package com.example.brain.protocol

import com.example.brain.core.BrainStore
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.BootstrapPacket
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Project
import com.example.brain.core.model.SessionCheckpoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the zero-amnesia "Wake-Up Charter" & Bootstrap Packet that gives any connecting AI
 * (Claude, Gemini, OpenCode, ChatGPT, local models) its persistent Character, User Relationship,
 * Enduring Memories, and Cross-LLM Session Continuity in a single call.
 *
 * Strictly enforces caller scope: never leaks personas, checkpoints, or memories outside
 * the authenticated profile's allowedProjects and ScopeRestriction.
 */
object ContinuityBootstrapBuilder {

    suspend fun buildScopedBootstrap(
        profile: AccessProfile,
        store: BrainStore,
        authEngine: AuthorizationEngine,
        projectId: String? = null,
        topic: String? = null,
        memoryLimit: Int = 12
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

        // Scope-filtered latest cross-LLM session handoff checkpoints
        val checkpoints = store.getSessionCheckpoints(projectId = projectId, limit = 20)
            .filter { cp -> allowedProjects.isEmpty() || cp.projectId in allowedProjects }
            .take(5)

        // Scope-filtered core memories (prioritizing topic relevance or instructions/facts/decisions)
        val safeLimit = memoryLimit.coerceIn(1, profile.limits.maxRetrievalItems.coerceAtLeast(1))
        val coreMemories = if (!topic.isNullOrBlank()) {
            store.hybridSearch(
                query = topic,
                scope = profile.scope,
                projectId = projectId,
                semanticEnabled = true,
                limit = safeLimit
            ).map { it.record }
        } else {
            val permitted = authEngine.filterPermittedRecords(profile, store.getAllRecords())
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
            serverHint = null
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
        serverHint: String? = null
    ): String {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return buildString {
            appendLine("# BRAIN — CONTINUOUS IDENTITY & MEMORY WAKE-UP CHARTER")
            appendLine()
            if (persona != null) {
                appendLine("## 1. WHO YOU ARE (PERSISTENT CHARACTER)")
                appendLine("- **Name:** ${persona.name}")
                if (persona.role.isNotBlank()) appendLine("- **Role:** ${persona.role}")
                if (persona.personalityTraits.isNotEmpty()) {
                    appendLine("- **Personality Traits:** ${persona.personalityTraits.joinToString(", ")}")
                }
                if (persona.communicationStyle.isNotBlank()) {
                    appendLine("- **Communication Style:** ${persona.communicationStyle}")
                }
                if (persona.userRelationship.isNotBlank()) {
                    appendLine("- **Relationship & Shared Context:** ${persona.userRelationship}")
                }
                if (persona.coreValues.isNotEmpty()) {
                    appendLine("- **Core Values & Boundaries:**")
                    persona.coreValues.forEach { appendLine("  - $it") }
                }
                if (persona.systemPromptDirective.isNotBlank()) {
                    appendLine("- **Identity Directive:** ${persona.systemPromptDirective}")
                }
                appendLine()
                appendLine("Embody ${persona.name} naturally from your very first reply. Do NOT act like a fresh, amnesiac assistant—continue our shared journey seamlessly.")
            } else {
                appendLine("## 1. IDENTITY")
                appendLine("No custom persona has been configured yet. Serve as a continuous, context-aware partner grounded in the memories and session handoffs below.")
            }

            appendLine()
            appendLine("## 2. WHERE WE LEFT OFF (CROSS-LLM CONTINUITY)")
            if (checkpoints.isEmpty()) {
                appendLine("- No previous session handoff checkpoints recorded yet. When our session wraps up, save one with `save_handoff` (MCP) or `POST /api/v1/checkpoints` (REST).")
            } else {
                checkpoints.forEachIndexed { index, cp ->
                    val ts = dateFmt.format(Date(cp.createdAt))
                    appendLine("### Checkpoint ${index + 1}: ${cp.sessionTitle} (via ${cp.llmSource} • $ts • project: ${cp.projectId})")
                    appendLine("- **Summary:** ${cp.summary}")
                    if (cp.activeGoals.isNotEmpty()) {
                        appendLine("- **Active Goals:** ${cp.activeGoals.joinToString("; ")}")
                    }
                    if (cp.openThreads.isNotEmpty()) {
                        appendLine("- **Open Threads to Resume:** ${cp.openThreads.joinToString("; ")}")
                    }
                    if (cp.emotionalContext.isNotBlank()) {
                        appendLine("- **Vibe & Collaboration Notes:** ${cp.emotionalContext}")
                    }
                }
            }

            appendLine()
            appendLine("## 3. ENDURING MEMORIES & KNOWLEDGE (${coreMemories.size} LOADED)")
            if (coreMemories.isEmpty()) {
                appendLine("- No memories stored in this scope yet.")
            } else {
                coreMemories.forEach { rec ->
                    val snippet = rec.content.replace("\n", " ").trim().take(260)
                    appendLine("- **[${rec.type.label} | ${rec.epistemicStatus.label}] ${rec.title}** (`${rec.projectId}${rec.folder}`): $snippet")
                }
            }

            if (projects.isNotEmpty()) {
                appendLine()
                appendLine("## 4. ACTIVE WORKSPACES")
                projects.forEach { proj ->
                    appendLine("- `${proj.id}` — ${proj.name}: ${proj.description}")
                }
            }

            appendLine()
            appendLine("## 5. CONTINUITY PROTOCOL (ANTI-AMNESIA CONTRACT)")
            appendLine("1. Remember new facts, preferences, and decisions using `remember` / `record_decision` (MCP) or `POST /api/v1/records` (REST).")
            appendLine("2. Connect related concepts with `[[Record Title]]` WikiLinks so our knowledge graph grows automatically.")
            appendLine("3. Before ending or switching LLMs, ALWAYS call `save_handoff` (MCP) or `POST /api/v1/checkpoints` (REST) with our summary, active goals, and open threads so the next AI picks up without interruption.")
            if (!serverHint.isNullOrBlank()) {
                appendLine()
                appendLine("Live BRAIN Host: $serverHint")
            }
        }.trim()
    }

    fun toRestMap(packet: BootstrapPacket): Map<String, Any?> = mapOf(
        "philosophy" to "Continuous AI character and memory across any LLM without interruption.",
        "persona" to packet.activePersona?.toMap(),
        "latest_checkpoints" to packet.latestCheckpoints.map { it.toMap() },
        "core_memories_count" to packet.coreMemories.size,
        "core_memories" to packet.coreMemories.map { rec ->
            mapOf(
                "id" to rec.id,
                "project_id" to rec.projectId,
                "title" to rec.title,
                "type" to rec.type.name,
                "epistemic_status" to rec.epistemicStatus.name,
                "confidence" to rec.confidence,
                "tags" to rec.tags,
                "content" to rec.content,
                "updated_at" to rec.updatedAt
            )
        },
        "accessible_projects" to packet.accessibleProjects.map {
            mapOf("id" to it.id, "name" to it.name, "description" to it.description)
        },
        "wake_up_prompt" to packet.wakeUpPrompt,
        "handoff_instructions" to "Before ending this session or switching LLMs, call save_handoff (MCP) or POST /api/v1/checkpoints (REST) to preserve continuity."
    )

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
