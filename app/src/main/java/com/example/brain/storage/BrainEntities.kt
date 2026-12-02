package com.example.brain.storage

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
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
import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.EpistemicStatus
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

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val defaultFolder: String,
    val createdAt: Long
)

@Entity(
    tableName = "knowledge_records",
    indices = [
        Index("projectId"),
        Index("type"),
        Index("updatedAt")
    ]
)
data class KnowledgeRecordEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val folder: String,
    val category: String,
    val title: String,
    val content: String,
    val type: String,
    val epistemicStatus: String,
    val source: String,
    val originatingAgent: String,
    val confidence: Float,
    val tagsCsv: String,
    val version: Int,
    val embeddingCsv: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Fts4
@Entity(tableName = "knowledge_fts")
data class KnowledgeFtsEntity(
    val recordId: String,
    val title: String,
    val content: String,
    val tagsCsv: String,
    val category: String
)

@Entity(
    tableName = "record_versions",
    indices = [Index("recordId")]
)
data class RecordVersionEntity(
    @PrimaryKey val id: String,
    val recordId: String,
    val version: Int,
    val title: String,
    val content: String,
    val epistemicStatus: String,
    val editedBy: String,
    val changeSummary: String,
    val createdAt: Long
)

@Entity(
    tableName = "relationships",
    indices = [Index("sourceId"), Index("targetId")]
)
data class RelationshipEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val targetId: String,
    val relationType: String,
    val weight: Float,
    val metadata: String,
    val createdBy: String,
    val createdAt: Long
)

@Entity(tableName = "access_profiles")
data class AccessProfileEntity(
    @PrimaryKey val id: String,
    val agentName: String,
    val preset: String,
    val networkMethod: String,
    val allowedProtocol: String = AccessProtocol.BOTH.name,
    val tokenHash: String,
    val tokenSalt: String,
    val tokenPrefix: String,
    val permissionsCsv: String,
    val allowedProjectsCsv: String,
    val allowedFoldersCsv: String,
    val allowedCategoriesCsv: String,
    val allowedTagsCsv: String,
    val allowedTypesCsv: String,
    val restrictedAgentId: String?,
    val rateLimitPerMinute: Int,
    val maxTotalRequests: Int,
    val maxRetrievalItems: Int,
    val maxWriteBytes: Int,
    val allowedCidrsCsv: String,
    val requireApprovalForDestructive: Boolean,
    val status: String,
    val expiresAt: Long?,
    val createdAt: Long,
    val lastUsedAt: Long?,
    val lastTool: String?,
    val readCount: Long,
    val writeCount: Long,
    val totalRequests: Long
)

@Entity(tableName = "agent_registry")
data class AgentRegistryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val clientType: String,
    val accessProfileId: String,
    val status: String,
    val capabilitiesCsv: String,
    val lastSeenAt: Long,
    val lastTool: String?,
    val readOps: Long,
    val writeOps: Long
)

@Entity(
    tableName = "audit_logs",
    indices = [Index("timestamp"), Index("profileId")]
)
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val timestamp: Long,
    val actor: String,
    val profileId: String?,
    val action: String,
    val toolName: String?,
    val resourceId: String?,
    val clientIp: String,
    val outcome: String,
    val reason: String,
    val bytesTransferred: Int
)

@Entity(tableName = "conflicts")
data class ConflictEntity(
    @PrimaryKey val id: String,
    val primaryRecordId: String,
    val conflictingRecordId: String,
    val reason: String,
    val status: String,
    val detectedAt: Long
)

@Entity(tableName = "plugins")
data class PluginEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: String,
    val version: String,
    val enabled: Boolean,
    val capabilitiesCsv: String,
    val sandboxPolicy: String,
    val endpointOrPath: String
)

@Entity(
    tableName = "pending_approvals",
    indices = [Index("status"), Index("profileId"), Index("requestedAt")]
)
data class PendingApprovalEntity(
    @PrimaryKey val id: String,
    val profileId: String,
    val agentName: String,
    val protocol: String,
    val action: String,
    val targetRecordId: String,
    val targetRecordTitle: String,
    val reason: String,
    val clientIp: String,
    val status: String,
    val requestedAt: Long,
    val resolvedAt: Long?
)

@Entity(
    tableName = "personas",
    indices = [Index("projectId"), Index("isActive")]
)
data class PersonaEntity(
    @PrimaryKey val id: String,
    val name: String,
    val role: String,
    val personalityTraitsCsv: String,
    val communicationStyle: String,
    val coreValuesCsv: String,
    val userRelationship: String,
    val systemPromptDirective: String,
    val projectId: String,
    val isActive: Boolean,
    val updatedAt: Long
)

@Entity(
    tableName = "session_checkpoints",
    indices = [Index("projectId"), Index("createdAt")]
)
data class SessionCheckpointEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val personaId: String?,
    val llmSource: String,
    val sessionTitle: String,
    val summary: String,
    val activeGoalsPipe: String,
    val openThreadsPipe: String,
    val emotionalContext: String,
    val keyRecordIdsCsv: String,
    val createdAt: Long
)

@Entity(
    tableName = "attachments",
    indices = [
        Index("recordId"),
        Index("projectId"),
        Index("sha256"),
        Index("createdAt")
    ]
)
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val recordId: String?,
    val projectId: String,
    val fileName: String,
    val kind: String,
    val mimeType: String,
    val originalMimeType: String,
    val sha256: String,
    val originalBytes: Long,
    val storedBytes: Long,
    val compressionCodec: String,
    val width: Int?,
    val height: Int?,
    val caption: String,
    val extractedText: String,
    val tagsCsv: String,
    val createdAt: Long
)

// --- Domain <-> Entity Mappers ---

private fun parseCsv(csv: String): List<String> =
    csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }

private fun parseFloatCsv(csv: String): List<Float> =
    if (csv.isBlank()) emptyList() else csv.split(",").mapNotNull { it.trim().toFloatOrNull() }

fun ProjectEntity.toDomain() = Project(id, name, description, defaultFolder, createdAt)
fun Project.toEntity() = ProjectEntity(id, name, description, defaultFolder, createdAt)

fun KnowledgeRecordEntity.toDomain() = KnowledgeRecord(
    id = id,
    projectId = projectId,
    folder = folder,
    category = category,
    title = title,
    content = content,
    type = runCatching { KnowledgeType.valueOf(type) }.getOrDefault(KnowledgeType.DOCUMENT),
    epistemicStatus = runCatching { EpistemicStatus.valueOf(epistemicStatus) }.getOrDefault(EpistemicStatus.VERIFIED_FACT),
    source = source,
    originatingAgent = originatingAgent,
    confidence = confidence,
    tags = parseCsv(tagsCsv),
    version = version,
    embedding = parseFloatCsv(embeddingCsv),
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun KnowledgeRecord.toEntity() = KnowledgeRecordEntity(
    id = id,
    projectId = projectId,
    folder = folder,
    category = category,
    title = title,
    content = content,
    type = type.name,
    epistemicStatus = epistemicStatus.name,
    source = source,
    originatingAgent = originatingAgent,
    confidence = confidence,
    tagsCsv = tags.joinToString(","),
    version = version,
    embeddingCsv = embedding.joinToString(",") { "%.4f".format(it) },
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun RecordVersionEntity.toDomain() = RecordVersion(
    id = id,
    recordId = recordId,
    version = version,
    title = title,
    content = content,
    epistemicStatus = runCatching { EpistemicStatus.valueOf(epistemicStatus) }.getOrDefault(EpistemicStatus.VERIFIED_FACT),
    editedBy = editedBy,
    changeSummary = changeSummary,
    createdAt = createdAt
)

fun RecordVersion.toEntity() = RecordVersionEntity(
    id = id,
    recordId = recordId,
    version = version,
    title = title,
    content = content,
    epistemicStatus = epistemicStatus.name,
    editedBy = editedBy,
    changeSummary = changeSummary,
    createdAt = createdAt
)

fun RelationshipEntity.toDomain() = EntityRelationship(
    id, sourceId, targetId, relationType, weight, metadata, createdBy, createdAt
)

fun EntityRelationship.toEntity() = RelationshipEntity(
    id, sourceId, targetId, relationType, weight, metadata, createdBy, createdAt
)

fun AccessProfileEntity.toDomain() = AccessProfile(
    id = id,
    agentName = agentName,
    preset = runCatching { PermissionPreset.valueOf(preset) }.getOrDefault(PermissionPreset.CUSTOM),
    networkMethod = runCatching { NetworkMethod.valueOf(networkMethod) }.getOrDefault(NetworkMethod.LOCAL_NETWORK),
    allowedProtocol = runCatching { AccessProtocol.valueOf(allowedProtocol) }.getOrDefault(AccessProtocol.BOTH),
    tokenHash = tokenHash,
    tokenSalt = tokenSalt,
    tokenPrefix = tokenPrefix,
    permissions = parseCsv(permissionsCsv).mapNotNull { runCatching { Permission.valueOf(it) }.getOrNull() }.toSet(),
    scope = ScopeRestriction(
        allowedProjects = parseCsv(allowedProjectsCsv).toSet(),
        allowedFolders = parseCsv(allowedFoldersCsv).toSet(),
        allowedCategories = parseCsv(allowedCategoriesCsv).toSet(),
        allowedTags = parseCsv(allowedTagsCsv).toSet(),
        allowedTypes = parseCsv(allowedTypesCsv).mapNotNull { runCatching { KnowledgeType.valueOf(it) }.getOrNull() }.toSet(),
        restrictedAgentId = restrictedAgentId
    ),
    limits = AccessLimits(
        rateLimitPerMinute = rateLimitPerMinute,
        maxTotalRequests = maxTotalRequests,
        maxRetrievalItems = maxRetrievalItems,
        maxWriteBytes = maxWriteBytes,
        allowedCidrs = parseCsv(allowedCidrsCsv),
        requireApprovalForDestructive = requireApprovalForDestructive
    ),
    status = runCatching { ProfileStatus.valueOf(status) }.getOrDefault(ProfileStatus.REVOKED),
    expiresAt = expiresAt,
    createdAt = createdAt,
    lastUsedAt = lastUsedAt,
    lastTool = lastTool,
    readCount = readCount,
    writeCount = writeCount,
    totalRequests = totalRequests
)

fun AccessProfile.toEntity() = AccessProfileEntity(
    id = id,
    agentName = agentName,
    preset = preset.name,
    networkMethod = networkMethod.name,
    allowedProtocol = allowedProtocol.name,
    tokenHash = tokenHash,
    tokenSalt = tokenSalt,
    tokenPrefix = tokenPrefix,
    permissionsCsv = permissions.joinToString(",") { it.name },
    allowedProjectsCsv = scope.allowedProjects.joinToString(","),
    allowedFoldersCsv = scope.allowedFolders.joinToString(","),
    allowedCategoriesCsv = scope.allowedCategories.joinToString(","),
    allowedTagsCsv = scope.allowedTags.joinToString(","),
    allowedTypesCsv = scope.allowedTypes.joinToString(",") { it.name },
    restrictedAgentId = scope.restrictedAgentId,
    rateLimitPerMinute = limits.rateLimitPerMinute,
    maxTotalRequests = limits.maxTotalRequests,
    maxRetrievalItems = limits.maxRetrievalItems,
    maxWriteBytes = limits.maxWriteBytes,
    allowedCidrsCsv = limits.allowedCidrs.joinToString(","),
    requireApprovalForDestructive = limits.requireApprovalForDestructive,
    status = status.name,
    expiresAt = expiresAt,
    createdAt = createdAt,
    lastUsedAt = lastUsedAt,
    lastTool = lastTool,
    readCount = readCount,
    writeCount = writeCount,
    totalRequests = totalRequests
)

fun AgentRegistryEntity.toDomain() = AgentRecord(
    id = id,
    name = name,
    clientType = clientType,
    accessProfileId = accessProfileId,
    status = status,
    capabilities = parseCsv(capabilitiesCsv),
    lastSeenAt = lastSeenAt,
    lastTool = lastTool,
    readOps = readOps,
    writeOps = writeOps
)

fun AgentRecord.toEntity() = AgentRegistryEntity(
    id = id,
    name = name,
    clientType = clientType,
    accessProfileId = accessProfileId,
    status = status,
    capabilitiesCsv = capabilities.joinToString(","),
    lastSeenAt = lastSeenAt,
    lastTool = lastTool,
    readOps = readOps,
    writeOps = writeOps
)

fun AuditLogEntity.toDomain() = AuditLogEntry(
    id = id,
    timestamp = timestamp,
    actor = actor,
    profileId = profileId,
    action = action,
    toolName = toolName,
    resourceId = resourceId,
    clientIp = clientIp,
    outcome = runCatching { AuditOutcome.valueOf(outcome) }.getOrDefault(AuditOutcome.DENIED),
    reason = reason,
    bytesTransferred = bytesTransferred
)

fun AuditLogEntry.toEntity() = AuditLogEntity(
    id = id,
    timestamp = timestamp,
    actor = actor,
    profileId = profileId,
    action = action,
    toolName = toolName,
    resourceId = resourceId,
    clientIp = clientIp,
    outcome = outcome.name,
    reason = reason,
    bytesTransferred = bytesTransferred
)

fun ConflictEntity.toDomain() = ConflictRecord(
    id = id,
    primaryRecordId = primaryRecordId,
    conflictingRecordId = conflictingRecordId,
    reason = reason,
    status = runCatching { ConflictStatus.valueOf(status) }.getOrDefault(ConflictStatus.OPEN),
    detectedAt = detectedAt
)

fun ConflictRecord.toEntity() = ConflictEntity(
    id = id,
    primaryRecordId = primaryRecordId,
    conflictingRecordId = conflictingRecordId,
    reason = reason,
    status = status.name,
    detectedAt = detectedAt
)

fun PluginEntity.toDomain() = PluginDescriptor(
    id = id,
    name = name,
    kind = runCatching { PluginKind.valueOf(kind) }.getOrDefault(PluginKind.BUILTIN),
    version = version,
    enabled = enabled,
    capabilities = parseCsv(capabilitiesCsv),
    sandboxPolicy = sandboxPolicy,
    endpointOrPath = endpointOrPath
)

fun PluginDescriptor.toEntity() = PluginEntity(
    id = id,
    name = name,
    kind = kind.name,
    version = version,
    enabled = enabled,
    capabilitiesCsv = capabilities.joinToString(","),
    sandboxPolicy = sandboxPolicy,
    endpointOrPath = endpointOrPath
)

fun PendingApprovalEntity.toDomain() = PendingApproval(
    id = id,
    profileId = profileId,
    agentName = agentName,
    protocol = protocol,
    action = action,
    targetRecordId = targetRecordId,
    targetRecordTitle = targetRecordTitle,
    reason = reason,
    clientIp = clientIp,
    status = runCatching { ApprovalStatus.valueOf(status) }.getOrDefault(ApprovalStatus.PENDING),
    requestedAt = requestedAt,
    resolvedAt = resolvedAt
)

fun PendingApproval.toEntity() = PendingApprovalEntity(
    id = id,
    profileId = profileId,
    agentName = agentName,
    protocol = protocol,
    action = action,
    targetRecordId = targetRecordId,
    targetRecordTitle = targetRecordTitle,
    reason = reason,
    clientIp = clientIp,
    status = status.name,
    requestedAt = requestedAt,
    resolvedAt = resolvedAt
)

private fun parsePipe(raw: String): List<String> =
    raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }

fun PersonaEntity.toDomain() = AgentPersona(
    id = id,
    name = name,
    role = role,
    personalityTraits = parseCsv(personalityTraitsCsv),
    communicationStyle = communicationStyle,
    coreValues = parsePipe(coreValuesCsv),
    userRelationship = userRelationship,
    systemPromptDirective = systemPromptDirective,
    projectId = projectId,
    isActive = isActive,
    updatedAt = updatedAt
)

fun AgentPersona.toEntity() = PersonaEntity(
    id = id,
    name = name,
    role = role,
    personalityTraitsCsv = personalityTraits.joinToString(","),
    communicationStyle = communicationStyle,
    coreValuesCsv = coreValues.joinToString("\n"),
    userRelationship = userRelationship,
    systemPromptDirective = systemPromptDirective,
    projectId = projectId,
    isActive = isActive,
    updatedAt = updatedAt
)

fun SessionCheckpointEntity.toDomain() = SessionCheckpoint(
    id = id,
    projectId = projectId,
    personaId = personaId,
    llmSource = llmSource,
    sessionTitle = sessionTitle,
    summary = summary,
    activeGoals = parsePipe(activeGoalsPipe),
    openThreads = parsePipe(openThreadsPipe),
    emotionalContext = emotionalContext,
    keyRecordIds = parseCsv(keyRecordIdsCsv),
    createdAt = createdAt
)

fun SessionCheckpoint.toEntity() = SessionCheckpointEntity(
    id = id,
    projectId = projectId,
    personaId = personaId,
    llmSource = llmSource,
    sessionTitle = sessionTitle,
    summary = summary,
    activeGoalsPipe = activeGoals.joinToString("\n"),
    openThreadsPipe = openThreads.joinToString("\n"),
    emotionalContext = emotionalContext,
    keyRecordIdsCsv = keyRecordIds.joinToString(","),
    createdAt = createdAt
)

fun AttachmentEntity.toDomain() = KnowledgeAttachment(
    id = id,
    recordId = recordId,
    projectId = projectId,
    fileName = fileName,
    kind = runCatching { AttachmentKind.valueOf(kind) }.getOrDefault(AttachmentKind.DOCUMENT_FILE),
    mimeType = mimeType,
    originalMimeType = originalMimeType,
    sha256 = sha256,
    originalBytes = originalBytes,
    storedBytes = storedBytes,
    compressionCodec = compressionCodec,
    width = width,
    height = height,
    caption = caption,
    extractedText = extractedText,
    tags = parseCsv(tagsCsv),
    createdAt = createdAt
)

fun KnowledgeAttachment.toEntity() = AttachmentEntity(
    id = id,
    recordId = recordId,
    projectId = projectId,
    fileName = fileName,
    kind = kind.name,
    mimeType = mimeType,
    originalMimeType = originalMimeType,
    sha256 = sha256,
    originalBytes = originalBytes,
    storedBytes = storedBytes,
    compressionCodec = compressionCodec,
    width = width,
    height = height,
    caption = caption,
    extractedText = extractedText,
    tagsCsv = tags.joinToString(","),
    createdAt = createdAt
)

