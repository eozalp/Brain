package com.example.brain.protocol

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.NetworkMethod
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkDiagnostics {
    fun inspect(context: Context): NetworkDiagnosticsInfo {
        val lanAddresses = mutableListOf<String>()
        var tailscaleIp: String? = null

        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isTailscaleCgnat(ip)) {
                            tailscaleIp = ip
                        } else if (isPrivateLan(ip)) {
                            lanAddresses += ip
                        }
                    }
                }
            }
        }

        val vpnActive = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = cm?.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }.getOrDefault(false)

        val vpnWarning = when {
            vpnActive && tailscaleIp == null ->
                "Another Android VPN is occupying the single Android VpnService slot. Disconnect it to activate Tailscale."
            !vpnActive && tailscaleIp == null ->
                "Tailscale interface (100.64.0.0/10) not detected. Start Tailscale Android app for private tailnet access."
            else -> null
        }

        val batteryIgnored = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)

        return NetworkDiagnosticsInfo(
            loopbackAddress = "127.0.0.1",
            lanAddresses = lanAddresses.distinct(),
            tailscaleAddress = tailscaleIp,
            tailscaleDetected = tailscaleIp != null,
            vpnActive = vpnActive,
            vpnConflictWarning = vpnWarning,
            batteryOptimizationIgnored = batteryIgnored
        )
    }

    fun resolveBaseUrl(
        method: NetworkMethod,
        diagnostics: NetworkDiagnosticsInfo,
        port: Int,
        publicProxyBaseUrl: String
    ): String {
        return when (method) {
            NetworkMethod.LOCAL_NETWORK -> {
                val host = diagnostics.lanAddresses.firstOrNull() ?: "127.0.0.1"
                "http://$host:$port"
            }
            NetworkMethod.TAILSCALE -> {
                val host = diagnostics.tailscaleAddress ?: "100.64.x.y"
                "http://$host:$port"
            }
            NetworkMethod.PUBLIC_HTTPS -> {
                val clean = publicProxyBaseUrl.trim().trimEnd('/')
                if (clean.startsWith("https://")) clean else "https://brain.your-domain.example"
            }
        }
    }

    fun resolveEndpointUrl(
        method: NetworkMethod,
        diagnostics: NetworkDiagnosticsInfo,
        port: Int,
        publicProxyBaseUrl: String
    ): String = "${resolveBaseUrl(method, diagnostics, port, publicProxyBaseUrl)}/mcp"

    fun resolveRestBaseUrl(
        method: NetworkMethod,
        diagnostics: NetworkDiagnosticsInfo,
        port: Int,
        publicProxyBaseUrl: String
    ): String = "${resolveBaseUrl(method, diagnostics, port, publicProxyBaseUrl)}/api/v1"

    fun buildRestCurlSnippet(
        restBaseUrl: String,
        apiKeyOrPlaceholder: String
    ): String = """
# 1. Instant Wake-Up (Character + Memory + Last Cross-LLM Handoff)
curl -H "X-API-Key: $apiKeyOrPlaceholder" "$restBaseUrl/bootstrap.md"

# 2. First-contact navigation guide & OpenAPI schema
curl -H "X-API-Key: $apiKeyOrPlaceholder" "$restBaseUrl/guide"

# 3. Save a cross-LLM session handoff before switching models
curl -X POST -H "X-API-Key: $apiKeyOrPlaceholder" \
  -H "Content-Type: application/json" \
  -d '{"llm_source":"MyLLM","session_title":"Session Wrap","summary":"Next steps captured."}' \
  "$restBaseUrl/checkpoints"
    """.trimIndent()

    fun buildFirstContactAgentPrompt(
        restBaseUrl: String,
        mcpEndpointUrl: String,
        apiKeyOrPlaceholder: String
    ): String = """
You are connected to my external BRAIN — your persistent Character, Memory, and Cross-LLM Continuity host.
Do NOT act like a fresh, amnesiac session. On first contact:
- MCP: Connect to $mcpEndpointUrl (Header `Authorization: Bearer $apiKeyOrPlaceholder`) and IMMEDIATELY call `wake_up` (or read `brain://identity/bootstrap`) to restore your character/persona, our shared memories, and our latest cross-LLM session checkpoint.
- REST API: Call GET $restBaseUrl/bootstrap.md (or GET $restBaseUrl/bootstrap) with header `X-API-Key: $apiKeyOrPlaceholder`. Full API map: $restBaseUrl/guide.
Embody your character naturally from reply #1, remember important new facts via `remember` / POST /api/v1/records, and BEFORE ending this session or switching LLMs, call `save_handoff` / POST /api/v1/checkpoints so our journey continues without interruption.
    """.trimIndent()

    fun buildClientConfigSnippet(
        clientName: String,
        endpointUrl: String,
        tokenPlaceholderOrOneTime: String
    ): String {
        return when (clientName.lowercase()) {
            "opencode" -> """
{
  "mcp": {
    "brain": {
      "type": "remote",
      "url": "$endpointUrl",
      "headers": {
        "Authorization": "Bearer $tokenPlaceholderOrOneTime"
      }
    }
  }
}
            """.trimIndent()

            "gemini" -> """
{
  "mcpServers": {
    "brain": {
      "httpUrl": "$endpointUrl",
      "headers": {
        "Authorization": "Bearer $tokenPlaceholderOrOneTime"
      }
    }
  }
}
            """.trimIndent()

            else -> """
{
  "mcpServers": {
    "brain": {
      "transport": "streamable-http",
      "url": "$endpointUrl",
      "headers": {
        "Authorization": "Bearer $tokenPlaceholderOrOneTime"
      }
    }
  }
}
            """.trimIndent()
        }
    }

    private fun isTailscaleCgnat(ip: String): Boolean {
        val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
        return parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
    }

    private fun isPrivateLan(ip: String): Boolean {
        val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        return parts[0] == 10 ||
            (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31)
    }
}
