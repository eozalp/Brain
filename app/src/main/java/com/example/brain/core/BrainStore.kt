package com.example.brain.core

import com.example.brain.core.model.AccessLimits
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.AgentRecord
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.AuditOutcome
import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.CreatedProfileResult
import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.NetworkMethod
import com.example.brain.core.model.Permission
import com.example.brain.core.model.PermissionPreset
import com.example.brain.core.model.ProfileStatus
import com.example.brain.core.model.Project
import com.example.brain.core.model.ScopeRestriction

data class ImportResult(
    val success: Boolean,
    val importedCount: Int,
    val conflictsDetected: Int,
    val format: String,
    val message: String
)

/**
 * Platform-independent storage contract separating Layer A/D (Core & Protocol) from Layer B
 * (Android Room SQLite or future desktop SQLite implementations).
 */
interface BrainStore {
    suspend fun getAllProjects(): List<Project>
    suspend fun getAllRecords(): List<KnowledgeRecord>
    suspend fun getRecordById(id: String): KnowledgeRecord?
    suspend fun saveKnowledgeRecord(
        existingId: String? = null,
        projectId: String,
        folder: String,
        category: String,
        title: String,
        content: String,
        type: KnowledgeType,
        epistemicStatus: EpistemicStatus,
        source: String,
        originatingAgent: String,
        confidence: Float,
        tags: List<String>,
        changeSummary: String = "Saved record"
    ): Pair<KnowledgeRecord, List<ConflictRecord>>

    suspend fun deleteKnowledgeRecord(id: String): Boolean
    suspend fun linkEntities(
        sourceId: String,
        targetId: String,
        relationType: String,
        weight: Float = 1.0f,
        metadata: String = "",
        createdBy: String = "local-user"
    ): EntityRelationship

    suspend fun getRelationships(recordId: String? = null): List<EntityRelationship>
    suspend fun hybridSearch(
        query: String,
        scope: ScopeRestriction? = null,
        projectId: String? = null,
        type: KnowledgeType? = null,
        semanticEnabled: Boolean = true,
        limit: Int = 25
    ): List<HybridSearchResult>

    suspend fun getAllAccessProfiles(): List<AccessProfile>
    suspend fun createAccessProfile(
        agentName: String,
        preset: PermissionPreset,
        networkMethod: NetworkMethod,
        permissions: Set<Permission>,
        scope: ScopeRestriction,
        limits: AccessLimits,
        expiresAt: Long?,
        allowedProtocol: AccessProtocol = AccessProtocol.BOTH
    ): CreatedProfileResult

    suspend fun setProfileStatus(id: String, status: ProfileStatus)
    suspend fun rotateProfileToken(id: String): CreatedProfileResult?
    suspend fun recordProfileUsage(profileId: String, toolName: String?, isWrite: Boolean)
    suspend fun registerOrTouchAgent(
        profile: AccessProfile,
        clientType: String,
        capabilities: List<String>,
        toolName: String?,
        isWrite: Boolean
    ): AgentRecord

    suspend fun logAudit(
        actor: String,
        profileId: String?,
        action: String,
        toolName: String?,
        resourceId: String?,
        clientIp: String,
        outcome: AuditOutcome,
        reason: String,
        bytesTransferred: Int
    )

    suspend fun getAuditLogsForProfile(profileId: String, limit: Int = 50): List<AuditLogEntry>
    suspend fun getOpenConflicts(): List<ConflictRecord>
    suspend fun resolveConflict(conflictId: String, status: com.example.brain.core.model.ConflictStatus)
    suspend fun runConsolidation(projectId: String? = null, actor: String = "operator"): KnowledgeRecord
    suspend fun scanAllConflicts(): List<ConflictRecord>
    fun exportRecordAsMarkdown(record: KnowledgeRecord): String
    suspend fun exportMarkdownBundle(scope: ScopeRestriction? = null, projectId: String? = null): String
    suspend fun exportBackupJson(scope: ScopeRestriction? = null): String
    suspend fun importMarkdownContent(
        rawMarkdown: String,
        defaultProjectId: String = "default",
        originatingAgent: String = "local-import",
        fallbackTitle: String = "Imported Note"
    ): ImportResult

    suspend fun importPortableJson(
        rawJson: String,
        defaultProjectId: String = "default",
        originatingAgent: String = "local-import"
    ): ImportResult

    // Phase 2: Human-in-the-loop destructive approvals, extraction & deduplication
    suspend fun queueDestructiveApproval(
        profile: AccessProfile,
        protocol: String,
        action: String,
        targetRecord: KnowledgeRecord,
        reason: String,
        clientIp: String
    ): com.example.brain.core.model.PendingApproval

    suspend fun getApprovalById(id: String): com.example.brain.core.model.PendingApproval?
    suspend fun resolveApproval(id: String, approve: Boolean): com.example.brain.core.model.PendingApproval?
    suspend fun extractAtomicMemories(recordId: String, actor: String): List<KnowledgeRecord>
    suspend fun findDuplicateCandidates(): List<com.example.brain.core.model.DuplicateCandidate>
    suspend fun mergeDuplicates(primaryId: String, duplicateId: String, actor: String = "operator"): KnowledgeRecord?

    // Portable AI Character (Persona) & Cross-LLM Session Continuity
    suspend fun getAllPersonas(): List<com.example.brain.core.model.AgentPersona>
    suspend fun getActivePersona(projectId: String? = null): com.example.brain.core.model.AgentPersona?
    suspend fun savePersona(persona: com.example.brain.core.model.AgentPersona): com.example.brain.core.model.AgentPersona
    suspend fun setActivePersona(id: String)
    suspend fun deletePersona(id: String): Boolean
    suspend fun getSessionCheckpoints(projectId: String? = null, limit: Int = 10): List<com.example.brain.core.model.SessionCheckpoint>
    suspend fun saveSessionCheckpoint(checkpoint: com.example.brain.core.model.SessionCheckpoint): com.example.brain.core.model.SessionCheckpoint
    suspend fun deleteSessionCheckpoint(id: String): Boolean

    // Storage-Optimized Multimodal Attachments (Pictures, Diagrams, Relevant Files)
    suspend fun getAllAttachments(projectId: String? = null, recordId: String? = null): List<com.example.brain.core.model.KnowledgeAttachment>
    suspend fun getAttachmentById(id: String): com.example.brain.core.model.KnowledgeAttachment?
    suspend fun saveAttachment(
        rawBytes: ByteArray,
        fileName: String,
        originalMimeType: String,
        kind: com.example.brain.core.model.AttachmentKind,
        projectId: String = "default",
        recordId: String? = null,
        caption: String = "",
        tags: List<String> = emptyList()
    ): Pair<com.example.brain.core.model.KnowledgeAttachment, Boolean>
    suspend fun readAttachmentBytes(attachment: com.example.brain.core.model.KnowledgeAttachment): ByteArray?
    suspend fun deleteAttachment(id: String): Boolean
}



