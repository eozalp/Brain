package com.example.brain.protocol

import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.PermissionPreset

object McpToolRegistry {
    const val MCP_PROTOCOL_VERSION = "2025-03-26"

    /**
     * P0-1: Core high-signal tool profile (~10-11 tools, <1,000 tokens total) advertised by default
     * to chat/coding LLMs so `tools/list` never burns ~4,300+ tokens on every single turn.
     * Legacy/admin tools remain callable via `tools/call` (enforced by AuthorizationEngine) and
     * are advertised for FULL_ADMIN profiles or when `tools/list` passes `profile="full"`.
     */
    val CORE_TOOL_NAMES: Set<String> = setOf(
        "wake_up",
        "save_handoff",
        "needle_search",
        "get_record_slice",
        "batch_get_records",
        "remember",
        "update_memory",
        "delete_memory",
        "link_entities",
        "detect_conflicts",
        "resolve_conflict"
    )

    data class ToolDefinition(
        val name: String,
        val description: String,
        val properties: Map<String, Map<String, Any>>,
        val required: List<String> = emptyList(),
        val isCore: Boolean = name in CORE_TOOL_NAMES
    ) {
        fun toMcpMap(): Map<String, Any> = buildMap {
            put("name", name)
            put("description", description)
            val schema = buildMap<String, Any> {
                put("type", "object")
                put("properties", properties)
                if (required.isNotEmpty()) put("required", required)
            }
            put("inputSchema", schema)
        }
    }

    private fun strProp(desc: String? = null): Map<String, Any> =
        if (desc == null) mapOf("type" to "string") else mapOf("type" to "string", "description" to desc)

    private fun intProp(desc: String? = null): Map<String, Any> =
        if (desc == null) mapOf("type" to "integer") else mapOf("type" to "integer", "description" to desc)

    private fun numProp(desc: String? = null): Map<String, Any> =
        if (desc == null) mapOf("type" to "number") else mapOf("type" to "number", "description" to desc)

    private fun boolProp(desc: String? = null): Map<String, Any> =
        if (desc == null) mapOf("type" to "boolean") else mapOf("type" to "boolean", "description" to desc)

    private fun strArrProp(desc: String? = null): Map<String, Any> = buildMap {
        put("type", "array")
        put("items", mapOf("type" to "string"))
        if (desc != null) put("description", desc)
    }

    val allTools: List<ToolDefinition> = listOf(
        // === CORE MEMORY & CONTINUITY PROFILE (11 lean tools, <=300 chars each) ===
        ToolDefinition(
            name = "wake_up",
            description = "Load persona, latest handoff, conflicts & compact memory index (O(1) token-capped).",
            properties = mapOf(
                "project_id" to strProp(),
                "topic" to strProp("Prioritize matching memories"),
                "limit" to intProp("Max index items (default 8)"),
                "max_tokens" to intProp("Token cap (default 600)")
            )
        ),
        ToolDefinition(
            name = "save_handoff",
            description = "Save cross-LLM session checkpoint; auto-attaches recently edited record IDs.",
            properties = mapOf(
                "session_title" to strProp(),
                "summary" to strProp(),
                "llm_source" to strProp(),
                "project_id" to strProp(),
                "active_goals" to strArrProp(),
                "open_threads" to strArrProp(),
                "key_record_ids" to strArrProp()
            ),
            required = listOf("session_title", "summary")
        ),
        ToolDefinition(
            name = "needle_search",
            description = "Token-budgeted search across all record types. Returns atomic excerpts under max_tokens.",
            properties = mapOf(
                "query" to strProp(),
                "detail" to strProp("index|snippet|outline|full"),
                "max_tokens" to intProp("Wire token cap (default 600)"),
                "limit" to intProp("Max hits (default 10)"),
                "project_id" to strProp(),
                "type" to strProp("MEMORY|DOCUMENT|DECISION|OBSERVATION"),
                "tags" to strArrProp(),
                "min_score" to numProp("Min relevance 0-1 (default 0.22)"),
                "include_links" to boolProp("Attach 1-hop graph neighbors"),
                "include_stats" to boolProp("Include token budget telemetry"),
                "compact" to boolProp("Short wire keys"),
                "format" to strProp("json|compact_md")
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "get_record_slice",
            description = "Read only a record's outline, one Markdown section, or a line range.",
            properties = mapOf(
                "id" to strProp(),
                "mode" to strProp("outline|section|lines|full"),
                "heading" to strProp(),
                "section_index" to intProp(),
                "line_start" to intProp(),
                "line_end" to intProp(),
                "max_tokens" to intProp()
            ),
            required = listOf("id")
        ),
        ToolDefinition(
            name = "batch_get_records",
            description = "Fetch multiple record IDs in one call under a max_tokens cap.",
            properties = mapOf(
                "ids" to strArrProp(),
                "detail" to strProp("index|snippet|outline|full"),
                "query" to strProp(),
                "max_tokens" to intProp(),
                "compact" to boolProp()
            ),
            required = listOf("ids")
        ),
        ToolDefinition(
            name = "remember",
            description = "Store a memory, document, observation, or decision. Pass supersedes_id to demote stale facts.",
            properties = mapOf(
                "title" to strProp(),
                "content" to strProp(),
                "type" to strProp("memory|document|observation|decision"),
                "project_id" to strProp(),
                "folder" to strProp(),
                "epistemic_status" to strProp("VERIFIED_FACT|HYPOTHESIS|OPINION|INSTRUCTION"),
                "confidence" to numProp(),
                "tags" to strArrProp(),
                "supersedes_id" to strProp("ID of stale record superseded by this one")
            ),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "update_memory",
            description = "Update an existing record (appends immutable version & checks conflicts).",
            properties = mapOf(
                "id" to strProp(),
                "title" to strProp(),
                "content" to strProp(),
                "epistemic_status" to strProp(),
                "confidence" to numProp(),
                "change_summary" to strProp()
            ),
            required = listOf("id", "content")
        ),
        ToolDefinition(
            name = "delete_memory",
            description = "Delete a record (requires DELETE_MEMORIES; may queue operator approval).",
            properties = mapOf("id" to strProp()),
            required = listOf("id")
        ),
        ToolDefinition(
            name = "link_entities",
            description = "Create a directed graph edge (e.g. mentions, depends_on, supersedes).",
            properties = mapOf(
                "source_id" to strProp(),
                "target_id" to strProp(),
                "relation_type" to strProp(),
                "weight" to numProp()
            ),
            required = listOf("source_id", "target_id", "relation_type")
        ),
        ToolDefinition(
            name = "detect_conflicts",
            description = "Scan scoped records for contradictions and return actionable conflict pairs.",
            properties = emptyMap()
        ),
        ToolDefinition(
            name = "resolve_conflict",
            description = "Resolve an open conflict by choosing a winner or saving merged content.",
            properties = mapOf(
                "conflict_id" to strProp(),
                "winning_record_id" to strProp("Record ID that supersedes the other"),
                "merged_content" to strProp("Optional merged text saved to winner/primary"),
                "resolution" to strProp("keep_primary|keep_both|dismiss"),
                "reason" to strProp()
            ),
            required = listOf("conflict_id")
        ),

        // === EXTENDED / ADMIN / LEGACY TOOLS (callable via tools/call; advertised in full/admin profile) ===
        ToolDefinition(
            name = "recall",
            description = "Recall a memory by ID or list recent memories.",
            properties = mapOf("id" to strProp(), "project_id" to strProp(), "limit" to intProp())
        ),
        ToolDefinition(
            name = "search_memory",
            description = "Search MEMORY records (alias of needle_search type=MEMORY).",
            properties = mapOf(
                "query" to strProp(),
                "project_id" to strProp(),
                "limit" to intProp(),
                "detail" to strProp(),
                "max_tokens" to intProp(),
                "min_score" to numProp(),
                "compact" to boolProp()
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "create_document",
            description = "Create a Markdown document (alias of remember type=document).",
            properties = mapOf(
                "title" to strProp(),
                "content" to strProp(),
                "project_id" to strProp(),
                "folder" to strProp(),
                "tags" to strArrProp()
            ),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "search_documents",
            description = "Search DOCUMENT records (alias of needle_search type=DOCUMENT).",
            properties = mapOf(
                "query" to strProp(),
                "project_id" to strProp(),
                "limit" to intProp(),
                "detail" to strProp(),
                "max_tokens" to intProp(),
                "min_score" to numProp(),
                "compact" to boolProp()
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "update_document",
            description = "Update an existing Markdown document with version history.",
            properties = mapOf(
                "id" to strProp(),
                "title" to strProp(),
                "content" to strProp(),
                "change_summary" to strProp()
            ),
            required = listOf("id", "content")
        ),
        ToolDefinition(
            name = "get_relationships",
            description = "List directed graph relationships in caller scope.",
            properties = mapOf("record_id" to strProp())
        ),
        ToolDefinition(
            name = "extract_memories",
            description = "Extract atomic memories from a document and link via extracted_from.",
            properties = mapOf("record_id" to strProp()),
            required = listOf("record_id")
        ),
        ToolDefinition(
            name = "register_agent",
            description = "Register caller agent metadata.",
            properties = mapOf("client_type" to strProp(), "capabilities" to strArrProp())
        ),
        ToolDefinition(
            name = "record_observation",
            description = "Record an observation (alias of remember type=observation).",
            properties = mapOf("title" to strProp(), "content" to strProp(), "project_id" to strProp(), "tags" to strArrProp()),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "record_decision",
            description = "Record an architecture decision (alias of remember type=decision).",
            properties = mapOf("title" to strProp(), "content" to strProp(), "project_id" to strProp(), "tags" to strArrProp()),
            required = listOf("title", "content")
        ),
        ToolDefinition(
            name = "retrieve_agent_context",
            description = "Retrieve token-budgeted context for a task.",
            properties = mapOf(
                "query" to strProp(),
                "project_id" to strProp(),
                "limit" to intProp(),
                "detail" to strProp(),
                "max_tokens" to intProp(),
                "format" to strProp(),
                "compact" to boolProp()
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "get_agent_history",
            description = "Read recent audit entries for caller profile.",
            properties = mapOf("limit" to intProp())
        ),
        ToolDefinition(
            name = "system_health",
            description = "Inspect BRAIN runtime health, counts, and cumulative token savings.",
            properties = emptyMap()
        ),
        ToolDefinition(
            name = "consolidate_memory",
            description = "Run offline consolidation across scoped records.",
            properties = mapOf("project_id" to strProp())
        ),
        ToolDefinition(
            name = "export_knowledge",
            description = "Paginated Markdown export of permitted records.",
            properties = mapOf(
                "project_id" to strProp(),
                "limit" to intProp("Page size (default 20, max 50)"),
                "cursor" to intProp("Offset cursor (default 0)")
            )
        ),
        ToolDefinition(
            name = "backup",
            description = "Generate SHA-256 checksummed JSON backup scoped to caller.",
            properties = emptyMap()
        ),
        ToolDefinition(
            name = "get_persona",
            description = "Read active portable AI character/persona.",
            properties = mapOf("project_id" to strProp())
        ),
        ToolDefinition(
            name = "update_persona",
            description = "Update active AI character/persona.",
            properties = mapOf(
                "name" to strProp(),
                "role" to strProp(),
                "personality_traits" to strArrProp(),
                "communication_style" to strProp(),
                "core_values" to strArrProp(),
                "user_relationship" to strProp(),
                "system_prompt_directive" to strProp(),
                "project_id" to strProp()
            ),
            required = listOf("name")
        ),
        ToolDefinition(
            name = "list_attachments",
            description = "List storage-optimized pictures, diagrams, and files (metadata only).",
            properties = mapOf("project_id" to strProp(), "record_id" to strProp(), "kind" to strProp(), "limit" to intProp())
        ),
        ToolDefinition(
            name = "get_attachment",
            description = "Read attachment metadata, caption & extracted text (include_data=true for base64).",
            properties = mapOf("id" to strProp(), "include_data" to boolProp()),
            required = listOf("id")
        ),
        ToolDefinition(
            name = "attach_file",
            description = "Store & optimize/deduplicate a picture, diagram, or file.",
            properties = mapOf(
                "file_name" to strProp(),
                "mime_type" to strProp(),
                "kind" to strProp(),
                "project_id" to strProp(),
                "record_id" to strProp(),
                "caption" to strProp(),
                "tags" to strArrProp(),
                "content_base64" to strProp(),
                "content_text" to strProp()
            ),
            required = listOf("file_name")
        ),
        ToolDefinition(
            name = "delete_attachment",
            description = "Delete an attachment and GC unreferenced blob.",
            properties = mapOf("id" to strProp()),
            required = listOf("id")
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
            description = "Restore persistent AI character, latest cross-LLM handoff, and memory index.",
            arguments = listOf(
                PromptArgument("project_id", "Optional project ID", required = false),
                PromptArgument("topic", "Optional focus topic", required = false)
            )
        ),
        PromptDefinition(
            name = "onboard_to_brain",
            description = "Caller-scoped orientation prompt listing projects and workflows.",
            arguments = listOf(
                PromptArgument("project_id", "Optional project ID", required = false)
            )
        ),
        PromptDefinition(
            name = "capture_architecture_decision",
            description = "Template to record a verifiable ADR with [[WikiLinks]].",
            arguments = listOf(
                PromptArgument("topic", "Decision topic", required = true),
                PromptArgument("project_id", "Target project ID", required = false)
            )
        ),
        PromptDefinition(
            name = "audit_project_conflicts",
            description = "Review and resolve open factual contradictions within caller scope.",
            arguments = listOf(
                PromptArgument("project_id", "Optional project ID", required = false)
            )
        )
    )

    fun promptsListMaps(): List<Map<String, Any>> = allPrompts.map { it.toMcpMap() }

    /**
     * Filters advertised tools by caller permissions AND tool profile (P0-1).
     * Non-admin profiles advertise only the lean core toolset (~8-11 tools, <1,000 tokens)
     * unless `includeFullCatalog=true` is explicitly requested.
     * Server-side tools/call enforcement always checks AuthorizationEngine independently.
     */
    fun toolsVisibleFor(
        profile: AccessProfile,
        includeFullCatalog: Boolean = profile.preset == PermissionPreset.FULL_ACCESS
    ): List<Map<String, Any>> {
        return allTools.filter { tool ->
            if (!includeFullCatalog && !tool.isCore) return@filter false
            val req = AuthorizationEngine.TOOL_REQUIRED_PERMISSIONS[tool.name] ?: return@filter false
            req.all { it in profile.permissions }
        }.map { it.toMcpMap() }
    }
}
