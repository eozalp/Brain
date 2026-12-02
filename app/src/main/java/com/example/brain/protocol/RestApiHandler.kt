package com.example.brain.protocol

import com.example.brain.core.BrainStore
import com.example.brain.core.auth.AuthDecision
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.event.BrainEvent
import com.example.brain.core.event.BrainEventBus
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.AuditOutcome
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Permission
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.protocol.ContinuityBootstrapBuilder.toMap
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.net.URLDecoder
import java.util.UUID

data class RestDispatchResult(
    val httpStatus: Int,
    val contentType: String = "application/json; charset=utf-8",
    val body: String
)

/**
 * REST API v1 protocol adapter sharing the exact same centralized AuthorizationEngine as MCP.
 * Authenticates via X-API-Key or Authorization: Bearer and enforces protocol, scope, rate,
 * CIDR, write size, and granular permission checks on every endpoint.
 */
class RestApiHandler(
    private val store: BrainStore,
    private val authEngine: AuthorizationEngine,
    private val eventBus: BrainEventBus
) {
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(mapType)

    suspend fun handleRequest(
        method: String,
        rawPath: String,
        body: String,
        apiKey: String?,
        clientIp: String
    ): RestDispatchResult {
        val path = rawPath.substringBefore("?").trimEnd('/')
        val queryParams = parseQueryParams(rawPath.substringAfter("?", ""))
        val profiles = store.getAllAccessProfiles()

        val auth = authEngine.authenticateRequest(
            bearerToken = apiKey,
            clientIp = clientIp,
            profiles = profiles,
            payloadBytes = body.toByteArray(Charsets.UTF_8).size,
            requestedProtocol = AccessProtocol.REST_API
        )

        if (auth is AuthDecision.Denied) {
            store.logAudit(
                actor = auth.profile?.agentName ?: "unauthenticated",
                profileId = auth.profile?.id,
                action = "rest.auth",
                toolName = "$method $path",
                resourceId = null,
                clientIp = clientIp,
                outcome = AuditOutcome.DENIED,
                reason = auth.reason,
                bytesTransferred = body.length
            )
            eventBus.emit(BrainEvent.SecurityAlert("REST Auth Denied", auth.reason))
            return RestDispatchResult(
                httpStatus = auth.httpStatus,
                body = json(
                    mapOf(
                        "error" to auth.reason,
                        "hint" to "Provide a valid key via X-API-Key or Authorization: Bearer, then call GET /api/v1/guide"
                    )
                )
            )
        }

        val profile = (auth as AuthDecision.Allowed).profile
        val isWrite = method in setOf("POST", "PUT", "PATCH", "DELETE") && path != "/api/v1/search"

        return try {
            val result = route(method, path, queryParams, body, profile, clientIp)
            val allowed = result.httpStatus in 200..299
            if (allowed) {
                store.recordProfileUsage(profile.id, "REST $method $path", isWrite = isWrite)
                store.registerOrTouchAgent(profile, "REST API Client", listOf("rest-api-v1"), "$method $path", isWrite)
            }
            store.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "rest.${method.lowercase()}",
                toolName = "$method $path",
                resourceId = path.removePrefix("/api/v1/records/").takeIf { path.startsWith("/api/v1/records/") },
                clientIp = clientIp,
                outcome = if (allowed) AuditOutcome.ALLOWED else AuditOutcome.DENIED,
                reason = if (allowed) "REST $method $path succeeded" else "REST $method $path rejected (${result.httpStatus})",
                bytesTransferred = body.length
            )
            eventBus.emit(BrainEvent.ToolInvoked(profile.agentName, "REST $method $path", allowed = allowed))
            result
        } catch (ex: Exception) {
            store.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "rest.error",
                toolName = "$method $path",
                resourceId = null,
                clientIp = clientIp,
                outcome = AuditOutcome.ERROR,
                reason = ex.message ?: "REST request error",
                bytesTransferred = body.length
            )
            RestDispatchResult(500, body = json(mapOf("error" to (ex.message ?: "Internal server error"))))
        }
    }

    private suspend fun route(
        method: String,
        path: String,
        query: Map<String, String>,
        body: String,
        profile: AccessProfile,
        clientIp: String
    ): RestDispatchResult {
        return when {
            // First-contact agent navigation & self-discovery
            method == "GET" && (path == "/api/v1" || path == "/api/v1/guide") -> {
                val guide = AgentNavigationGuide.buildRestNavigationMap(profile, store, authEngine)
                RestDispatchResult(200, body = json(guide))
            }

            // One-call "Ta-Da" Character + Memory + Cross-LLM Continuity Bootstrap
            method == "GET" && (path == "/api/v1/bootstrap" || path == "/api/v1/bootstrap.md") -> {
                val requestedProject = query["project_id"]
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.RETRIEVE_CONTEXT, Permission.READ_MEMORIES),
                    targetProjectId = requestedProject
                )
                if (check is AuthDecision.Denied) return denied(check)
                val limit = (query["limit"]?.toIntOrNull() ?: 12).coerceAtMost(profile.limits.maxRetrievalItems)
                val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(
                    profile = profile,
                    store = store,
                    authEngine = authEngine,
                    projectId = requestedProject,
                    topic = query["topic"],
                    memoryLimit = limit
                )
                val wantMarkdown = path.endsWith(".md") || query["format"]?.lowercase() in setOf("md", "markdown")
                if (wantMarkdown) {
                    RestDispatchResult(200, contentType = "text/markdown; charset=utf-8", body = packet.wakeUpPrompt)
                } else {
                    RestDispatchResult(200, body = json(ContinuityBootstrapBuilder.toRestMap(packet)))
                }
            }

            method == "GET" && path == "/api/v1/persona" -> {
                val requestedProject = query["project_id"]
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.READ_MEMORIES, Permission.RETRIEVE_CONTEXT),
                    targetProjectId = requestedProject
                )
                if (check is AuthDecision.Denied) return denied(check)
                val allowedProjects = profile.scope.allowedProjects
                val scoped = store.getAllPersonas().filter { p ->
                    (allowedProjects.isEmpty() || p.projectId in allowedProjects) &&
                        (requestedProject.isNullOrBlank() || p.projectId == requestedProject)
                }
                val active = scoped.firstOrNull { it.isActive } ?: scoped.firstOrNull()
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "active_persona" to active?.toMap(),
                            "personas" to scoped.map { it.toMap() }
                        )
                    )
                )
            }

            method == "PUT" && path == "/api/v1/persona" -> {
                val payload = parseJsonMap(body) ?: return badRequest("Invalid JSON body")
                val targetProj = payload.str("project_id") ?: profile.scope.allowedProjects.firstOrNull() ?: "default"
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.EDIT_MEMORIES),
                    targetProjectId = targetProj,
                    payloadBytes = body.toByteArray(Charsets.UTF_8).size,
                    isWrite = true
                )
                if (check is AuthDecision.Denied) return denied(check)
                val existing = store.getActivePersona(targetProj)
                val saved = store.savePersona(
                    AgentPersona(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = payload.str("name") ?: existing?.name ?: "Companion",
                        role = payload.str("role") ?: existing?.role.orEmpty(),
                        personalityTraits = payload.strList("personality_traits").ifEmpty { existing?.personalityTraits.orEmpty() },
                        communicationStyle = payload.str("communication_style") ?: existing?.communicationStyle.orEmpty(),
                        coreValues = payload.strList("core_values").ifEmpty { existing?.coreValues.orEmpty() },
                        userRelationship = payload.str("user_relationship") ?: existing?.userRelationship.orEmpty(),
                        systemPromptDirective = payload.str("system_prompt_directive") ?: existing?.systemPromptDirective.orEmpty(),
                        projectId = targetProj,
                        isActive = true,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                RestDispatchResult(200, body = json(mapOf("saved" to true, "persona" to saved.toMap())))
            }

            method == "GET" && path == "/api/v1/checkpoints" -> {
                val requestedProject = query["project_id"]
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.READ_MEMORIES, Permission.RETRIEVE_CONTEXT),
                    targetProjectId = requestedProject
                )
                if (check is AuthDecision.Denied) return denied(check)
                val limit = (query["limit"]?.toIntOrNull() ?: 10).coerceAtMost(profile.limits.maxRetrievalItems)
                val allowedProjects = profile.scope.allowedProjects
                val cps = store.getSessionCheckpoints(requestedProject, limit).filter { cp ->
                    allowedProjects.isEmpty() || cp.projectId in allowedProjects
                }
                RestDispatchResult(
                    200,
                    body = json(mapOf("count" to cps.size, "checkpoints" to cps.map { it.toMap() }))
                )
            }

            method == "POST" && path == "/api/v1/checkpoints" -> {
                val payload = parseJsonMap(body) ?: return badRequest("Invalid JSON body")
                val targetProj = payload.str("project_id") ?: profile.scope.allowedProjects.firstOrNull() ?: "default"
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.WRITE_MEMORIES),
                    targetProjectId = targetProj,
                    payloadBytes = body.toByteArray(Charsets.UTF_8).size,
                    isWrite = true
                )
                if (check is AuthDecision.Denied) return denied(check)
                val activePersona = store.getActivePersona(targetProj)
                val saved = store.saveSessionCheckpoint(
                    SessionCheckpoint(
                        id = UUID.randomUUID().toString(),
                        projectId = targetProj,
                        personaId = activePersona?.id,
                        llmSource = payload.str("llm_source") ?: profile.agentName,
                        sessionTitle = payload.str("session_title") ?: "Cross-LLM Handoff",
                        summary = payload.str("summary") ?: return badRequest("Missing 'summary' field"),
                        activeGoals = payload.strList("active_goals"),
                        openThreads = payload.strList("open_threads"),
                        emotionalContext = payload.str("emotional_context").orEmpty(),
                        keyRecordIds = payload.strList("key_record_ids"),
                        createdAt = System.currentTimeMillis()
                    )
                )
                RestDispatchResult(
                    201,
                    body = json(
                        mapOf(
                            "checkpoint_id" to saved.id,
                            "checkpoint" to saved.toMap(),
                            "message" to "Session handoff saved. Any next LLM can resume seamlessly via GET /api/v1/bootstrap."
                        )
                    )
                )
            }

            method == "GET" && path == "/api/v1/openapi.json" -> {
                RestDispatchResult(200, body = json(AgentNavigationGuide.buildOpenApiSpec(profile)))
            }

            method == "GET" && path == "/api/v1/whoami" -> {
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "agent_name" to profile.agentName,
                            "profile_id" to profile.id,
                            "preset" to profile.preset.label,
                            "allowed_protocol" to profile.allowedProtocol.label,
                            "permissions" to profile.permissions.map { it.name }.sorted(),
                            "scope" to profile.scope.summary(),
                            "expires_at" to profile.expiresAt,
                            "rate_limit_per_minute" to profile.limits.rateLimitPerMinute,
                            "guide_url" to "/api/v1/guide"
                        )
                    )
                )
            }

            method == "GET" && path == "/api/v1/health" -> {
                val check = authEngine.authorizePermissions(profile, setOf(Permission.READ_SERVER_STATUS))
                if (check is AuthDecision.Denied) return denied(check)
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "status" to "healthy",
                            "records" to store.getAllRecords().size,
                            "projects" to store.getAllProjects().size,
                            "open_conflicts" to store.getOpenConflicts().size
                        )
                    )
                )
            }

            method == "GET" && path == "/api/v1/projects" -> {
                val accessible = store.getAllProjects().filter {
                    profile.scope.allowedProjects.isEmpty() || it.id in profile.scope.allowedProjects
                }
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "count" to accessible.size,
                            "projects" to accessible.map {
                                mapOf("id" to it.id, "name" to it.name, "description" to it.description, "default_folder" to it.defaultFolder)
                            }
                        )
                    )
                )
            }

            method == "GET" && path == "/api/v1/records" -> {
                val check = authEngine.authorizePermissions(
                    profile,
                    setOf(Permission.READ_DOCUMENTS, Permission.READ_MEMORIES, Permission.SEARCH_KNOWLEDGE),
                    targetProjectId = query["project_id"]
                )
                if (check is AuthDecision.Denied) return denied(check)
                val q = query["q"].orEmpty()
                val type = query["type"]?.let { runCatching { KnowledgeType.valueOf(it.uppercase()) }.getOrNull() }
                val limit = (query["limit"]?.toIntOrNull() ?: 20).coerceAtMost(profile.limits.maxRetrievalItems)
                val results = if (q.isNotBlank()) {
                    store.hybridSearch(
                        query = q,
                        scope = profile.scope,
                        projectId = query["project_id"],
                        type = type,
                        semanticEnabled = Permission.SEMANTIC_SEARCH in profile.permissions,
                        limit = limit
                    ).map { it.record.toRestMap(it.totalScore) }
                } else {
                    authEngine.filterPermittedRecords(profile, store.getAllRecords())
                        .filter {
                            (query["project_id"].isNullOrBlank() || it.projectId == query["project_id"]) &&
                                (type == null || it.type == type)
                        }
                        .take(limit)
                        .map { it.toRestMap() }
                }
                RestDispatchResult(200, body = json(mapOf("count" to results.size, "records" to results)))
            }

            method == "GET" && path.startsWith("/api/v1/records/") -> {
                val id = path.removePrefix("/api/v1/records/")
                val check = authEngine.authorizePermissions(profile, setOf(Permission.READ_DOCUMENTS, Permission.READ_MEMORIES))
                if (check is AuthDecision.Denied) return denied(check)
                val rec = store.getRecordById(id) ?: return RestDispatchResult(404, body = json(mapOf("error" to "Record not found")))
                val scopeCheck = authEngine.authorizeRecordAccess(profile, rec)
                if (scopeCheck is AuthDecision.Denied) return denied(scopeCheck)
                RestDispatchResult(200, body = json(mapOf("record" to rec.toRestMap())))
            }

            method == "POST" && path == "/api/v1/records" -> {
                val payload = parseJsonMap(body) ?: return badRequest("Invalid JSON body")
                val type = payload.str("type")?.let { runCatching { KnowledgeType.valueOf(it.uppercase()) }.getOrNull() }
                    ?: KnowledgeType.DOCUMENT
                val requiredPerm = when (type) {
                    KnowledgeType.MEMORY -> setOf(Permission.WRITE_MEMORIES)
                    KnowledgeType.OBSERVATION -> setOf(Permission.WRITE_OBSERVATIONS, Permission.WRITE_MEMORIES)
                    KnowledgeType.DECISION -> setOf(Permission.RECORD_DECISIONS, Permission.CREATE_DOCUMENTS)
                    else -> setOf(Permission.CREATE_DOCUMENTS, Permission.WRITE_MEMORIES)
                }
                val projectId = payload.str("project_id") ?: profile.scope.allowedProjects.firstOrNull() ?: "default"
                val folder = payload.str("folder") ?: "/"
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = requiredPerm,
                    targetProjectId = projectId,
                    targetFolder = folder,
                    payloadBytes = body.toByteArray(Charsets.UTF_8).size,
                    isWrite = true
                )
                if (check is AuthDecision.Denied) return denied(check)

                val (saved, conflicts) = store.saveKnowledgeRecord(
                    existingId = null,
                    projectId = projectId,
                    folder = folder,
                    category = payload.str("category") ?: "general",
                    title = payload.str("title") ?: "Untitled Record",
                    content = payload.str("content").orEmpty(),
                    type = type,
                    epistemicStatus = payload.str("epistemic_status")
                        ?.let { runCatching { EpistemicStatus.valueOf(it.uppercase()) }.getOrNull() }
                        ?: EpistemicStatus.VERIFIED_FACT,
                    source = payload.str("source") ?: "rest:${profile.agentName}",
                    originatingAgent = profile.agentName,
                    confidence = payload.num("confidence")?.toFloat() ?: 0.85f,
                    tags = payload.strList("tags"),
                    changeSummary = "Created via REST API ($clientIp)"
                )
                RestDispatchResult(
                    201,
                    body = json(
                        mapOf(
                            "record" to saved.toRestMap(),
                            "conflicts_detected" to conflicts.size
                        )
                    )
                )
            }

            method == "PUT" && path.startsWith("/api/v1/records/") -> {
                val id = path.removePrefix("/api/v1/records/")
                val payload = parseJsonMap(body) ?: return badRequest("Invalid JSON body")
                val existing = store.getRecordById(id) ?: return RestDispatchResult(404, body = json(mapOf("error" to "Record not found")))
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.EDIT_DOCUMENTS, Permission.EDIT_MEMORIES),
                    targetProjectId = existing.projectId,
                    targetFolder = existing.folder,
                    payloadBytes = body.toByteArray(Charsets.UTF_8).size,
                    isWrite = true
                )
                if (check is AuthDecision.Denied) return denied(check)
                val scopeCheck = authEngine.authorizeRecordAccess(profile, existing)
                if (scopeCheck is AuthDecision.Denied) return denied(scopeCheck)

                val (saved, conflicts) = store.saveKnowledgeRecord(
                    existingId = existing.id,
                    projectId = existing.projectId,
                    folder = payload.str("folder") ?: existing.folder,
                    category = payload.str("category") ?: existing.category,
                    title = payload.str("title") ?: existing.title,
                    content = payload.str("content") ?: existing.content,
                    type = existing.type,
                    epistemicStatus = payload.str("epistemic_status")
                        ?.let { runCatching { EpistemicStatus.valueOf(it.uppercase()) }.getOrNull() }
                        ?: existing.epistemicStatus,
                    source = existing.source,
                    originatingAgent = profile.agentName,
                    confidence = payload.num("confidence")?.toFloat() ?: existing.confidence,
                    tags = payload.strList("tags").ifEmpty { existing.tags },
                    changeSummary = payload.str("change_summary") ?: "Updated via REST API"
                )
                RestDispatchResult(200, body = json(mapOf("record" to saved.toRestMap(), "conflicts_detected" to conflicts.size)))
            }

            method == "DELETE" && path.startsWith("/api/v1/records/") -> {
                val id = path.removePrefix("/api/v1/records/")
                val existing = store.getRecordById(id) ?: return RestDispatchResult(404, body = json(mapOf("error" to "Record not found")))
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.DELETE_DOCUMENTS, Permission.DELETE_MEMORIES),
                    targetProjectId = existing.projectId,
                    isDestructive = false
                )
                if (check is AuthDecision.Denied) return denied(check)
                val scopeCheck = authEngine.authorizeRecordAccess(profile, existing)
                if (scopeCheck is AuthDecision.Denied) return denied(scopeCheck)

                if (profile.limits.requireApprovalForDestructive) {
                    val approval = store.queueDestructiveApproval(
                        profile = profile,
                        protocol = "REST",
                        action = "DELETE /api/v1/records/$id",
                        targetRecord = existing,
                        reason = "REST client '${profile.agentName}' requested deletion of '${existing.title}'",
                        clientIp = clientIp
                    )
                    eventBus.emit(BrainEvent.SecurityAlert("Approval Required", "${profile.agentName} requested REST delete on '${existing.title}'"))
                    return RestDispatchResult(
                        202,
                        body = json(
                            mapOf(
                                "status" to "PENDING_APPROVAL",
                                "approval_id" to approval.id,
                                "poll_url" to "/api/v1/approvals/${approval.id}",
                                "message" to "Destructive delete queued for operator approval in Brain Android app."
                            )
                        )
                    )
                }

                val deleted = store.deleteKnowledgeRecord(id)
                RestDispatchResult(200, body = json(mapOf("deleted" to deleted, "id" to id)))
            }

            method == "GET" && path.startsWith("/api/v1/approvals/") -> {
                val approvalId = path.removePrefix("/api/v1/approvals/")
                val approval = store.getApprovalById(approvalId)
                    ?: return RestDispatchResult(404, body = json(mapOf("error" to "Approval request not found")))
                // Strictly enforce per-profile isolation so no agent can inspect another agent's approvals
                if (approval.profileId != profile.id) {
                    return RestDispatchResult(403, body = json(mapOf("error" to "Approval request belongs to a different profile")))
                }
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "id" to approval.id,
                            "status" to approval.status.name,
                            "protocol" to approval.protocol,
                            "action" to approval.action,
                            "target_record_id" to approval.targetRecordId,
                            "target_title" to approval.targetRecordTitle,
                            "requested_at" to approval.requestedAt,
                            "resolved_at" to approval.resolvedAt
                        )
                    )
                )
            }

            method == "POST" && path.startsWith("/api/v1/records/") && path.endsWith("/extract") -> {
                val id = path.removePrefix("/api/v1/records/").removeSuffix("/extract")
                val existing = store.getRecordById(id)
                    ?: return RestDispatchResult(404, body = json(mapOf("error" to "Record not found")))
                val readCheck = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.READ_DOCUMENTS, Permission.READ_MEMORIES),
                    targetProjectId = existing.projectId
                )
                if (readCheck is AuthDecision.Denied) return denied(readCheck)
                val writeCheck = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.WRITE_MEMORIES),
                    targetProjectId = existing.projectId,
                    isWrite = true
                )
                if (writeCheck is AuthDecision.Denied) return denied(writeCheck)
                val scopeCheck = authEngine.authorizeRecordAccess(profile, existing)
                if (scopeCheck is AuthDecision.Denied) return denied(scopeCheck)

                val extracted = store.extractAtomicMemories(id, profile.agentName)
                RestDispatchResult(
                    201,
                    body = json(
                        mapOf(
                            "source_record_id" to id,
                            "extracted_count" to extracted.size,
                            "records" to extracted.map { it.toRestMap() }
                        )
                    )
                )
            }

            method == "POST" && path == "/api/v1/search" -> {
                val payload = parseJsonMap(body) ?: return badRequest("Invalid JSON body")
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.SEARCH_KNOWLEDGE),
                    targetProjectId = payload.str("project_id")
                )
                if (check is AuthDecision.Denied) return denied(check)
                val queryText = payload.str("query").orEmpty()
                val limit = (payload.num("limit")?.toInt() ?: 15).coerceAtMost(profile.limits.maxRetrievalItems)
                val type = payload.str("type")?.let { runCatching { KnowledgeType.valueOf(it.uppercase()) }.getOrNull() }
                val semantic = Permission.SEMANTIC_SEARCH in profile.permissions
                val results = store.hybridSearch(
                    query = queryText,
                    scope = profile.scope,
                    projectId = payload.str("project_id"),
                    type = type,
                    semanticEnabled = semantic,
                    limit = limit
                )
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "query" to queryText,
                            "semantic_used" to semantic,
                            "count" to results.size,
                            "results" to results.map { it.record.toRestMap(it.totalScore) }
                        )
                    )
                )
            }

            method == "GET" && path == "/api/v1/relationships" -> {
                val check = authEngine.authorizePermissions(profile, setOf(Permission.READ_RELATIONSHIPS))
                if (check is AuthDecision.Denied) return denied(check)
                val permittedIds = authEngine.filterPermittedRecords(profile, store.getAllRecords()).map { it.id }.toSet()
                val rels = store.getRelationships(query["record_id"])
                    .filter { it.sourceId in permittedIds || it.targetId in permittedIds }
                    .take(profile.limits.maxRetrievalItems)
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "count" to rels.size,
                            "relationships" to rels.map {
                                mapOf("id" to it.id, "source_id" to it.sourceId, "target_id" to it.targetId, "relation_type" to it.relationType, "weight" to it.weight)
                            }
                        )
                    )
                )
            }

            method == "POST" && path == "/api/v1/relationships" -> {
                val payload = parseJsonMap(body) ?: return badRequest("Invalid JSON body")
                val check = authEngine.authorizePermissions(profile, setOf(Permission.CREATE_RELATIONSHIPS), isWrite = true, payloadBytes = body.length)
                if (check is AuthDecision.Denied) return denied(check)
                val src = payload.str("source_id") ?: return badRequest("Missing source_id")
                val dst = payload.str("target_id") ?: return badRequest("Missing target_id")
                val srcRec = store.getRecordById(src)
                val dstRec = store.getRecordById(dst)
                if (srcRec != null && authEngine.authorizeRecordAccess(profile, srcRec) is AuthDecision.Denied) {
                    return RestDispatchResult(403, body = json(mapOf("error" to "Source record outside scope")))
                }
                if (dstRec != null && authEngine.authorizeRecordAccess(profile, dstRec) is AuthDecision.Denied) {
                    return RestDispatchResult(403, body = json(mapOf("error" to "Target record outside scope")))
                }
                val rel = store.linkEntities(src, dst, payload.str("relation_type") ?: "related_to", payload.num("weight")?.toFloat() ?: 1f, payload.str("metadata").orEmpty(), profile.agentName)
                RestDispatchResult(201, body = json(mapOf("relationship_id" to rel.id, "relation_type" to rel.relationType)))
            }

            method == "GET" && path == "/api/v1/export" -> {
                val check = authEngine.authorizePermissions(profile, setOf(Permission.BACKUP), targetProjectId = query["project_id"])
                if (check is AuthDecision.Denied) return denied(check)
                val format = query["format"]?.lowercase() ?: "json"
                if (format == "markdown" || format == "md") {
                    val md = store.exportMarkdownBundle(scope = profile.scope, projectId = query["project_id"])
                    RestDispatchResult(200, contentType = "text/markdown; charset=utf-8", body = md)
                } else {
                    val jsonExport = store.exportBackupJson(scope = profile.scope)
                    RestDispatchResult(200, body = jsonExport)
                }
            }

            method == "POST" && path == "/api/v1/import" -> {
                val payload = parseJsonMap(body) ?: return badRequest("Invalid JSON body")
                val projectId = payload.str("project_id") ?: profile.scope.allowedProjects.firstOrNull() ?: "default"
                val check = authEngine.authorizePermissions(
                    profile = profile,
                    requiredAnyOf = setOf(Permission.CREATE_DOCUMENTS, Permission.WRITE_MEMORIES),
                    targetProjectId = projectId,
                    payloadBytes = body.toByteArray(Charsets.UTF_8).size,
                    isWrite = true
                )
                if (check is AuthDecision.Denied) return denied(check)

                val format = payload.str("format")?.lowercase() ?: "markdown"
                val data = payload.str("data") ?: return badRequest("Missing 'data' string field")
                val importResult = if (format == "json") {
                    store.importPortableJson(data, defaultProjectId = projectId, originatingAgent = profile.agentName)
                } else {
                    store.importMarkdownContent(data, defaultProjectId = projectId, originatingAgent = profile.agentName)
                }
                RestDispatchResult(
                    if (importResult.success) 201 else 400,
                    body = json(
                        mapOf(
                            "success" to importResult.success,
                            "imported_count" to importResult.importedCount,
                            "conflicts_detected" to importResult.conflictsDetected,
                            "format" to importResult.format,
                            "message" to importResult.message
                        )
                    )
                )
            }

            method == "POST" && path == "/api/v1/agents/register" -> {
                val payload = parseJsonMap(body) ?: emptyMap()
                val check = authEngine.authorizePermissions(profile, setOf(Permission.REGISTER_AGENT), isWrite = true)
                if (check is AuthDecision.Denied) return denied(check)
                val agent = store.registerOrTouchAgent(
                    profile = profile,
                    clientType = payload.str("client_type") ?: "REST AI Agent",
                    capabilities = payload.strList("capabilities").ifEmpty { listOf("rest-api-v1") },
                    toolName = "POST /api/v1/agents/register",
                    isWrite = true
                )
                val guide = AgentNavigationGuide.buildRestNavigationMap(profile, store, authEngine)
                RestDispatchResult(
                    200,
                    body = json(
                        mapOf(
                            "agent_id" to agent.id,
                            "name" to agent.name,
                            "status" to agent.status,
                            "navigation_guide" to guide
                        )
                    )
                )
            }

            else -> RestDispatchResult(
                404,
                body = json(
                    mapOf(
                        "error" to "Unknown REST endpoint: $method $path",
                        "navigation_guide" to "/api/v1/guide"
                    )
                )
            )
        }
    }

    private fun denied(d: AuthDecision.Denied) = RestDispatchResult(d.httpStatus, body = json(mapOf("error" to d.reason)))
    private fun badRequest(msg: String) = RestDispatchResult(400, body = json(mapOf("error" to msg)))
    private fun json(map: Map<String, Any?>): String = mapAdapter.toJson(map)
    private fun parseJsonMap(raw: String): Map<String, Any?>? = runCatching { mapAdapter.fromJson(raw) }.getOrNull()

    private fun parseQueryParams(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null else {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault(pair.substring(0, idx))
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
                k to v
            }
        }.toMap()
    }

    private fun KnowledgeRecord.toRestMap(score: Float? = null): Map<String, Any?> = buildMap {
        put("id", id)
        put("project_id", projectId)
        put("folder", folder)
        put("category", category)
        put("title", title)
        put("content", content)
        put("type", type.name)
        put("epistemic_status", epistemicStatus.name)
        put("confidence", confidence)
        put("source", source)
        put("originating_agent", originatingAgent)
        put("version", version)
        put("tags", tags)
        put("updated_at", updatedAt)
        if (score != null) put("score", score)
    }

    private fun Map<String, Any?>.str(key: String): String? = this[key]?.toString()?.takeIf { it.isNotBlank() }
    private fun Map<String, Any?>.num(key: String): Double? = when (val v = this[key]) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull()
        else -> null
    }
    private fun Map<String, Any?>.strList(key: String): List<String> = when (val v = this[key]) {
        is List<*> -> v.mapNotNull { it?.toString()?.trim() }.filter { it.isNotBlank() }
        is String -> v.split(",").map { it.trim() }.filter { it.isNotBlank() }
        else -> emptyList()
    }
}
