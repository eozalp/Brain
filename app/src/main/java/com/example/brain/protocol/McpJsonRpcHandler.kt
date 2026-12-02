package com.example.brain.protocol

import com.example.brain.core.BrainStore
import com.example.brain.core.auth.AuthDecision
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.event.BrainEvent
import com.example.brain.core.event.BrainEventBus
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.AttachmentKind
import com.example.brain.core.model.AuditOutcome
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.KnowledgeAttachment
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Permission
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.intelligence.DetailLevel
import com.example.brain.intelligence.TokenEfficientRetrievalEngine
import com.example.brain.intelligence.TokenSavingsTracker
import com.example.brain.protocol.ContinuityBootstrapBuilder.toMap
import com.example.brain.storage.AttachmentBlobStore
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.util.Base64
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

    /**
     * Authenticates MCP Streamable HTTP auxiliary transport methods (GET /mcp SSE stream
     * and DELETE /mcp session close) using the same centralized AuthorizationEngine.
     */
    suspend fun authenticateMcpTransport(
        bearerToken: String?,
        clientIp: String,
        action: String
    ): AuthDecision {
        val profiles = repository.getAllAccessProfiles()
        val auth = authEngine.authenticateRequest(
            bearerToken = bearerToken,
            clientIp = clientIp,
            profiles = profiles,
            payloadBytes = 0,
            requestedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )
        if (auth is AuthDecision.Denied) {
            repository.logAudit(
                actor = auth.profile?.agentName ?: "unauthenticated",
                profileId = auth.profile?.id,
                action = action,
                toolName = action,
                resourceId = null,
                clientIp = clientIp,
                outcome = AuditOutcome.DENIED,
                reason = auth.reason,
                bytesTransferred = 0
            )
            eventBus.emit(BrainEvent.SecurityAlert("MCP Stream Auth Denied", auth.reason))
            return auth
        }
        val profile = (auth as AuthDecision.Allowed).profile
        repository.logAudit(
            actor = profile.agentName,
            profileId = profile.id,
            action = action,
            toolName = action,
            resourceId = null,
            clientIp = clientIp,
            outcome = AuditOutcome.ALLOWED,
            reason = "Authorized $action",
            bytesTransferred = 0
        )
        return auth
    }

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
            eventBus.emit(BrainEvent.ToolInvoked(profile.agentName, toolName, allowed = true, projectId = targetProject))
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
                eventBus.emit(
                    BrainEvent.KnowledgeMutated(
                        actor = profile.agentName,
                        projectId = saved.projectId,
                        recordId = saved.id,
                        title = saved.title,
                        operation = "remember"
                    )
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
                val detailRaw = args.str("detail")
                val maxTokens = args.num("max_tokens")?.toInt()
                val compact = args.bool("compact")
                val minScore = args.num("min_score")?.toFloat() ?: 0f
                if (detailRaw != null || maxTokens != null || compact || minScore > 0f) {
                    val detail = DetailLevel.parse(detailRaw, DetailLevel.SNIPPET)
                    val packed = TokenEfficientRetrievalEngine.packResults(
                        query = query,
                        results = results,
                        detail = detail,
                        maxTokens = maxTokens,
                        minScore = minScore,
                        compact = compact
                    )
                    mapOf(
                        "query" to query,
                        "semantic_used" to semantic,
                        "token_budget" to packed.budget.toMap(),
                        "results" to packed.hits.map { it.toProtocolMap(detail, compact) }
                    )
                } else {
                    mapOf(
                        "query" to query,
                        "semantic_used" to semantic,
                        "results" to results.map { it.record.toSummaryMap(it.totalScore) }
                    )
                }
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
                if (deleted) {
                    eventBus.emit(
                        BrainEvent.KnowledgeMutated(
                            actor = profile.agentName,
                            projectId = existing.projectId,
                            recordId = existing.id,
                            title = existing.title,
                            operation = "delete"
                        )
                    )
                }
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
                eventBus.emit(
                    BrainEvent.KnowledgeMutated(
                        actor = profile.agentName,
                        projectId = saved.projectId,
                        recordId = saved.id,
                        title = saved.title,
                        operation = "create_document"
                    )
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
                val detailRaw = args.str("detail")
                val maxTokens = args.num("max_tokens")?.toInt()
                val compact = args.bool("compact")
                val minScore = args.num("min_score")?.toFloat() ?: 0f
                if (detailRaw != null || maxTokens != null || compact || minScore > 0f) {
                    val detail = DetailLevel.parse(detailRaw, DetailLevel.SNIPPET)
                    val packed = TokenEfficientRetrievalEngine.packResults(
                        query = query,
                        results = results,
                        detail = detail,
                        maxTokens = maxTokens,
                        minScore = minScore,
                        compact = compact
                    )
                    mapOf(
                        "query" to query,
                        "semantic_used" to semantic,
                        "token_budget" to packed.budget.toMap(),
                        "results" to packed.hits.map { it.toProtocolMap(detail, compact) }
                    )
                } else {
                    mapOf(
                        "query" to query,
                        "semantic_used" to semantic,
                        "results" to results.map { it.record.toSummaryMap(it.totalScore) }
                    )
                }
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
                ).filter { canReadRecordType(profile, it.record.type) }
                val detailRaw = args.str("detail")
                val maxTokens = args.num("max_tokens")?.toInt()
                val format = args.str("format")?.lowercase()
                val compact = args.bool("compact")
                if (detailRaw != null || maxTokens != null || format == "compact_md" || compact) {
                    val detail = DetailLevel.parse(detailRaw, DetailLevel.SNIPPET)
                    val packed = TokenEfficientRetrievalEngine.packResults(
                        query = query,
                        results = results,
                        detail = detail,
                        maxTokens = maxTokens ?: 800,
                        compact = compact
                    )
                    buildMap {
                        put("agent", profile.agentName)
                        put("scope", profile.scope.summary())
                        put("token_budget", packed.budget.toMap())
                        if (format == "compact_md") {
                            put("compact_markdown", packed.compactMarkdown)
                        } else {
                            put("items", packed.hits.map { it.toProtocolMap(detail, compact) })
                        }
                    }
                } else {
                    mapOf(
                        "agent" to profile.agentName,
                        "scope" to profile.scope.summary(),
                        "items" to results.map { it.record.toSummaryMap(it.totalScore) }
                    )
                }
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
                    "projects" to repository.getAllProjects().size,
                    "token_savings" to TokenSavingsTracker.currentSnapshot().toMap()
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
                eventBus.emit(
                    BrainEvent.ContinuityUpdated(
                        actor = profile.agentName,
                        projectId = updated.projectId,
                        kind = "persona",
                        summary = "Updated AI character '${updated.name}'"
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
                eventBus.emit(
                    BrainEvent.ContinuityUpdated(
                        actor = profile.agentName,
                        projectId = checkpoint.projectId,
                        kind = "handoff",
                        summary = "${checkpoint.llmSource}: ${checkpoint.sessionTitle}"
                    )
                )
                mapOf(
                    "checkpoint_id" to checkpoint.id,
                    "status" to "saved",
                    "checkpoint" to checkpoint.toMap(),
                    "message" to "Handoff preserved. The next LLM connecting to BRAIN will seamlessly resume from this checkpoint."
                )
            }

            "needle_search" -> {
                val query = args.str("query").orEmpty()
                val detail = DetailLevel.parse(args.str("detail"), DetailLevel.SNIPPET)
                val maxTokens = args.num("max_tokens")?.toInt() ?: 800
                val limit = (args.num("limit")?.toInt() ?: 15).coerceAtMost(profile.limits.maxRetrievalItems)
                val type = args.str("type")?.let { runCatching { KnowledgeType.valueOf(it.uppercase()) }.getOrNull() }
                val epistemic = args.str("epistemic_status")?.let { runCatching { EpistemicStatus.valueOf(it.uppercase()) }.getOrNull() }
                val minConfidence = args.num("min_confidence")?.toFloat()
                val minScore = args.num("min_score")?.toFloat() ?: 0f
                val maxSnippets = (args.num("max_snippets_per_record")?.toInt() ?: 2).coerceIn(1, 5)
                val compact = args.bool("compact")
                val format = args.str("format")?.lowercase() ?: "json"
                val semantic = Permission.SEMANTIC_SEARCH in profile.permissions

                val rawResults = repository.hybridSearch(
                    query = query,
                    scope = profile.scope,
                    projectId = args.str("project_id"),
                    type = type,
                    semanticEnabled = semantic,
                    limit = (limit * 2).coerceAtMost(profile.limits.maxRetrievalItems.coerceAtLeast(limit))
                ).filter { canReadRecordType(profile, it.record.type) }.take(limit)

                val packed = TokenEfficientRetrievalEngine.packResults(
                    query = query,
                    results = rawResults,
                    detail = detail,
                    maxTokens = maxTokens,
                    minScore = minScore,
                    tagsFilter = args.strList("tags"),
                    epistemicFilter = epistemic,
                    minConfidence = minConfidence,
                    folderFilter = args.str("folder"),
                    maxSnippetsPerRecord = maxSnippets,
                    compact = compact
                )

                buildMap {
                    put("query", query)
                    put("semantic_used", semantic)
                    put("token_budget", packed.budget.toMap())
                    if (format == "compact_md") {
                        put("compact_markdown", packed.compactMarkdown)
                    } else {
                        put("results", packed.hits.map { it.toProtocolMap(detail, compact) })
                    }
                }
            }

            "get_record_slice" -> {
                val recordId = args.str("id") ?: throw IllegalArgumentException("Missing record id")
                val rec = repository.getRecordById(recordId)
                    ?: throw IllegalArgumentException("Record '$recordId' not found")
                if (!canReadRecordType(profile, rec.type) ||
                    authEngine.authorizeRecordAccess(profile, rec) is AuthDecision.Denied
                ) {
                    throw SecurityException("Record '$recordId' is outside allowed scope or permissions")
                }
                val slice = TokenEfficientRetrievalEngine.sliceRecord(
                    record = rec,
                    mode = args.str("mode") ?: "outline",
                    heading = args.str("heading"),
                    sectionIndex = args.num("section_index")?.toInt(),
                    lineStart = args.num("line_start")?.toInt(),
                    lineEnd = args.num("line_end")?.toInt(),
                    maxTokens = args.num("max_tokens")?.toInt()
                )
                slice.toMap()
            }

            "batch_get_records" -> {
                val ids = args.strList("ids").distinct().take(profile.limits.maxRetrievalItems.coerceAtMost(25))
                if (ids.isEmpty()) throw IllegalArgumentException("Missing ids array")
                val query = args.str("query").orEmpty()
                val defaultDetail = if (query.isNotBlank()) DetailLevel.SNIPPET else DetailLevel.FULL
                val detail = DetailLevel.parse(args.str("detail"), defaultDetail)
                val maxTokens = args.num("max_tokens")?.toInt() ?: 1200
                val compact = args.bool("compact")

                val permittedRecords = mutableListOf<com.example.brain.core.model.HybridSearchResult>()
                val deniedOrMissing = mutableListOf<String>()
                for (id in ids) {
                    val rec = repository.getRecordById(id)
                    if (rec == null ||
                        !canReadRecordType(profile, rec.type) ||
                        authEngine.authorizeRecordAccess(profile, rec) is AuthDecision.Denied
                    ) {
                        deniedOrMissing += id
                    } else {
                        permittedRecords += com.example.brain.core.model.HybridSearchResult(
                            record = rec,
                            totalScore = 1f,
                            ftsScore = 1f,
                            semanticScore = 0f,
                            graphScore = 0f,
                            recencyScore = 1f,
                            matchedRelations = 0
                        )
                    }
                }
                val packed = TokenEfficientRetrievalEngine.packResults(
                    query = query,
                    results = permittedRecords,
                    detail = detail,
                    maxTokens = maxTokens,
                    compact = compact,
                    recordTelemetry = false
                )
                TokenSavingsTracker.recordBatch(
                    fullTokens = packed.budget.fullContentTokens,
                    deliveredTokens = packed.budget.deliveredTokens
                )
                mapOf(
                    "requested_count" to ids.size,
                    "returned_count" to packed.hits.size,
                    "unavailable_ids" to deniedOrMissing,
                    "token_budget" to packed.budget.toMap(),
                    "records" to packed.hits.map { it.toProtocolMap(detail, compact) }
                )
            }

            "list_attachments" -> {
                val requestedProject = args.str("project_id")
                val recordId = args.str("record_id")
                val kindFilter = args.str("kind")?.let { runCatching { AttachmentKind.valueOf(it.uppercase()) }.getOrNull() }
                val limit = (args.num("limit")?.toInt() ?: 20).coerceIn(1, profile.limits.maxRetrievalItems)
                val permittedRecordIds = authEngine.filterPermittedRecords(profile, repository.getAllRecords()).map { it.id }.toSet()
                val items = repository.getAllAttachments(projectId = requestedProject, recordId = recordId)
                    .filter { att ->
                        val projOk = profile.scope.allowedProjects.isEmpty() || att.projectId in profile.scope.allowedProjects
                        val recOk = att.recordId == null || att.recordId in permittedRecordIds
                        val kindOk = kindFilter == null || att.kind == kindFilter
                        projOk && recOk && kindOk
                    }
                    .take(limit)
                val totalOriginal = items.sumOf { it.originalBytes }
                val totalStored = items.sumOf { it.storedBytes }
                mapOf(
                    "count" to items.size,
                    "storage_summary" to mapOf(
                        "original_bytes" to totalOriginal,
                        "stored_bytes" to totalStored,
                        "saved_bytes" to (totalOriginal - totalStored).coerceAtLeast(0L)
                    ),
                    "attachments" to items.map { it.toMcpMap(includeExtractedText = false) }
                )
            }

            "get_attachment" -> {
                val id = args.str("id") ?: throw IllegalArgumentException("Missing attachment id")
                val att = repository.getAttachmentById(id)
                    ?: throw IllegalArgumentException("Attachment '$id' not found")
                if (profile.scope.allowedProjects.isNotEmpty() && att.projectId !in profile.scope.allowedProjects) {
                    throw SecurityException("Attachment '$id' is outside allowed project scope")
                }
                if (att.recordId != null) {
                    val parent = repository.getRecordById(att.recordId)
                    if (parent != null && authEngine.authorizeRecordAccess(profile, parent) is AuthDecision.Denied) {
                        throw SecurityException("Attachment '$id' parent record is outside allowed scope")
                    }
                }
                val includeData = args.bool("include_data")
                buildMap {
                    put("attachment", att.toMcpMap(includeExtractedText = true))
                    if (includeData) {
                        val bytes = repository.readAttachmentBytes(att)
                            ?: throw IllegalStateException("Attachment blob missing for '$id'")
                        put("content_base64", Base64.getEncoder().encodeToString(bytes))
                        put("content_mime_type", att.mimeType)
                    } else {
                        put("token_saving_hint", "Binary payload omitted by default. Pass include_data=true or GET /api/v1/attachments/${att.id}/raw if you need the raw bytes.")
                    }
                }
            }

            "attach_file" -> {
                val fileName = args.str("file_name") ?: throw IllegalArgumentException("Missing file_name")
                val projectId = args.str("project_id") ?: defaultProject
                val recordId = args.str("record_id")
                if (recordId != null) {
                    val parent = repository.getRecordById(recordId)
                        ?: throw IllegalArgumentException("Parent record '$recordId' not found")
                    if (authEngine.authorizeRecordAccess(profile, parent) is AuthDecision.Denied) {
                        throw SecurityException("Parent record '$recordId' is outside allowed scope")
                    }
                }
                val rawBytes = when {
                    !args.str("content_base64").isNullOrBlank() -> runCatching {
                        Base64.getDecoder().decode(args.str("content_base64")!!.trim())
                    }.getOrElse { throw IllegalArgumentException("Invalid base64 content_base64") }
                    args["content_text"] != null -> args["content_text"].toString().toByteArray(Charsets.UTF_8)
                    else -> throw IllegalArgumentException("Provide either content_base64 or content_text")
                }
                if (rawBytes.size > profile.limits.maxWriteBytes) {
                    throw SecurityException("Attachment raw size ${rawBytes.size} exceeds profile max ${profile.limits.maxWriteBytes} bytes")
                }
                val mimeType = args.str("mime_type").orEmpty()
                val kindHint = args.str("kind")?.let { runCatching { AttachmentKind.valueOf(it.uppercase()) }.getOrNull() }
                val kind = AttachmentBlobStore.inferKind(fileName, mimeType, kindHint)
                val (saved, deduplicated) = repository.saveAttachment(
                    rawBytes = rawBytes,
                    fileName = fileName,
                    originalMimeType = mimeType,
                    kind = kind,
                    projectId = projectId,
                    recordId = recordId,
                    caption = args.str("caption").orEmpty(),
                    tags = args.strList("tags")
                )
                mapOf(
                    "attachment" to saved.toMcpMap(includeExtractedText = false),
                    "deduplicated" to deduplicated,
                    "bytes_saved" to saved.bytesSaved,
                    "savings_percent" to saved.savingsPercent
                )
            }

            "delete_attachment" -> {
                val id = args.str("id") ?: throw IllegalArgumentException("Missing attachment id")
                val existing = repository.getAttachmentById(id)
                    ?: throw IllegalArgumentException("Attachment '$id' not found")
                if (profile.scope.allowedProjects.isNotEmpty() && existing.projectId !in profile.scope.allowedProjects) {
                    throw SecurityException("Attachment '$id' is outside allowed project scope")
                }
                val deleted = repository.deleteAttachment(id)
                mapOf("deleted" to deleted, "id" to id)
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

    private fun KnowledgeAttachment.toMcpMap(includeExtractedText: Boolean): Map<String, Any?> = buildMap {
        put("id", id)
        put("project_id", projectId)
        if (recordId != null) put("record_id", recordId)
        put("file_name", fileName)
        put("kind", kind.name)
        put("original_mime_type", originalMimeType)
        put("stored_mime_type", mimeType)
        put("compression_codec", compressionCodec)
        put("original_bytes", originalBytes)
        put("stored_bytes", storedBytes)
        put("bytes_saved", bytesSaved)
        put("savings_percent", savingsPercent)
        put("sha256", sha256)
        if (width != null && height != null) {
            put("width", width)
            put("height", height)
        }
        if (caption.isNotBlank()) put("caption", caption)
        if (includeExtractedText && extractedText.isNotBlank()) put("extracted_text", extractedText)
        put("tags", tags)
        put("created_at", createdAt)
    }

    private fun canReadRecordType(profile: AccessProfile, type: KnowledgeType): Boolean = when (type) {
        KnowledgeType.DOCUMENT -> Permission.READ_DOCUMENTS in profile.permissions
        KnowledgeType.MEMORY -> Permission.READ_MEMORIES in profile.permissions
        else -> Permission.READ_MEMORIES in profile.permissions ||
            Permission.READ_DOCUMENTS in profile.permissions ||
            Permission.RETRIEVE_CONTEXT in profile.permissions
    }

    private fun parseEpistemic(raw: String?): EpistemicStatus =
        raw?.let { runCatching { EpistemicStatus.valueOf(it.uppercase()) }.getOrNull() }
            ?: EpistemicStatus.VERIFIED_FACT

    private fun Map<String, Any?>.str(key: String): String? = this[key]?.toString()?.takeIf { it.isNotBlank() }

    private fun Map<String, Any?>.bool(key: String): Boolean = when (val v = this[key]) {
        is Boolean -> v
        is String -> v.equals("true", ignoreCase = true)
        else -> false
    }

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
