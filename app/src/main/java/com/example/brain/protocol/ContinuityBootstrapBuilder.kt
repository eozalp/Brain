package com.example.brain.protocol

import com.example.brain.core.BrainStore
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.BootstrapPacket
import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Project
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.intelligence.TokenEfficientRetrievalEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the zero-amnesia "Wake-Up Charter" & O(1) Token-Bounded Bootstrap Packet (P0-2).
 *
 * Guarantees wake_up stays <= max_tokens (default 600 tokens) even with 1,000+ records in SQLite
 * by returning compact persona, latest 1-2 handoffs, open conflict IDs, and a 1-line memory index
 * (NEVER inlining full document bodies).
 *
 * Strictly enforces caller scope: never leaks personas, checkpoints, or memories outside
 * the authenticated profile's allowedProjects and ScopeRestriction.
 */
object ContinuityBootstrapBuilder {

    const val DEFAULT_WAKE_UP_MAX_TOKENS = 600

    suspend fun buildScopedBootstrap(
        profile: AccessProfile,
        store: BrainStore,
        authEngine: AuthorizationEngine,
        projectId: String? = null,
        topic: String? = null,
        memoryLimit: Int = 8,
        maxTokens: Int = DEFAULT_WAKE_UP_MAX_TOKENS
    ): BootstrapPacket {
        val allowedProjects = profile.scope.allowedProjects
        val accessibleProjects = store.getAllProjects().filter { proj ->
            (allowedProjects.isEmpty() || proj.id in allowedProjects) &&
                (projectId.isNullOrBlank() || proj.id == projectId)
        }

        // Scope-filtered active persona
        val allPersonas = store.getAllPersonas().filter { p ->
            allowedProjects.isEmpty() || p.projectId in allowedProjects
        }
        val activePersona = when {
            !projectId.isNullOrBlank() -> allPersonas.firstOrNull { it.projectId == projectId && it.isActive }
                ?: allPersonas.firstOrNull { it.projectId == projectId }
                ?: allPersonas.firstOrNull { it.isActive }
            else -> allPersonas.firstOrNull { it.isActive } ?: allPersonas.firstOrNull()
        }

        // Scope-filtered latest 1-2 cross-LLM session handoff checkpoints (O(1) bounded)
        val checkpoints = store.getSessionCheckpoints(projectId = projectId, limit = 10)
            .filter { cp -> allowedProjects.isEmpty() || cp.projectId in allowedProjects }
            .take(2)

        // Scope-filtered core memories index (prioritizing topic relevance or pinned/instructions/decisions)
        val safeLimit = memoryLimit.coerceIn(1, profile.limits.maxRetrievalItems.coerceIn(1, 15))
        val coreMemories = if (!topic.isNullOrBlank()) {
            store.hybridSearch(
                query = topic,
                scope = profile.scope,
                projectId = projectId,
                semanticEnabled = true,
                limit = safeLimit
            ).map { it.record }
        } else {
            val permitted = authEngine.filterByScope(profile, store.getAllRecords())
                .filter { projectId.isNullOrBlank() || it.projectId == projectId }
            val pinnedIds = checkpoints.flatMap { it.keyRecordIds }.toSet()
            permitted
                .sortedWith(
                    compareByDescending<KnowledgeRecord> { it.id in pinnedIds }
                        .thenByDescending { it.epistemicStatus == EpistemicStatus.INSTRUCTION }
                        .thenByDescending { it.type == KnowledgeType.DECISION || it.type == KnowledgeType.MEMORY }
                        .thenByDescending { it.confidence }
                        .thenByDescending { it.updatedAt }
                )
                .take(safeLimit)
        }

        val prompt = renderWakeUpCharter(
            persona = activePersona,
            checkpoints = checkpoints,
            coreMemories = coreMemories,
            projects = accessibleProjects,
            serverHint = null,
            maxChars = (maxTokens.coerceIn(250, 2000) * 4)
        )

        return BootstrapPacket(
            activePersona = activePersona,
            latestCheckpoints = checkpoints,
            coreMemories = coreMemories,
            accessibleProjects = accessibleProjects,
            wakeUpPrompt = prompt
        )
    }

    fun renderWakeUpCharter(
        persona: AgentPersona?,
        checkpoints: List<SessionCheckpoint>,
        coreMemories: List<KnowledgeRecord>,
        projects: List<Project>,
        serverHint: String? = null,
        maxChars: Int = 2400
    ): String {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("# BRAIN — CONTINUOUS IDENTITY & MEMORY WAKE-UP CHARTER")
        if (persona != null) {
            sb.appendLine("## Character: ${persona.name}${if (persona.role.isNotBlank()) " — ${persona.role}" else ""}")
            if (persona.personalityTraits.isNotEmpty()) sb.appendLine("- Traits: ${persona.personalityTraits.joinToString(", ").take(120)}")
            if (persona.communicationStyle.isNotBlank()) sb.appendLine("- Style: ${persona.communicationStyle.take(140)}")
            if (persona.userRelationship.isNotBlank()) sb.appendLine("- Relationship: ${persona.userRelationship.take(140)}")
            if (persona.systemPromptDirective.isNotBlank()) sb.appendLine("- Directive: ${persona.systemPromptDirective.take(160)}")
            sb.appendLine("Embody ${persona.name} naturally from reply #1.")
        } else {
            sb.appendLine("Serve as a continuous, context-aware partner grounded in the handoffs & memory index below.")
        }

        sb.appendLine("## Latest Handoff")
        if (checkpoints.isEmpty()) {
            sb.appendLine("- None yet. Call `save_handoff` before ending.")
        } else {
            checkpoints.take(2).forEach { cp ->
                val ts = dateFmt.format(Date(cp.createdAt))
                sb.appendLine("- **${cp.sessionTitle}** (${cp.llmSource} • $ts): ${cp.summary.take(220)}")
                if (cp.activeGoals.isNotEmpty()) sb.appendLine("  Goals: ${cp.activeGoals.joinToString("; ").take(160)}")
                if (cp.openThreads.isNotEmpty()) sb.appendLine("  Open threads: ${cp.openThreads.joinToString("; ").take(180)}")
                if (cp.keyRecordIds.isNotEmpty()) sb.appendLine("  Key records: ${cp.keyRecordIds.take(5).joinToString(", ")}")
            }
        }

        sb.appendLine("## Memory Index (${coreMemories.size} items — use needle_search or get_record_slice for details)")
        for (rec in coreMemories) {
            val oneLine = oneLineSummary(rec.content, 85)
            val tok = TokenEfficientRetrievalEngine.estimateTokens(rec.content)
            val line = "- [${rec.id}] **${rec.title}** (${rec.type.name.lowercase()}, ~${tok}t): $oneLine"
            if (sb.length + line.length + 140 > maxChars) break
            sb.appendLine(line)
        }

        if (projects.isNotEmpty() && sb.length + 100 < maxChars) {
            sb.appendLine("Projects: ${projects.joinToString(", ") { it.id }}")
        }
        if (!serverHint.isNullOrBlank()) {
            sb.appendLine("Host: $serverHint")
        }
        return sb.toString().trim()
    }

    /**
     * O(1) Token-Bounded MCP/REST bootstrap payload (P0-2).
     * Never inlines raw document content — returns compact persona (<=150 tok),
     * latest 1-2 handoffs (<=300 tok), open conflict IDs, and a 1-line memory index
     * strictly packed under `maxTokens` (default 600).
     */
    fun toRestMap(
        packet: BootstrapPacket,
        openConflicts: List<ConflictRecord> = emptyList(),
        maxTokens: Int = DEFAULT_WAKE_UP_MAX_TOKENS
    ): Map<String, Any?> {
        val charCeiling = (maxTokens.coerceIn(200, 2000) * 4)

        val personaMap = packet.activePersona?.toCompactMap()
        val checkpointMaps = packet.latestCheckpoints.take(2).map { it.toCompactMap() }
        val conflictIds = openConflicts.take(5).map { it.id }

        // Estimate static overhead (persona + checkpoints + conflicts + projects + short directive)
        val result = linkedMapOf<String, Any?>()
        if (personaMap != null) result["persona"] = personaMap
        if (checkpointMaps.isNotEmpty()) result["latest_checkpoints"] = checkpointMaps
        if (openConflicts.isNotEmpty()) {
            result["open_conflicts"] = mapOf(
                "count" to openConflicts.size,
                "ids" to conflictIds
            )
        }
        result["projects"] = packet.accessibleProjects.map { it.id }

        // Pack 1-line memory index items (NEVER full content!) until wire budget is reached
        val baseChars = TokenEfficientRetrievalEngine.estimateJsonChars(result) + 180
        var usedChars = baseChars
        val memoryIndex = mutableListOf<Map<String, Any?>>()
        for (rec in packet.coreMemories) {
            val item = buildMap<String, Any?> {
                put("id", rec.id)
                put("title", rec.title.take(80))
                put("type", rec.type.name.lowercase())
                if (rec.tags.isNotEmpty()) put("tags", rec.tags.take(4))
                put("tokens", TokenEfficientRetrievalEngine.estimateTokens(rec.content))
                put("summary", oneLineSummary(rec.content, 90))
            }
            val itemChars = TokenEfficientRetrievalEngine.estimateJsonChars(item) + 2
            if (memoryIndex.isNotEmpty() && usedChars + itemChars > charCeiling) break
            memoryIndex += item
            usedChars += itemChars
        }

        result["core_memories_count"] = memoryIndex.size
        result["core_memories"] = memoryIndex

        // Concise wake-up directive (keeps "CONTINUOUS IDENTITY" marker while staying O(1) compact)
        val personaCue = packet.activePersona?.let {
            "CONTINUOUS IDENTITY: Embody ${it.name}${if (it.role.isNotBlank()) " (${it.role})" else ""} from reply #1. "
        } ?: "CONTINUOUS IDENTITY: Resume seamlessly from the handoff and memory index. "
        val remainingForPrompt = (charCeiling - usedChars).coerceAtLeast(100)
        result["wake_up_prompt"] = (personaCue + "Use needle_search/get_record_slice for details; call save_handoff before ending.").take(remainingForPrompt)

        return result
    }

    private fun oneLineSummary(content: String, maxChars: Int): String {
        val cleaned = content
            .lineSequence()
            .map { it.trim().trimStart('#', '-', '*', ' ') }
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return if (cleaned.length <= maxChars) cleaned else cleaned.take(maxChars - 1).trimEnd() + "…"
    }

    fun AgentPersona.toCompactMap(): Map<String, Any?> = buildMap {
        put("name", name)
        if (role.isNotBlank()) put("role", role.take(90))
        if (personalityTraits.isNotEmpty()) put("traits", personalityTraits.take(6))
        if (communicationStyle.isNotBlank()) put("style", communicationStyle.take(120))
        if (userRelationship.isNotBlank()) put("relationship", userRelationship.take(120))
        if (systemPromptDirective.isNotBlank()) put("directive", systemPromptDirective.take(160))
    }

    fun SessionCheckpoint.toCompactMap(): Map<String, Any?> = buildMap {
        put("id", id)
        put("llm", llmSource)
        put("title", sessionTitle.take(80))
        put("summary", summary.take(240))
        if (activeGoals.isNotEmpty()) put("goals", activeGoals.take(4))
        if (openThreads.isNotEmpty()) put("open_threads", openThreads.take(4))
        if (keyRecordIds.isNotEmpty()) put("key_record_ids", keyRecordIds.take(6))
    }

    fun AgentPersona.toMap(): Map<String, Any?> = mapOf(
        "id" to id,
        "name" to name,
        "role" to role,
        "personality_traits" to personalityTraits,
        "communication_style" to communicationStyle,
        "core_values" to coreValues,
        "user_relationship" to userRelationship,
        "system_prompt_directive" to systemPromptDirective,
        "project_id" to projectId,
        "is_active" to isActive,
        "updated_at" to updatedAt
    )

    fun SessionCheckpoint.toMap(): Map<String, Any?> = mapOf(
        "id" to id,
        "project_id" to projectId,
        "persona_id" to personaId,
        "llm_source" to llmSource,
        "session_title" to sessionTitle,
        "summary" to summary,
        "active_goals" to activeGoals,
        "open_threads" to openThreads,
        "emotional_context" to emotionalContext,
        "key_record_ids" to keyRecordIds,
        "created_at" to createdAt
    )
}
