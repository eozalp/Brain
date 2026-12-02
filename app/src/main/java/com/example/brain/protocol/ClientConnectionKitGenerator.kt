package com.example.brain.protocol

import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.NetworkMethod
import com.example.brain.core.model.ServerConfig

enum class LlmClientTarget(
    val id: String,
    val label: String,
    val protocolBadge: String,
    val requiredProtocol: AccessProtocol
) {
    CLAUDE_DESKTOP("claude_desktop", "Claude Desktop", "MCP HTTP", AccessProtocol.MCP_STREAMABLE_HTTP),
    CLAUDE_CODE("claude_code", "Claude Code", "MCP CLI", AccessProtocol.MCP_STREAMABLE_HTTP),
    CURSOR("cursor", "Cursor", "MCP HTTP", AccessProtocol.MCP_STREAMABLE_HTTP),
    OPENCODE("opencode", "OpenCode", "MCP Remote", AccessProtocol.MCP_STREAMABLE_HTTP),
    GEMINI_CLI("gemini_cli", "Gemini CLI", "MCP HTTP", AccessProtocol.MCP_STREAMABLE_HTTP),
    CHATGPT_ACTIONS("chatgpt_actions", "ChatGPT Actions", "OpenAPI 3.1", AccessProtocol.REST_API),
    REST_CURL("rest_curl", "REST cURL", "REST v1", AccessProtocol.REST_API),
    WAKE_UP_PROMPT("wake_up_prompt", "Any AI Prompt", "Universal", AccessProtocol.BOTH)
}

data class ResolvedEndpointBundle(
    val method: NetworkMethod,
    val transportLabel: String,
    val isConfigured: Boolean,
    val statusNote: String,
    val baseUrl: String,
    val mcpEndpoint: String,
    val restBaseUrl: String
)

data class ClientConnectionKit(
    val target: LlmClientTarget,
    val title: String,
    val protocolBadge: String,
    val configFilePath: String,
    val quickSteps: List<String>,
    val snippetLabel: String,
    val configSnippet: String,
    val qrSafeUrl: String,
    val qrLabel: String,
    val shareSubject: String
)

object ClientConnectionKitGenerator {
    const val TOKEN_PLACEHOLDER = "<PASTE_YOUR_API_KEY>"

    fun availableTargets(allowedProtocol: AccessProtocol): List<LlmClientTarget> = when (allowedProtocol) {
        AccessProtocol.MCP_STREAMABLE_HTTP -> listOf(
            LlmClientTarget.CLAUDE_DESKTOP,
            LlmClientTarget.CLAUDE_CODE,
            LlmClientTarget.CURSOR,
            LlmClientTarget.OPENCODE,
            LlmClientTarget.GEMINI_CLI,
            LlmClientTarget.WAKE_UP_PROMPT
        )
        AccessProtocol.REST_API -> listOf(
            LlmClientTarget.CHATGPT_ACTIONS,
            LlmClientTarget.REST_CURL,
            LlmClientTarget.WAKE_UP_PROMPT
        )
        AccessProtocol.BOTH -> LlmClientTarget.entries
    }

    fun hasPublicHttpsConfigured(serverConfig: ServerConfig): Boolean {
        val clean = serverConfig.publicProxyBaseUrl.trim()
        return clean.startsWith("https://") && clean.length > "https://".length
    }

    fun recommendedMethod(
        profileMethod: NetworkMethod,
        diagnostics: NetworkDiagnosticsInfo,
        serverConfig: ServerConfig
    ): NetworkMethod = when {
        profileMethod == NetworkMethod.PUBLIC_HTTPS && hasPublicHttpsConfigured(serverConfig) ->
            NetworkMethod.PUBLIC_HTTPS
        profileMethod == NetworkMethod.TAILSCALE && diagnostics.tailscaleDetected ->
            NetworkMethod.TAILSCALE
        hasPublicHttpsConfigured(serverConfig) && profileMethod != NetworkMethod.LOCAL_NETWORK ->
            NetworkMethod.PUBLIC_HTTPS
        else -> profileMethod
    }

    fun resolveEndpointBundle(
        method: NetworkMethod,
        diagnostics: NetworkDiagnosticsInfo,
        serverConfig: ServerConfig
    ): ResolvedEndpointBundle {
        val baseUrl = NetworkDiagnostics.resolveBaseUrl(
            method = method,
            diagnostics = diagnostics,
            port = serverConfig.port,
            publicProxyBaseUrl = serverConfig.publicProxyBaseUrl
        )
        val mcpEndpoint = "$baseUrl/mcp"
        val restBaseUrl = "$baseUrl/api/v1"

        return when (method) {
            NetworkMethod.PUBLIC_HTTPS -> {
                val configured = hasPublicHttpsConfigured(serverConfig)
                ResolvedEndpointBundle(
                    method = method,
                    transportLabel = "Cloudflare / Public HTTPS",
                    isConfigured = configured,
                    statusNote = if (configured) {
                        "Using your active TLS tunnel URL — works from any cloud or desktop LLM."
                    } else {
                        "Set your Cloudflare Tunnel or Tailscale Funnel URL in Server tab to replace the example host."
                    },
                    baseUrl = baseUrl,
                    mcpEndpoint = mcpEndpoint,
                    restBaseUrl = restBaseUrl
                )
            }
            NetworkMethod.TAILSCALE -> {
                val detected = diagnostics.tailscaleDetected && !diagnostics.tailscaleAddress.isNullOrBlank()
                ResolvedEndpointBundle(
                    method = method,
                    transportLabel = "Tailscale Mesh",
                    isConfigured = detected,
                    statusNote = if (detected) {
                        "Private WireGuard tailnet IP (${diagnostics.tailscaleAddress}) — reachable from any device on your tailnet."
                    } else {
                        "Tailscale IP not detected right now. Start Tailscale on this device or switch to Public HTTPS / Wi-Fi."
                    },
                    baseUrl = baseUrl,
                    mcpEndpoint = mcpEndpoint,
                    restBaseUrl = restBaseUrl
                )
            }
            NetworkMethod.LOCAL_NETWORK -> {
                val lanIp = diagnostics.lanAddresses.firstOrNull()
                ResolvedEndpointBundle(
                    method = method,
                    transportLabel = "Local Wi-Fi LAN",
                    isConfigured = lanIp != null,
                    statusNote = if (lanIp != null) {
                        "Fast local Wi-Fi endpoint ($lanIp:${serverConfig.port}) for laptops on the same router."
                    } else {
                        "No Wi-Fi LAN IP detected — falling back to loopback (127.0.0.1:${serverConfig.port})."
                    },
                    baseUrl = baseUrl,
                    mcpEndpoint = mcpEndpoint,
                    restBaseUrl = restBaseUrl
                )
            }
        }
    }

    fun buildKit(
        target: LlmClientTarget,
        mcpEndpoint: String,
        restBaseUrl: String,
        apiKeyOrPlaceholder: String = TOKEN_PLACEHOLDER,
        agentName: String = "Brain",
        allowedProtocol: AccessProtocol = AccessProtocol.BOTH
    ): ClientConnectionKit {
        val safeKey = apiKeyOrPlaceholder.ifBlank { TOKEN_PLACEHOLDER }
        val cleanMcp = mcpEndpoint.trim()
        val cleanRest = restBaseUrl.trim().trimEnd('/')
        val serverKey = sanitizeServerSlug(agentName)

        val kit = when (target) {
            LlmClientTarget.CLAUDE_DESKTOP -> ClientConnectionKit(
                target = target,
                title = "Claude Desktop MCP Bridge",
                protocolBadge = target.protocolBadge,
                configFilePath = "macOS: ~/Library/Application Support/Claude/claude_desktop_config.json\nWindows: %APPDATA%\\Claude\\claude_desktop_config.json",
                quickSteps = listOf(
                    "Open claude_desktop_config.json and merge the mcpServers block below.",
                    "Fully quit and relaunch Claude Desktop so mcp-remote connects to Brain.",
                    "Start your chat with: \"Call wake_up to load our character and memory.\""
                ),
                snippetLabel = "CLAUDE_DESKTOP_CONFIG.JSON",
                configSnippet = """
{
  "mcpServers": {
    "$serverKey": {
      "command": "npx",
      "args": [
        "-y",
        "mcp-remote",
        "$cleanMcp",
        "--header",
        "Authorization: Bearer $safeKey"
      ]
    }
  }
}
                """.trimIndent(),
                qrSafeUrl = cleanMcp,
                qrLabel = "Credential-Free MCP Endpoint URL",
                shareSubject = "Brain MCP Setup for Claude Desktop ($agentName)"
            )

            LlmClientTarget.CLAUDE_CODE -> ClientConnectionKit(
                target = target,
                title = "Claude Code CLI (1-Line Install)",
                protocolBadge = target.protocolBadge,
                configFilePath = "Run in your terminal (macOS / Linux / WSL / PowerShell)",
                quickSteps = listOf(
                    "Paste and run the command below in your terminal to register Brain over Streamable HTTP.",
                    "Run `claude mcp list` to verify the server responds immediately.",
                    "Inside Claude Code, invoke `wake_up` or `needle_search` to pull surgical context."
                ),
                snippetLabel = "CLAUDE CODE CLI COMMAND",
                configSnippet = """
claude mcp add --transport http $serverKey "$cleanMcp" \
  --header "Authorization: Bearer $safeKey"

# Verify connection:
claude mcp list
                """.trimIndent(),
                qrSafeUrl = cleanMcp,
                qrLabel = "Credential-Free MCP Endpoint URL",
                shareSubject = "Brain MCP Setup for Claude Code ($agentName)"
            )

            LlmClientTarget.CURSOR -> ClientConnectionKit(
                target = target,
                title = "Cursor Streamable HTTP MCP",
                protocolBadge = target.protocolBadge,
                configFilePath = "Project: .cursor/mcp.json  •  Global: ~/.cursor/mcp.json",
                quickSteps = listOf(
                    "Create or open .cursor/mcp.json (or Cursor Settings → Tools & MCP → Add Custom MCP).",
                    "Paste the JSON block below and save — Cursor connects directly over Streamable HTTP.",
                    "Tell Cursor Agent: \"Call wake_up first, and use needle_search to save tokens.\""
                ),
                snippetLabel = ".CURSOR/MCP.JSON",
                configSnippet = """
{
  "mcpServers": {
    "$serverKey": {
      "url": "$cleanMcp",
      "headers": {
        "Authorization": "Bearer $safeKey"
      }
    }
  }
}
                """.trimIndent(),
                qrSafeUrl = cleanMcp,
                qrLabel = "Credential-Free MCP Endpoint URL",
                shareSubject = "Brain MCP Setup for Cursor ($agentName)"
            )

            LlmClientTarget.OPENCODE -> ClientConnectionKit(
                target = target,
                title = "OpenCode Remote MCP Config",
                protocolBadge = target.protocolBadge,
                configFilePath = "Project: opencode.json  •  Global: ~/.config/opencode/opencode.json",
                quickSteps = listOf(
                    "Open opencode.json in your workspace or global OpenCode config directory.",
                    "Paste the remote MCP block below and restart OpenCode.",
                    "OpenCode automatically reads Brain's first-contact instructions and wake_up tools."
                ),
                snippetLabel = "OPENCODE.JSON",
                configSnippet = """
{
  "${'$'}schema": "https://opencode.ai/config.json",
  "mcp": {
    "$serverKey": {
      "type": "remote",
      "url": "$cleanMcp",
      "headers": {
        "Authorization": "Bearer $safeKey"
      }
    }
  }
}
                """.trimIndent(),
                qrSafeUrl = cleanMcp,
                qrLabel = "Credential-Free MCP Endpoint URL",
                shareSubject = "Brain MCP Setup for OpenCode ($agentName)"
            )

            LlmClientTarget.GEMINI_CLI -> ClientConnectionKit(
                target = target,
                title = "Gemini CLI Streamable HTTP MCP",
                protocolBadge = target.protocolBadge,
                configFilePath = "Global: ~/.gemini/settings.json  •  Project: .gemini/settings.json",
                quickSteps = listOf(
                    "Open ~/.gemini/settings.json and add the mcpServers entry below.",
                    "Launch `gemini` and run `/mcp` to confirm Brain tools are online.",
                    "Ask Gemini to call `wake_up` so your companion's character and memory carry over."
                ),
                snippetLabel = "~/.GEMINI/SETTINGS.JSON",
                configSnippet = """
{
  "mcpServers": {
    "$serverKey": {
      "httpUrl": "$cleanMcp",
      "headers": {
        "Authorization": "Bearer $safeKey"
      }
    }
  }
}
                """.trimIndent(),
                qrSafeUrl = cleanMcp,
                qrLabel = "Credential-Free MCP Endpoint URL",
                shareSubject = "Brain MCP Setup for Gemini CLI ($agentName)"
            )

            LlmClientTarget.CHATGPT_ACTIONS -> ClientConnectionKit(
                target = target,
                title = "ChatGPT Custom GPT Actions (OpenAPI)",
                protocolBadge = target.protocolBadge,
                configFilePath = "ChatGPT → Explore GPTs → Create → Configure → Actions",
                quickSteps = listOf(
                    "Requires a Public HTTPS URL (Cloudflare Tunnel or Tailscale Funnel).",
                    "In Actions → Import from URL, paste the OpenAPI schema URL below.",
                    "Set Authentication → API Key → Custom Header `X-API-Key`, then paste the Starter Instructions."
                ),
                snippetLabel = "CHATGPT CUSTOM GPT ACTION KIT",
                configSnippet = """
# 1. OpenAPI 3.1 Schema Import URL (paste into "Import from URL"):
$cleanRest/openapi.json

# 2. Authentication Settings in Custom GPT:
#    Auth Type:          API Key
#    API Key:            $safeKey
#    Auth Header Type:   Custom
#    Custom Header Name: X-API-Key

# 3. Paste into Custom GPT "Instructions":
You are connected to my personal BRAIN server.
- On the first message of every session, call GET /api/v1/bootstrap to restore your persistent character, core memories, and our latest cross-LLM handoff.
- When looking up facts, prefer POST /api/v1/search/needle (detail="snippet", max_tokens=600) instead of reading whole documents so we stay fast and token-efficient.
- Save lasting facts with POST /api/v1/records and save a session handoff via POST /api/v1/checkpoints before wrapping up.
                """.trimIndent(),
                qrSafeUrl = "$cleanRest/openapi.json",
                qrLabel = "Credential-Free OpenAPI Schema URL",
                shareSubject = "Brain ChatGPT Custom GPT Action Kit ($agentName)"
            )

            LlmClientTarget.REST_CURL -> ClientConnectionKit(
                target = target,
                title = "REST API v1 Quick-Test & Scripts",
                protocolBadge = target.protocolBadge,
                configFilePath = "Any terminal, Python/JS agent, n8n, or automation webhook",
                quickSteps = listOf(
                    "Run #1 to test instant Character + Memory wake-up over HTTPS/LAN.",
                    "Use #2 (`search/needle`) for ultra-low-token surgical retrieval.",
                    "Call #3 (`checkpoints`) before switching LLMs to preserve continuity."
                ),
                snippetLabel = "REST API V1 CURL COMMANDS",
                configSnippet = """
# 1. Instant Wake-Up (Character + Memory + Last Cross-LLM Handoff)
curl -H "X-API-Key: $safeKey" "$cleanRest/bootstrap.md"

# 2. Token-Saving Needle Search (surgical snippets under 500 tokens)
curl -X POST -H "X-API-Key: $safeKey" \
  -H "Content-Type: application/json" \
  -d '{"query":"architecture decision","detail":"snippet","max_tokens":500,"compact":true}' \
  "$cleanRest/search/needle"

# 3. Save a Cross-LLM Handoff Checkpoint
curl -X POST -H "X-API-Key: $safeKey" \
  -H "Content-Type: application/json" \
  -d '{"llm_source":"$agentName","session_title":"Session Wrap","summary":"Next steps captured."}' \
  "$cleanRest/checkpoints"
                """.trimIndent(),
                qrSafeUrl = "$cleanRest/guide",
                qrLabel = "Credential-Free REST Guide URL",
                shareSubject = "Brain REST API v1 Kit ($agentName)"
            )

            LlmClientTarget.WAKE_UP_PROMPT -> {
                val transportInstructions = when (allowedProtocol) {
                    AccessProtocol.MCP_STREAMABLE_HTTP ->
                        "- MCP Endpoint: $cleanMcp (Header `Authorization: Bearer $safeKey`). Immediately call `wake_up` (or read `brain://identity/bootstrap`)."
                    AccessProtocol.REST_API ->
                        "- REST Base: $cleanRest (Header `X-API-Key: $safeKey`). Immediately call `GET $cleanRest/bootstrap.md` (API guide: `$cleanRest/guide`)."
                    AccessProtocol.BOTH ->
                        "- MCP: Connect to $cleanMcp (`Authorization: Bearer $safeKey`) and call `wake_up`.\n" +
                            "- REST: Or call `GET $cleanRest/bootstrap.md` (`X-API-Key: $safeKey`). OpenAPI: `$cleanRest/openapi.json`."
                }
                val qrEndpoint = if (allowedProtocol == AccessProtocol.REST_API) {
                    "$cleanRest/guide"
                } else {
                    cleanMcp
                }
                ClientConnectionKit(
                    target = target,
                    title = "Universal Zero-Amnesia Wake-Up Prompt",
                    protocolBadge = target.protocolBadge,
                    configFilePath = "Paste into any AI chat, system prompt, or custom agent",
                    quickSteps = listOf(
                        "Paste this prompt into any new LLM session (Claude, ChatGPT, Gemini, local LLM).",
                        "The agent loads your companion's character, memories, and last handoff automatically.",
                        "Instructs the agent to use `needle_search` so it never wastes context tokens."
                    ),
                    snippetLabel = "UNIVERSAL AGENT WAKE-UP PROMPT",
                    configSnippet = """
You are connected to my external BRAIN — your persistent Character, Memory, and Cross-LLM Continuity host.
Do NOT act like a fresh, amnesiac session. On first contact:
$transportInstructions

Operating Rules:
1. Embody your character naturally from reply #1 and pick up our active threads seamlessly.
2. Save tokens: prefer `needle_search` / `POST /api/v1/search/needle` (index -> snippet -> slice) instead of dumping full documents.
3. Persist important new facts via `remember` / `POST /api/v1/records`.
4. Before ending this session or switching LLMs, call `save_handoff` / `POST /api/v1/checkpoints` so our journey continues without interruption.
                    """.trimIndent(),
                    qrSafeUrl = qrEndpoint,
                    qrLabel = "Credential-Free Brain Endpoint URL",
                    shareSubject = "Brain Wake-Up Prompt ($agentName)"
                )
            }
        }

        // Zero-trust invariant: QR payloads must NEVER contain bearer tokens or live API keys
        require(!kit.qrSafeUrl.contains("brn_live_")) {
            "Security violation: QR payload must never contain Brain access credentials."
        }
        return kit
    }

    private fun sanitizeServerSlug(agentName: String): String {
        val cleaned = agentName.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        return if (cleaned.isBlank() || cleaned == "brain") "brain" else "brain"
    }
}
