package com.example.brain.core.model

enum class KnowledgeType(val label: String) {
    DOCUMENT("Document"),
    MEMORY("Memory"),
    ENTITY("Entity"),
    DECISION("Decision"),
    TASK("Task"),
    OBSERVATION("Observation"),
    CONVERSATION_SUMMARY("Summary")
}

enum class EpistemicStatus(val label: String) {
    VERIFIED_FACT("Verified Fact"),
    HYPOTHESIS("Hypothesis"),
    OPINION("Opinion"),
    INSTRUCTION("Instruction")
}

enum class PermissionCategory(val label: String) {
    KNOWLEDGE("Knowledge"),
    AGENT("Agent"),
    ADMIN("Administration")
}

enum class Permission(val label: String, val category: PermissionCategory) {
    // Knowledge permissions (12)
    READ_MEMORIES("Read memories", PermissionCategory.KNOWLEDGE),
    WRITE_MEMORIES("Write memories", PermissionCategory.KNOWLEDGE),
    EDIT_MEMORIES("Edit memories", PermissionCategory.KNOWLEDGE),
    DELETE_MEMORIES("Delete memories", PermissionCategory.KNOWLEDGE),
    READ_DOCUMENTS("Read documents", PermissionCategory.KNOWLEDGE),
    CREATE_DOCUMENTS("Create documents", PermissionCategory.KNOWLEDGE),
    EDIT_DOCUMENTS("Edit documents", PermissionCategory.KNOWLEDGE),
    DELETE_DOCUMENTS("Delete documents", PermissionCategory.KNOWLEDGE),
    SEARCH_KNOWLEDGE("Search knowledge", PermissionCategory.KNOWLEDGE),
    SEMANTIC_SEARCH("Semantic search", PermissionCategory.KNOWLEDGE),
    READ_RELATIONSHIPS("Read relationships", PermissionCategory.KNOWLEDGE),
    CREATE_RELATIONSHIPS("Create relationships", PermissionCategory.KNOWLEDGE),

    // Agent permissions (6)
    REGISTER_AGENT("Register agent", PermissionCategory.AGENT),
    READ_AGENT_HISTORY("Read agent history", PermissionCategory.AGENT),
    WRITE_OBSERVATIONS("Write observations", PermissionCategory.AGENT),
    RECORD_DECISIONS("Record decisions", PermissionCategory.AGENT),
    RETRIEVE_CONTEXT("Retrieve context", PermissionCategory.AGENT),
    REQUEST_CONSOLIDATION("Request consolidation", PermissionCategory.AGENT),

    // Administrative permissions (8)
    READ_SERVER_STATUS("Read server status", PermissionCategory.ADMIN),
    CHANGE_CONFIGURATION("Change configuration", PermissionCategory.ADMIN),
    MANAGE_CONNECTIONS("Manage connections", PermissionCategory.ADMIN),
    MANAGE_PERMISSIONS("Manage permissions", PermissionCategory.ADMIN),
    CREATE_TOKENS("Create tokens", PermissionCategory.ADMIN),
    REVOKE_TOKENS("Revoke tokens", PermissionCategory.ADMIN),
    BACKUP("Backup", PermissionCategory.ADMIN),
    RESTORE("Restore", PermissionCategory.ADMIN)
}

enum class PermissionPreset(
    val label: String,
    val description: String,
    val defaultPermissions: Set<Permission>
) {
    READ_ONLY(
        label = "Read Only",
        description = "Inspect documents, memories, and relationships without writes.",
        defaultPermissions = setOf(
            Permission.READ_MEMORIES,
            Permission.READ_DOCUMENTS,
            Permission.SEARCH_KNOWLEDGE,
            Permission.SEMANTIC_SEARCH,
            Permission.READ_RELATIONSHIPS,
            Permission.RETRIEVE_CONTEXT
        )
    ),
    RESEARCH_AGENT(
        label = "Research Agent",
        description = "Read knowledge, search semantically, and log observations in scoped projects.",
        defaultPermissions = setOf(
            Permission.READ_MEMORIES,
            Permission.READ_DOCUMENTS,
            Permission.SEARCH_KNOWLEDGE,
            Permission.SEMANTIC_SEARCH,
            Permission.READ_RELATIONSHIPS,
            Permission.REGISTER_AGENT,
            Permission.WRITE_OBSERVATIONS,
            Permission.RETRIEVE_CONTEXT
        )
    ),
    MEMORY_WRITER(
        label = "Memory Writer",
        description = "Read and write atomic memories, observations, and entity links.",
        defaultPermissions = setOf(
            Permission.READ_MEMORIES,
            Permission.WRITE_MEMORIES,
            Permission.EDIT_MEMORIES,
            Permission.SEARCH_KNOWLEDGE,
            Permission.SEMANTIC_SEARCH,
            Permission.READ_RELATIONSHIPS,
            Permission.CREATE_RELATIONSHIPS,
            Permission.REGISTER_AGENT,
            Permission.WRITE_OBSERVATIONS,
            Permission.RETRIEVE_CONTEXT
        )
    ),
    DEVELOPMENT_AGENT(
        label = "Development Agent",
        description = "Read/write docs, memories, decisions, and code-project relationships.",
        defaultPermissions = setOf(
            Permission.READ_MEMORIES,
            Permission.WRITE_MEMORIES,
            Permission.EDIT_MEMORIES,
            Permission.READ_DOCUMENTS,
            Permission.CREATE_DOCUMENTS,
            Permission.EDIT_DOCUMENTS,
            Permission.SEARCH_KNOWLEDGE,
            Permission.SEMANTIC_SEARCH,
            Permission.READ_RELATIONSHIPS,
            Permission.CREATE_RELATIONSHIPS,
            Permission.REGISTER_AGENT,
            Permission.READ_AGENT_HISTORY,
            Permission.WRITE_OBSERVATIONS,
            Permission.RECORD_DECISIONS,
            Permission.RETRIEVE_CONTEXT
        )
    ),
    FULL_ACCESS(
        label = "Full Access",
        description = "All knowledge, agent, and non-escalation admin controls.",
        defaultPermissions = Permission.entries.toSet() - setOf(
            Permission.MANAGE_PERMISSIONS,
            Permission.CREATE_TOKENS
        )
    ),
    CUSTOM(
        label = "Custom",
        description = "Deny all by default; explicitly enable each capability.",
        defaultPermissions = emptySet()
    )
}

enum class NetworkMethod(val label: String, val defaultCidr: String) {
    LOCAL_NETWORK("Local Network (LAN)", "192.168.0.0/16,10.0.0.0/8,127.0.0.1/32"),
    TAILSCALE("Tailscale Tailnet", "100.64.0.0/10,127.0.0.1/32"),
    PUBLIC_HTTPS("Public Internet (HTTPS Proxy)", "0.0.0.0/0")
}

enum class AccessProtocol(val label: String, val shortLabel: String) {
    MCP_STREAMABLE_HTTP("MCP Streamable HTTP", "MCP"),
    REST_API("REST API (API Key)", "REST"),
    BOTH("MCP + REST API", "MCP + REST")
}

enum class ProfileStatus(val label: String) {
    ACTIVE("Active"),
    PAUSED("Paused"),
    REVOKED("Revoked")
}

enum class AuditOutcome(val label: String) {
    ALLOWED("Allowed"),
    DENIED("Denied"),
    ERROR("Error")
}

enum class ConflictStatus(val label: String) {
    OPEN("Open"),
    RESOLVED_KEEP_PRIMARY("Kept Primary"),
    RESOLVED_KEEP_BOTH("Kept Both"),
    DISMISSED("Dismissed")
}

enum class PluginKind(val label: String) {
    BUILTIN("Built-in Module"),
    WASM("Sandboxed WASM"),
    EXTERNAL_MCP("External MCP Server"),
    EMBEDDING_PROVIDER("Embedding Provider"),
    LLM_PROVIDER("LLM Provider"),
    IMPORT_EXPORT("Import / Export Adapter"),
    RETRIEVAL_STRATEGY("Retrieval Strategy")
}

enum class BindMode(val label: String, val bindHost: String) {
    LOOPBACK("Localhost Only (127.0.0.1)", "127.0.0.1"),
    LAN("Local Network (0.0.0.0)", "0.0.0.0"),
    TAILSCALE("Tailscale Interface", "0.0.0.0")
}

data class ScopeRestriction(
    val allowedProjects: Set<String> = emptySet(),
    val allowedFolders: Set<String> = emptySet(),
    val allowedCategories: Set<String> = emptySet(),
    val allowedTags: Set<String> = emptySet(),
    val allowedTypes: Set<KnowledgeType> = emptySet(),
    val restrictedAgentId: String? = null
) {
    fun permitsRecord(record: KnowledgeRecord): Boolean {
        if (allowedProjects.isNotEmpty() && record.projectId !in allowedProjects) return false
        if (allowedFolders.isNotEmpty() && record.folder.isNotBlank() &&
            allowedFolders.none { record.folder.equals(it, ignoreCase = true) || record.folder.startsWith("$it/", ignoreCase = true) }
        ) return false
        if (allowedCategories.isNotEmpty() && record.category !in allowedCategories) return false
        if (allowedTags.isNotEmpty() && record.tags.none { it in allowedTags }) return false
        if (allowedTypes.isNotEmpty() && record.type !in allowedTypes) return false
        if (!restrictedAgentId.isNullOrBlank() &&
            record.originatingAgent.isNotBlank() &&
            record.originatingAgent != restrictedAgentId &&
            record.originatingAgent != "local-user"
        ) return false
        return true
    }

    fun summary(): String {
        val parts = mutableListOf<String>()
        if (allowedProjects.isNotEmpty()) parts += "Projects: ${allowedProjects.joinToString()}"
        if (allowedFolders.isNotEmpty()) parts += "Folders: ${allowedFolders.joinToString()}"
        if (allowedCategories.isNotEmpty()) parts += "Categories: ${allowedCategories.joinToString()}"
        if (allowedTags.isNotEmpty()) parts += "Tags: ${allowedTags.joinToString()}"
        if (allowedTypes.isNotEmpty()) parts += "Types: ${allowedTypes.joinToString { it.label }}"
        if (!restrictedAgentId.isNullOrBlank()) parts += "Agent: $restrictedAgentId"
        return if (parts.isEmpty()) "All workspace projects (subject to permissions)" else parts.joinToString(" | ")
    }
}

data class AccessLimits(
    val rateLimitPerMinute: Int = 60,
    val maxTotalRequests: Int = 10_000,
    val maxRetrievalItems: Int = 25,
    val maxWriteBytes: Int = 65_536,
    val allowedCidrs: List<String> = listOf("127.0.0.1/32", "192.168.0.0/16", "10.0.0.0/8", "100.64.0.0/10"),
    val requireApprovalForDestructive: Boolean = true
)

data class Project(
    val id: String,
    val name: String,
    val description: String,
    val defaultFolder: String = "/",
    val createdAt: Long = System.currentTimeMillis()
)

data class KnowledgeRecord(
    val id: String,
    val projectId: String,
    val folder: String,
    val category: String,
    val title: String,
    val content: String,
    val type: KnowledgeType,
    val epistemicStatus: EpistemicStatus,
    val source: String,
    val originatingAgent: String,
    val confidence: Float,
    val tags: List<String>,
    val version: Int,
    val embedding: List<Float>,
    val createdAt: Long,
    val updatedAt: Long
)

data class RecordVersion(
    val id: String,
    val recordId: String,
    val version: Int,
    val title: String,
    val content: String,
    val epistemicStatus: EpistemicStatus,
    val editedBy: String,
    val changeSummary: String,
    val createdAt: Long
)

data class EntityRelationship(
    val id: String,
    val sourceId: String,
    val targetId: String,
    val relationType: String,
    val weight: Float = 1.0f,
    val metadata: String = "",
    val createdBy: String = "local-user",
    val createdAt: Long = System.currentTimeMillis()
)

data class AccessProfile(
    val id: String,
    val agentName: String,
    val preset: PermissionPreset,
    val networkMethod: NetworkMethod,
    val allowedProtocol: AccessProtocol = AccessProtocol.BOTH,
    val tokenHash: String,
    val tokenSalt: String,
    val tokenPrefix: String,
    val permissions: Set<Permission>,
    val scope: ScopeRestriction,
    val limits: AccessLimits,
    val status: ProfileStatus,
    val expiresAt: Long?,
    val createdAt: Long,
    val lastUsedAt: Long?,
    val lastTool: String?,
    val readCount: Long,
    val writeCount: Long,
    val totalRequests: Long
) {
    fun isExpired(now: Long = System.currentTimeMillis()): Boolean =
        expiresAt != null && now > expiresAt

    fun isOnline(now: Long = System.currentTimeMillis()): Boolean =
        status == ProfileStatus.ACTIVE && !isExpired(now) && lastUsedAt != null && (now - lastUsedAt) < 5 * 60 * 1000L
}

data class AgentRecord(
    val id: String,
    val name: String,
    val clientType: String,
    val accessProfileId: String,
    val status: String,
    val capabilities: List<String>,
    val lastSeenAt: Long,
    val lastTool: String?,
    val readOps: Long,
    val writeOps: Long
)

data class AuditLogEntry(
    val id: String,
    val timestamp: Long,
    val actor: String,
    val profileId: String?,
    val action: String,
    val toolName: String?,
    val resourceId: String?,
    val clientIp: String,
    val outcome: AuditOutcome,
    val reason: String,
    val bytesTransferred: Int
)

data class ConflictRecord(
    val id: String,
    val primaryRecordId: String,
    val conflictingRecordId: String,
    val reason: String,
    val status: ConflictStatus,
    val detectedAt: Long
)

data class PluginDescriptor(
    val id: String,
    val name: String,
    val kind: PluginKind,
    val version: String,
    val enabled: Boolean,
    val capabilities: List<String>,
    val sandboxPolicy: String,
    val endpointOrPath: String
)

data class HybridSearchResult(
    val record: KnowledgeRecord,
    val totalScore: Float,
    val ftsScore: Float,
    val semanticScore: Float,
    val graphScore: Float,
    val recencyScore: Float,
    val matchedRelations: Int
)

data class ServerConfig(
    val port: Int = 8765,
    val bindMode: BindMode = BindMode.LAN,
    val mcpEnabled: Boolean = true,
    val restApiEnabled: Boolean = true,
    val publicProxyBaseUrl: String = "",
    val denyByDefaultEnforced: Boolean = true,
    val keystoreActive: Boolean = true,
    val defaultRateLimitPerMinute: Int = 60
)

data class ServerRuntimeState(
    val isRunning: Boolean = false,
    val boundAddress: String = "127.0.0.1",
    val port: Int = 8765,
    val startedAt: Long? = null,
    val activeSessions: Int = 0,
    val totalHandledRequests: Long = 0,
    val lastError: String? = null
)

data class NetworkDiagnosticsInfo(
    val loopbackAddress: String = "127.0.0.1",
    val lanAddresses: List<String> = emptyList(),
    val tailscaleAddress: String? = null,
    val tailscaleDetected: Boolean = false,
    val vpnActive: Boolean = false,
    val vpnConflictWarning: String? = null,
    val batteryOptimizationIgnored: Boolean = false
)

data class CreatedProfileResult(
    val profile: AccessProfile,
    val oneTimePlaintextToken: String
)

enum class ApprovalStatus(val label: String) {
    PENDING("Pending Review"),
    APPROVED("Approved & Executed"),
    REJECTED("Rejected")
}

data class PendingApproval(
    val id: String,
    val profileId: String,
    val agentName: String,
    val protocol: String,
    val action: String,
    val targetRecordId: String,
    val targetRecordTitle: String,
    val reason: String,
    val clientIp: String,
    val status: ApprovalStatus = ApprovalStatus.PENDING,
    val requestedAt: Long = System.currentTimeMillis(),
    val resolvedAt: Long? = null
)

data class DuplicateCandidate(
    val primaryRecord: KnowledgeRecord,
    val duplicateRecord: KnowledgeRecord,
    val similarity: Float,
    val reason: String
)

data class ExtractedMemoryCandidate(
    val title: String,
    val content: String,
    val type: KnowledgeType,
    val epistemicStatus: EpistemicStatus,
    val confidence: Float,
    val tags: List<String>
)

/**
 * Portable AI Character & Identity definition ("The Soul").
 * Delivered to any connecting LLM (Claude, Gemini, OpenCode, ChatGPT, custom agents) on wake_up
 * so the user's companion preserves its exact character, values, and relationship across models.
 */
data class AgentPersona(
    val id: String,
    val name: String,
    val role: String,
    val personalityTraits: List<String> = emptyList(),
    val communicationStyle: String = "",
    val coreValues: List<String> = emptyList(),
    val userRelationship: String = "",
    val systemPromptDirective: String = "",
    val projectId: String = "default",
    val isActive: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Persistent cross-LLM Session Handoff Checkpoint ("Zero Amnesia Continuity").
 * Captures where a conversation left off so any new LLM session resumes seamlessly.
 */
data class SessionCheckpoint(
    val id: String,
    val projectId: String = "default",
    val personaId: String? = null,
    val llmSource: String,
    val sessionTitle: String,
    val summary: String,
    val activeGoals: List<String> = emptyList(),
    val openThreads: List<String> = emptyList(),
    val emotionalContext: String = "",
    val keyRecordIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

data class BootstrapPacket(
    val activePersona: AgentPersona?,
    val latestCheckpoints: List<SessionCheckpoint>,
    val coreMemories: List<KnowledgeRecord>,
    val accessibleProjects: List<Project>,
    val wakeUpPrompt: String
)

enum class AttachmentKind(val label: String) {
    PICTURE("Picture"),
    DIAGRAM("Diagram"),
    DOCUMENT_FILE("File")
}

/**
 * Storage-optimized multimodal attachment (pictures, diagrams, relevant files).
 * Physical bytes are deduplicated on disk by SHA-256 after WebP / SVG-minify / GZIP optimization.
 */
data class KnowledgeAttachment(
    val id: String,
    val recordId: String? = null,
    val projectId: String = "default",
    val fileName: String,
    val kind: AttachmentKind = AttachmentKind.DOCUMENT_FILE,
    val mimeType: String,
    val originalMimeType: String = mimeType,
    val sha256: String,
    val originalBytes: Long,
    val storedBytes: Long,
    val compressionCodec: String = "raw",
    val width: Int? = null,
    val height: Int? = null,
    val caption: String = "",
    val extractedText: String = "",
    val tags: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
) {
    val bytesSaved: Long
        get() = (originalBytes - storedBytes).coerceAtLeast(0L)

    val savingsPercent: Int
        get() = if (originalBytes <= 0L) 0 else {
            (((originalBytes - storedBytes).coerceAtLeast(0L).toDouble() / originalBytes.toDouble()) * 100.0)
                .toInt()
                .coerceIn(0, 99)
        }
}



