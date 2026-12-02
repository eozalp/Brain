package com.example.brain.protocol

import com.example.brain.core.BrainStore
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.Permission

/**
 * Generates caller-scoped First-Contact Navigation Guides for AI agents connecting over
 * either MCP Streamable HTTP or REST API (API Key).
 *
 * Strictly enforces least privilege: only reveals projects, endpoints, and tools that the
 * authenticated profile is authorized to access. Never includes credentials.
 */
object AgentNavigationGuide {

    suspend fun buildRestNavigationMap(
        profile: AccessProfile,
        store: BrainStore,
        authEngine: AuthorizationEngine
    ): Map<String, Any?> {
        val permittedRecords = authEngine.filterPermittedRecords(profile, store.getAllRecords())
        val countsByProject = permittedRecords.groupingBy { it.projectId }.eachCount()
        val accessibleProjects = store.getAllProjects()
            .filter { proj ->
                profile.scope.allowedProjects.isEmpty() || proj.id in profile.scope.allowedProjects
            }
            .map { proj ->
                mapOf(
                    "id" to proj.id,
                    "name" to proj.name,
                    "description" to proj.description,
                    "default_folder" to proj.defaultFolder,
                    "accessible_record_count" to (countsByProject[proj.id] ?: 0)
                )
            }

        val endpoints = buildPermittedRestEndpoints(profile)

        return mapOf(
            "service" to "BRAIN Knowledge Infrastructure",
            "guide_version" to "2.1",
            "welcome" to "You are connected to BRAIN — a persistent, portable Character & Memory infrastructure designed to end AI session amnesia. " +
                "Call GET /api/v1/bootstrap (or /api/v1/bootstrap.md) FIRST to restore your persistent character/persona, our shared memories, and our latest cross-LLM session checkpoint so you can continue our journey without interruption.",
            "caller_identity" to mapOf(
                "agent_name" to profile.agentName,
                "preset" to profile.preset.label,
                "allowed_protocol" to profile.allowedProtocol.label,
                "expires_at" to profile.expiresAt,
                "limits" to mapOf(
                    "rate_limit_per_minute" to profile.limits.rateLimitPerMinute,
                    "max_retrieval_items" to profile.limits.maxRetrievalItems,
                    "max_write_bytes" to profile.limits.maxWriteBytes,
                    "destructive_requires_approval" to profile.limits.requireApprovalForDestructive
                )
            ),
            "scope" to mapOf(
                "summary" to profile.scope.summary(),
                "allowed_projects" to profile.scope.allowedProjects.toList(),
                "allowed_folders" to profile.scope.allowedFolders.toList(),
                "allowed_tags" to profile.scope.allowedTags.toList(),
                "allowed_types" to profile.scope.allowedTypes.map { it.name }
            ),
            "effective_permissions" to profile.permissions.map { it.name }.sorted(),
            "accessible_projects" to accessibleProjects,
            "recommended_first_contact_workflow" to listOf(
                "1. WAKE UP FIRST: Call GET /api/v1/bootstrap (or GET /api/v1/bootstrap.md) to load your character/persona, latest cross-LLM handoff checkpoint, and enduring memories.",
                "2. SAVE TOKENS (NEEDLE-IN-HAYSTACK): Prefer POST /api/v1/search/needle with detail='index' or 'snippet' and max_tokens=600 instead of dumping whole documents.",
                "3. SURGICAL DRILL-DOWN: Use GET /api/v1/records/{id}/slice?mode=section&heading=... (or POST /api/v1/records/batch for multiple IDs in 1 round-trip) to fetch only the exact lines you need.",
                "4. Write memories and decisions via POST /api/v1/records with project_id, tags, source, confidence, and epistemic_status, linking notes with [[Record Title]] WikiLinks.",
                "5. BEFORE ENDING OR SWITCHING LLMs: Call POST /api/v1/checkpoints with your session summary, active_goals, and open_threads so the next AI continues seamlessly."
            ),
            "endpoints" to endpoints,
            "links" to mapOf(
                "bootstrap" to "/api/v1/bootstrap",
                "bootstrap_markdown" to "/api/v1/bootstrap.md",
                "persona" to "/api/v1/persona",
                "checkpoints" to "/api/v1/checkpoints",
                "self" to "/api/v1/guide",
                "openapi" to "/api/v1/openapi.json",
                "whoami" to "/api/v1/whoami",
                "projects" to "/api/v1/projects",
                "records" to "/api/v1/records",
                "records_batch" to "/api/v1/records/batch",
                "record_slice" to "/api/v1/records/{id}/slice",
                "search" to "/api/v1/search",
                "needle_search" to "/api/v1/search/needle",
                "relationships" to "/api/v1/relationships",
                "attachments" to "/api/v1/attachments",
                "export" to "/api/v1/export?format=markdown",
                "import" to "/api/v1/import",
                "events_sse" to "/api/v1/events",
                "metrics" to "/api/v1/metrics",
                "mcp_endpoint" to "/mcp"
            )
        )
    }

    /**
     * Generates the official MCP 2025-03-26 `initialize.result.instructions` text so MCP clients
     * (OpenCode, Claude, Gemini, custom agents) immediately know how to navigate BRAIN on first contact.
     */
    suspend fun buildMcpFirstContactInstructions(
        profile: AccessProfile,
        store: BrainStore
    ): String {
        val visibleProjects = store.getAllProjects()
            .filter { profile.scope.allowedProjects.isEmpty() || it.id in profile.scope.allowedProjects }
            .joinToString(", ") { "${it.id} (${it.name})" }
            .ifBlank { "default" }
        val allowedTools = McpToolRegistry.toolsVisibleFor(profile).mapNotNull { it["name"]?.toString() }
        val scopedPersona = store.getAllPersonas()
            .filter { profile.scope.allowedProjects.isEmpty() || it.projectId in profile.scope.allowedProjects }
            .firstOrNull { it.isActive }

        return buildString {
            appendLine("Welcome to BRAIN — Portable AI Character & Cross-LLM Memory Infrastructure.")
            appendLine("Agent Profile: ${profile.agentName} [${profile.preset.label}]")
            if (scopedPersona != null) {
                appendLine("Active Companion Character: ${scopedPersona.name} — ${scopedPersona.role}")
            }
            appendLine("Permitted Projects: $visibleProjects")
            appendLine("Scope Summary: ${profile.scope.summary()}")
            appendLine("Authorized MCP Tools (${allowedTools.size}): ${allowedTools.joinToString(", ")}")
            appendLine()
            appendLine("Zero-Amnesia & Token-Saving First-Contact Protocol:")
            appendLine("1. WAKE UP IMMEDIATELY: Call `wake_up` (or read `brain://identity/bootstrap` / prompt `wake_up_as_companion`) to embody your persistent character, restore our shared memories, and load our latest cross-LLM session checkpoint.")
            appendLine("2. SAVE TOKENS (NEEDLE-IN-HAYSTACK): Read `brain://navigation/guide` or prefer `needle_search(query, detail='snippet' or 'index', max_tokens=600)` to scan cheaply and extract ONLY matching atomic excerpts with line numbers.")
            appendLine("3. SURGICAL DRILL-DOWN: Call `get_record_slice(id, mode='outline'|'section'|'lines')` to pull only one section, or `batch_get_records(ids, detail='snippet')` to fetch multiple records in a single round-trip.")
            appendLine("4. Embed [[Record Title]] WikiLinks in Markdown or call `link_entities` / `extract_memories` to grow our knowledge graph.")
            appendLine("5. BEFORE ENDING OR SWITCHING LLMs: Call `save_handoff` with a concise summary, active_goals, and open_threads so the next LLM picks up our journey without interruption.")
            appendLine("6. Stay within your granted scope and permissions; edits append immutable versions and flag conflicts.")
        }.trim()
    }

    fun buildPublicRootDiscoveryMap(mcpEnabled: Boolean, restEnabled: Boolean): Map<String, Any> {
        return mapOf(
            "service" to "BRAIN — Portable AI Character & Memory Infrastructure",
            "status" to "ready",
            "auth_required" to true,
            "authentication" to mapOf(
                "rest_headers" to listOf("X-API-Key: <your_api_key>", "Authorization: Bearer <your_api_key>"),
                "mcp_header" to "Authorization: Bearer <your_token>"
            ),
            "protocols" to mapOf(
                "mcp_streamable_http" to if (mcpEnabled) "/mcp" else "disabled",
                "rest_api_v1" to if (restEnabled) "/api/v1" else "disabled"
            ),
            "first_contact" to "Authenticate with your API key and call GET /api/v1/bootstrap (REST) or MCP tool wake_up to restore your persistent character, memory, and latest cross-LLM session handoff. Full API map: GET /api/v1/guide."
        )
    }

    fun buildOpenApiSpec(profile: AccessProfile): Map<String, Any> {
        val paths = linkedMapOf<String, Any>(
            "/api/v1/bootstrap" to mapOf(
                "get" to mapOf("summary" to "One-call Wake-Up Packet: active AI character/persona, latest cross-LLM checkpoints, core memories, and ready-to-use wake_up_prompt")
            ),
            "/api/v1/bootstrap.md" to mapOf(
                "get" to mapOf("summary" to "Markdown Wake-Up Charter ready for direct system prompt injection")
            ),
            "/api/v1/persona" to mapOf(
                "get" to mapOf("summary" to "Retrieve active portable AI character/persona within caller scope"),
                "put" to mapOf("summary" to "Update active AI character/persona (requires EDIT_MEMORIES)")
            ),
            "/api/v1/checkpoints" to mapOf(
                "get" to mapOf("summary" to "List recent cross-LLM session handoff checkpoints"),
                "post" to mapOf("summary" to "Save a new cross-LLM session handoff checkpoint before switching models")
            ),
            "/api/v1/guide" to mapOf(
                "get" to mapOf("summary" to "First-contact agent navigation guide tailored to caller scope")
            ),
            "/api/v1/whoami" to mapOf(
                "get" to mapOf("summary" to "Inspect authenticated profile identity, permissions, scope, and rate limits")
            ),
            "/api/v1/projects" to mapOf(
                "get" to mapOf("summary" to "List knowledge projects permitted by caller scope")
            ),
            "/api/v1/events" to mapOf(
                "get" to mapOf("summary" to "Real-time scope-filtered Server-Sent Events (SSE) stream of knowledge & continuity updates")
            ),
            "/api/v1/metrics" to mapOf(
                "get" to mapOf("summary" to "Scoped runtime telemetry (record, persona, checkpoint, and conflict counts)")
            )
        )

        val recordOps = linkedMapOf<String, Any>()
        if (Permission.READ_DOCUMENTS in profile.permissions || Permission.READ_MEMORIES in profile.permissions) {
            recordOps["get"] = mapOf("summary" to "List or filter permitted knowledge records (?q=&project_id=&type=&limit=)")
        }
        if (Permission.CREATE_DOCUMENTS in profile.permissions || Permission.WRITE_MEMORIES in profile.permissions) {
            recordOps["post"] = mapOf("summary" to "Create a versioned knowledge record with epistemic status and provenance")
        }
        if (recordOps.isNotEmpty()) paths["/api/v1/records"] = recordOps

        if (Permission.SEARCH_KNOWLEDGE in profile.permissions) {
            paths["/api/v1/search"] = mapOf(
                "post" to mapOf("summary" to "Hybrid FTS4 + semantic vector + graph search within caller scope (supports detail=index|snippet|outline|full and max_tokens)")
            )
            paths["/api/v1/search/needle"] = mapOf(
                "post" to mapOf("summary" to "TOKEN-SAVER: Atomic needle-in-haystack search with progressive disclosure, heading+line spans, hard max_tokens packing, and compact_md mode")
            )
        }
        if (Permission.READ_DOCUMENTS in profile.permissions ||
            Permission.READ_MEMORIES in profile.permissions ||
            Permission.RETRIEVE_CONTEXT in profile.permissions
        ) {
            paths["/api/v1/records/{id}/slice"] = mapOf(
                "get" to mapOf("summary" to "TOKEN-SAVER: Fetch only a record's heading outline, one Markdown section (?mode=section&heading=...), or line range (?mode=lines&line_start=&line_end=)")
            )
            paths["/api/v1/records/batch"] = mapOf(
                "post" to mapOf("summary" to "TOKEN-SAVER: Fetch multiple record IDs in one round-trip with detail=index|snippet|outline|full and max_tokens budget")
            )
            paths["/api/v1/attachments"] = buildMap<String, Any> {
                put("get", mapOf("summary" to "List storage-optimized pictures, diagrams, and files (?project_id=&record_id=&kind=)"))
                if (Permission.CREATE_DOCUMENTS in profile.permissions || Permission.WRITE_MEMORIES in profile.permissions) {
                    put("post", mapOf("summary" to "Upload and optimize/deduplicate a picture, diagram, or relevant file (content_base64 or content_text)"))
                }
            }
            paths["/api/v1/attachments/{id}"] = mapOf(
                "get" to mapOf("summary" to "Inspect attachment metadata, storage savings, caption, and extracted diagram/text labels (?include_data=true for base64)")
            )
            paths["/api/v1/attachments/{id}/raw"] = mapOf(
                "get" to mapOf("summary" to "Download optimized raw bytes of an attachment")
            )
        }
        if (Permission.BACKUP in profile.permissions) {
            paths["/api/v1/export"] = mapOf(
                "get" to mapOf("summary" to "Export permitted knowledge + deduplicated attachments (?format=markdown|json)")
            )
        }
        if (Permission.CREATE_DOCUMENTS in profile.permissions || Permission.WRITE_MEMORIES in profile.permissions) {
            paths["/api/v1/import"] = mapOf(
                "post" to mapOf("summary" to "Import Markdown frontmatter or portable JSON records into permitted project scope")
            )
        }
        if ((Permission.READ_DOCUMENTS in profile.permissions || Permission.READ_MEMORIES in profile.permissions) &&
            Permission.WRITE_MEMORIES in profile.permissions
        ) {
            paths["/api/v1/records/{id}/extract"] = mapOf(
                "post" to mapOf("summary" to "Extract atomic memories, decisions, and instructions from a record and auto-link them")
            )
        }
        if (Permission.DELETE_DOCUMENTS in profile.permissions || Permission.DELETE_MEMORIES in profile.permissions) {
            paths["/api/v1/approvals/{id}"] = mapOf(
                "get" to mapOf("summary" to "Poll human-in-the-loop operator approval status for a queued destructive request")
            )
        }

        return mapOf(
            "openapi" to "3.1.0",
            "info" to mapOf(
                "title" to "BRAIN Knowledge Infrastructure REST API",
                "version" to "1.0.0",
                "description" to "Scoped API-key authenticated knowledge endpoints for ${profile.agentName}."
            ),
            "components" to mapOf(
                "securitySchemes" to mapOf(
                    "ApiKeyHeader" to mapOf("type" to "apiKey", "in" to "header", "name" to "X-API-Key"),
                    "BearerAuth" to mapOf("type" to "http", "scheme" to "bearer")
                )
            ),
            "security" to listOf(mapOf("ApiKeyHeader" to emptyList<String>()), mapOf("BearerAuth" to emptyList<String>())),
            "paths" to paths
        )
    }

    private fun buildPermittedRestEndpoints(profile: AccessProfile): List<Map<String, Any>> {
        val list = mutableListOf<Map<String, Any>>(
            mapOf("method" to "GET", "path" to "/api/v1/bootstrap", "purpose" to "START HERE: Restore AI character/persona, latest cross-LLM handoff, and core memories in one call"),
            mapOf("method" to "GET", "path" to "/api/v1/bootstrap.md", "purpose" to "Plain Markdown Wake-Up Charter for instant system prompt hydration"),
            mapOf("method" to "GET", "path" to "/api/v1/guide", "purpose" to "Retrieve this first-contact navigation guide"),
            mapOf("method" to "GET", "path" to "/api/v1/whoami", "purpose" to "Inspect granted permissions, scope, and rate limits"),
            mapOf("method" to "GET", "path" to "/api/v1/openapi.json", "purpose" to "Machine-readable OpenAPI 3.1 schema"),
            mapOf("method" to "GET", "path" to "/api/v1/projects", "purpose" to "List accessible projects")
        )
        if (Permission.READ_MEMORIES in profile.permissions || Permission.RETRIEVE_CONTEXT in profile.permissions) {
            list += mapOf("method" to "GET", "path" to "/api/v1/persona", "purpose" to "Read active portable AI character/persona")
            list += mapOf("method" to "GET", "path" to "/api/v1/checkpoints", "purpose" to "Read latest cross-LLM session handoff checkpoints")
        }
        if (Permission.WRITE_MEMORIES in profile.permissions) {
            list += mapOf(
                "method" to "POST",
                "path" to "/api/v1/checkpoints",
                "purpose" to "Save a cross-LLM session handoff before ending or switching models",
                "example_body" to mapOf(
                    "llm_source" to "Claude / Gemini / OpenCode",
                    "session_title" to "Architecture Session",
                    "summary" to "Completed API design and verified tests.",
                    "active_goals" to listOf("Ship mobile sync"),
                    "open_threads" to listOf("Benchmark vector index")
                )
            )
        }
        if (Permission.EDIT_MEMORIES in profile.permissions) {
            list += mapOf("method" to "PUT", "path" to "/api/v1/persona", "purpose" to "Evolve the active AI character/persona profile")
        }
        if (Permission.READ_DOCUMENTS in profile.permissions || Permission.READ_MEMORIES in profile.permissions) {
            list += mapOf("method" to "GET", "path" to "/api/v1/records", "purpose" to "List or query scoped records (?q=&project_id=&type=&limit=)")
            list += mapOf("method" to "GET", "path" to "/api/v1/records/{id}", "purpose" to "Fetch a single scoped record by ID")
            list += mapOf("method" to "GET", "path" to "/api/v1/records/{id}/slice", "purpose" to "TOKEN-SAVER: Fetch only outline, one Markdown section (?mode=section&heading=...), or line range (?mode=lines&line_start=1&line_end=20)")
            list += mapOf(
                "method" to "POST",
                "path" to "/api/v1/records/batch",
                "purpose" to "TOKEN-SAVER: Fetch multiple record IDs in a single call under a max_tokens budget",
                "example_body" to mapOf("ids" to listOf("id-1", "id-2"), "detail" to "snippet", "query" to "encryption", "max_tokens" to 500)
            )
            list += mapOf(
                "method" to "GET",
                "path" to "/api/v1/attachments",
                "purpose" to "List storage-optimized pictures, diagrams (SVG/Mermaid/Draw.io), and relevant files (metadata + savings only)"
            )
            list += mapOf(
                "method" to "GET",
                "path" to "/api/v1/attachments/{id}",
                "purpose" to "Read attachment caption & extracted diagram/file text (?include_data=true or /raw for bytes)"
            )
        }
        if (Permission.SEARCH_KNOWLEDGE in profile.permissions) {
            list += mapOf(
                "method" to "POST",
                "path" to "/api/v1/search/needle",
                "purpose" to "TOKEN-SAVER (PREFERRED): Atomic needle-in-haystack search with detail=index|snippet|outline|full, max_tokens budget, and format=compact_md",
                "example_body" to mapOf("query" to "AES-256-GCM vault", "detail" to "snippet", "max_tokens" to 600, "compact" to true)
            )
            list += mapOf(
                "method" to "POST",
                "path" to "/api/v1/search",
                "purpose" to "Hybrid FTS4 + semantic + relationship search (supports optional detail and max_tokens)",
                "example_body" to mapOf("query" to "architecture decisions", "detail" to "snippet", "max_tokens" to 800, "limit" to 10)
            )
        }
        if (Permission.CREATE_DOCUMENTS in profile.permissions || Permission.WRITE_MEMORIES in profile.permissions) {
            list += mapOf(
                "method" to "POST",
                "path" to "/api/v1/records",
                "purpose" to "Create a document, memory, observation, or decision",
                "example_body" to mapOf(
                    "title" to "Service Design Note",
                    "content" to "Markdown content...",
                    "project_id" to (profile.scope.allowedProjects.firstOrNull() ?: "default"),
                    "type" to "MEMORY",
                    "epistemic_status" to "VERIFIED_FACT",
                    "tags" to listOf("architecture")
                )
            )
            list += mapOf(
                "method" to "POST",
                "path" to "/api/v1/import",
                "purpose" to "Import Markdown frontmatter or portable JSON bundle (including attachments) into permitted project",
                "example_body" to mapOf("format" to "markdown", "project_id" to (profile.scope.allowedProjects.firstOrNull() ?: "default"), "data" to "---\ntitle: Note\n---\nBody")
            )
            list += mapOf(
                "method" to "POST",
                "path" to "/api/v1/attachments",
                "purpose" to "Upload & optimize/deduplicate a picture, diagram (SVG/Mermaid/Draw.io), or relevant file",
                "example_body" to mapOf("file_name" to "architecture.mmd", "kind" to "DIAGRAM", "caption" to "System flow", "content_text" to "graph TD; A-->B;")
            )
        }
        if (Permission.EDIT_DOCUMENTS in profile.permissions || Permission.EDIT_MEMORIES in profile.permissions) {
            list += mapOf("method" to "PUT", "path" to "/api/v1/records/{id}", "purpose" to "Update an existing record (creates immutable version)")
        }
        if ((Permission.READ_DOCUMENTS in profile.permissions || Permission.READ_MEMORIES in profile.permissions) &&
            Permission.WRITE_MEMORIES in profile.permissions
        ) {
            list += mapOf("method" to "POST", "path" to "/api/v1/records/{id}/extract", "purpose" to "Extract atomic memories/decisions from a record and link them via 'extracted_from'")
        }
        if (Permission.DELETE_DOCUMENTS in profile.permissions || Permission.DELETE_MEMORIES in profile.permissions) {
            list += mapOf("method" to "DELETE", "path" to "/api/v1/records/{id}", "purpose" to "Delete a record (returns 202 PENDING_APPROVAL when operator approval is required)")
            list += mapOf("method" to "GET", "path" to "/api/v1/approvals/{id}", "purpose" to "Poll approval status for your profile's queued destructive requests")
        }
        if (Permission.READ_RELATIONSHIPS in profile.permissions) {
            list += mapOf("method" to "GET", "path" to "/api/v1/relationships", "purpose" to "Read entity relationships (?record_id=)")
        }
        if (Permission.CREATE_RELATIONSHIPS in profile.permissions) {
            list += mapOf("method" to "POST", "path" to "/api/v1/relationships", "purpose" to "Link two records/entities")
        }
        if (Permission.BACKUP in profile.permissions) {
            list += mapOf("method" to "GET", "path" to "/api/v1/export?format=markdown", "purpose" to "Export permitted knowledge as Markdown or JSON")
        }
        if (Permission.REGISTER_AGENT in profile.permissions) {
            list += mapOf("method" to "POST", "path" to "/api/v1/agents/register", "purpose" to "Register agent identity and client metadata")
        }
        if (Permission.READ_SERVER_STATUS in profile.permissions ||
            Permission.RETRIEVE_CONTEXT in profile.permissions ||
            Permission.READ_MEMORIES in profile.permissions
        ) {
            list += mapOf("method" to "GET", "path" to "/api/v1/events", "purpose" to "Subscribe to live scope-filtered Server-Sent Events (SSE) for real-time cross-LLM sync")
            list += mapOf("method" to "GET", "path" to "/api/v1/metrics", "purpose" to "Fetch scoped runtime telemetry metrics")
        }
        if (Permission.READ_SERVER_STATUS in profile.permissions) {
            list += mapOf("method" to "GET", "path" to "/api/v1/health", "purpose" to "Inspect server and storage health metrics")
        }
        return list
    }
}
