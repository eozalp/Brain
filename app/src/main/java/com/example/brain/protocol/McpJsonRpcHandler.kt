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
import java.util.UUID

data class McpDispatchResult(
    val httpStatus: Int,
    val jsonResponse: String,
    val isNotificationAck: Boolean = false
)

/**
 * Transport-agnostic MCP JSON-RPC 2.0 dispatcher usable over Streamable HTTP (Android/Desktop)
 * or stdio (Desktop/CLI). Enforces server-side AuthorizationEngine checks on every operation.
 */
class McpJsonRpcHandler(
    private val repository: BrainStore,
    private val authEngine: AuthorizationEngine,
    private val eventBus: BrainEventBus
) {
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(mapType)

    suspend fun handleRequest(
        rawBody: String,
        bearerToken: String?,
        clientIp: String
    ): McpDispatchResult {
        val profiles = repository.getAllAccessProfiles()
        val auth = authEngine.authenticateRequest(
            bearerToken = bearerToken,
            clientIp = clientIp,
            profiles = profiles,
            payloadBytes = rawBody.toByteArray(Charsets.UTF_8).size,
            requestedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )

        if (auth is AuthDecision.Denied) {
            repository.logAudit(
                actor = auth.profile?.agentName ?: "unauthenticated",
                profileId = auth.profile?.id,
                action = "mcp.auth",
                toolName = null,
                resourceId = null,
                clientIp = clientIp,
                outcome = AuditOutcome.DENIED,
                reason = auth.reason,
                bytesTransferred = rawBody.length
            )
            eventBus.emit(BrainEvent.SecurityAlert("MCP Auth Denied", auth.reason))
            return McpDispatchResult(
                httpStatus = auth.httpStatus,
                jsonResponse = errorJson(null, -32001, auth.reason)
            )
        }

        val profile = (auth as AuthDecision.Allowed).profile
        val requestMap = runCatching { mapAdapter.fromJson(rawBody) }.getOrNull()
            ?: return McpDispatchResult(400, errorJson(null, -32700, "Parse error: invalid JSON-RPC payload"))

        val id = requestMap["id"]
        val method = requestMap["method"] as? String
            ?: return McpDispatchResult(400, errorJson(id, -32600, "Invalid Request: missing method"))
        @Suppress("UNCHECKED_CAST")
        val params = requestMap["params"] as? Map<String, Any?> ?: emptyMap()

        return when (method) {
            "initialize" -> {
                repository.recordProfileUsage(profile.id, "initialize", isWrite = false)
                repository.registerOrTouchAgent(profile, "MCP Streamable HTTP", listOf("mcp-2025-03-26"), "initialize", false)
                repository.logAudit(
                    actor = profile.agentName,
                    profileId = profile.id,
                    action = "mcp.initialize",
                    toolName = "initialize",
                    resourceId = null,
                    clientIp = clientIp,
                    outcome = AuditOutcome.ALLOWED,
                    reason = "MCP session initialized",
                    bytesTransferred = rawBody.length
                )
                val instructions = AgentNavigationGuide.buildMcpFirstContactInstructions(profile, repository)
                val result = mapOf(
                    "protocolVersion" to McpToolRegistry.MCP_PROTOCOL_VERSION,
                    "capabilities" to mapOf(
                        "tools" to mapOf("listChanged" to false),
                        "resources" to mapOf("listChanged" to false),
                        "prompts" to mapOf("listChanged" to false)
                    ),
                    "serverInfo" to mapOf(
                        "name" to "BRAIN Knowledge Infrastructure",
                        "version" to "2.0.0"
                    ),
                    "instructions" to instructions
                )
                McpDispatchResult(200, successJson(id, result))
            }

            "notifications/initialized" -> {
                McpDispatchResult(202, "", isNotificationAck = true)
            }

            "ping" -> {
                McpDispatchResult(200, successJson(id, mapOf("status" to "ok")))
            }

            "tools/list" -> {
                repository.recordProfileUsage(profile.id, "tools/list", isWrite = false)
                McpDispatchResult(
                    200,
                    successJson(id, mapOf("tools" to McpToolRegistry.toolsVisibleFor(profile)))
                )
            }

            "resources/list" -> {
                val permitted = authEngine.filterPermittedRecords(profile, repository.getAllRecords())
                val systemResources = listOf(
                    mapOf(
                        "uri" to "brain://identity/bootstrap",
                        "name" to "Zero-Amnesia Identity & Continuity Bootstrap",
                        "mimeType" to "text/markdown",
                        "description" to "Instant Wake-Up Charter containing active AI character/persona, latest cross-LLM session handoff, and core memories."
                    ),
                    mapOf(
                        "uri" to "brain://identity/persona",
                        "name" to "Active Portable AI Character (Persona)",
                        "mimeType" to "application/json",
                        "description" to "Active character traits, communication style, core values, and user relationship."
                    ),
                    mapOf(
                        "uri" to "brain://continuity/latest",
                        "name" to "Latest Cross-LLM Session Checkpoints",
                        "mimeType" to "application/json",
                        "description" to "Recent session handoffs across LLMs (summary, active goals, open threads)."
                    ),
                    mapOf(
                        "uri" to "brain://navigation/guide",
                        "name" to "First-Contact Agent Navigation Guide",
                        "mimeType" to "application/json",
                        "description" to "Caller-scoped orientation map: accessible projects, effective permissions, workflow, and tool guide."
                    )
                )
                val resources = systemResources + permitted.map { rec ->
                    mapOf(
                        "uri" to "brain://${rec.projectId}/${rec.id}",
                        "name" to rec.title,
                        "mimeType" to "text/markdown",
                        "description" to "${rec.type.label} (${rec.epistemicStatus.label})"
                    )
                }
                McpDispatchResult(200, successJson(id, mapOf("resources" to resources)))
            }

            "resources/read" -> {
                val uri = params["uri"] as? String
                    ?: return McpDispatchResult(400, errorJson(id, -32602, "Missing resource uri"))
                when {
                    uri == "brain://identity/bootstrap" -> {
                        val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(profile, repository, authEngine)
                        val contents = listOf(
                            mapOf("uri" to uri, "mimeType" to "text/markdown", "text" to packet.wakeUpPrompt)
                        )
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)))
                    }
                    uri == "brain://identity/persona" -> {
                        val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(profile, repository, authEngine)
                        val contents = listOf(
                            mapOf(
                                "uri" to uri,
                                "mimeType" to "application/json",
                                "text" to mapAdapter.toJson(mapOf("persona" to packet.activePersona?.toMap()))
                            )
                        )
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)))
                    }
                    uri == "brain://continuity/latest" -> {
                        val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(profile, repository, authEngine)
                        val contents = listOf(
                            mapOf(
                                "uri" to uri,
                                "mimeType" to "application/json",
                                "text" to mapAdapter.toJson(mapOf("checkpoints" to packet.latestCheckpoints.map { it.toMap() }))
                            )
                        )
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)))
                    }
                    uri == "brain://navigation/guide" -> {
                        val guideMap = AgentNavigationGuide.buildRestNavigationMap(profile, repository, authEngine)
                        val contents = listOf(
                            mapOf(
                                "uri" to uri,
                                "mimeType" to "application/json",
                                "text" to mapAdapter.toJson(guideMap)
                            )
                        )
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)))
                    }
                    uri.startsWith("brain://") -> {
                        val recordId = uri.substringAfterLast("/")
                        val rec = repository.getRecordById(recordId)
                            ?: return McpDispatchResult(404, errorJson(id, -32004, "Resource not found"))
                        if (authEngine.authorizeRecordAccess(profile, rec) is AuthDecision.Denied) {
                            return McpDispatchResult(403, errorJson(id, -32003, "Resource outside allowed scope"))
                        }
                        val contents = listOf(
                            mapOf(
                                "uri" to uri,
                                "mimeType" to "text/markdown",
                                "text" to repository.exportRecordAsMarkdown(rec)
                            )
                        )
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)))
                    }
                    else -> McpDispatchResult(404, errorJson(id, -32004, "Unknown resource URI"))
                }
            }

            "prompts/list" -> {
                repository.recordProfileUsage(profile.id, "prompts/list", isWrite = false)
                McpDispatchResult(200, successJson(id, mapOf("prompts" to McpToolRegistry.promptsListMaps())))
            }

            "prompts/get" -> handlePromptGet(id, profile, params)

            "tools/call" -> handleToolCall(id, profile, params, clientIp, rawBody.length)

            else -> McpDispatchResult(
                404,
                errorJson(id, -32601, "Method not found: $method")
            )
        }
    }

    private suspend fun handlePromptGet(
        id: Any?,
        profile: AccessProfile,
        params: Map<String, Any?>
    ): McpDispatchResult {
        val name = params["name"] as? String
            ?: return McpDispatchResult(400, errorJson(id, -32602, "Missing prompt name"))
        @Suppress("UNCHECKED_CAST")
        val args = params["arguments"] as? Map<String, Any?> ?: emptyMap()
        val requestedProject = args.str("project_id")
        if (requestedProject != null && profile.scope.allowedProjects.isNotEmpty() && requestedProject !in profile.scope.allowedProjects) {
            return McpDispatchResult(403, errorJson(id, -32003, "Project '$requestedProject' is outside allowed scope"))
        }

        val promptDef = McpToolRegistry.allPrompts.firstOrNull { it.name == name }
            ?: return McpDispatchResult(404, errorJson(id, -32004, "Unknown prompt: $name"))

        val targetProject = requestedProject ?: profile.scope.allowedProjects.firstOrNull() ?: "default"
        val promptText = when (name) {
            "wake_up_as_companion" -> {
                val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(
                    profile = profile,
                    store = repository,
                    authEngine = authEngine,
                    projectId = requestedProject,
                    topic = args.str("topic")
                )
                packet.wakeUpPrompt
            }

            "onboard_to_brain" -> buildString {
                appendLine(AgentNavigationGuide.buildMcpFirstContactInstructions(profile, repository))
                appendLine()
                appendLine("Focus Project: $targetProject")
                appendLine("Tip: Embed [[Record Title]] inside Markdown content to automatically create 'mentions' edges in the BRAIN knowledge graph.")
            }.trim()

            "capture_architecture_decision" -> {
                val topic = args.str("topic") ?: "Unnamed Architecture Decision"
                buildString {
                    appendLine("Record an Architecture Decision Record (ADR) in project '$targetProject' for topic: $topic.")
                    appendLine("1. First call `retrieve_agent_context` with query=\"$topic\" to inspect prior decisions and avoid contradictions.")
                    appendLine("2. Call `record_decision` with title=\"ADR: $topic\", project_id=\"$targetProject\", tags=[\"adr\", \"architecture\"].")
                    appendLine("3. Structure Markdown content with Context, Decision, Consequences, and [[WikiLinks]] to related records.")
                    appendLine("4. If the decision depends on other records, call `link_entities` with relation_type=\"depends_on\" or \"supersedes\".")
                }.trim()
            }

            "audit_project_conflicts" -> {
                val permittedIds = authEngine.filterPermittedRecords(profile, repository.getAllRecords())
                    .filter { requestedProject == null || it.projectId == requestedProject }
                    .map { it.id }.toSet()
                val scopedConflicts = repository.getOpenConflicts().filter {
                    it.primaryRecordId in permittedIds && it.conflictingRecordId in permittedIds
                }
                buildString {
                    appendLine("Audit open conflicts for project scope '$targetProject' (profile: ${profile.agentName}).")
                    appendLine("Open scoped contradictions detected: ${scopedConflicts.size}")
                    scopedConflicts.take(10).forEachIndexed { idx, c ->
                        appendLine("${idx + 1}. Conflict ${c.id}: ${c.reason} (records: ${c.primaryRecordId} vs ${c.conflictingRecordId})")
                    }
                    appendLine("Inspect both records via `recall` or `resources/read`, verify provenance, and propose a consolidated resolution without silently deleting historical versions.")
                }.trim()
            }

            else -> return McpDispatchResult(404, errorJson(id, -32004, "Unknown prompt: $name"))
        }

        repository.recordProfileUsage(profile.id, "prompts/get:$name", isWrite = false)
        val result = mapOf(
            "description" to promptDef.description,
            "messages" to listOf(
                mapOf(
                    "role" to "user",
                    "content" to mapOf(
                        "type" to "text",
                        "text" to promptText
                    )
                )
            )
        )
        return McpDispatchResult(200, successJson(id, result))
    }

    private suspend fun handleToolCall(
        id: Any?,
        profile: AccessProfile,
        params: Map<String, Any?>,
        clientIp: String,
        rawBytes: Int
    ): McpDispatchResult {
        val toolName = params["name"] as? String
            ?: return McpDispatchResult(400, errorJson(id, -32602, "Missing tool name"))
        @Suppress("UNCHECKED_CAST")
        val args = params["arguments"] as? Map<String, Any?> ?: emptyMap()

        val targetProject = args.str("project_id")
        val targetFolder = args.str("folder")
        val targetTags = args.strList("tags")
        val contentBytes = (args.str("content") ?: "").toByteArray(Charsets.UTF_8).size

        // Human-in-the-loop destructive approval queue: if caller has DELETE_MEMORIES and record is in scope,
        // queue a PendingApproval for operator decision instead of immediately executing deletion.
        if (toolName == "delete_memory" && profile.limits.requireApprovalForDestructive) {
            val baseAuthz = authEngine.authorizeToolCall(
                profile = profile,
                toolName = toolName,
                targetProjectId = targetProject,
                targetFolder = targetFolder,
                targetTags = targetTags,
                payloadBytes = contentBytes.coerceAtLeast(rawBytes),
                destructiveApproved = true
            )
            if (baseAuthz is AuthDecision.Denied) {
                repository.logAudit(
                    actor = profile.agentName,
                    profileId = profile.id,
                    action = "mcp.tools.call",
                    toolName = toolName,
                    resourceId = args.str("id") ?: targetProject,
                    clientIp = clientIp,
                    outcome = AuditOutcome.DENIED,
                    reason = baseAuthz.reason,
                    bytesTransferred = rawBytes
                )
                eventBus.emit(BrainEvent.ToolInvoked(profile.agentName, toolName, allowed = false))
                return McpDispatchResult(baseAuthz.httpStatus, errorJson(id, -32003, baseAuthz.reason))
            }

            val recordId = args.str("id")
                ?: return McpDispatchResult(400, errorJson(id, -32602, "Missing id"))
            val existing = repository.getRecordById(recordId)
                ?: return McpDispatchResult(404, errorJson(id, -32004, "Memory '$recordId' not found"))
            val scopeCheck = authEngine.authorizeRecordAccess(profile, existing)
            if (scopeCheck is AuthDecision.Denied) {
                repository.logAudit(
                    actor = profile.agentName,
                    profileId = profile.id,
                    action = "mcp.tools.call",
                    toolName = toolName,
                    resourceId = recordId,
                    clientIp = clientIp,
                    outcome = AuditOutcome.DENIED,
                    reason = scopeCheck.reason,
                    bytesTransferred = rawBytes
                )
                return McpDispatchResult(403, errorJson(id, -32003, scopeCheck.reason))
            }

            val approval = repository.queueDestructiveApproval(
                profile = profile,
                protocol = "MCP",
                action = "delete_memory",
                targetRecord = existing,
                reason = "MCP agent '${profile.agentName}' requested deletion of '${existing.title}'",
                clientIp = clientIp
            )
            repository.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "mcp.approval.queued",
                toolName = toolName,
                resourceId = recordId,
                clientIp = clientIp,
                outcome = AuditOutcome.DENIED,
                reason = "Destructive operation queued for operator approval (approval_id=${approval.id})",
                bytesTransferred = rawBytes
            )
            eventBus.emit(BrainEvent.SecurityAlert("Approval Required", "${profile.agentName} requested delete_memory on '${existing.title}'"))
            return McpDispatchResult(
                httpStatus = 403,
                jsonResponse = errorJson(
                    id,
                    -32003,
                    "Destructive operation requires operator approval (status=PENDING_APPROVAL, approval_id=${approval.id})"
                )
            )
        }

        val authz = authEngine.authorizeToolCall(
            profile = profile,
            toolName = toolName,
            targetProjectId = targetProject,
            targetFolder = targetFolder,
            targetTags = targetTags,
            payloadBytes = contentBytes.coerceAtLeast(rawBytes),
            destructiveApproved = false
        )

        if (authz is AuthDecision.Denied) {
            repository.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "mcp.tools.call",
                toolName = toolName,
                resourceId = args.str("id") ?: targetProject,
                clientIp = clientIp,
                outcome = AuditOutcome.DENIED,
                reason = authz.reason,
                bytesTransferred = rawBytes
            )
            eventBus.emit(BrainEvent.ToolInvoked(profile.agentName, toolName, allowed = false))
            return McpDispatchResult(
                httpStatus = authz.httpStatus,
                jsonResponse = errorJson(id, -32003, authz.reason)
            )
        }

        val isWrite = toolName in AuthorizationEngine.WRITE_TOOLS
        return try {
            val payload = executeTool(profile, toolName, args)
            repository.recordProfileUsage(profile.id, toolName, isWrite = isWrite)
            repository.registerOrTouchAgent(profile, "", emptyList(), toolName, isWrite)
            repository.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "mcp.tools.call",
                toolName = toolName,
                resourceId = args.str("id") ?: targetProject,
                clientIp = clientIp,
                outcome = AuditOutcome.ALLOWED,
                reason = "Executed $toolName",
                bytesTransferred = rawBytes
            )
            eventBus.emit(BrainEvent.ToolInvoked(profile.agentName, toolName, allowed = true))
            val textJson = mapAdapter.toJson(payload)
            val mcpToolResult = mapOf(
                "content" to listOf(mapOf("type" to "text", "text" to textJson)),
                "isError" to false
            )
            McpDispatchResult(200, successJson(id, mcpToolResult))
        } catch (se: SecurityException) {
            repository.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "mcp.tools.call",
                toolName = toolName,
                resourceId = args.str("id"),
                clientIp = clientIp,
                outcome = AuditOutcome.DENIED,
                reason = se.message ?: "Scope access denied",
                bytesTransferred = rawBytes
            )
            eventBus.emit(BrainEvent.ToolInvoked(profile.agentName, toolName, allowed = false))
            McpDispatchResult(403, errorJson(id, -32003, se.message ?: "Access denied"))
        } catch (ex: Exception) {
            repository.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "mcp.tools.call",
                toolName = toolName,
                resourceId = args.str("id"),
                clientIp = clientIp,
                outcome = AuditOutcome.ERROR,
                reason = ex.message ?: "Tool execution failed",
                bytesTransferred = rawBytes
            )
            McpDispatchResult(500, errorJson(id, -32603, ex.message ?: "Internal server error"))
        }
    }

    private suspend fun executeTool(
        profile: AccessProfile,
        toolName: String,
        args: Map<String, Any?>
    ): Map<String, Any?> {
        val defaultProject = profile.scope.allowedProjects.firstOrNull() ?: "default"

        return when (toolName) {
            "remember" -> {
                val (saved, conflicts) = repository.saveKnowledgeRecord(
                    projectId = args.str("project_id") ?: defaultProject,
                    folder = args.str("folder") ?: "/memories",
                    category = args.str("category") ?: "memory",
                    title = args.str("title") ?: "Untitled Memory",
                    content = args.str("content") ?: "",
                    type = KnowledgeType.MEMORY,
                    epistemicStatus = parseEpistemic(args.str("epistemic_status")),
                    source = args.str("source") ?: "mcp:${profile.agentName}",
                    originatingAgent = profile.agentName,
                    confidence = args.num("confidence")?.toFloat() ?: 0.85f,
                    tags = args.strList("tags"),
                    changeSummary = "Stored via MCP remember"
                )
                mapOf(
                    "record_id" to saved.id,
                    "version" to saved.version,
                    "conflicts_detected" to conflicts.size
                )
            }

            "recall" -> {
                val recordId = args.str("id")
                if (!recordId.isNullOrBlank()) {
                    val rec = repository.getRecordById(recordId)
                        ?: throw IllegalArgumentException("Memory '$recordId' not found")
                    if (authEngine.authorizeRecordAccess(profile, rec) is AuthDecision.Denied) {
                        throw SecurityException("Memory '$recordId' is outside allowed scope")
                    }
                    mapOf("record" to rec.toSummaryMap())
                } else {
                    val limit = (args.num("limit")?.toInt() ?: 10).coerceAtMost(profile.limits.maxRetrievalItems)
                    val projectFilter = args.str("project_id")
                    val all = repository.getAllRecords().filter {
                        it.type == KnowledgeType.MEMORY &&
                            (projectFilter.isNullOrBlank() || it.projectId == projectFilter)
                    }
                    val permitted = authEngine.filterPermittedRecords(profile, all).take(limit)
                    mapOf("count" to permitted.size, "memories" to permitted.map { it.toSummaryMap() })
                }
            }

            "search_memory" -> {
                val query = args.str("query").orEmpty()
                val limit = (args.num("limit")?.toInt() ?: 10).coerceAtMost(profile.limits.maxRetrievalItems)
                val semantic = Permission.SEMANTIC_SEARCH in profile.permissions
                val results = repository.hybridSearch(
                    query = query,
                    scope = profile.scope,
                    projectId = args.str("project_id"),
                    type = KnowledgeType.MEMORY,
                    semanticEnabled = semantic,
                    limit = limit
                )
                mapOf(
                    "query" to query,
                    "semantic_used" to semantic,
                    "results" to results.map { it.record.toSummaryMap(it.totalScore) }
                )
            }

            "update_memory" -> updateScopedRecord(profile, args, expectedType = KnowledgeType.MEMORY)

            "delete_memory" -> {
                val recordId = args.str("id") ?: throw IllegalArgumentException("Missing id")
                val existing = repository.getRecordById(recordId)
                    ?: throw IllegalArgumentException("Memory '$recordId' not found")
                if (authEngine.authorizeRecordAccess(profile, existing) is AuthDecision.Denied) {
                    throw SecurityException("Memory '$recordId' is outside allowed scope")
                }
                val deleted = repository.deleteKnowledgeRecord(recordId)
                mapOf("deleted" to deleted, "id" to recordId)
            }

            "create_document" -> {
                val (saved, conflicts) = repository.saveKnowledgeRecord(
                    projectId = args.str("project_id") ?: defaultProject,
                    folder = args.str("folder") ?: "/docs",
                    category = args.str("category") ?: "documentation",
                    title = args.str("title") ?: "Untitled Document",
                    content = args.str("content") ?: "",
                    type = KnowledgeType.DOCUMENT,
                    epistemicStatus = parseEpistemic(args.str("epistemic_status")),
                    source = args.str("source") ?: "mcp:${profile.agentName}",
                    originatingAgent = profile.agentName,
                    confidence = args.num("confidence")?.toFloat() ?: 0.9f,
                    tags = args.strList("tags"),
                    changeSummary = "Created via MCP create_document"
                )
                mapOf("record_id" to saved.id, "version" to saved.version, "conflicts_detected" to conflicts.size)
            }

            "search_documents" -> {
                val query = args.str("query").orEmpty()
                val limit = (args.num("limit")?.toInt() ?: 10).coerceAtMost(profile.limits.maxRetrievalItems)
                val semantic = Permission.SEMANTIC_SEARCH in profile.permissions
                val results = repository.hybridSearch(
                    query = query,
                    scope = profile.scope,
                    projectId = args.str("project_id"),
                    type = KnowledgeType.DOCUMENT,
                    semanticEnabled = semantic,
                    limit = limit
                )
                mapOf(
                    "query" to query,
                    "semantic_used" to semantic,
                    "results" to results.map { it.record.toSummaryMap(it.totalScore) }
                )
            }

            "update_document" -> updateScopedRecord(profile, args, expectedType = KnowledgeType.DOCUMENT)

            "link_entities" -> {
                val sourceId = args.str("source_id") ?: throw IllegalArgumentException("Missing source_id")
                val targetId = args.str("target_id") ?: throw IllegalArgumentException("Missing target_id")
                val sourceRec = repository.getRecordById(sourceId)
                val targetRec = repository.getRecordById(targetId)
                if (sourceRec != null && authEngine.authorizeRecordAccess(profile, sourceRec) is AuthDecision.Denied) {
                    throw SecurityException("Source record '$sourceId' outside scope")
                }
                if (targetRec != null && authEngine.authorizeRecordAccess(profile, targetRec) is AuthDecision.Denied) {
                    throw SecurityException("Target record '$targetId' outside scope")
                }
                val rel = repository.linkEntities(
                    sourceId = sourceId,
                    targetId = targetId,
                    relationType = args.str("relation_type") ?: "related_to",
                    weight = args.num("weight")?.toFloat() ?: 1.0f,
                    metadata = args.str("metadata").orEmpty(),
                    createdBy = profile.agentName
                )
                mapOf("relationship_id" to rel.id, "relation_type" to rel.relationType)
            }

            "get_relationships" -> {
                val recordId = args.str("record_id")
                val permittedIds = authEngine.filterPermittedRecords(profile, repository.getAllRecords())
                    .map { it.id }.toSet()
                val rels = repository.getRelationships(recordId).filter {
                    it.sourceId in permittedIds || it.targetId in permittedIds
                }.take(profile.limits.maxRetrievalItems)
                mapOf(
                    "count" to rels.size,
                    "relationships" to rels.map {
                        mapOf(
                            "id" to it.id,
                            "source_id" to it.sourceId,
                            "target_id" to it.targetId,
                            "relation_type" to it.relationType,
                            "weight" to it.weight
                        )
                    }
                )
            }

            "extract_memories" -> {
                val recordId = args.str("record_id") ?: throw IllegalArgumentException("Missing record_id")
                val existing = repository.getRecordById(recordId)
                    ?: throw IllegalArgumentException("Record '$recordId' not found")
                if (authEngine.authorizeRecordAccess(profile, existing) is AuthDecision.Denied) {
                    throw SecurityException("Record '$recordId' is outside allowed scope")
                }
                val extracted = repository.extractAtomicMemories(recordId, profile.agentName)
                mapOf(
                    "source_record_id" to recordId,
                    "extracted_count" to extracted.size,
                    "extracted_records" to extracted.map { it.toSummaryMap() }
                )
            }

            "register_agent" -> {
                val agent = repository.registerOrTouchAgent(
                    profile = profile,
                    clientType = args.str("client_type") ?: "Custom MCP Agent",
                    capabilities = args.strList("capabilities"),
                    toolName = "register_agent",
                    isWrite = true
                )
                mapOf("agent_id" to agent.id, "name" to agent.name, "status" to agent.status)
            }

            "record_observation" -> {
                val (saved, conflicts) = repository.saveKnowledgeRecord(
                    projectId = args.str("project_id") ?: defaultProject,
                    folder = "/observations",
                    category = "observation",
                    title = args.str("title") ?: "Agent Observation",
                    content = args.str("content") ?: "",
                    type = KnowledgeType.OBSERVATION,
                    epistemicStatus = EpistemicStatus.HYPOTHESIS,
                    source = "agent:${profile.agentName}",
                    originatingAgent = profile.agentName,
                    confidence = args.num("confidence")?.toFloat() ?: 0.75f,
                    tags = args.strList("tags") + "observation",
                    changeSummary = "Recorded agent observation"
                )
                mapOf("record_id" to saved.id, "conflicts_detected" to conflicts.size)
            }

            "record_decision" -> {
                val (saved, conflicts) = repository.saveKnowledgeRecord(
                    projectId = args.str("project_id") ?: defaultProject,
                    folder = "/decisions",
                    category = "decision",
                    title = args.str("title") ?: "Recorded Decision",
                    content = args.str("content") ?: "",
                    type = KnowledgeType.DECISION,
                    epistemicStatus = EpistemicStatus.VERIFIED_FACT,
                    source = "agent:${profile.agentName}",
                    originatingAgent = profile.agentName,
                    confidence = 0.95f,
                    tags = args.strList("tags") + "decision",
                    changeSummary = "Recorded agent decision"
                )
                mapOf("record_id" to saved.id, "conflicts_detected" to conflicts.size)
            }

            "retrieve_agent_context" -> {
                val query = args.str("query").orEmpty()
                val limit = (args.num("limit")?.toInt() ?: 8).coerceAtMost(profile.limits.maxRetrievalItems)
                val semantic = Permission.SEMANTIC_SEARCH in profile.permissions
                val results = repository.hybridSearch(
                    query = query,
                    scope = profile.scope,
                    projectId = args.str("project_id"),
                    semanticEnabled = semantic,
                    limit = limit
                )
                mapOf(
                    "agent" to profile.agentName,
                    "scope" to profile.scope.summary(),
                    "items" to results.map { it.record.toSummaryMap(it.totalScore) }
                )
            }

            "get_agent_history" -> {
                val limit = (args.num("limit")?.toInt() ?: 20).coerceAtMost(50)
                val logs = repository.getAuditLogsForProfile(profile.id, limit)
                mapOf(
                    "profile_id" to profile.id,
                    "entries" to logs.map {
                        mapOf(
                            "timestamp" to it.timestamp,
                            "action" to it.action,
                            "tool" to it.toolName,
                            "outcome" to it.outcome.name,
                            "reason" to it.reason
                        )
                    }
                )
            }

            "system_health" -> {
                mapOf(
                    "status" to "healthy",
                    "protocol_version" to McpToolRegistry.MCP_PROTOCOL_VERSION,
                    "total_records" to repository.getAllRecords().size,
                    "open_conflicts" to repository.getOpenConflicts().size,
                    "projects" to repository.getAllProjects().size
                )
            }

            "consolidate_memory" -> {
                val summary = repository.runConsolidation(args.str("project_id") ?: profile.scope.allowedProjects.firstOrNull(), profile.agentName)
                mapOf("summary_record_id" to summary.id, "title" to summary.title)
            }

            "detect_conflicts" -> {
                val conflicts = repository.scanAllConflicts()
                mapOf(
                    "open_conflicts" to repository.getOpenConflicts().size,
                    "newly_detected" to conflicts.size
                )
            }

            "export_knowledge" -> {
                val projectFilter = args.str("project_id")
                val permitted = authEngine.filterPermittedRecords(profile, repository.getAllRecords())
                    .filter { projectFilter.isNullOrBlank() || it.projectId == projectFilter }
                mapOf(
                    "count" to permitted.size,
                    "markdown_documents" to permitted.map { repository.exportRecordAsMarkdown(it) }
                )
            }

            "backup" -> {
                val json = repository.exportBackupJson(scope = profile.scope)
                mapOf("size_bytes" to json.length, "backup_json" to json)
            }

            "wake_up" -> {
                val projectId = args.str("project_id")
                val topic = args.str("topic")
                val limit = (args.num("limit")?.toInt() ?: 12).coerceAtMost(profile.limits.maxRetrievalItems)
                val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(
                    profile = profile,
                    store = repository,
                    authEngine = authEngine,
                    projectId = projectId,
                    topic = topic,
                    memoryLimit = limit
                )
                ContinuityBootstrapBuilder.toRestMap(packet)
            }

            "get_persona" -> {
                val projectId = args.str("project_id")
                val allowedProjects = profile.scope.allowedProjects
                val scopedPersonas = repository.getAllPersonas().filter { p ->
                    (allowedProjects.isEmpty() || p.projectId in allowedProjects) &&
                        (projectId.isNullOrBlank() || p.projectId == projectId)
                }
                val active = scopedPersonas.firstOrNull { it.isActive } ?: scopedPersonas.firstOrNull()
                mapOf(
                    "active_persona" to active?.toMap(),
                    "personas" to scopedPersonas.map { it.toMap() }
                )
            }

            "update_persona" -> {
                val targetProj = args.str("project_id") ?: defaultProject
                val existing = repository.getActivePersona(targetProj)
                val updated = repository.savePersona(
                    AgentPersona(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = args.str("name") ?: existing?.name ?: "Companion",
                        role = args.str("role") ?: existing?.role.orEmpty(),
                        personalityTraits = args.strList("personality_traits").ifEmpty { existing?.personalityTraits.orEmpty() },
                        communicationStyle = args.str("communication_style") ?: existing?.communicationStyle.orEmpty(),
                        coreValues = args.strList("core_values").ifEmpty { existing?.coreValues.orEmpty() },
                        userRelationship = args.str("user_relationship") ?: existing?.userRelationship.orEmpty(),
                        systemPromptDirective = args.str("system_prompt_directive") ?: existing?.systemPromptDirective.orEmpty(),
                        projectId = targetProj,
                        isActive = true,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                mapOf("saved" to true, "persona" to updated.toMap())
            }

            "save_handoff" -> {
                val targetProj = args.str("project_id") ?: defaultProject
                val activePersona = repository.getActivePersona(targetProj)
                val checkpoint = repository.saveSessionCheckpoint(
                    SessionCheckpoint(
                        id = UUID.randomUUID().toString(),
                        projectId = targetProj,
                        personaId = activePersona?.id,
                        llmSource = args.str("llm_source") ?: profile.agentName,
                        sessionTitle = args.str("session_title") ?: "Session Handoff",
                        summary = args.str("summary") ?: "",
                        activeGoals = args.strList("active_goals"),
                        openThreads = args.strList("open_threads"),
                        emotionalContext = args.str("emotional_context").orEmpty(),
                        keyRecordIds = args.strList("key_record_ids"),
                        createdAt = System.currentTimeMillis()
                    )
                )
                mapOf(
                    "checkpoint_id" to checkpoint.id,
                    "status" to "saved",
                    "checkpoint" to checkpoint.toMap(),
                    "message" to "Handoff preserved. The next LLM connecting to BRAIN will seamlessly resume from this checkpoint."
                )
            }

            else -> throw IllegalArgumentException("Unsupported tool: $toolName")
        }
    }

    private suspend fun updateScopedRecord(
        profile: AccessProfile,
        args: Map<String, Any?>,
        expectedType: KnowledgeType
    ): Map<String, Any?> {
        val recordId = args.str("id") ?: throw IllegalArgumentException("Missing id")
        val existing = repository.getRecordById(recordId)
            ?: throw IllegalArgumentException("Record '$recordId' not found")
        if (authEngine.authorizeRecordAccess(profile, existing) is AuthDecision.Denied) {
            throw SecurityException("Record '$recordId' is outside allowed scope")
        }
        val (saved, conflicts) = repository.saveKnowledgeRecord(
            existingId = existing.id,
            projectId = existing.projectId,
            folder = existing.folder,
            category = existing.category,
            title = args.str("title") ?: existing.title,
            content = args.str("content") ?: existing.content,
            type = expectedType,
            epistemicStatus = args.str("epistemic_status")?.let { parseEpistemic(it) } ?: existing.epistemicStatus,
            source = existing.source,
            originatingAgent = profile.agentName,
            confidence = args.num("confidence")?.toFloat() ?: existing.confidence,
            tags = existing.tags,
            changeSummary = args.str("change_summary") ?: "Updated via MCP"
        )
        return mapOf(
            "record_id" to saved.id,
            "version" to saved.version,
            "conflicts_detected" to conflicts.size
        )
    }

    private fun KnowledgeRecord.toSummaryMap(score: Float? = null): Map<String, Any?> = buildMap {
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

    private fun parseEpistemic(raw: String?): EpistemicStatus =
        raw?.let { runCatching { EpistemicStatus.valueOf(it.uppercase()) }.getOrNull() }
            ?: EpistemicStatus.VERIFIED_FACT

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

    private fun successJson(id: Any?, result: Any): String {
        return mapAdapter.toJson(
            mapOf(
                "jsonrpc" to "2.0",
                "id" to id,
                "result" to result
            )
        )
    }

    private fun errorJson(id: Any?, code: Int, message: String): String {
        return mapAdapter.toJson(
            mapOf(
                "jsonrpc" to "2.0",
                "id" to id,
                "error" to mapOf("code" to code, "message" to message)
            )
        )
    }
}
