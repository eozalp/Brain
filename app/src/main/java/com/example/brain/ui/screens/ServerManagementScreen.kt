package com.example.brain.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.BindMode
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.ServerConfig
import com.example.brain.core.model.ServerRuntimeState
import com.example.brain.protocol.McpToolRegistry
import com.example.brain.ui.components.MonoCodeBlock
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.brain.ui.components.formatTimestamp
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianSurface

@Composable
fun ServerManagementScreen(
    config: ServerConfig,
    state: ServerRuntimeState,
    diagnostics: NetworkDiagnosticsInfo,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onSaveConfig: (ServerConfig) -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onShareMcp: () -> Unit
) {
    val context = LocalContext.current
    var portText by remember(config.port) { mutableStateOf(config.port.toString()) }
    var bindMode by remember(config.bindMode) { mutableStateOf(config.bindMode) }
    var mcpEnabled by remember(config.mcpEnabled) { mutableStateOf(config.mcpEnabled) }
    var restApiEnabled by remember(config.restApiEnabled) { mutableStateOf(config.restApiEnabled) }
    var proxyUrl by remember(config.publicProxyBaseUrl) { mutableStateOf(config.publicProxyBaseUrl) }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onStartServer()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            SectionHeader(
                title = "Network Server Host",
                subtitle = "MCP Streamable HTTP (${McpToolRegistry.MCP_PROTOCOL_VERSION}) & REST API v1",
                trailing = {
                    IconButton(
                        onClick = onRefreshDiagnostics,
                        modifier = Modifier.testTag("server_refresh_diag")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.cd_refresh))
                    }
                }
            )
        }

        // Live Host Control
        item {
            ObsidianCard(
                borderColor = if (state.isRunning) EmeraldSignal.copy(alpha = 0.5f) else ElectricCyan.copy(alpha = 0.35f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        StatusPill(
                            label = if (state.isRunning) "RUNNING • PORT ${state.port}" else "STOPPED",
                            color = if (state.isRunning) EmeraldSignal else AmberWarn,
                            containerColor = if (state.isRunning) EmeraldContainer else AmberContainer
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (state.isRunning) {
                                "Started ${formatTimestamp(state.startedAt)} • ${state.totalHandledRequests} reqs handled"
                            } else {
                                "Start foreground host to accept authenticated MCP & REST agents."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = {
                            if (state.isRunning) {
                                onStopServer()
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                onStartServer()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.isRunning) CrimsonAlert else ElectricCyan
                        ),
                        modifier = Modifier.testTag("server_start_stop_button")
                    ) {
                        Icon(
                            if (state.isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.isRunning) "Stop" else "Start")
                    }
                }
                if (!state.lastError.isNullOrBlank()) {
                    Text(
                        text = "Last error: ${state.lastError}",
                        style = MaterialTheme.typography.bodySmall,
                        color = CrimsonAlert
                    )
                }
            }
        }

        // Network Bind & Protocol Configuration
        item {
            ObsidianCard(containerColor = ObsidianSurface) {
                Text("Transport & API Protocols", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("MCP Streamable HTTP (/mcp)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "JSON-RPC tools, resources & initialize instructions",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = mcpEnabled,
                        onCheckedChange = { mcpEnabled = it },
                        modifier = Modifier.testTag("server_toggle_mcp")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("REST API v1 (/api/v1)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Network API Key (X-API-Key / Bearer) + /guide & OpenAPI",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = restApiEnabled,
                        onCheckedChange = { restApiEnabled = it },
                        modifier = Modifier.testTag("server_toggle_rest")
                    )
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BindMode.entries) { mode ->
                        FilterChip(
                            selected = bindMode == mode,
                            onClick = { bindMode = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("HTTP Port (1024–65535)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = proxyUrl,
                    onValueChange = { proxyUrl = it },
                    label = { Text("Public HTTPS Reverse Proxy URL (optional)") },
                    placeholder = { Text("https://brain.your-domain.example") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val parsedPort = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: 8765
                            onSaveConfig(
                                config.copy(
                                    port = parsedPort,
                                    bindMode = bindMode,
                                    mcpEnabled = mcpEnabled,
                                    restApiEnabled = restApiEnabled,
                                    publicProxyBaseUrl = proxyUrl
                                )
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("server_save_config_button")
                    ) {
                        Text("Save Host Config")
                    }
                    OutlinedButton(
                        onClick = onShareMcp,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("server_share_mcp_button")
                    ) {
                        Text("Share Access")
                    }
                }
            }
        }

        // First-Contact Agent Navigation Guide Info
        item {
            ObsidianCard(
                containerColor = ObsidianSurface,
                borderColor = ElectricCyan.copy(alpha = 0.35f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Explore, contentDescription = null, tint = ElectricCyan)
                    Text("First-Contact Agent Navigation", style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = "Connecting agents automatically learn their permitted projects, capabilities, and workflow on first contact without exposing vault contents.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MonoCodeBlock(
                    label = "AGENT DISCOVERY SURFACES",
                    text = buildString {
                        appendLine("Public Hint : GET / (protocol endpoints + auth headers)")
                        appendLine("REST Guide  : GET /api/v1/guide (header: X-API-Key: <key>)")
                        appendLine("OpenAPI 3.1 : GET /api/v1/openapi.json")
                        append("MCP Init    : initialize.instructions + resource brain://navigation/guide")
                    }
                )
            }
        }

        // Network & Tailscale Diagnostics
        item {
            ObsidianCard(containerColor = ObsidianSurface) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Lan, contentDescription = null, tint = ElectricCyan)
                    Text("Local Network (LAN)", style = MaterialTheme.typography.titleMedium)
                }
                val lanHosts = diagnostics.lanAddresses.ifEmpty { listOf("127.0.0.1") }
                val lanText = lanHosts.joinToString("\n") { host ->
                    buildList {
                        if (config.mcpEnabled) add("MCP  http://$host:${config.port}/mcp")
                        if (config.restApiEnabled) add("REST http://$host:${config.port}/api/v1")
                    }.ifEmpty { listOf("Both protocols disabled") }.joinToString("\n")
                }
                MonoCodeBlock(text = lanText, label = "DETECTED LAN ENDPOINTS")
            }
        }

        item {
            ObsidianCard(
                containerColor = ObsidianSurface,
                borderColor = if (diagnostics.tailscaleDetected) EmeraldSignal.copy(alpha = 0.45f) else AmberWarn.copy(alpha = 0.4f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.VpnLock, contentDescription = null, tint = ElectricCyan)
                        Text("Tailscale Tailnet", style = MaterialTheme.typography.titleMedium)
                    }
                    StatusPill(
                        label = if (diagnostics.tailscaleDetected) "CONNECTED" else "NOT DETECTED",
                        color = if (diagnostics.tailscaleDetected) EmeraldSignal else AmberWarn,
                        containerColor = if (diagnostics.tailscaleDetected) EmeraldContainer else AmberContainer,
                        showDot = false
                    )
                }
                if (diagnostics.tailscaleAddress != null) {
                    val tsLines = buildList {
                        if (config.mcpEnabled) add("MCP  http://${diagnostics.tailscaleAddress}:${config.port}/mcp")
                        if (config.restApiEnabled) add("REST http://${diagnostics.tailscaleAddress}:${config.port}/api/v1")
                    }.ifEmpty { listOf("Both protocols disabled") }.joinToString("\n")
                    MonoCodeBlock(
                        text = tsLines,
                        label = "TAILNET ENDPOINTS (100.64.0.0/10 — NO PUBLIC PORT)"
                    )
                }
                if (diagnostics.vpnConflictWarning != null) {
                    Text(
                        text = diagnostics.vpnConflictWarning,
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberWarn
                    )
                }
            }
        }

        // Public HTTPS Tunnel / Proxy Guide
        item {
            ObsidianCard(containerColor = ObsidianSurface) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Public, contentDescription = null, tint = ElectricCyan)
                    Text("Public Internet (HTTPS Only)", style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = "Never expose cleartext HTTP directly to the public internet. Terminate TLS 1.3 via Caddy or Cloudflare Tunnel forwarding to Brain's Tailnet/LAN endpoint.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MonoCodeBlock(
                    label = "CADDY REVERSE PROXY SNIPPET",
                    text = """
brain.example.com {
  reverse_proxy ${diagnostics.tailscaleAddress ?: "100.64.x.y"}:${config.port}
}
                    """.trimIndent()
                )
            }
        }

        // Android Background & Battery Restrictions
        item {
            ObsidianCard(containerColor = ObsidianSurface) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = if (diagnostics.batteryOptimizationIgnored) Icons.Outlined.CheckCircle else Icons.Outlined.BatteryAlert,
                            contentDescription = null,
                            tint = if (diagnostics.batteryOptimizationIgnored) EmeraldSignal else AmberWarn
                        )
                        Text("Android Doze & Background Hosting", style = MaterialTheme.typography.titleMedium)
                    }
                }
                Text(
                    text = if (diagnostics.batteryOptimizationIgnored) {
                        "Battery optimization is disabled for Brain. Foreground MCP service stays resilient while backgrounded (Android 15 dataSync 6h timeout handled gracefully)."
                    } else {
                        "Android Doze mode can throttle background sockets when the screen turns off. Exempt Brain from battery optimizations if hosting MCP continuously."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!diagnostics.batteryOptimizationIgnored) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                context.startActivity(intent)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Android Battery Settings")
                    }
                }
                Text(
                    text = "Transport note: Android hosts MCP Streamable HTTP (/mcp). Desktop/CLI builds additionally expose stdio transport.",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
