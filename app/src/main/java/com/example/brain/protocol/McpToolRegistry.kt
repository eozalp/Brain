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
            description = "Hybrid FTS4 + semantic + graph search across atomic memories within caller scope. Pass detail='index'|'snippet' and max_tokens to save context tokens.",
            properties = mapOf(
                "query" to mapOf("type" to "string", "description" to "Search query"),
                "project_id" to mapOf("type" to "string", "description" to "Optional project filter"),
                "limit" to mapOf("type" to "integer", "description" to "Maximum results"),
                "detail" to mapOf("type" to "string", "description" to "Progressive disclosure: index | snippet | outline | full"),
                "max_tokens" to mapOf("type" to "integer", "description" to "Hard token budget ceiling for packed results"),
                "min_score" to mapOf("type" to "number", "description" to "Minimum relevance score (0.0-1.0)"),
                "compact" to mapOf("type" to "boolean", "description" to "Ultra-compact wire keys to minimize JSON token overhead")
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
            description = "Search Markdown documents using hybrid lexical, semantic, and graph ranking. Pass detail='index'|'snippet'|'outline' and max_tokens to avoid dumping whole documents.",
            properties = mapOf(
                "query" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string"),
                "limit" to mapOf("type" to "integer"),
                "detail" to mapOf("type" to "string", "description" to "Progressive disclosure: index | snippet | outline | full"),
                "max_tokens" to mapOf("type" to "integer", "description" to "Hard token budget ceiling"),
                "min_score" to mapOf("type" to "number", "description" to "Minimum relevance score (0.0-1.0)"),
                "compact" to mapOf("type" to "boolean", "description" to "Compact JSON keys")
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
            description = "Retrieve ranked, token-budgeted, scope-filtered context tailored for an active agent task. Defaults to atomic needle snippets when detail/max_tokens is provided.",
            properties = mapOf(
                "query" to mapOf("type" to "string"),
                "project_id" to mapOf("type" to "string"),
                "limit" to mapOf("type" to "integer"),
                "detail" to mapOf("type" to "string", "description" to "index | snippet | outline | full"),
                "max_tokens" to mapOf("type" to "integer", "description" to "Hard token budget ceiling (e.g. 600)"),
                "format" to mapOf("type" to "string", "description" to "json | compact_md (ultra-dense Markdown)"),
                "compact" to mapOf("type" to "boolean")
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
        ),

        // Token-Saving Atomic Retrieval ("Needle-in-Haystack" Progressive Disclosure)
        ToolDefinition(
            name = "needle_search",
            description = "TOKEN-SAVER (PREFERRED SEARCH): Find the exact needle in the haystack without burning context tokens. Defaults to detail='snippet' (only highest-scoring atomic excerpts with heading + line numbers) under a strict max_tokens budget (default 800). Use detail='index' (~20 tok/hit) to scan dozens of records first.",
            properties = mapOf(
                "query" to mapOf("type" to "string", "description" to "Targeted search query"),
                "detail" to mapOf("type" to "string", "description" to "index (~20 tok/hit) | snippet (default, atomic needle excerpts) | outline (heading TOC) | full"),
                "max_tokens" to mapOf("type" to "integer", "description" to "Hard token budget ceiling (default 800)"),
                "limit" to mapOf("type" to "integer", "description" to "Max candidate hits to evaluate (default 15)"),
                "project_id" to mapOf("type" to "string", "description" to "Optional project filter"),
                "folder" to mapOf("type" to "string", "description" to "Optional folder prefix filter"),
                "type" to mapOf("type" to "string", "description" to "Optional type: MEMORY | DOCUMENT | DECISION | OBSERVATION | ENTITY"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Optional tag filter"),
                "epistemic_status" to mapOf("type" to "string", "description" to "Optional filter: VERIFIED_FACT | HYPOTHESIS | OPINION | INSTRUCTION"),
                "min_confidence" to mapOf("type" to "number", "description" to "Minimum confidence score 0.0-1.0"),
                "min_score" to mapOf("type" to "number", "description" to "Minimum relevance score 0.0-1.0"),
                "max_snippets_per_record" to mapOf("type" to "integer", "description" to "Max atomic excerpts per hit (1-5, default 2)"),
                "compact" to mapOf("type" to "boolean", "description" to "Use ultra-compact wire keys to save JSON syntax tokens"),
                "format" to mapOf("type" to "string", "description" to "json (default) | compact_md (ultra-dense Markdown bullets)")
            ),
            required = listOf("query")
        ),
        ToolDefinition(
            name = "get_record_slice",
            description = "TOKEN-SAVER DRILL-DOWN: Read ONLY a record's heading outline, one specific Markdown section (by heading or section_index), or a specific line range (line_start..line_end) instead of loading the entire document.",
            properties = mapOf(
                "id" to mapOf("type" to "string", "description" to "Target record ID"),
                "mode" to mapOf("type" to "string", "description" to "outline (default) | section | lines | full"),
                "heading" to mapOf("type" to "string", "description" to "Markdown heading name (when mode='section')"),
                "section_index" to mapOf("type" to "integer", "description" to "0-based section index from outline (when mode='section')"),
                "line_start" to mapOf("type" to "integer", "description" to "1-based start line (when mode='lines')"),
                "line_end" to mapOf("type" to "integer", "description" to "1-based end line (when mode='lines')"),
                "max_tokens" to mapOf("type" to "integer", "description" to "Optional hard token ceiling")
            ),
            required = listOf("id")
        ),
        ToolDefinition(
            name = "batch_get_records",
            description = "TOKEN-SAVER BATCH FETCH: Retrieve multiple specific record IDs in ONE round-trip (eliminating repeated prompt history replay) with optional detail='index'|'snippet'|'outline'|'full' and max_tokens budget.",
            properties = mapOf(
                "ids" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "List of record IDs to fetch in one call"),
                "detail" to mapOf("type" to "string", "description" to "index | snippet | outline | full (default: snippet if query set, else full)"),
                "query" to mapOf("type" to "string", "description" to "Optional query to extract only matching atomic needles from each record"),
                "max_tokens" to mapOf("type" to "integer", "description" to "Hard token budget ceiling across the whole batch"),
                "compact" to mapOf("type" to "boolean", "description" to "Use compact JSON keys")
            ),
            required = listOf("ids")
        ),

        // Storage-Optimized Multimodal Attachments (Pictures, Diagrams, Relevant Files)
        ToolDefinition(
            name = "list_attachments",
            description = "List storage-optimized pictures, diagrams (SVG/Mermaid/Draw.io/PNG/WebP), and relevant files accessible within caller scope (metadata + storage savings + captions only, zero binary token bloat).",
            properties = mapOf(
                "project_id" to mapOf("type" to "string", "description" to "Optional project filter"),
                "record_id" to mapOf("type" to "string", "description" to "Optional parent knowledge record ID filter"),
                "kind" to mapOf("type" to "string", "description" to "Optional filter: PICTURE | DIAGRAM | DOCUMENT_FILE"),
                "limit" to mapOf("type" to "integer", "description" to "Max items to return (default 20)")
            )
        ),
        ToolDefinition(
            name = "get_attachment",
            description = "Inspect a stored picture, diagram, or file. Defaults to TOKEN-SAVING metadata + caption + extracted diagram/text labels (include_data=false). Pass include_data=true only when you explicitly need the base64 payload.",
            properties = mapOf(
                "id" to mapOf("type" to "string", "description" to "Attachment ID"),
                "include_data" to mapOf("type" to "boolean", "description" to "If true, include base64-encoded optimized payload (default false to save tokens)")
            ),
            required = listOf("id")
        ),
        ToolDefinition(
            name = "attach_file",
            description = "Store and automatically optimize/deduplicate a picture, diagram (SVG/Mermaid/Draw.io/image), or relevant file (JSON/YAML/CSV/code/PDF). Provide either content_base64 or content_text.",
            properties = mapOf(
                "file_name" to mapOf("type" to "string", "description" to "File name with extension (e.g. architecture.svg, flow.mmd, screenshot.png, schema.json)"),
                "mime_type" to mapOf("type" to "string", "description" to "Original MIME type (e.g. image/png, image/svg+xml, text/plain, application/json)"),
                "kind" to mapOf("type" to "string", "description" to "PICTURE | DIAGRAM | DOCUMENT_FILE (auto-inferred if omitted)"),
                "project_id" to mapOf("type" to "string", "description" to "Target project ID"),
                "record_id" to mapOf("type" to "string", "description" to "Optional parent knowledge record ID"),
                "caption" to mapOf("type" to "string", "description" to "Short human/agent description for low-token discovery"),
                "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
                "content_base64" to mapOf("type" to "string", "description" to "Base64-encoded file bytes"),
                "content_text" to mapOf("type" to "string", "description" to "Plain UTF-8 text content for SVG/Mermaid/JSON/Markdown/code files")
            ),
            required = listOf("file_name")
        ),
        ToolDefinition(
            name = "delete_attachment",
            description = "Delete an attachment and garbage-collect its deduplicated blob if unreferenced (requires DELETE_DOCUMENTS and destructive approval policy).",
            properties = mapOf(
                "id" to mapOf("type" to "string", "description" to "Attachment ID to delete")
            ),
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
