package com.example.brain.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProjectEntity::class,
        KnowledgeRecordEntity::class,
        KnowledgeFtsEntity::class,
        RecordVersionEntity::class,
        RelationshipEntity::class,
        AccessProfileEntity::class,
        AgentRegistryEntity::class,
        AuditLogEntity::class,
        ConflictEntity::class,
        PluginEntity::class,
        PendingApprovalEntity::class,
        PersonaEntity::class,
        SessionCheckpointEntity::class,
        AttachmentEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class BrainDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun accessProfileDao(): AccessProfileDao
    abstract fun agentDao(): AgentDao
    abstract fun auditDao(): AuditDao
    abstract fun conflictDao(): ConflictDao
    abstract fun pluginDao(): PluginDao
    abstract fun approvalDao(): ApprovalDao
    abstract fun personaDao(): PersonaDao
    abstract fun checkpointDao(): SessionCheckpointDao
    abstract fun attachmentDao(): AttachmentDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE access_profiles ADD COLUMN allowedProtocol TEXT NOT NULL DEFAULT 'BOTH'"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_approvals` (
                        `id` TEXT NOT NULL,
                        `profileId` TEXT NOT NULL,
                        `agentName` TEXT NOT NULL,
                        `protocol` TEXT NOT NULL,
                        `action` TEXT NOT NULL,
                        `targetRecordId` TEXT NOT NULL,
                        `targetRecordTitle` TEXT NOT NULL,
                        `reason` TEXT NOT NULL,
                        `clientIp` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `requestedAt` INTEGER NOT NULL,
                        `resolvedAt` INTEGER,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_approvals_status` ON `pending_approvals` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_approvals_profileId` ON `pending_approvals` (`profileId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_approvals_requestedAt` ON `pending_approvals` (`requestedAt`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `personas` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `personalityTraitsCsv` TEXT NOT NULL,
                        `communicationStyle` TEXT NOT NULL,
                        `coreValuesCsv` TEXT NOT NULL,
                        `userRelationship` TEXT NOT NULL,
                        `systemPromptDirective` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_personas_projectId` ON `personas` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_personas_isActive` ON `personas` (`isActive`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `session_checkpoints` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `personaId` TEXT,
                        `llmSource` TEXT NOT NULL,
                        `sessionTitle` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `activeGoalsPipe` TEXT NOT NULL,
                        `openThreadsPipe` TEXT NOT NULL,
                        `emotionalContext` TEXT NOT NULL,
                        `keyRecordIdsCsv` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_session_checkpoints_projectId` ON `session_checkpoints` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_session_checkpoints_createdAt` ON `session_checkpoints` (`createdAt`)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `attachments` (
                        `id` TEXT NOT NULL,
                        `recordId` TEXT,
                        `projectId` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `originalMimeType` TEXT NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `originalBytes` INTEGER NOT NULL,
                        `storedBytes` INTEGER NOT NULL,
                        `compressionCodec` TEXT NOT NULL,
                        `width` INTEGER,
                        `height` INTEGER,
                        `caption` TEXT NOT NULL,
                        `extractedText` TEXT NOT NULL,
                        `tagsCsv` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_attachments_recordId` ON `attachments` (`recordId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_attachments_projectId` ON `attachments` (`projectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_attachments_sha256` ON `attachments` (`sha256`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_attachments_createdAt` ON `attachments` (`createdAt`)")
            }
        }

        @Volatile
        private var instance: BrainDatabase? = null

        fun getInstance(context: Context): BrainDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BrainDatabase::class.java,
                    "brain_infrastructure.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { instance = it }
            }
        }

        fun createInMemory(context: Context): BrainDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                BrainDatabase::class.java
            )
                .allowMainThreadQueries()
                .build()
        }
    }
}
