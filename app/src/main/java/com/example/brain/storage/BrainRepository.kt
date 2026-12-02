package com.example.brain.storage

import androidx.room.withTransaction
import com.example.brain.core.BrainStore
import com.example.brain.core.ImportResult
import com.example.brain.core.auth.TokenCrypto
import com.example.brain.core.auth.VaultCrypto
import com.example.brain.core.model.AccessLimits
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.AgentRecord
import com.example.brain.core.model.ApprovalStatus
import com.example.brain.core.model.AttachmentKind
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.AuditOutcome
import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.ConflictStatus
import com.example.brain.core.model.CreatedProfileResult
import com.example.brain.core.model.DuplicateCandidate
import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeAttachment
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.NetworkMethod
import com.example.brain.core.model.PendingApproval
import com.example.brain.core.model.Permission
import com.example.brain.core.model.PermissionPreset
import com.example.brain.core.model.PluginDescriptor
import com.example.brain.core.model.PluginKind
import com.example.brain.core.model.ProfileStatus
import com.example.brain.core.model.Project
import com.example.brain.core.model.RecordVersion
import com.example.brain.core.model.ScopeRestriction
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.intelligence.EmbeddingProvider
import com.example.brain.intelligence.HybridRetrievalEngine
import com.example.brain.intelligence.MemoryIntelligenceEngine
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.Base64
import java.util.UUID

data class BackupPayload(
    val schemaVersion: Int = 3,
    val exportedAt: Long,
    val checksumSha256: String,
    val projects: List<Project>,
    val records: List<KnowledgeRecord>,
    val relationships: List<EntityRelationship>,
    val versions: List<RecordVersion>,
    val personas: List<AgentPersona> = emptyList(),
    val checkpoints: List<SessionCheckpoint> = emptyList(),
    val attachments: List<KnowledgeAttachment> = emptyList(),
    val attachmentBlobs: Map<String, String> = emptyMap()
)

data class RestoreSummary(
    val valid: Boolean,
    val projectsRestored: Int,
    val recordsRestored: Int,
    val relationshipsRestored: Int,
    val message: String,
    val personasRestored: Int = 0,
    val checkpointsRestored: Int = 0,
    val attachmentsRestored: Int = 0,
    val wasEncrypted: Boolean = false
)

class BrainRepository(
    private val db: BrainDatabase,
    private val embeddingProvider: EmbeddingProvider,
    private val intelligence: MemoryIntelligenceEngine,
    private val retrieval: HybridRetrievalEngine,
    private val blobStore: AttachmentBlobStore
) : BrainStore {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    val projects: Flow<List<Project>> = db.projectDao().observeAll().map { list -> list.map { it.toDomain() } }
    val records: Flow<List<KnowledgeRecord>> = db.knowledgeDao().observeAll().map { list -> list.map { it.toDomain() } }
    val relationships: Flow<List<EntityRelationship>> = db.knowledgeDao().observeRelationships().map { list -> list.map { it.toDomain() } }
    val accessProfiles: Flow<List<AccessProfile>> = db.accessProfileDao().observeAll().map { list -> list.map { it.toDomain() } }
    val agents: Flow<List<AgentRecord>> = db.agentDao().observeAll().map { list -> list.map { it.toDomain() } }
    val auditLogs: Flow<List<AuditLogEntry>> = db.auditDao().observeRecent().map { list -> list.map { it.toDomain() } }
    val conflicts: Flow<List<ConflictRecord>> = db.conflictDao().observeAll().map { list -> list.map { it.toDomain() } }
    val plugins: Flow<List<PluginDescriptor>> = db.pluginDao().observeAll().map { list -> list.map { it.toDomain() } }
    val pendingApprovals: Flow<List<PendingApproval>> = db.approvalDao().observeAll().map { list -> list.map { it.toDomain() } }
    val personas: Flow<List<AgentPersona>> = db.personaDao().observeAll().map { list -> list.map { it.toDomain() } }
    val checkpoints: Flow<List<SessionCheckpoint>> = db.checkpointDao().observeRecent().map { list -> list.map { it.toDomain() } }
    val attachments: Flow<List<KnowledgeAttachment>> = db.attachmentDao().observeAll().map { list -> list.map { it.toDomain() } }

    fun observeAttachmentsForRecord(recordId: String): Flow<List<KnowledgeAttachment>> =
        db.attachmentDao().observeForRecord(recordId).map { list -> list.map { it.toDomain() } }

    fun getAttachmentBlobFile(sha256: String): File = blobStore.getBlobFile(sha256)

    fun observeVersions(recordId: String): Flow<List<RecordVersion>> =
        db.knowledgeDao().observeVersions(recordId).map { list -> list.map { it.toDomain() } }

    /**
     * Initializes baseline system structures (default workspace project & real built-in modules).
     * Does not populate fake user records or fake connected agents.
     */
    suspend fun ensureInitialized() {
        if (db.projectDao().getAll().isEmpty()) {
            db.projectDao().upsert(
                Project(
                    id = "default",
                    name = "Core Workspace",
                    description = "Primary self-hosted knowledge namespace.",
                    defaultFolder = "/"
                ).toEntity()
            )
        }
        if (db.pluginDao().getAll().isEmpty()) {
            val builtins = listOf(
                PluginDescriptor(
                    id = "plugin-fts4-local",
                    name = "SQLite FTS4 + Local N-Gram Vector Engine",
                    kind = PluginKind.EMBEDDING_PROVIDER,
                    version = "1.0.0",
                    enabled = true,
                    capabilities = listOf("embed:local", "search:fts4", "search:cosine"),
                    sandboxPolicy = "In-process read-only tokenizer; zero network access",
                    endpointOrPath = "builtin://local-ngram-v1"
                ),
                PluginDescriptor(
                    id = "plugin-hybrid-ranker",
                    name = "Hybrid Graph + Recency Retriever",
                    kind = PluginKind.RETRIEVAL_STRATEGY,
                    version = "1.0.0",
                    enabled = true,
                    capabilities = listOf("retrieve:hybrid", "graph:1-hop", "rank:recency"),
                    sandboxPolicy = "Scoped strictly to caller AccessProfile filter",
                    endpointOrPath = "builtin://hybrid-retrieval-v1"
                ),
                PluginDescriptor(
                    id = "plugin-markdown-io",
                    name = "Markdown Frontmatter & JSON Backup Adapter",
                    kind = PluginKind.IMPORT_EXPORT,
                    version = "1.0.0",
                    enabled = true,
                    capabilities = listOf("export:markdown", "export:json-sha256", "import:saf"),
                    sandboxPolicy = "Android SAF document URI access only; no broad storage access",
                    endpointOrPath = "builtin://markdown-backup-v1"
                ),
                PluginDescriptor(
                    id = "plugin-conflict-guard",
                    name = "Epistemic Conflict & Consolidation Engine",
                    kind = PluginKind.BUILTIN,
                    version = "1.0.0",
                    enabled = true,
                    capabilities = listOf("analyze:contradiction", "analyze:dedup", "memory:consolidate"),
                    sandboxPolicy = "Append-only conflict flagging; never overwrites source records",
                    endpointOrPath = "builtin://conflict-guard-v1"
                ),
                PluginDescriptor(
                    id = "plugin-wasm-sandbox",
                    name = "WASM Capability Sandbox Policy",
                    kind = PluginKind.WASM,
                    version = "0.1.0-spec",
                    enabled = false,
                    capabilities = listOf("sandbox:no-fs", "sandbox:no-net", "sandbox:memory-cap-16mb"),
                    sandboxPolicy = "Google Play compliant: no dynamic native code loading on Android",
                    endpointOrPath = "policy://wasm-capability-manifest"
                )
            )
            builtins.forEach { db.pluginDao().upsert(it.toEntity()) }
        }
    }

    suspend fun createProject(name: String, description: String, defaultFolder: String = "/"): Project {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank {
            UUID.randomUUID().toString().take(8)
        }
        val project = Project(
            id = slug,
            name = name.trim(),
            description = description.trim(),
            defaultFolder = defaultFolder.ifBlank { "/" }
        )
        db.projectDao().upsert(project.toEntity())
        return project
    }

    override suspend fun getAllProjects(): List<Project> = db.projectDao().getAll().map { it.toDomain() }

    override suspend fun getAllRecords(): List<KnowledgeRecord> = db.knowledgeDao().getAll().map { it.toDomain() }

    override suspend fun getRecordById(id: String): KnowledgeRecord? = db.knowledgeDao().getById(id)?.toDomain()

    suspend fun getRecordVersions(recordId: String): List<RecordVersion> =
        db.knowledgeDao().getVersions(recordId).map { it.toDomain() }

    /**
     * Atomically saves a new or updated knowledge record, updates the FTS4 index,
     * appends an immutable version snapshot, and runs contradiction detection.
     */
    override suspend fun saveKnowledgeRecord(
        existingId: String?,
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
        changeSummary: String
    ): Pair<KnowledgeRecord, List<ConflictRecord>> {
        val now = System.currentTimeMillis()
        val existing = existingId?.let { db.knowledgeDao().getById(it)?.toDomain() }
        val mergedTags = (tags + intelligence.extractTagsAndEntities(title, content))
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
        val embedding = embeddingProvider.embed("$title\n$content\n${mergedTags.joinToString(" ")}")

        val record = KnowledgeRecord(
            id = existing?.id ?: UUID.randomUUID().toString(),
            projectId = projectId.ifBlank { "default" },
            folder = folder.ifBlank { "/" },
            category = category.ifBlank { "general" },
            title = title.trim().ifBlank { "Untitled Record" },
            content = content,
            type = type,
            epistemicStatus = epistemicStatus,
            source = source.ifBlank { "manual" },
            originatingAgent = originatingAgent.ifBlank { "local-user" },
            confidence = confidence.coerceIn(0f, 1f),
            tags = mergedTags,
            version = (existing?.version ?: 0) + 1,
            embedding = embedding,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )

        val allExisting = db.knowledgeDao().getAll().map { it.toDomain() }
        val detectedConflicts = intelligence.detectConflicts(record, allExisting)

        db.withTransaction {
            db.knowledgeDao().upsertRecord(record.toEntity())
            db.knowledgeDao().deleteFtsForRecord(record.id)
            db.knowledgeDao().insertFts(
                KnowledgeFtsEntity(
                    recordId = record.id,
                    title = record.title,
                    content = record.content,
                    tagsCsv = record.tags.joinToString(" "),
                    category = record.category
                )
            )
            db.knowledgeDao().insertVersion(
                RecordVersion(
                    id = UUID.randomUUID().toString(),
                    recordId = record.id,
                    version = record.version,
                    title = record.title,
                    content = record.content,
                    epistemicStatus = record.epistemicStatus,
                    editedBy = originatingAgent.ifBlank { "local-user" },
                    changeSummary = changeSummary,
                    createdAt = now
                ).toEntity()
            )
            detectedConflicts.forEach { db.conflictDao().upsert(it.toEntity()) }

            // Phase 2: Auto-resolve [[WikiLinks]] into directed 'mentions' entity graph relationships
            val wikiTargets = intelligence.extractWikiLinkTargets(record.content)
            if (wikiTargets.isNotEmpty()) {
                val existingRels = db.knowledgeDao().getRelationshipsFor(record.id)
                for (targetTitle in wikiTargets) {
                    val matched = allExisting.firstOrNull { other ->
                        other.id != record.id &&
                            other.projectId == record.projectId &&
                            other.title.equals(targetTitle, ignoreCase = true)
                    } ?: continue
                    val alreadyLinked = existingRels.any {
                        it.sourceId == record.id && it.targetId == matched.id && it.relationType == "mentions"
                    }
                    if (!alreadyLinked) {
                        db.knowledgeDao().upsertRelationship(
                            EntityRelationship(
                                id = UUID.randomUUID().toString(),
                                sourceId = record.id,
                                targetId = matched.id,
                                relationType = "mentions",
                                weight = 0.85f,
                                metadata = "Auto-linked via [[$targetTitle]]",
                                createdBy = record.originatingAgent,
                                createdAt = now
                            ).toEntity()
                        )
                    }
                }
            }
        }
        return record to detectedConflicts
    }

    override suspend fun deleteKnowledgeRecord(id: String): Boolean {
        val existing = db.knowledgeDao().getById(id) ?: return false
        val attached = db.attachmentDao().getForRecord(existing.id)
        db.withTransaction {
            db.knowledgeDao().deleteRecordById(existing.id)
            db.knowledgeDao().deleteFtsForRecord(existing.id)
            attached.forEach { db.attachmentDao().deleteById(it.id) }
        }
        attached.map { it.sha256 }.distinct().forEach { sha ->
            if (db.attachmentDao().countBySha256(sha) == 0) {
                blobStore.deleteBlob(sha)
            }
        }
        return true
    }

    override suspend fun linkEntities(
        sourceId: String,
        targetId: String,
        relationType: String,
        weight: Float,
        metadata: String,
        createdBy: String
    ): EntityRelationship {
        val rel = EntityRelationship(
            id = UUID.randomUUID().toString(),
            sourceId = sourceId,
            targetId = targetId,
            relationType = relationType.trim().ifBlank { "related_to" },
            weight = weight.coerceIn(0.1f, 1.0f),
            metadata = metadata,
            createdBy = createdBy,
            createdAt = System.currentTimeMillis()
        )
        db.knowledgeDao().upsertRelationship(rel.toEntity())
        return rel
    }

    override suspend fun getRelationships(recordId: String?): List<EntityRelationship> {
        val entities = if (recordId.isNullOrBlank()) {
            db.knowledgeDao().getAllRelationships()
        } else {
            db.knowledgeDao().getRelationshipsFor(recordId)
        }
        return entities.map { it.toDomain() }
    }

    override suspend fun hybridSearch(
        query: String,
        scope: ScopeRestriction?,
        projectId: String?,
        type: KnowledgeType?,
        semanticEnabled: Boolean,
        limit: Int
    ): List<HybridSearchResult> {
        val allRecords = db.knowledgeDao().getAll().map { it.toDomain() }
        val relationships = db.knowledgeDao().getAllRelationships().map { it.toDomain() }
        val ftsMatchedIds = if (query.isNotBlank()) {
            val sanitized = sanitizeFtsQuery(query)
            if (sanitized.isNotBlank()) {
                runCatching { db.knowledgeDao().searchFtsRecordIds(sanitized).toSet() }
                    .getOrDefault(emptySet())
            } else emptySet()
        } else {
            emptySet()
        }
        return retrieval.rank(
            query = query,
            allRecords = allRecords,
            ftsMatchedIds = ftsMatchedIds,
            relationships = relationships,
            scope = scope,
            filterProjectId = projectId,
            filterType = type,
            semanticEnabled = semanticEnabled,
            limit = limit
        )
    }

    private fun sanitizeFtsQuery(raw: String): String {
        val tokens = raw.lowercase()
            .replace(Regex("[^a-z0-9_\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .take(8)
        return tokens.joinToString(" OR ") { "$it*" }
    }

    // --- Access Profiles & Security ---

    override suspend fun getAllAccessProfiles(): List<AccessProfile> =
        db.accessProfileDao().getAll().map { it.toDomain() }

    suspend fun getAccessProfile(id: String): AccessProfile? =
        db.accessProfileDao().getById(id)?.toDomain()

    override suspend fun createAccessProfile(
        agentName: String,
        preset: PermissionPreset,
        networkMethod: NetworkMethod,
        permissions: Set<Permission>,
        scope: ScopeRestriction,
        limits: AccessLimits,
        expiresAt: Long?,
        allowedProtocol: AccessProtocol
    ): CreatedProfileResult {
        val token = TokenCrypto.generateAccessToken()
        val profile = AccessProfile(
            id = UUID.randomUUID().toString(),
            agentName = agentName.trim().ifBlank { "Unnamed Agent" },
            preset = preset,
            networkMethod = networkMethod,
            allowedProtocol = allowedProtocol,
            tokenHash = token.hashHex,
            tokenSalt = token.saltHex,
            tokenPrefix = token.displayPrefix,
            permissions = permissions,
            scope = scope,
            limits = limits,
            status = ProfileStatus.ACTIVE,
            expiresAt = expiresAt,
            createdAt = System.currentTimeMillis(),
            lastUsedAt = null,
            lastTool = null,
            readCount = 0,
            writeCount = 0,
            totalRequests = 0
        )
        db.accessProfileDao().upsert(profile.toEntity())
        logAudit(
            actor = "operator",
            profileId = profile.id,
            action = "profile.created",
            toolName = null,
            resourceId = profile.id,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Created ${preset.label} profile for ${profile.agentName} (${permissions.size} permissions)",
            bytesTransferred = 0
        )
        return CreatedProfileResult(profile = profile, oneTimePlaintextToken = token.plaintext)
    }

    suspend fun updateAccessProfile(profile: AccessProfile) {
        db.accessProfileDao().upsert(profile.toEntity())
        logAudit(
            actor = "operator",
            profileId = profile.id,
            action = "profile.updated",
            toolName = null,
            resourceId = profile.id,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Updated permissions (${profile.permissions.size}) and scope for ${profile.agentName}",
            bytesTransferred = 0
        )
    }

    override suspend fun setProfileStatus(id: String, status: ProfileStatus) {
        db.accessProfileDao().updateStatus(id, status.name)
        logAudit(
            actor = "operator",
            profileId = id,
            action = "profile.status.${status.name.lowercase()}",
            toolName = null,
            resourceId = id,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Profile status changed to ${status.label}",
            bytesTransferred = 0
        )
    }

    override suspend fun rotateProfileToken(id: String): CreatedProfileResult? {
        val existing = db.accessProfileDao().getById(id)?.toDomain() ?: return null
        val token = TokenCrypto.generateAccessToken()
        val updated = existing.copy(
            tokenHash = token.hashHex,
            tokenSalt = token.saltHex,
            tokenPrefix = token.displayPrefix,
            status = if (existing.status == ProfileStatus.REVOKED) ProfileStatus.ACTIVE else existing.status
        )
        db.accessProfileDao().upsert(updated.toEntity())
        logAudit(
            actor = "operator",
            profileId = id,
            action = "profile.token_rotated",
            toolName = null,
            resourceId = id,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Rotated authentication token for ${existing.agentName}; prior token immediately invalidated",
            bytesTransferred = 0
        )
        return CreatedProfileResult(updated, token.plaintext)
    }

    override suspend fun recordProfileUsage(
        profileId: String,
        toolName: String?,
        isWrite: Boolean
    ) {
        db.accessProfileDao().recordUsage(
            id = profileId,
            timestamp = System.currentTimeMillis(),
            toolName = toolName,
            readDelta = if (isWrite) 0L else 1L,
            writeDelta = if (isWrite) 1L else 0L
        )
    }

    override suspend fun registerOrTouchAgent(
        profile: AccessProfile,
        clientType: String,
        capabilities: List<String>,
        toolName: String?,
        isWrite: Boolean
    ): AgentRecord {
        val existing = db.agentDao().getById(profile.id)?.toDomain()
        val updated = AgentRecord(
            id = profile.id,
            name = profile.agentName,
            clientType = clientType.ifBlank { existing?.clientType ?: "MCP Client" },
            accessProfileId = profile.id,
            status = profile.status.label,
            capabilities = capabilities.ifEmpty { existing?.capabilities ?: listOf("mcp-streamable-http") },
            lastSeenAt = System.currentTimeMillis(),
            lastTool = toolName ?: existing?.lastTool,
            readOps = (existing?.readOps ?: 0L) + if (!isWrite && toolName != null) 1L else 0L,
            writeOps = (existing?.writeOps ?: 0L) + if (isWrite && toolName != null) 1L else 0L
        )
        db.agentDao().upsert(updated.toEntity())
        return updated
    }

    override suspend fun logAudit(
        actor: String,
        profileId: String?,
        action: String,
        toolName: String?,
        resourceId: String?,
        clientIp: String,
        outcome: AuditOutcome,
        reason: String,
        bytesTransferred: Int
    ) {
        val safeReason = TokenCrypto.redactSecrets(reason)
        val safeActor = TokenCrypto.redactSecrets(actor)
        db.auditDao().insert(
            AuditLogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                actor = safeActor,
                profileId = profileId,
                action = action,
                toolName = toolName,
                resourceId = resourceId,
                clientIp = clientIp,
                outcome = outcome,
                reason = safeReason,
                bytesTransferred = bytesTransferred
            ).toEntity()
        )
    }

    override suspend fun getAuditLogsForProfile(profileId: String, limit: Int): List<AuditLogEntry> =
        db.auditDao().getForProfile(profileId, limit).map { it.toDomain() }

    override suspend fun getOpenConflicts(): List<ConflictRecord> =
        db.conflictDao().getOpen().map { it.toDomain() }

    override suspend fun resolveConflict(conflictId: String, status: ConflictStatus) {
        db.conflictDao().updateStatus(conflictId, status.name)
    }

    override suspend fun runConsolidation(projectId: String?, actor: String): KnowledgeRecord {
        val all = db.knowledgeDao().getAll().map { it.toDomain() }
            .filter { projectId.isNullOrBlank() || it.projectId == projectId }
        val summaryMd = intelligence.buildConsolidationSummary(all)
        val (saved, _) = saveKnowledgeRecord(
            projectId = projectId ?: "default",
            folder = "/consolidations",
            category = "consolidation",
            title = "Consolidated Memory Brief (${all.size} records)",
            content = summaryMd,
            type = KnowledgeType.CONVERSATION_SUMMARY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "brain-consolidator",
            originatingAgent = actor,
            confidence = 0.95f,
            tags = listOf("consolidation", "summary"),
            changeSummary = "Automated local memory consolidation"
        )
        return saved
    }

    override suspend fun scanAllConflicts(): List<ConflictRecord> {
        val all = db.knowledgeDao().getAll().map { it.toDomain() }
        val found = mutableListOf<ConflictRecord>()
        for (i in all.indices) {
            val sub = all.subList(0, i)
            val hits = intelligence.detectConflicts(all[i], sub)
            hits.forEach {
                db.conflictDao().upsert(it.toEntity())
                found += it
            }
        }
        return found
    }

    suspend fun setPluginEnabled(id: String, enabled: Boolean) {
        db.pluginDao().setEnabled(id, enabled)
    }

    suspend fun registerPlugin(plugin: PluginDescriptor) {
        db.pluginDao().upsert(plugin.toEntity())
    }

    // --- Phase 2: Human-in-the-Loop Destructive Approvals, Extraction & Deduplication ---

    override suspend fun queueDestructiveApproval(
        profile: AccessProfile,
        protocol: String,
        action: String,
        targetRecord: KnowledgeRecord,
        reason: String,
        clientIp: String
    ): PendingApproval {
        val approval = PendingApproval(
            id = UUID.randomUUID().toString(),
            profileId = profile.id,
            agentName = profile.agentName,
            protocol = protocol,
            action = action,
            targetRecordId = targetRecord.id,
            targetRecordTitle = targetRecord.title,
            reason = reason,
            clientIp = clientIp,
            status = ApprovalStatus.PENDING,
            requestedAt = System.currentTimeMillis(),
            resolvedAt = null
        )
        db.approvalDao().upsert(approval.toEntity())
        logAudit(
            actor = profile.agentName,
            profileId = profile.id,
            action = "approval.queued",
            toolName = action,
            resourceId = targetRecord.id,
            clientIp = clientIp,
            outcome = AuditOutcome.DENIED,
            reason = "Destructive operation queued for operator approval (id=${approval.id})",
            bytesTransferred = 0
        )
        return approval
    }

    override suspend fun getApprovalById(id: String): PendingApproval? =
        db.approvalDao().getById(id)?.toDomain()

    override suspend fun resolveApproval(id: String, approve: Boolean): PendingApproval? {
        val existing = db.approvalDao().getById(id)?.toDomain() ?: return null
        if (existing.status != ApprovalStatus.PENDING) return existing
        val now = System.currentTimeMillis()
        val finalStatus = if (approve) ApprovalStatus.APPROVED else ApprovalStatus.REJECTED

        if (approve) {
            deleteKnowledgeRecord(existing.targetRecordId)
        }
        db.approvalDao().updateStatus(id, finalStatus.name, now)
        logAudit(
            actor = "operator",
            profileId = existing.profileId,
            action = if (approve) "approval.approved" else "approval.rejected",
            toolName = existing.action,
            resourceId = existing.targetRecordId,
            clientIp = "local",
            outcome = if (approve) AuditOutcome.ALLOWED else AuditOutcome.DENIED,
            reason = if (approve) {
                "Operator approved & executed ${existing.action} for '${existing.targetRecordTitle}'"
            } else {
                "Operator rejected ${existing.action} for '${existing.targetRecordTitle}'"
            },
            bytesTransferred = 0
        )
        return existing.copy(status = finalStatus, resolvedAt = now)
    }

    override suspend fun extractAtomicMemories(recordId: String, actor: String): List<KnowledgeRecord> {
        val source = getRecordById(recordId) ?: return emptyList()
        val candidates = intelligence.extractAtomicMemories(source)
        val created = mutableListOf<KnowledgeRecord>()
        for (cand in candidates) {
            val (saved, _) = saveKnowledgeRecord(
                existingId = null,
                projectId = source.projectId,
                folder = "/extracted",
                category = "extracted",
                title = cand.title,
                content = cand.content,
                type = cand.type,
                epistemicStatus = cand.epistemicStatus,
                source = "extracted:${source.id}",
                originatingAgent = actor,
                confidence = cand.confidence,
                tags = cand.tags,
                changeSummary = "Extracted from '${source.title}'"
            )
            linkEntities(
                sourceId = saved.id,
                targetId = source.id,
                relationType = "extracted_from",
                weight = 0.9f,
                metadata = "Atomic extraction from v${source.version}",
                createdBy = actor
            )
            created += saved
        }
        return created
    }

    override suspend fun findDuplicateCandidates(): List<DuplicateCandidate> {
        val all = db.knowledgeDao().getAll().map { it.toDomain() }
        return intelligence.findDuplicatePairs(all)
    }

    override suspend fun mergeDuplicates(primaryId: String, duplicateId: String, actor: String): KnowledgeRecord? {
        val primary = getRecordById(primaryId) ?: return null
        val duplicate = getRecordById(duplicateId) ?: return null
        if (primary.id == duplicate.id) return primary

        val mergedTags = (primary.tags + duplicate.tags).distinct()
        val mergedContent = if (primary.content.contains(duplicate.content.trim(), ignoreCase = true)) {
            primary.content
        } else {
            "${primary.content.trim()}\n\n---\n### Merged Context (${duplicate.title})\n${duplicate.content.trim()}"
        }

        val (updatedPrimary, _) = saveKnowledgeRecord(
            existingId = primary.id,
            projectId = primary.projectId,
            folder = primary.folder,
            category = primary.category,
            title = primary.title,
            content = mergedContent,
            type = primary.type,
            epistemicStatus = primary.epistemicStatus,
            source = primary.source,
            originatingAgent = actor,
            confidence = maxOf(primary.confidence, duplicate.confidence),
            tags = mergedTags,
            changeSummary = "Merged duplicate '${duplicate.title}' (${duplicate.id.take(8)})"
        )

        // Re-point graph edges from duplicate to primary without self-loops
        val rels = db.knowledgeDao().getRelationshipsFor(duplicate.id)
        db.withTransaction {
            for (rel in rels) {
                val newSrc = if (rel.sourceId == duplicate.id) primary.id else rel.sourceId
                val newDst = if (rel.targetId == duplicate.id) primary.id else rel.targetId
                db.knowledgeDao().deleteRelationship(rel.id)
                if (newSrc != newDst) {
                    db.knowledgeDao().upsertRelationship(
                        rel.copy(id = UUID.randomUUID().toString(), sourceId = newSrc, targetId = newDst)
                    )
                }
            }
            db.knowledgeDao().deleteRecordById(duplicate.id)
            db.knowledgeDao().deleteFtsForRecord(duplicate.id)
        }

        logAudit(
            actor = actor,
            profileId = null,
            action = "knowledge.dedup.merged",
            toolName = "merge_duplicates",
            resourceId = updatedPrimary.id,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Merged duplicate '${duplicate.title}' into '${updatedPrimary.title}'",
            bytesTransferred = mergedContent.length
        )
        return updatedPrimary
    }

    // --- Markdown & Checksummed Backup / Restore ---

    override fun exportRecordAsMarkdown(record: KnowledgeRecord): String =
        KnowledgeTransferCodec.exportRecordMarkdown(record)

    override suspend fun exportMarkdownBundle(scope: ScopeRestriction?, projectId: String?): String {
        val records = db.knowledgeDao().getAll().map { it.toDomain() }
            .filter { (scope == null || scope.permitsRecord(it)) && (projectId.isNullOrBlank() || it.projectId == projectId) }
        return KnowledgeTransferCodec.exportMarkdownBundle(records)
    }

    override suspend fun importMarkdownContent(
        rawMarkdown: String,
        defaultProjectId: String,
        originatingAgent: String,
        fallbackTitle: String
    ): ImportResult {
        val parsed = KnowledgeTransferCodec.parseMarkdownBundle(rawMarkdown, defaultProjectId, fallbackTitle)
        if (parsed.isEmpty()) {
            return ImportResult(false, 0, 0, "Markdown", "No readable Markdown records found in file.")
        }
        var totalConflicts = 0
        parsed.forEach { item ->
            val (_, conflicts) = saveKnowledgeRecord(
                existingId = null,
                projectId = item.projectId,
                folder = item.folder,
                category = item.category,
                title = item.title,
                content = item.content,
                type = item.type,
                epistemicStatus = item.epistemicStatus,
                source = item.source,
                originatingAgent = originatingAgent,
                confidence = item.confidence,
                tags = item.tags,
                changeSummary = "Imported from Markdown"
            )
            totalConflicts += conflicts.size
        }
        logAudit(
            actor = originatingAgent,
            profileId = null,
            action = "knowledge.import.markdown",
            toolName = null,
            resourceId = defaultProjectId,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Imported ${parsed.size} Markdown record(s) ($totalConflicts conflicts flagged)",
            bytesTransferred = rawMarkdown.length
        )
        return ImportResult(
            success = true,
            importedCount = parsed.size,
            conflictsDetected = totalConflicts,
            format = "Markdown",
            message = "Imported ${parsed.size} Markdown record(s)" +
                if (totalConflicts > 0) " ($totalConflicts conflict(s) flagged)" else "."
        )
    }

    override suspend fun importPortableJson(
        rawJson: String,
        defaultProjectId: String,
        originatingAgent: String
    ): ImportResult {
        // If it's a checksummed Brain BackupPayload, delegate to strict checksummed restore first
        if (rawJson.contains("\"checksumSha256\"")) {
            val restored = restoreBackupJson(rawJson)
            return ImportResult(
                success = restored.valid,
                importedCount = restored.recordsRestored,
                conflictsDetected = 0,
                format = "Brain Snapshot JSON",
                message = restored.message
            )
        }
        val parsed = KnowledgeTransferCodec.parsePortableJson(rawJson, defaultProjectId)
        if (parsed.isEmpty()) {
            return ImportResult(false, 0, 0, "JSON", "No valid knowledge records found in JSON payload.")
        }
        var totalConflicts = 0
        parsed.forEach { item ->
            val (_, conflicts) = saveKnowledgeRecord(
                existingId = null,
                projectId = item.projectId,
                folder = item.folder,
                category = item.category,
                title = item.title,
                content = item.content,
                type = item.type,
                epistemicStatus = item.epistemicStatus,
                source = item.source,
                originatingAgent = originatingAgent,
                confidence = item.confidence,
                tags = item.tags,
                changeSummary = "Imported from JSON"
            )
            totalConflicts += conflicts.size
        }
        logAudit(
            actor = originatingAgent,
            profileId = null,
            action = "knowledge.import.json",
            toolName = null,
            resourceId = defaultProjectId,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Imported ${parsed.size} JSON record(s) ($totalConflicts conflicts flagged)",
            bytesTransferred = rawJson.length
        )
        return ImportResult(
            success = true,
            importedCount = parsed.size,
            conflictsDetected = totalConflicts,
            format = "Portable JSON",
            message = "Imported ${parsed.size} JSON record(s)" +
                if (totalConflicts > 0) " ($totalConflicts conflict(s) flagged)" else "."
        )
    }

    override suspend fun exportBackupJson(scope: ScopeRestriction?): String {
        val projects = db.projectDao().getAll().map { it.toDomain() }
            .filter { scope == null || scope.allowedProjects.isEmpty() || it.id in scope.allowedProjects }
        val records = db.knowledgeDao().getAll().map { it.toDomain() }
            .filter { scope == null || scope.permitsRecord(it) }
        val recordIds = records.map { it.id }.toSet()
        val rels = db.knowledgeDao().getAllRelationships().map { it.toDomain() }
            .filter { it.sourceId in recordIds || it.targetId in recordIds || scope == null }
        val versions = db.knowledgeDao().getAllVersions().map { it.toDomain() }
            .filter { it.recordId in recordIds || scope == null }
        val personas = db.personaDao().getAll().map { it.toDomain() }
            .filter { scope == null || scope.allowedProjects.isEmpty() || it.projectId in scope.allowedProjects }
        val checkpoints = db.checkpointDao().getRecent(200).map { it.toDomain() }
            .filter { scope == null || scope.allowedProjects.isEmpty() || it.projectId in scope.allowedProjects }
        val attachments = db.attachmentDao().getAll().map { it.toDomain() }
            .filter { att ->
                val projectAllowed = scope == null || scope.allowedProjects.isEmpty() || att.projectId in scope.allowedProjects
                val recordAllowed = att.recordId == null || scope == null || att.recordId in recordIds
                projectAllowed && recordAllowed
            }

        // Deduplicated content-addressed blob map: identical blobs are exported once
        val encoder = Base64.getEncoder()
        val attachmentBlobs = linkedMapOf<String, String>()
        attachments.map { it.sha256 }.distinct().forEach { sha ->
            val raw = blobStore.readRawStoredBytes(sha)
            if (raw != null) {
                attachmentBlobs[sha] = encoder.encodeToString(raw)
            }
        }

        val canonicalBody = moshi.adapter<Map<String, Any>>(
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        ).toJson(
            mapOf(
                "projects" to projects.size,
                "records" to records.map { "${it.id}:${it.version}:${it.updatedAt}" },
                "relationships" to rels.map { it.id },
                "personas" to personas.map { "${it.id}:${it.updatedAt}" },
                "checkpoints" to checkpoints.map { "${it.id}:${it.createdAt}" },
                "attachments" to attachments.map { "${it.id}:${it.sha256}:${it.storedBytes}" }
            )
        )
        val checksum = TokenCrypto.sha256Hex(canonicalBody)
        val payload = BackupPayload(
            schemaVersion = 3,
            exportedAt = System.currentTimeMillis(),
            checksumSha256 = checksum,
            projects = projects,
            records = records,
            relationships = rels,
            versions = versions,
            personas = personas,
            checkpoints = checkpoints,
            attachments = attachments,
            attachmentBlobs = attachmentBlobs
        )
        return moshi.adapter(BackupPayload::class.java).indent("  ").toJson(payload)
    }

    suspend fun exportEncryptedVault(passphrase: String, scope: ScopeRestriction? = null): String {
        val plaintextJson = exportBackupJson(scope)
        val encrypted = VaultCrypto.encrypt(plaintextJson, passphrase)
        logAudit(
            actor = "operator",
            profileId = null,
            action = "backup.encrypted_vault_exported",
            toolName = null,
            resourceId = null,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Exported AES-256-GCM passphrase-encrypted Brain Vault (${encrypted.length} bytes)",
            bytesTransferred = encrypted.length
        )
        return encrypted
    }

    suspend fun restoreEncryptedVault(rawEnvelope: String, passphrase: String): RestoreSummary {
        val decryptedJson = try {
            VaultCrypto.decrypt(rawEnvelope, passphrase)
        } catch (se: SecurityException) {
            logAudit(
                actor = "operator",
                profileId = null,
                action = "backup.encrypted_vault_failed",
                toolName = null,
                resourceId = null,
                clientIp = "local",
                outcome = AuditOutcome.DENIED,
                reason = se.message ?: "Encrypted vault decryption failed",
                bytesTransferred = rawEnvelope.length
            )
            return RestoreSummary(
                valid = false,
                projectsRestored = 0,
                recordsRestored = 0,
                relationshipsRestored = 0,
                message = se.message ?: "Incorrect passphrase or tampered vault file.",
                wasEncrypted = true
            )
        }
        return restoreBackupJson(decryptedJson).copy(wasEncrypted = true)
    }

    suspend fun restoreBackupJson(json: String): RestoreSummary {
        val payload = runCatching {
            moshi.adapter(BackupPayload::class.java).fromJson(json)
        }.getOrNull() ?: return RestoreSummary(
            valid = false,
            projectsRestored = 0,
            recordsRestored = 0,
            relationshipsRestored = 0,
            message = "Invalid backup JSON structure."
        )

        val mapAdapter = moshi.adapter<Map<String, Any>>(
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        )
        val canonicalBodyV3 = mapAdapter.toJson(
            mapOf(
                "projects" to payload.projects.size,
                "records" to payload.records.map { "${it.id}:${it.version}:${it.updatedAt}" },
                "relationships" to payload.relationships.map { it.id },
                "personas" to payload.personas.map { "${it.id}:${it.updatedAt}" },
                "checkpoints" to payload.checkpoints.map { "${it.id}:${it.createdAt}" },
                "attachments" to payload.attachments.map { "${it.id}:${it.sha256}:${it.storedBytes}" }
            )
        )
        val canonicalBodyV2 = mapAdapter.toJson(
            mapOf(
                "projects" to payload.projects.size,
                "records" to payload.records.map { "${it.id}:${it.version}:${it.updatedAt}" },
                "relationships" to payload.relationships.map { it.id },
                "personas" to payload.personas.map { "${it.id}:${it.updatedAt}" },
                "checkpoints" to payload.checkpoints.map { "${it.id}:${it.createdAt}" }
            )
        )
        val canonicalBodyV1 = mapAdapter.toJson(
            mapOf(
                "projects" to payload.projects.size,
                "records" to payload.records.map { "${it.id}:${it.version}:${it.updatedAt}" },
                "relationships" to payload.relationships.map { it.id }
            )
        )
        val expectedV3 = TokenCrypto.sha256Hex(canonicalBodyV3)
        val expectedV2 = TokenCrypto.sha256Hex(canonicalBodyV2)
        val expectedV1 = TokenCrypto.sha256Hex(canonicalBodyV1)
        val checksumValid = expectedV3.equals(payload.checksumSha256, ignoreCase = true) ||
            (payload.schemaVersion <= 2 && expectedV2.equals(payload.checksumSha256, ignoreCase = true)) ||
            (payload.schemaVersion <= 1 && expectedV1.equals(payload.checksumSha256, ignoreCase = true))

        if (!checksumValid) {
            return RestoreSummary(
                valid = false,
                projectsRestored = 0,
                recordsRestored = 0,
                relationshipsRestored = 0,
                message = "Backup checksum verification failed (corrupted or modified file)."
            )
        }

        // Verify & restore deduplicated attachment blobs first
        val decoder = Base64.getDecoder()
        val verifiedShas = mutableSetOf<String>()
        for ((sha, b64) in payload.attachmentBlobs) {
            val bytes = runCatching { decoder.decode(b64) }.getOrNull() ?: continue
            if (blobStore.writeRawStoredBytes(sha, bytes)) {
                verifiedShas += sha.lowercase()
            }
        }
        val validAttachments = payload.attachments.filter { att ->
            att.sha256.lowercase() in verifiedShas || blobStore.readRawStoredBytes(att.sha256) != null
        }

        db.withTransaction {
            payload.projects.forEach { db.projectDao().upsert(it.toEntity()) }
            payload.records.forEach { rec ->
                db.knowledgeDao().upsertRecord(rec.toEntity())
                db.knowledgeDao().deleteFtsForRecord(rec.id)
                db.knowledgeDao().insertFts(
                    KnowledgeFtsEntity(
                        recordId = rec.id,
                        title = rec.title,
                        content = rec.content,
                        tagsCsv = rec.tags.joinToString(" "),
                        category = rec.category
                    )
                )
            }
            payload.versions.forEach { db.knowledgeDao().insertVersion(it.toEntity()) }
            payload.relationships.forEach { db.knowledgeDao().upsertRelationship(it.toEntity()) }
            payload.personas.forEach { db.personaDao().upsert(it.toEntity()) }
            payload.checkpoints.forEach { db.checkpointDao().upsert(it.toEntity()) }
            validAttachments.forEach { db.attachmentDao().upsert(it.toEntity()) }
        }

        logAudit(
            actor = "operator",
            profileId = null,
            action = "backup.restored",
            toolName = null,
            resourceId = null,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Validated SHA-256 backup and restored ${payload.records.size} records, ${validAttachments.size} attachment(s), ${payload.personas.size} character(s), ${payload.checkpoints.size} handoff(s)",
            bytesTransferred = json.length
        )

        return RestoreSummary(
            valid = true,
            projectsRestored = payload.projects.size,
            recordsRestored = payload.records.size,
            relationshipsRestored = payload.relationships.size,
            personasRestored = payload.personas.size,
            checkpointsRestored = payload.checkpoints.size,
            attachmentsRestored = validAttachments.size,
            message = "Checksum verified. Restored ${payload.records.size} record(s), ${validAttachments.size} attachment(s), ${payload.relationships.size} link(s), ${payload.personas.size} character(s), and ${payload.checkpoints.size} handoff(s)."
        )
    }

    // --- Portable AI Character (Persona) & Cross-LLM Session Continuity ---

    override suspend fun getAllPersonas(): List<AgentPersona> =
        db.personaDao().getAll().map { it.toDomain() }

    override suspend fun getActivePersona(projectId: String?): AgentPersona? {
        val all = db.personaDao().getAll().map { it.toDomain() }
        if (!projectId.isNullOrBlank()) {
            val projectMatch = all.firstOrNull { it.projectId == projectId && it.isActive }
                ?: all.firstOrNull { it.projectId == projectId }
            if (projectMatch != null) return projectMatch
        }
        return all.firstOrNull { it.isActive } ?: all.firstOrNull()
    }

    override suspend fun savePersona(persona: AgentPersona): AgentPersona {
        val now = System.currentTimeMillis()
        val existingCount = db.personaDao().getAll().size
        val shouldBeActive = persona.isActive || existingCount == 0
        val saved = persona.copy(isActive = shouldBeActive, updatedAt = now)
        db.withTransaction {
            if (shouldBeActive) {
                db.personaDao().clearAllActive()
            }
            db.personaDao().upsert(saved.toEntity())
        }
        return saved
    }

    override suspend fun setActivePersona(id: String) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            db.personaDao().clearAllActive()
            db.personaDao().markActive(id, now)
        }
    }

    override suspend fun deletePersona(id: String): Boolean =
        db.personaDao().deleteById(id) > 0

    override suspend fun getSessionCheckpoints(projectId: String?, limit: Int): List<SessionCheckpoint> {
        val safeLimit = limit.coerceIn(1, 100)
        return if (!projectId.isNullOrBlank()) {
            db.checkpointDao().getByProject(projectId, safeLimit).map { it.toDomain() }
        } else {
            db.checkpointDao().getRecent(safeLimit).map { it.toDomain() }
        }
    }

    override suspend fun saveSessionCheckpoint(checkpoint: SessionCheckpoint): SessionCheckpoint {
        val saved = checkpoint.copy(
            id = checkpoint.id.ifBlank { UUID.randomUUID().toString() },
            createdAt = if (checkpoint.createdAt > 0L) checkpoint.createdAt else System.currentTimeMillis()
        )
        db.checkpointDao().upsert(saved.toEntity())
        return saved
    }

    override suspend fun deleteSessionCheckpoint(id: String): Boolean =
        db.checkpointDao().deleteById(id) > 0

    // --- Storage-Optimized Multimodal Attachments (Pictures, Diagrams, Relevant Files) ---

    override suspend fun getAllAttachments(
        projectId: String?,
        recordId: String?
    ): List<KnowledgeAttachment> {
        val list = if (!recordId.isNullOrBlank()) {
            db.attachmentDao().getForRecord(recordId)
        } else {
            db.attachmentDao().getAll()
        }.map { it.toDomain() }
        return list.filter { projectId.isNullOrBlank() || it.projectId == projectId }
    }

    override suspend fun getAttachmentById(id: String): KnowledgeAttachment? =
        db.attachmentDao().getById(id)?.toDomain()

    override suspend fun saveAttachment(
        rawBytes: ByteArray,
        fileName: String,
        originalMimeType: String,
        kind: AttachmentKind,
        projectId: String,
        recordId: String?,
        caption: String,
        tags: List<String>
    ): Pair<KnowledgeAttachment, Boolean> {
        val cleanName = fileName.trim().ifBlank { "attachment.bin" }
        val resolvedKind = AttachmentBlobStore.inferKind(cleanName, originalMimeType, kind)
        val optimized = blobStore.optimizeAndStore(
            rawBytes = rawBytes,
            fileName = cleanName,
            originalMimeType = originalMimeType,
            kind = resolvedKind
        )
        val normalizedTags = tags.map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()
        val attachment = KnowledgeAttachment(
            id = UUID.randomUUID().toString(),
            recordId = recordId?.ifBlank { null },
            projectId = projectId.ifBlank { "default" },
            fileName = cleanName,
            kind = resolvedKind,
            originalMimeType = originalMimeType.ifBlank { optimized.storedMimeType },
            mimeType = optimized.storedMimeType,
            compressionCodec = optimized.compressionCodec,
            originalBytes = optimized.originalBytes,
            storedBytes = optimized.storedBytes,
            sha256 = optimized.sha256,
            width = optimized.width,
            height = optimized.height,
            caption = caption.trim(),
            extractedText = optimized.extractedText,
            tags = normalizedTags,
            createdAt = System.currentTimeMillis()
        )
        db.attachmentDao().upsert(attachment.toEntity())
        logAudit(
            actor = "operator",
            profileId = null,
            action = "attachment.saved",
            toolName = "attach_file",
            resourceId = attachment.id,
            clientIp = "local",
            outcome = AuditOutcome.ALLOWED,
            reason = "Stored ${attachment.kind.label} '${attachment.fileName}' (${AttachmentBlobStore.formatBytes(attachment.originalBytes)} -> ${AttachmentBlobStore.formatBytes(attachment.storedBytes)}, codec=${attachment.compressionCodec}, dedup=${optimized.deduplicated})",
            bytesTransferred = attachment.storedBytes.toInt().coerceAtLeast(0)
        )
        return attachment to optimized.deduplicated
    }

    override suspend fun readAttachmentBytes(attachment: KnowledgeAttachment): ByteArray? =
        blobStore.readDecompressedBytes(attachment.sha256, attachment.compressionCodec)

    override suspend fun deleteAttachment(id: String): Boolean {
        val existing = db.attachmentDao().getById(id) ?: return false
        db.attachmentDao().deleteById(id)
        if (db.attachmentDao().countBySha256(existing.sha256) == 0) {
            blobStore.deleteBlob(existing.sha256)
        }
        return true
    }
}

