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
import com.example.brain.core.model.ConflictStatus
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.KnowledgeAttachment
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Permission
import com.example.brain.core.model.PermissionPreset
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.intelligence.DetailLevel
import com.example.brain.intelligence.HybridRetrievalEngine
import com.example.brain.intelligence.LinkedRecordHint
import com.example.brain.intelligence.MemorySalienceTracker
import com.example.brain.intelligence.TokenEfficientRetrievalEngine
import com.example.brain.intelligence.TokenSavingsTracker
import com.example.brain.protocol.ContinuityBootstrapBuilder.toMap
import com.example.brain.storage.AttachmentBlobStore
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class McpDispatchResult(
    val httpStatus: Int,
    val jsonResponse: String,
    val isNotificationAck: Boolean = false,
    val isInitialize: Boolean = false,
    val authenticatedProfileId: String? = null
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

    /** P2-3: Tracks recently written/updated record IDs per profile to auto-attach on save_handoff. */
    private val sessionTouchedRecords = ConcurrentHashMap<String, ArrayDeque<String>>()

    private fun trackTouchedRecord(profileId: String, recordId: String) {
        val deque = sessionTouchedRecords.computeIfAbsent(profileId) { ArrayDeque() }
        synchronized(deque) {
            deque.remove(recordId)
            deque.addFirst(recordId)
            while (deque.size > 12) deque.removeLast()
        }
    }

    private fun recentTouchedRecords(profileId: String): List<String> {
        val deque = sessionTouchedRecords[profileId] ?: return emptyList()
        return synchronized(deque) { deque.toList() }
    }

    /** Lightweight peek used by McpStreamableHttpServer to allow `initialize` before session exists. */
    fun isInitializeRequest(rawBody: String): Boolean {
        val map = runCatching { mapAdapter.fromJson(rawBody) }.getOrNull() ?: return false
        return (map["method"] as? String) == "initialize"
    }

    /** P1-2: Preserve integer JSON-RPC `id` values instead of Moshi's default Double (e.g. `1`, not `1.0`). */
    private fun normalizeJsonRpcId(rawId: Any?): Any? = when (rawId) {
        is Double -> if (rawId.isFinite() && rawId % 1.0 == 0.0 && rawId >= Long.MIN_VALUE && rawId <= Long.MAX_VALUE) rawId.toLong() else rawId
        is Float -> if (rawId.isFinite() && rawId % 1.0f == 0.0f) rawId.toLong() else rawId
        else -> rawId
    }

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
            ?: return McpDispatchResult(400, errorJson(null, -32700, "Parse error: invalid JSON-RPC payload"), authenticatedProfileId = profile.id)

        val id = normalizeJsonRpcId(requestMap["id"])
        val method = requestMap["method"] as? String
            ?: return McpDispatchResult(400, errorJson(id, -32600, "Invalid Request: missing method"), authenticatedProfileId = profile.id)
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
                McpDispatchResult(200, successJson(id, result), isInitialize = true, authenticatedProfileId = profile.id)
            }

            "notifications/initialized" -> {
                McpDispatchResult(202, "", isNotificationAck = true, authenticatedProfileId = profile.id)
            }

            "ping" -> {
                McpDispatchResult(200, successJson(id, mapOf("status" to "ok")), authenticatedProfileId = profile.id)
            }

            "tools/list" -> {
                repository.recordProfileUsage(profile.id, "tools/list", isWrite = false)
                val requestedProfile = (params["profile"] as? String)?.lowercase()
                val includeFull = requestedProfile == "full" ||
                    requestedProfile == "admin" ||
                    (requestedProfile == null && profile.preset == PermissionPreset.FULL_ACCESS)
                McpDispatchResult(
                    200,
                    successJson(id, mapOf("tools" to McpToolRegistry.toolsVisibleFor(profile, includeFullCatalog = includeFull))),
                    authenticatedProfileId = profile.id
                )
            }

            "resources/list" -> {
                // P0-5: Expose ONLY fixed system resources (O(1) size); individual records use resources/templates/list
                val systemResources = listOf(
                    mapOf(
                        "uri" to "brain://identity/bootstrap",
                        "name" to "Zero-Amnesia Identity & Continuity Bootstrap",
                        "mimeType" to "text/markdown",
                        "description" to "O(1) Wake-Up Charter: active persona, latest handoff, and memory index."
                    ),
                    mapOf(
                        "uri" to "brain://identity/persona",
                        "name" to "Active Portable AI Character (Persona)",
                        "mimeType" to "application/json",
                        "description" to "Active character traits, communication style, and user relationship."
                    ),
                    mapOf(
                        "uri" to "brain://continuity/latest",
                        "name" to "Latest Cross-LLM Session Checkpoints",
                        "mimeType" to "application/json",
                        "description" to "Recent session handoffs across LLMs."
                    ),
                    mapOf(
                        "uri" to "brain://navigation/guide",
                        "name" to "First-Contact Agent Navigation Guide",
                        "mimeType" to "application/json",
                        "description" to "Caller-scoped orientation map and permissions."
                    )
                )
                McpDispatchResult(200, successJson(id, mapOf("resources" to systemResources)), authenticatedProfileId = profile.id)
            }

            "resources/templates/list" -> {
                val templates = listOf(
                    mapOf(
                        "uriTemplate" to "brain://{project_id}/{record_id}",
                        "name" to "Scoped Knowledge Record",
                        "description" to "Read a permitted knowledge record as Markdown by project_id and record_id",
                        "mimeType" to "text/markdown"
                    )
                )
                McpDispatchResult(200, successJson(id, mapOf("resourceTemplates" to templates)), authenticatedProfileId = profile.id)
            }

            "resources/read" -> {
                val uri = params["uri"] as? String
                    ?: return McpDispatchResult(400, errorJson(id, -32602, "Missing resource uri"), authenticatedProfileId = profile.id)
                when {
                    uri == "brain://identity/bootstrap" -> {
                        val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(profile, repository, authEngine)
                        val contents = listOf(
                            mapOf("uri" to uri, "mimeType" to "text/markdown", "text" to packet.wakeUpPrompt)
                        )
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)), authenticatedProfileId = profile.id)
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
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)), authenticatedProfileId = profile.id)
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
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)), authenticatedProfileId = profile.id)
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
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)), authenticatedProfileId = profile.id)
                    }
                    uri.startsWith("brain://") -> {
                        // P0-5 Security Fix: strictly parse and authorize BOTH uri project_id AND actual record project_id
                        val stripped = uri.removePrefix("brain://")
                        val slashIdx = stripped.indexOf('/')
                        if (slashIdx <= 0 || slashIdx == stripped.lastIndex) {
                            return McpDispatchResult(400, errorJson(id, -32602, "Invalid resource URI; expected brain://{project_id}/{record_id}"), authenticatedProfileId = profile.id)
                        }
                        val uriProjectId = stripped.substring(0, slashIdx)
                        val recordId = stripped.substring(slashIdx + 1)
                        if (profile.scope.allowedProjects.isNotEmpty() && uriProjectId !in profile.scope.allowedProjects) {
                            return McpDispatchResult(403, errorJson(id, -32003, "Project '$uriProjectId' is outside allowed scope"), authenticatedProfileId = profile.id)
                        }
                        val rec = repository.getRecordById(recordId)
                            ?: return McpDispatchResult(404, errorJson(id, -32004, "Resource not found"), authenticatedProfileId = profile.id)
                        if (rec.projectId != uriProjectId || authEngine.authorizeRecordAccess(profile, rec) is AuthDecision.Denied) {
                            return McpDispatchResult(403, errorJson(id, -32003, "Resource outside allowed scope"), authenticatedProfileId = profile.id)
                        }
                        MemorySalienceTracker.recordRecall(rec.id)
                        val contents = listOf(
                            mapOf(
                                "uri" to uri,
                                "mimeType" to "text/markdown",
                                "text" to repository.exportRecordAsMarkdown(rec)
                            )
                        )
                        McpDispatchResult(200, successJson(id, mapOf("contents" to contents)), authenticatedProfileId = profile.id)
                    }
                    else -> McpDispatchResult(404, errorJson(id, -32004, "Unknown resource URI"), authenticatedProfileId = profile.id)
                }
            }

            "prompts/list" -> {
                repository.recordProfileUsage(profile.id, "prompts/list", isWrite = false)
                McpDispatchResult(200, successJson(id, mapOf("prompts" to McpToolRegistry.promptsListMaps())), authenticatedProfileId = profile.id)
            }

            "prompts/get" -> handlePromptGet(id, profile, params).copy(authenticatedProfileId = profile.id)

            "tools/call" -> handleToolCall(id, profile, params, clientIp, rawBody.length).copy(authenticatedProfileId = profile.id)

            else -> McpDispatchResult(
                404,
                errorJson(id, -32601, "Method not found: $method"),
                authenticatedProfileId = profile.id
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
        } catch (iae: IllegalArgumentException) {
            // P1-2: Return MCP-compliant tool error (HTTP 200 + isError=true), NOT HTTP 500
            repository.logAudit(
                actor = profile.agentName,
                profileId = profile.id,
                action = "mcp.tools.call",
                toolName = toolName,
                resourceId = args.str("id"),
                clientIp = clientIp,
                outcome = AuditOutcome.DENIED,
                reason = iae.message ?: "Invalid tool arguments",
                bytesTransferred = rawBytes
            )
            val errResult = mapOf(
                "content" to listOf(mapOf("type" to "text", "text" to mapAdapter.toJson(mapOf("error" to (iae.message ?: "Invalid tool arguments"))))),
                "isError" to true
            )
            McpDispatchResult(200, successJson(id, errResult))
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
                val resolvedType = when (args.str("type")?.lowercase()) {
                    "document", "doc" -> KnowledgeType.DOCUMENT
                    "observation", "obs" -> KnowledgeType.OBSERVATION
                    "decision", "adr" -> KnowledgeType.DECISION
                    else -> KnowledgeType.MEMORY
                }
                val defaultFolder = when (resolvedType) {
                    KnowledgeType.DOCUMENT -> "/docs"
                    KnowledgeType.OBSERVATION -> "/observations"
                    KnowledgeType.DECISION -> "/decisions"
                    else -> "/memories"
                }
                val defaultCategory = resolvedType.name.lowercase()
                val defaultEpistemic = when (resolvedType) {
                    KnowledgeType.OBSERVATION -> EpistemicStatus.HYPOTHESIS
                    else -> EpistemicStatus.VERIFIED_FACT
                }
                val supersedesId = args.str("supersedes_id")
                if (supersedesId != null) {
                    val oldRec = repository.getRecordById(supersedesId)
                        ?: throw IllegalArgumentException("Superseded record '$supersedesId' not found")
                    if (authEngine.authorizeRecordAccess(profile, oldRec) is AuthDecision.Denied) {
                        throw SecurityException("Superseded record '$supersedesId' is outside allowed scope")
                    }
                }
                val (saved, conflicts) = repository.saveKnowledgeRecord(
                    projectId = args.str("project_id") ?: defaultProject,
                    folder = args.str("folder") ?: defaultFolder,
                    category = args.str("category") ?: defaultCategory,
                    title = args.str("title") ?: "Untitled ${resolvedType.label}",
                    content = args.str("content") ?: "",
                    type = resolvedType,
                    epistemicStatus = args.str("epistemic_status")?.let { parseEpistemic(it) } ?: defaultEpistemic,
                    source = args.str("source") ?: "mcp:${profile.agentName}",
                    originatingAgent = profile.agentName,
                    confidence = args.num("confidence")?.toFloat() ?: if (resolvedType == KnowledgeType.DECISION) 0.95f else 0.85f,
                    tags = args.strList("tags"),
                    changeSummary = "Stored via MCP remember (${resolvedType.name.lowercase()})"
                )
                trackTouchedRecord(profile.id, saved.id)
                if (supersedesId != null && supersedesId != saved.id) {
                    repository.linkEntities(
                        sourceId = saved.id,
                        targetId = supersedesId,
                        relationType = "supersedes",
                        weight = 1.0f,
                        metadata = "Superseded via MCP remember",
                        createdBy = profile.agentName
                    )
                }
                eventBus.emit(
                    BrainEvent.KnowledgeMutated(
                        actor = profile.agentName,
                        projectId = saved.projectId,
                        recordId = saved.id,
                        title = saved.title,
                        operation = "remember"
                    )
                )
                buildMap {
                    put("record_id", saved.id)
                    put("type", saved.type.name)
                    put("version", saved.version)
                    put("conflicts_detected", conflicts.size)
                    if (supersedesId != null) put("superseded_id", supersedesId)
                }
            }

            "recall" -> {
                val recordId = args.str("id")
                if (!recordId.isNullOrBlank()) {
                    val rec = repository.getRecordById(recordId)
                        ?: throw IllegalArgumentException("Memory '$recordId' not found")
                    if (authEngine.authorizeRecordAccess(profile, rec) is AuthDecision.Denied) {
                        throw SecurityException("Memory '$recordId' is outside allowed scope")
                    }
                    MemorySalienceTracker.recordRecall(rec.id)
                    mapOf("record" to rec.toSummaryMap())
                } else {
                    val limit = (args.num("limit")?.toInt() ?: 10).coerceAtMost(profile.limits.maxRetrievalItems)
                    val projectFilter = args.str("project_id")
                    val all = repository.getAllRecords().filter {
                        it.type == KnowledgeType.MEMORY &&
                            (projectFilter.isNullOrBlank() || it.projectId == projectFilter)
                    }
                    val permitted = authEngine.filterPermittedRecords(profile, all).take(limit)
                    permitted.forEach { MemorySalienceTracker.recordRecall(it.id) }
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
                trackTouchedRecord(profile.id, saved.id)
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
                trackTouchedRecord(profile.id, saved.id)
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
                trackTouchedRecord(profile.id, saved.id)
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
                val newly = repository.scanAllConflicts()
                val recById = authEngine.filterByScope(profile, repository.getAllRecords()).associateBy { it.id }
                val scopedOpen = repository.getOpenConflicts().filter {
                    it.primaryRecordId in recById && it.conflictingRecordId in recById
                }
                val scopedNewly = newly.count {
                    it.primaryRecordId in recById && it.conflictingRecordId in recById
                }
                mapOf(
                    "open_conflicts" to scopedOpen.size,
                    "newly_detected" to scopedNewly,
                    "conflicts" to scopedOpen.take(20).map { c ->
                        mapOf(
                            "conflict_id" to c.id,
                            "record_a_id" to c.primaryRecordId,
                            "record_a_title" to (recById[c.primaryRecordId]?.title ?: ""),
                            "record_b_id" to c.conflictingRecordId,
                            "record_b_title" to (recById[c.conflictingRecordId]?.title ?: ""),
                            "summary" to c.reason
                        )
                    }
                )
            }

            "resolve_conflict" -> {
                val conflictId = args.str("conflict_id") ?: throw IllegalArgumentException("Missing conflict_id")
                val conflict = repository.getOpenConflicts().firstOrNull { it.id == conflictId }
                    ?: throw IllegalArgumentException("Open conflict '$conflictId' not found")
                val recA = repository.getRecordById(conflict.primaryRecordId)
                val recB = repository.getRecordById(conflict.conflictingRecordId)
                if (recA != null && authEngine.authorizeRecordAccess(profile, recA) is AuthDecision.Denied) {
                    throw SecurityException("Conflict record '${recA.id}' is outside allowed scope")
                }
                if (recB != null && authEngine.authorizeRecordAccess(profile, recB) is AuthDecision.Denied) {
                    throw SecurityException("Conflict record '${recB.id}' is outside allowed scope")
                }

                val winningId = args.str("winning_record_id")
                val mergedContent = args.str("merged_content")
                val reason = args.str("reason") ?: "Resolved via MCP resolve_conflict"
                val resolutionRaw = args.str("resolution")?.lowercase()

                var winner: KnowledgeRecord? = null
                var loser: KnowledgeRecord? = null
                if (winningId != null) {
                    if (winningId != conflict.primaryRecordId && winningId != conflict.conflictingRecordId) {
                        throw IllegalArgumentException("winning_record_id must match either record_a_id or record_b_id")
                    }
                    winner = if (winningId == conflict.primaryRecordId) recA else recB
                    loser = if (winningId == conflict.primaryRecordId) recB else recA
                } else {
                    winner = recA
                    loser = recB
                }

                var updatedVersion: Int? = null
                if (mergedContent != null && winner != null) {
                    val (updated, _) = repository.saveKnowledgeRecord(
                        existingId = winner.id,
                        projectId = winner.projectId,
                        folder = winner.folder,
                        category = winner.category,
                        title = winner.title,
                        content = mergedContent,
                        type = winner.type,
                        epistemicStatus = winner.epistemicStatus,
                        source = winner.source,
                        originatingAgent = profile.agentName,
                        confidence = winner.confidence,
                        tags = winner.tags,
                        changeSummary = "Conflict resolved ($conflictId): $reason"
                    )
                    updatedVersion = updated.version
                    trackTouchedRecord(profile.id, updated.id)
                }

                val status = when (resolutionRaw) {
                    "keep_both" -> ConflictStatus.RESOLVED_KEEP_BOTH
                    "dismiss", "dismissed" -> ConflictStatus.DISMISSED
                    else -> ConflictStatus.RESOLVED_KEEP_PRIMARY
                }

                if (status == ConflictStatus.RESOLVED_KEEP_PRIMARY && winner != null && loser != null && winner.id != loser.id) {
                    repository.linkEntities(
                        sourceId = winner.id,
                        targetId = loser.id,
                        relationType = "supersedes",
                        weight = 1.0f,
                        metadata = "Conflict resolution: $reason",
                        createdBy = profile.agentName
                    )
                }

                // Resolve the target conflict plus any duplicate open conflict re-detected for the same pair during merge
                val pairIds = setOf(conflict.primaryRecordId, conflict.conflictingRecordId)
                repository.resolveConflict(conflictId, status)
                repository.getOpenConflicts()
                    .filter { setOf(it.primaryRecordId, it.conflictingRecordId) == pairIds }
                    .forEach { repository.resolveConflict(it.id, status) }
                buildMap {
                    put("conflict_id", conflictId)
                    put("status", status.name)
                    if (winner != null) put("winning_record_id", winner.id)
                    if (status == ConflictStatus.RESOLVED_KEEP_PRIMARY && loser != null) put("superseded_record_id", loser.id)
                    if (updatedVersion != null) put("updated_version", updatedVersion)
                }
            }

            "export_knowledge" -> {
                val projectFilter = args.str("project_id")
                val limit = (args.num("limit")?.toInt() ?: 20).coerceIn(1, 50)
                val cursor = (args.num("cursor")?.toInt() ?: 0).coerceAtLeast(0)
                val permitted = authEngine.filterByScope(profile, repository.getAllRecords())
                    .filter { projectFilter.isNullOrBlank() || it.projectId == projectFilter }
                val page = permitted.drop(cursor).take(limit)
                val nextCursor = if (cursor + page.size < permitted.size) cursor + page.size else null
                buildMap {
                    put("count", page.size)
                    put("total", permitted.size)
                    put("cursor", cursor)
                    if (nextCursor != null) put("next_cursor", nextCursor)
                    put("has_more", nextCursor != null)
                    put("markdown_documents", page.map { repository.exportRecordAsMarkdown(it) })
                }
            }

            "backup" -> {
                val json = repository.exportBackupJson(scope = profile.scope)
                mapOf("size_bytes" to json.length, "backup_json" to json)
            }

            "wake_up" -> {
                val projectId = args.str("project_id")
                val topic = args.str("topic")
                val limit = (args.num("limit")?.toInt() ?: 8).coerceAtMost(profile.limits.maxRetrievalItems)
                val maxTokens = (args.num("max_tokens")?.toInt() ?: ContinuityBootstrapBuilder.DEFAULT_WAKE_UP_MAX_TOKENS)
                    .coerceIn(200, 2000)
                val packet = ContinuityBootstrapBuilder.buildScopedBootstrap(
                    profile = profile,
                    store = repository,
                    authEngine = authEngine,
                    projectId = projectId,
                    topic = topic,
                    memoryLimit = limit,
                    maxTokens = maxTokens
                )
                val permittedIds = authEngine.filterByScope(profile, repository.getAllRecords()).map { it.id }.toSet()
                val scopedConflicts = repository.getOpenConflicts().filter {
                    it.primaryRecordId in permittedIds && it.conflictingRecordId in permittedIds
                }
                ContinuityBootstrapBuilder.toRestMap(packet, scopedConflicts, maxTokens)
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
                val explicitKeyIds = args.strList("key_record_ids")
                val autoTouched = recentTouchedRecords(profile.id)
                val mergedKeyIds = (explicitKeyIds + autoTouched).distinct().take(12)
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
                        keyRecordIds = mergedKeyIds,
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
                    "key_record_ids" to checkpoint.keyRecordIds,
                    "checkpoint" to checkpoint.toMap(),
                    "message" to "Handoff preserved for the next LLM."
                )
            }

            "needle_search" -> {
                val query = args.str("query").orEmpty()
                // P0-4: Empty/whitespace query fast-path — zero DB/embedding work, zero token burn
                if (query.isBlank()) {
                    return mapOf("results" to emptyList<Any>())
                }
                val detail = DetailLevel.parse(args.str("detail"), DetailLevel.SNIPPET)
                val maxTokens = (args.num("max_tokens")?.toInt() ?: 600).coerceAtLeast(20)
                val limit = (args.num("limit")?.toInt() ?: 10).coerceAtMost(profile.limits.maxRetrievalItems)
                val type = args.str("type")?.let { runCatching { KnowledgeType.valueOf(it.uppercase()) }.getOrNull() }
                val epistemic = args.str("epistemic_status")?.let { runCatching { EpistemicStatus.valueOf(it.uppercase()) }.getOrNull() }
                val minConfidence = args.num("min_confidence")?.toFloat()
                val minScore = args.num("min_score")?.toFloat() ?: HybridRetrievalEngine.DEFAULT_MIN_SCORE
                val maxSnippets = (args.num("max_snippets_per_record")?.toInt() ?: 2).coerceIn(1, 5)
                val compact = args.bool("compact")
                val includeLinks = args.bool("include_links")
                val includeStats = args.bool("include_stats")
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

                val linkedHints = if (includeLinks && rawResults.isNotEmpty()) {
                    val permittedById = authEngine.filterByScope(profile, repository.getAllRecords()).associateBy { it.id }
                    rawResults.associate { hit ->
                        val hints = repository.getRelationships(hit.record.id).mapNotNull { rel ->
                            val neighborId = if (rel.sourceId == hit.record.id) rel.targetId else rel.sourceId
                            val neighbor = permittedById[neighborId] ?: return@mapNotNull null
                            LinkedRecordHint(neighbor.id, neighbor.title, rel.relationType)
                        }.distinctBy { it.id }.take(5)
                        hit.record.id to hints
                    }
                } else {
                    emptyMap()
                }

                val useCompactWire = compact || maxTokens <= 160
                val envelopeOverhead = when {
                    includeStats -> 220
                    useCompactWire -> 24
                    else -> 40
                }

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
                    compact = compact,
                    includeStats = includeStats,
                    linkedHintsByRecordId = linkedHints,
                    envelopeOverheadChars = envelopeOverhead
                )

                packed.hits.forEach { MemorySalienceTracker.recordRecall(it.record.id) }

                if (format == "compact_md") {
                    buildMap {
                        if (includeStats) put("token_budget", packed.budget.toMap())
                        put("compact_markdown", packed.compactMarkdown)
                    }
                } else {
                    val hitMaps = packed.hits.map { it.toProtocolMap(detail, useCompactWire, includeStats) }.toMutableList()
                    val hardCharCap = (maxTokens * 4 * 1.08).toInt().coerceAtLeast(80)

                    fun buildWirePayload(): Map<String, Any?> = buildMap {
                        if (includeStats) {
                            put("query", query.take(60))
                            put("semantic_used", semantic)
                            put("token_budget", packed.budget.toMap())
                        }
                        put("results", hitMaps)
                        val omittedCount = packed.budget.omittedRecords.size + (packed.hits.size - hitMaps.size)
                        if (omittedCount > 0 && !useCompactWire) {
                            put("more", omittedCount)
                        }
                    }

                    // P0-3 Final Wire Guard: enforce len(response_json) / 4 <= max_tokens * 1.1
                    if (!includeStats) {
                        while (hitMaps.size > 1 && mapAdapter.toJson(buildWirePayload()).length > hardCharCap) {
                            hitMaps.removeAt(hitMaps.lastIndex)
                        }
                        if (hitMaps.size == 1 && mapAdapter.toJson(buildWirePayload()).length > hardCharCap) {
                            val first = hitMaps[0].toMutableMap()
                            val overflow = mapAdapter.toJson(buildWirePayload()).length - hardCharCap
                            // Trim title & first snippet excerpt cleanly if tight budget (e.g. max_tokens=50)
                            val titleKey = if (useCompactWire) "t" else "title"
                            (first[titleKey] as? String)?.let { t ->
                                if (t.length > 24) first[titleKey] = t.take(24).trimEnd() + "…"
                            }
                            @Suppress("UNCHECKED_CAST")
                            val needlesList = (first[if (useCompactWire) "n" else "needles"] as? List<Map<String, Any>>)
                            if (!needlesList.isNullOrEmpty()) {
                                val n0 = needlesList.first().toMutableMap()
                                n0.remove("h")
                                n0.remove("heading")
                                val exKey = if (useCompactWire) "t" else "excerpt"
                                (n0[exKey] as? String)?.let { ex ->
                                    val newLen = (ex.length - overflow - 12).coerceAtLeast(16)
                                    if (ex.length > newLen) n0[exKey] = ex.take(newLen).trimEnd() + "…"
                                }
                                first[if (useCompactWire) "n" else "needles"] = listOf(n0)
                            }
                            hitMaps[0] = first
                        }
                    }
                    buildWirePayload()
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
                MemorySalienceTracker.recordRecall(rec.id)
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
                val maxTokens = (args.num("max_tokens")?.toInt() ?: 1200).coerceAtLeast(20)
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
                        MemorySalienceTracker.recordRecall(rec.id)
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
                    "records" to packed.hits.map { it.toProtocolMap(detail, compact || maxTokens <= 160) }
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
        trackTouchedRecord(profile.id, saved.id)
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
