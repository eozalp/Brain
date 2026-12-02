package com.example.brain.core.auth

import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.Permission
import com.example.brain.core.model.ProfileStatus
import java.util.concurrent.ConcurrentHashMap

sealed class AuthDecision {
    data class Allowed(val profile: AccessProfile) : AuthDecision()
    data class Denied(
        val httpStatus: Int,
        val reason: String,
        val profile: AccessProfile? = null
    ) : AuthDecision()
}

/**
 * Centralized, deny-by-default server-side authorization engine shared by all protocol layers.
 * Never trusts MCP clients, enforces permissions on every request, blocks privilege escalation,
 * checks IP CIDRs, rate limits, write sizes, expiration, revocation, and scope isolation.
 */
class AuthorizationEngine(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val minuteWindows = ConcurrentHashMap<String, ArrayDeque<Long>>()

    companion object {
        val TOOL_REQUIRED_PERMISSIONS: Map<String, Set<Permission>> = mapOf(
            // Memory tools
            "remember" to setOf(Permission.WRITE_MEMORIES),
            "recall" to setOf(Permission.READ_MEMORIES),
            "search_memory" to setOf(Permission.READ_MEMORIES, Permission.SEARCH_KNOWLEDGE),
            "update_memory" to setOf(Permission.EDIT_MEMORIES),
            "delete_memory" to setOf(Permission.DELETE_MEMORIES),
            // Knowledge tools
            "create_document" to setOf(Permission.CREATE_DOCUMENTS),
            "search_documents" to setOf(Permission.READ_DOCUMENTS, Permission.SEARCH_KNOWLEDGE),
            "update_document" to setOf(Permission.EDIT_DOCUMENTS),
            "link_entities" to setOf(Permission.CREATE_RELATIONSHIPS),
            "get_relationships" to setOf(Permission.READ_RELATIONSHIPS),
            // Agent tools
            "register_agent" to setOf(Permission.REGISTER_AGENT),
            "record_observation" to setOf(Permission.WRITE_OBSERVATIONS),
            "record_decision" to setOf(Permission.RECORD_DECISIONS),
            "retrieve_agent_context" to setOf(Permission.RETRIEVE_CONTEXT),
            "get_agent_history" to setOf(Permission.READ_AGENT_HISTORY),
            // Administration tools
            "system_health" to setOf(Permission.READ_SERVER_STATUS),
            "consolidate_memory" to setOf(Permission.REQUEST_CONSOLIDATION),
            "detect_conflicts" to setOf(Permission.READ_MEMORIES, Permission.SEARCH_KNOWLEDGE),
            "resolve_conflict" to setOf(Permission.EDIT_MEMORIES),
            "export_knowledge" to setOf(Permission.BACKUP),
            "backup" to setOf(Permission.BACKUP),
            "extract_memories" to setOf(Permission.READ_DOCUMENTS, Permission.WRITE_MEMORIES),
            // Character & Cross-LLM Continuity tools
            "wake_up" to setOf(Permission.RETRIEVE_CONTEXT),
            "get_persona" to setOf(Permission.READ_MEMORIES),
            "update_persona" to setOf(Permission.EDIT_MEMORIES),
            "save_handoff" to setOf(Permission.WRITE_MEMORIES),
            // Token-Saving Atomic Retrieval tools ("Needle-in-Haystack")
            "needle_search" to setOf(Permission.SEARCH_KNOWLEDGE),
            "get_record_slice" to setOf(Permission.RETRIEVE_CONTEXT),
            "batch_get_records" to setOf(Permission.RETRIEVE_CONTEXT),
            // Storage-Optimized Multimodal Attachment tools (Pictures, Diagrams, Files)
            "list_attachments" to setOf(Permission.READ_DOCUMENTS),
            "get_attachment" to setOf(Permission.READ_DOCUMENTS),
            "attach_file" to setOf(Permission.CREATE_DOCUMENTS),
            "delete_attachment" to setOf(Permission.DELETE_DOCUMENTS)
        )

        val WRITE_TOOLS: Set<String> = setOf(
            "remember", "update_memory", "delete_memory",
            "create_document", "update_document", "link_entities",
            "register_agent", "record_observation", "record_decision",
            "consolidate_memory", "extract_memories", "resolve_conflict",
            "update_persona", "save_handoff",
            "attach_file", "delete_attachment"
        )

        val DESTRUCTIVE_TOOLS: Set<String> = setOf("delete_memory", "delete_attachment")

        // Agents are strictly prohibited from escalating privileges or minting/editing tokens via MCP.
        val FORBIDDEN_AGENT_TOOLS: Set<String> = setOf(
            "grant_permission", "escalate_permissions", "create_token",
            "update_permissions", "read_raw_db", "exec_sql", "read_filesystem"
        )
    }

    fun authenticateRequest(
        bearerToken: String?,
        clientIp: String,
        profiles: List<AccessProfile>,
        payloadBytes: Int = 0,
        requestedProtocol: AccessProtocol? = null
    ): AuthDecision {
        if (bearerToken.isNullOrBlank()) {
            return AuthDecision.Denied(401, "Missing API key or Bearer authentication token")
        }
        val matched = profiles.firstOrNull { profile ->
            TokenCrypto.verifyToken(bearerToken, profile.tokenHash, profile.tokenSalt)
        } ?: return AuthDecision.Denied(401, "Invalid API key or authentication token")

        if (requestedProtocol != null &&
            matched.allowedProtocol != AccessProtocol.BOTH &&
            matched.allowedProtocol != requestedProtocol
        ) {
            return AuthDecision.Denied(
                403,
                "Credential is restricted to ${matched.allowedProtocol.label}; ${requestedProtocol.label} access denied",
                matched
            )
        }

        val now = clock()
        when (matched.status) {
            ProfileStatus.REVOKED -> return AuthDecision.Denied(403, "Token has been revoked", matched)
            ProfileStatus.PAUSED -> return AuthDecision.Denied(403, "Access profile is paused", matched)
            ProfileStatus.ACTIVE -> Unit
        }

        if (matched.isExpired(now)) {
            return AuthDecision.Denied(403, "Access token expired", matched)
        }

        if (!TokenCrypto.isIpAllowed(clientIp, matched.limits.allowedCidrs)) {
            return AuthDecision.Denied(403, "Client IP $clientIp not in allowed CIDR ranges", matched)
        }

        if (matched.totalRequests >= matched.limits.maxTotalRequests) {
            return AuthDecision.Denied(429, "Total request quota exceeded for profile", matched)
        }

        if (!consumeRateLimit(matched.id, matched.limits.rateLimitPerMinute, now)) {
            return AuthDecision.Denied(429, "Per-minute rate limit exceeded (${matched.limits.rateLimitPerMinute}/min)", matched)
        }

        if (payloadBytes > matched.limits.maxWriteBytes) {
            return AuthDecision.Denied(413, "Payload size $payloadBytes exceeds limit ${matched.limits.maxWriteBytes} bytes", matched)
        }

        return AuthDecision.Allowed(matched)
    }

    fun authorizeToolCall(
        profile: AccessProfile,
        toolName: String,
        targetProjectId: String? = null,
        targetFolder: String? = null,
        targetTags: List<String> = emptyList(),
        payloadBytes: Int = 0,
        destructiveApproved: Boolean = false
    ): AuthDecision {
        if (toolName in FORBIDDEN_AGENT_TOOLS) {
            return AuthDecision.Denied(403, "Forbidden operation: privilege escalation or raw access denied", profile)
        }

        val required = TOOL_REQUIRED_PERMISSIONS[toolName]
            ?: return AuthDecision.Denied(403, "Unknown tool '$toolName' denied by default", profile)

        val missing = required.filter { it !in profile.permissions }
        if (missing.isNotEmpty()) {
            return AuthDecision.Denied(
                403,
                "Missing required permission(s): ${missing.joinToString { it.label }}",
                profile
            )
        }

        if (toolName in WRITE_TOOLS && payloadBytes > profile.limits.maxWriteBytes) {
            return AuthDecision.Denied(
                413,
                "Write size $payloadBytes exceeds profile max ${profile.limits.maxWriteBytes} bytes",
                profile
            )
        }

        if (toolName in DESTRUCTIVE_TOOLS && profile.limits.requireApprovalForDestructive && !destructiveApproved) {
            return AuthDecision.Denied(
                403,
                "Destructive operation '$toolName' requires explicit operator approval",
                profile
            )
        }

        if (!targetProjectId.isNullOrBlank() &&
            profile.scope.allowedProjects.isNotEmpty() &&
            targetProjectId !in profile.scope.allowedProjects
        ) {
            return AuthDecision.Denied(
                403,
                "Project '$targetProjectId' is outside this profile's allowed scope",
                profile
            )
        }

        if (!targetFolder.isNullOrBlank() &&
            profile.scope.allowedFolders.isNotEmpty() &&
            profile.scope.allowedFolders.none {
                targetFolder.equals(it, ignoreCase = true) || targetFolder.startsWith("$it/", ignoreCase = true)
            }
        ) {
            return AuthDecision.Denied(
                403,
                "Folder '$targetFolder' is outside this profile's allowed scope",
                profile
            )
        }

        if (targetTags.isNotEmpty() &&
            profile.scope.allowedTags.isNotEmpty() &&
            targetTags.none { it in profile.scope.allowedTags }
        ) {
            return AuthDecision.Denied(
                403,
                "Requested tags are outside this profile's allowed tag scope",
                profile
            )
        }

        return AuthDecision.Allowed(profile)
    }

    fun authorizePermissions(
        profile: AccessProfile,
        requiredAnyOf: Set<Permission>,
        targetProjectId: String? = null,
        targetFolder: String? = null,
        payloadBytes: Int = 0,
        isWrite: Boolean = false,
        isDestructive: Boolean = false
    ): AuthDecision {
        if (requiredAnyOf.isNotEmpty() && requiredAnyOf.none { it in profile.permissions }) {
            return AuthDecision.Denied(
                403,
                "Missing required permission (requires one of: ${requiredAnyOf.joinToString { it.label }})",
                profile
            )
        }
        if (isWrite && payloadBytes > profile.limits.maxWriteBytes) {
            return AuthDecision.Denied(
                413,
                "Write size $payloadBytes exceeds profile max ${profile.limits.maxWriteBytes} bytes",
                profile
            )
        }
        if (isDestructive && profile.limits.requireApprovalForDestructive) {
            return AuthDecision.Denied(
                403,
                "Destructive operation requires explicit operator approval",
                profile
            )
        }
        if (!targetProjectId.isNullOrBlank() &&
            profile.scope.allowedProjects.isNotEmpty() &&
            targetProjectId !in profile.scope.allowedProjects
        ) {
            return AuthDecision.Denied(
                403,
                "Project '$targetProjectId' is outside this profile's allowed scope",
                profile
            )
        }
        if (!targetFolder.isNullOrBlank() &&
            profile.scope.allowedFolders.isNotEmpty() &&
            profile.scope.allowedFolders.none {
                targetFolder.equals(it, ignoreCase = true) || targetFolder.startsWith("$it/", ignoreCase = true)
            }
        ) {
            return AuthDecision.Denied(
                403,
                "Folder '$targetFolder' is outside this profile's allowed scope",
                profile
            )
        }
        return AuthDecision.Allowed(profile)
    }

    fun filterByScope(
        profile: AccessProfile,
        records: List<KnowledgeRecord>
    ): List<KnowledgeRecord> = records.filter { profile.scope.permitsRecord(it) }

    fun filterPermittedRecords(
        profile: AccessProfile,
        records: List<KnowledgeRecord>
    ): List<KnowledgeRecord> {
        return records
            .filter { profile.scope.permitsRecord(it) }
            .take(profile.limits.maxRetrievalItems.coerceAtLeast(1))
    }

    fun authorizeRecordAccess(profile: AccessProfile, record: KnowledgeRecord): AuthDecision {
        return if (profile.scope.permitsRecord(record)) {
            AuthDecision.Allowed(profile)
        } else {
            AuthDecision.Denied(403, "Record '${record.id}' is outside allowed scope", profile)
        }
    }

    fun clearRateLimits(profileId: String) {
        minuteWindows.remove(profileId)
    }

    private fun consumeRateLimit(profileId: String, limitPerMinute: Int, now: Long): Boolean {
        val queue = minuteWindows.computeIfAbsent(profileId) { ArrayDeque() }
        synchronized(queue) {
            val cutoff = now - 60_000L
            while (queue.isNotEmpty() && queue.first() < cutoff) {
                queue.removeFirst()
            }
            if (queue.size >= limitPerMinute.coerceAtLeast(1)) {
                return false
            }
            queue.addLast(now)
            return true
        }
    }
}
