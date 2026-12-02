package com.example.brain.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Architecture
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.PluginDescriptor
import com.example.brain.core.model.PluginKind
import com.example.brain.core.model.ServerConfig
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletSemantic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    config: ServerConfig,
    plugins: List<PluginDescriptor>,
    pluginProbeStatus: Map<String, String>,
    onTogglePlugin: (String, Boolean) -> Unit,
    onRegisterPlugin: (name: String, endpointUrl: String, capabilitiesCsv: String) -> Unit,
    onProbePlugin: (PluginDescriptor) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    var showAddConnectorDialog by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = { Text("Plugins & Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Security Invariants
            item {
                ObsidianCard(borderColor = EmeraldSignal.copy(alpha = 0.45f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Lock, contentDescription = null, tint = EmeraldSignal)
                        Text("Mandatory Security Invariants", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "• Deny-by-default server-side authorization (locked ON)\n" +
                            "• Salted SHA-256 token hashing + constant-time verification\n" +
                            "• Android Keystore AES-256-GCM: ${if (config.keystoreActive) "Hardware Active" else "Software Fallback"}\n" +
                            "• Human-in-the-loop approval queue for destructive operations\n" +
                            "• Zero plaintext tokens in audit logs or QR codes\n" +
                            "• Zero dynamic native/DEX code loading (Google Play compliant)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Plugin Control Center
            item {
                SectionHeader(
                    title = "Pluggable Modules (${plugins.size})",
                    subtitle = "Built-in modules and declarative external HTTP/MCP connectors",
                    trailing = {
                        OutlinedButton(
                            onClick = { showAddConnectorDialog = true },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("settings_add_connector_button")
                        ) {
                            Icon(Icons.Outlined.AddLink, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Connector")
                        }
                    }
                )
            }

            items(plugins, key = { it.id }) { plugin ->
                val probeStatus = pluginProbeStatus[plugin.id]
                ObsidianCard(containerColor = ObsidianSurface) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Extension, contentDescription = null, tint = ElectricCyan)
                                Text(plugin.name, style = MaterialTheme.typography.titleSmall)
                            }
                            Text(
                                text = "${plugin.kind.label} • v${plugin.version}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = plugin.enabled,
                            onCheckedChange = { onTogglePlugin(plugin.id, it) },
                            modifier = Modifier.testTag("plugin_toggle_${plugin.id}")
                        )
                    }
                    StatusPill(
                        label = "Capabilities: ${plugin.capabilities.joinToString()}",
                        color = ElectricCyan,
                        containerColor = ElectricCyanContainer,
                        showDot = false
                    )
                    if (plugin.endpointOrPath.isNotBlank()) {
                        Text(
                            text = "Endpoint: ${plugin.endpointOrPath}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = ElectricCyan
                        )
                    }
                    Text(
                        text = "Sandbox: ${plugin.sandboxPolicy}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (plugin.kind == PluginKind.EXTERNAL_MCP) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = probeStatus ?: "Ready for HTTP health probe",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (probeStatus?.startsWith("HTTP 2") == true) EmeraldSignal else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = { onProbePlugin(plugin) },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("plugin_probe_${plugin.id}")
                            ) {
                                Icon(Icons.Outlined.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Probe")
                            }
                        }
                    }
                }
            }

            // Embedded Architecture Decision Summary (ADR-001)
            item {
                ObsidianCard(containerColor = ObsidianSurface) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Architecture, contentDescription = null, tint = VioletSemantic)
                        Text("ADR-001: Architecture & Roadmap", style = MaterialTheme.typography.titleMedium)
                    }
                    StatusPill(
                        label = "5-Layer Decoupled Core • Offline-First",
                        color = VioletSemantic,
                        containerColor = VioletContainer,
                        showDot = false
                    )
                    Text(
                        text = "Android Host: Kotlin + Jetpack Compose + Material 3 + Room SQLite (FTS4 WAL) + Coroutines MCP Streamable HTTP (2025-03-26) + REST API v1 + Android Foreground Service.\n\n" +
                            "Cross-Platform Single Binary Roadmap: Pure-Kotlin :brain-core compiles to single executables via GraalVM Native Image / Kotlin Native (with stdio + Streamable HTTP) or swaps with a Rust UniFFI core sharing the identical SQLite schema and 26-permission authorization engine.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showAddConnectorDialog) {
        var name by remember { mutableStateOf("") }
        var endpointUrl by remember { mutableStateOf("http://127.0.0.1:8787/") }
        var capabilities by remember { mutableStateOf("mcp-connector, retrieval, sync") }
        AlertDialog(
            onDismissRequest = { showAddConnectorDialog = false },
            title = { Text("Register External Connector") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Declarative remote MCP/HTTP connectors run out-of-process over HTTP(S) with zero dynamic code loading.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Connector Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = endpointUrl,
                        onValueChange = { endpointUrl = it },
                        label = { Text("HTTP(S) Endpoint URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = capabilities,
                        onValueChange = { capabilities = it },
                        label = { Text("Capabilities (comma separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRegisterPlugin(name, endpointUrl, capabilities)
                        showAddConnectorDialog = false
                    }
                ) { Text("Register") }
            },
            dismissButton = {
                TextButton(onClick = { showAddConnectorDialog = false }) { Text("Cancel") }
            }
        )
    }
}
