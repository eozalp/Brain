package com.example.brain.protocol

import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.model.AccessProfile

object McpToolRegistry {
    const val MCP_PROTOCOL_VERSION = "2025-03-26"

    data class ToolDefinition(
        val name: String,
        val description: String,
        val properties: Map<String, Map<String, Any>>,
        val required: List<String> = emptyList()
    ) {
        fun toMcpMap(): Map<String, Any> = mapOf(
            "name" to name,
            "description" to description,
            "inputSchema" to mapOf(
                "type" to "object",
                "properties" to properties,
                "required" to required
            )
        )
    }

    val allTools: List<ToolDefinition> = listOf(
        // Memory
        ToolDefinition(
            name = "remember",
            description = "Store an atomic memory with provenance, epistemic status, and confidence.",
            properties = mapOf(
                "title" to mapOf("type" to "string", "description" to "Short memory title"),
                "content" to mapOf("type" to "string", "description" to "Memory content in Markdown or plain text"),
                "project_id" to mapOf("type" to "string", "description" to "Target project ID (default: default)"),
                "folder" to mapOf("type" to "string", "description" to "Folder path"),
                "category" to mapOf("type" to "string", "description" to "Category label"),
                "epistemic_status" to mapOf("type" to "string", "description" to "VERIFIED_FACT | HYPOTHESIS | OPINION | INSTRUCTION"),
                "confidence" to mapOf("type" to "number", "description" to "Confidence score 0.0 to 1.0"),
                "source" to mapOf("type" to "string", "description" to "Origin source URL or citation"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"))
            ),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "recall",
            description = "Recall a specific memory by ID or retrieve recent scoped memories.",
            properties = mapOf(
                "id" to mapOf("type" to "string", "description" to "Optional memory record ID"),
                "project_id" to mapOf("type" to "string", "description" to "Optional project filter"),
                "limit" to mapOf("type" to "integer", "description" to "Max items to return")
            )
        ),
        ToolDefinition(
            name = "search_memory",
            description = "Hybrid FTS4 + semantic + graph search across atomic memories within caller scope.",
            properties = mapOf(
                "query" to mapOf("type" to "string", "description" to "Search query"),
                "project_id" to mapOf("type" to "string", "description" to "Optional project filter"),
                "limit" to mapOf("type" to "integer", "description" to "Maximum results")
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "update_memory",
            description = "Update an existing memory while preserving immutable version history and checking conflicts.",
            properties = mapOf(
                "id" to mapOf("type" to "string", "description" to "Memory record ID"),
                "title" to mapOf("type" to "string"),
                "content" to mapOf("type" to "string"),
                "epistemic_status" to mapOf("type" to "string"),
                "confidence" to mapOf("type" to "number"),
                "change_summary" to mapOf("type" to "string")
            ),
            required = listOf("id", "content")
        ),
        ToolDefinition(
            name = "delete_memory",
            description = "Delete a memory record (requires DELETE_MEMORIES and destructive approval policy).",
            properties = mapOf(
                "id" to mapOf("type" to "string", "description" to "Memory record ID to delete")
            ),
            required = listOf("id")
        ),

        // Knowledge
        ToolDefinition(
            name = "create_document",
            description = "Create a structured Markdown document with metadata and provenance.",
            properties = mapOf(
                "title" to mapOf("type" to "string"),
                "content" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string"),
                "folder" to mapOf("type" to "string"),
                "category" to mapOf("type" to "string"),
                "epistemic_status" to mapOf("type" to "string"),
                "source" to mapOf("type" to "string"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"))
            ),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "search_documents",
            description = "Search Markdown documents using hybrid lexical, semantic, and graph ranking.",
            properties = mapOf(
                "query" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string"),
                "limit" to mapOf("type" to "integer")
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "update_document",
            description = "Update an existing Markdown document while appending a new version snapshot.",
            properties = mapOf(
                "id" to mapOf("type" to "string"),
                "title" to mapOf("type" to "string"),
                "content" to mapOf("type" to "string"),
                "change_summary" to mapOf("type" to "string")
            ),
            required = listOf("id", "content")
        ),
        ToolDefinition(
            name = "link_entities",
            description = "Create a typed directed relationship between two knowledge records or entities.",
            properties = mapOf(
                "source_id" to mapOf("type" to "string"),
                "target_id" to mapOf("type" to "string"),
                "relation_type" to mapOf("type" to "string"),
                "weight" to mapOf("type" to "number"),
                "metadata" to mapOf("type" to "string")
            ),
            required = listOf("source_id", "target_id", "relation_type")
        ),
        ToolDefinition(
            name = "get_relationships",
            description = "Inspect directed entity relationships accessible within caller scope.",
            properties = mapOf(
                "record_id" to mapOf("type" to "string", "description" to "Optional source/target record ID")
            )
        ),
        ToolDefinition(
            name = "extract_memories",
            description = "Extract structured atomic memories, decisions, and instructions from an existing document and link them via 'extracted_from'.",
            properties = mapOf(
                "record_id" to mapOf("type" to "string", "description" to "Source document/record ID to extract atomic memories from")
            ),
            required = listOf("record_id")
        ),

        // Agents
        ToolDefinition(
            name = "register_agent",
            description = "Register or refresh the calling AI agent's identity and client capabilities.",
            properties = mapOf(
                "client_type" to mapOf("type" to "string", "description" to "e.g. OpenCode, Claude, Gemini"),
                "capabilities" to mapOf("type" to "array", "items" to mapOf("type" to "string"))
            )
        ),
        ToolDefinition(
            name = "record_observation",
            description = "Record a timestamped agent observation linked to a project.",
            properties = mapOf(
                "title" to mapOf("type" to "string"),
                "content" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string"),
                "confidence" to mapOf("type" to "number"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"))
            ),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "record_decision",
            description = "Record an architectural or operational decision with rationale.",
            properties = mapOf(
                "title" to mapOf("type" to "string"),
                "content" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"))
            ),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "retrieve_agent_context",
            description = "Retrieve ranked, scope-filtered context tailored for an active agent task.",
            properties = mapOf(
                "query" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string"),
                "limit" to mapOf("type" to "integer")
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "get_agent_history",
            description = "Retrieve audit and activity history for the authenticated agent profile.",
            properties = mapOf(
                "limit" to mapOf("type" to "integer")
            )
        ),

        // Administration
        ToolDefinition(
            name = "system_health",
            description = "Inspect BRAIN server runtime health, storage counts, and open conflicts.",
            properties = emptyMap()
        ),
        ToolDefinition(
            name = "consolidate_memory",
            description = "Run local offline consolidation across scoped knowledge records.",
            properties = mapOf(
                "project_id" to mapOf("type" to "string")
            )
        ),
        ToolDefinition(
            name = "detect_conflicts",
            description = "Scan scoped knowledge records for factual contradictions without overwriting.",
            properties = emptyMap()
        ),
        ToolDefinition(
            name = "export_knowledge",
            description = "Export permitted knowledge records as Markdown frontmatter bundles.",
            properties = mapOf(
                "project_id" to mapOf("type" to "string")
            )
        ),
        ToolDefinition(
            name = "backup",
            description = "Generate a SHA-256 checksummed JSON backup scoped to the caller profile.",
            properties = emptyMap()
        ),

        // Portable AI Character & Cross-LLM Continuity ("Zero Amnesia")
        ToolDefinition(
            name = "wake_up",
            description = "FIRST-CONTACT HYDRATION: Restore your persistent AI character/persona, user relationship, enduring memories, and latest cross-LLM session handoff in a single call.",
            properties = mapOf(
                "project_id" to mapOf("type" to "string", "description" to "Optional project ID to focus hydration on"),
                "topic" to mapOf("type" to "string", "description" to "Optional current topic to prioritize relevant memories"),
                "limit" to mapOf("type" to "integer", "description" to "Maximum core memories to include (default 12)")
            )
        ),
        ToolDefinition(
            name = "save_handoff",
            description = "Save a persistent cross-LLM session handoff checkpoint so the user can switch to any other AI model without losing context, goals, or momentum.",
            properties = mapOf(
                "session_title" to mapOf("type" to "string", "description" to "Short title of this session"),
                "summary" to mapOf("type" to "string", "description" to "Concise summary of what was accomplished and decided"),
                "llm_source" to mapOf("type" to "string", "description" to "Current LLM/client name (e.g., Claude, Gemini, OpenCode, ChatGPT)"),
                "project_id" to mapOf("type" to "string", "description" to "Project ID (default: caller's first allowed project)"),
                "active_goals" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Current active goals"),
                "open_threads" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Unfinished questions or next steps to resume"),
                "emotional_context" to mapOf("type" to "string", "description" to "Collaboration tone, preferences, or shared vibe learned this session"),
                "key_record_ids" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Optional important knowledge record IDs to pin")
            ),
            required = listOf("session_title", "summary")
        ),
        ToolDefinition(
            name = "get_persona",
            description = "Retrieve the active portable AI character/persona definition within caller scope.",
            properties = mapOf(
                "project_id" to mapOf("type" to "string", "description" to "Optional project filter")
            )
        ),
        ToolDefinition(
            name = "update_persona",
            description = "Update or evolve the active AI character/persona profile within caller scope.",
            properties = mapOf(
                "name" to mapOf("type" to "string", "description" to "Character/companion name"),
                "role" to mapOf("type" to "string", "description" to "Role or identity"),
                "personality_traits" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
                "communication_style" to mapOf("type" to "string"),
                "core_values" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
                "user_relationship" to mapOf("type" to "string"),
                "system_prompt_directive" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string")
            ),
            required = listOf("name")
        )
    )

    data class PromptArgument(
        val name: String,
        val description: String,
        val required: Boolean = false
    )

    data class PromptDefinition(
        val name: String,
        val description: String,
        val arguments: List<PromptArgument> = emptyList()
    ) {
        fun toMcpMap(): Map<String, Any> = mapOf(
            "name" to name,
            "description" to description,
            "arguments" to arguments.map {
                mapOf(
                    "name" to it.name,
                    "description" to it.description,
                    "required" to it.required
                )
            }
        )
    }

    val allPrompts: List<PromptDefinition> = listOf(
        PromptDefinition(
            name = "wake_up_as_companion",
            description = "Instant zero-amnesia hydration prompt: restores your persistent AI character/persona, user relationship, latest cross-LLM handoff checkpoint, and enduring memories.",
            arguments = listOf(
                PromptArgument("project_id", "Optional project ID to focus continuity on", required = false),
                PromptArgument("topic", "Optional current topic to pull top relevant memories", required = false)
            )
        ),
        PromptDefinition(
            name = "onboard_to_brain",
            description = "Caller-scoped first-contact orientation prompt listing permitted projects, workflows, and epistemic conventions.",
            arguments = listOf(
                PromptArgument("project_id", "Optional target project ID to focus orientation on", required = false)
            )
        ),
        PromptDefinition(
            name = "capture_architecture_decision",
            description = "Structured template guiding an AI agent to record a verifiable Architecture Decision Record (ADR) with [[WikiLinks]] and provenance.",
            arguments = listOf(
                PromptArgument("topic", "Architecture decision topic", required = true),
                PromptArgument("project_id", "Target project ID", required = false)
            )
        ),
        PromptDefinition(
            name = "audit_project_conflicts",
            description = "Review open factual contradictions and duplicate knowledge candidates within caller scope.",
            arguments = listOf(
                PromptArgument("project_id", "Optional project ID to audit", required = false)
            )
        )
    )

    fun promptsListMaps(): List<Map<String, Any>> = allPrompts.map { it.toMcpMap() }

    /**
     * Filters advertised tools for UX clarity only. Server-side tools/call enforcement always
     * checks AuthorizationEngine independently because hiding a tool is NEVER security.
     */
    fun toolsVisibleFor(profile: AccessProfile): List<Map<String, Any>> {
        return allTools.filter { tool ->
            val req = AuthorizationEngine.TOOL_REQUIRED_PERMISSIONS[tool.name] ?: return@filter false
            req.all { it in profile.permissions }
        }.map { it.toMcpMap() }
    }
}
