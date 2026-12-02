package com.example.brain.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY createdAt ASC")
    suspend fun getAll(): List<ProjectEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM knowledge_records ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<KnowledgeRecordEntity>>

    @Query("SELECT * FROM knowledge_records ORDER BY updatedAt DESC")
    suspend fun getAll(): List<KnowledgeRecordEntity>

    @Query("SELECT * FROM knowledge_records WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): KnowledgeRecordEntity?

    @Query("SELECT * FROM knowledge_records WHERE type = :type ORDER BY updatedAt DESC")
    suspend fun getByType(type: String): List<KnowledgeRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecord(record: KnowledgeRecordEntity)

    @Query("DELETE FROM knowledge_records WHERE id = :id")
    suspend fun deleteRecordById(id: String)

    @Query("DELETE FROM knowledge_records")
    suspend fun clearAllRecords()

    // FTS4 operations
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFts(entry: KnowledgeFtsEntity)

    @Query("DELETE FROM knowledge_fts WHERE recordId = :recordId")
    suspend fun deleteFtsForRecord(recordId: String)

    @Query("DELETE FROM knowledge_fts")
    suspend fun clearFts()

    @Query("SELECT recordId FROM knowledge_fts WHERE knowledge_fts MATCH :ftsQuery")
    suspend fun searchFtsRecordIds(ftsQuery: String): List<String>

    // Version history
    @Query("SELECT * FROM record_versions WHERE recordId = :recordId ORDER BY version DESC")
    fun observeVersions(recordId: String): Flow<List<RecordVersionEntity>>

    @Query("SELECT * FROM record_versions WHERE recordId = :recordId ORDER BY version DESC")
    suspend fun getVersions(recordId: String): List<RecordVersionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVersion(version: RecordVersionEntity)

    @Query("SELECT * FROM record_versions ORDER BY createdAt DESC")
    suspend fun getAllVersions(): List<RecordVersionEntity>

    // Relationships
    @Query("SELECT * FROM relationships ORDER BY createdAt DESC")
    fun observeRelationships(): Flow<List<RelationshipEntity>>

    @Query("SELECT * FROM relationships ORDER BY createdAt DESC")
    suspend fun getAllRelationships(): List<RelationshipEntity>

    @Query("SELECT * FROM relationships WHERE sourceId = :recordId OR targetId = :recordId")
    suspend fun getRelationshipsFor(recordId: String): List<RelationshipEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRelationship(relationship: RelationshipEntity)

    @Query("DELETE FROM relationships WHERE id = :id")
    suspend fun deleteRelationship(id: String)

    @Query("DELETE FROM relationships")
    suspend fun clearRelationships()
}

@Dao
interface AccessProfileDao {
    @Query("SELECT * FROM access_profiles ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<AccessProfileEntity>>

    @Query("SELECT * FROM access_profiles ORDER BY createdAt DESC")
    suspend fun getAll(): List<AccessProfileEntity>

    @Query("SELECT * FROM access_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AccessProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: AccessProfileEntity)

    @Query("UPDATE access_profiles SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query(
        """
        UPDATE access_profiles
        SET lastUsedAt = :timestamp,
            lastTool = :toolName,
            readCount = readCount + :readDelta,
            writeCount = writeCount + :writeDelta,
            totalRequests = totalRequests + 1
        WHERE id = :id
        """
    )
    suspend fun recordUsage(
        id: String,
        timestamp: Long,
        toolName: String?,
        readDelta: Long,
        writeDelta: Long
    )

    @Query("DELETE FROM access_profiles WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface AgentDao {
    @Query("SELECT * FROM agent_registry ORDER BY lastSeenAt DESC")
    fun observeAll(): Flow<List<AgentRegistryEntity>>

    @Query("SELECT * FROM agent_registry ORDER BY lastSeenAt DESC")
    suspend fun getAll(): List<AgentRegistryEntity>

    @Query("SELECT * FROM agent_registry WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AgentRegistryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(agent: AgentRegistryEntity)
}

@Dao
interface AuditDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT 500")
    fun observeRecent(): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 200): List<AuditLogEntity>

    @Query("SELECT * FROM audit_logs WHERE profileId = :profileId ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getForProfile(profileId: String, limit: Int = 100): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: AuditLogEntity)

    @Query("DELETE FROM audit_logs")
    suspend fun clearAll()
}

@Dao
interface ConflictDao {
    @Query("SELECT * FROM conflicts ORDER BY detectedAt DESC")
    fun observeAll(): Flow<List<ConflictEntity>>

    @Query("SELECT * FROM conflicts WHERE status = 'OPEN' ORDER BY detectedAt DESC")
    suspend fun getOpen(): List<ConflictEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(conflict: ConflictEntity)

    @Query("UPDATE conflicts SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)
}

@Dao
interface PluginDao {
    @Query("SELECT * FROM plugins ORDER BY kind ASC, name ASC")
    fun observeAll(): Flow<List<PluginEntity>>

    @Query("SELECT * FROM plugins")
    suspend fun getAll(): List<PluginEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(plugin: PluginEntity)

    @Query("UPDATE plugins SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)
}

@Dao
interface ApprovalDao {
    @Query("SELECT * FROM pending_approvals ORDER BY requestedAt DESC")
    fun observeAll(): Flow<List<PendingApprovalEntity>>

    @Query("SELECT * FROM pending_approvals WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PendingApprovalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(approval: PendingApprovalEntity)

    @Query("UPDATE pending_approvals SET status = :status, resolvedAt = :resolvedAt WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, resolvedAt: Long)
}

@Dao
interface PersonaDao {
    @Query("SELECT * FROM personas ORDER BY isActive DESC, updatedAt DESC")
    fun observeAll(): Flow<List<PersonaEntity>>

    @Query("SELECT * FROM personas ORDER BY isActive DESC, updatedAt DESC")
    suspend fun getAll(): List<PersonaEntity>

    @Query("SELECT * FROM personas WHERE isActive = 1 ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getActive(): PersonaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(persona: PersonaEntity)

    @Query("UPDATE personas SET isActive = 0")
    suspend fun clearAllActive()

    @Query("UPDATE personas SET isActive = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun markActive(id: String, updatedAt: Long)

    @Query("DELETE FROM personas WHERE id = :id")
    suspend fun deleteById(id: String): Int
}

@Dao
interface SessionCheckpointDao {
    @Query("SELECT * FROM session_checkpoints ORDER BY createdAt DESC LIMIT 100")
    fun observeRecent(): Flow<List<SessionCheckpointEntity>>

    @Query("SELECT * FROM session_checkpoints ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<SessionCheckpointEntity>

    @Query("SELECT * FROM session_checkpoints WHERE projectId = :projectId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getByProject(projectId: String, limit: Int): List<SessionCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(checkpoint: SessionCheckpointEntity)

    @Query("DELETE FROM session_checkpoints WHERE id = :id")
    suspend fun deleteById(id: String): Int
}

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachments ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE recordId = :recordId ORDER BY createdAt DESC")
    fun observeForRecord(recordId: String): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments ORDER BY createdAt DESC")
    suspend fun getAll(): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AttachmentEntity?

    @Query("SELECT * FROM attachments WHERE recordId = :recordId ORDER BY createdAt DESC")
    suspend fun getForRecord(recordId: String): List<AttachmentEntity>

    @Query("SELECT COUNT(*) FROM attachments WHERE sha256 = :sha256")
    suspend fun countBySha256(sha256: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(attachment: AttachmentEntity)

    @Query("DELETE FROM attachments WHERE id = :id")
    suspend fun deleteById(id: String): Int
}


