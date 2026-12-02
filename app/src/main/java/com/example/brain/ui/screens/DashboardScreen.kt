package com.example.brain.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.ApprovalStatus
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.AuditOutcome
import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.ConflictStatus
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.PendingApproval
import com.example.brain.core.model.ProfileStatus
import com.example.brain.core.model.ServerConfig
import com.example.brain.core.model.ServerRuntimeState
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.MetricTile
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.brain.ui.components.formatTimestamp
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletSemantic

@Composable
fun DashboardScreen(
    serverState: ServerRuntimeState,
    serverConfig: ServerConfig,
    diagnostics: NetworkDiagnosticsInfo,
    records: List<KnowledgeRecord>,
    profiles: List<AccessProfile>,
    conflicts: List<ConflictRecord>,
    auditLogs: List<AuditLogEntry>,
    pendingApprovals: List<PendingApproval>,
    personas: List<AgentPersona>,
    checkpoints: List<SessionCheckpoint>,
    onToggleServer: () -> Unit,
    onShareMcp: () -> Unit,
    onNewRecord: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenActivity: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenServer: () -> Unit,
    onOpenKnowledge: () -> Unit,
    onOpenGraph: () -> Unit,
    onOpenIdentity: () -> Unit,
    onResolveApproval: (id: String, approve: Boolean) -> Unit
) {
    val activeProfiles = profiles.count { it.status == ProfileStatus.ACTIVE && !it.isExpired() }
    val openConflicts = conflicts.count { it.status == ConflictStatus.OPEN }
    val deniedCount = auditLogs.count { it.outcome == AuditOutcome.DENIED }
    val activePendingApprovals = pendingApprovals.filter { it.status == ApprovalStatus.PENDING }
    val activePersona = personas.firstOrNull { it.isActive } ?: personas.firstOrNull()
    val latestCheckpoint = checkpoints.firstOrNull()
    val primaryHost = diagnostics.tailscaleAddress ?: diagnostics.lanAddresses.firstOrNull() ?: "127.0.0.1"
    val mcpEndpoint = "http://$primaryHost:${serverState.port}/mcp"
    val restEndpoint = "http://$primaryHost:${serverState.port}/api/v1"
    val protocolHeadline = when {
        serverConfig.mcpEnabled && serverConfig.restApiEnabled -> "MCP & REST API Host"
        serverConfig.restApiEnabled -> "REST API v1 Host"
        else -> "MCP Streamable HTTP Host"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "BRAIN",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Self-Hosted AI Knowledge Infrastructure",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(
                    label = if (serverState.isRunning) "HOST ONLINE" else "HOST IDLE",
                    color = if (serverState.isRunning) EmeraldSignal else AmberWarn,
                    containerColor = if (serverState.isRunning) EmeraldContainer else AmberContainer
                )
            }
        }

        // Primary MCP Host Control Card
        item {
            ObsidianCard(
                borderColor = if (serverState.isRunning) EmeraldSignal.copy(alpha = 0.45f) else ElectricCyan.copy(alpha = 0.3f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = protocolHeadline,
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (serverConfig.mcpEnabled) {
                            Text(
                                text = mcpEndpoint,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = ElectricCyan
                            )
                        }
                        if (serverConfig.restApiEnabled) {
                            Text(
                                text = restEndpoint,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = EmeraldSignal
                            )
                        }
                    }
                    Button(
                        onClick = onToggleServer,
                        modifier = Modifier.testTag("dashboard_toggle_server_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (serverState.isRunning) CrimsonAlert else ElectricCyan
                        )
                    ) {
                        Icon(
                            imageVector = if (serverState.isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (serverState.isRunning) "Stop" else "Start")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPill(
                        label = "Deny-by-Default",
                        color = EmeraldSignal,
                        containerColor = EmeraldContainer,
                        showDot = false
                    )
                    StatusPill(
                        label = if (diagnostics.tailscaleDetected) "Tailscale Ready" else "LAN / Loopback",
                        color = if (diagnostics.tailscaleDetected) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                        containerColor = if (diagnostics.tailscaleDetected) ElectricCyanContainer else ObsidianSurface,
                        showDot = false
                    )
                    if (serverConfig.keystoreActive) {
                        StatusPill(
                            label = "Keystore",
                            color = VioletSemantic,
                            containerColor = ObsidianSurface,
                            showDot = false
                        )
                    }
                }
            }
        }

        // Urgent Human-in-the-Loop Destructive Approvals Banner
        if (activePendingApprovals.isNotEmpty()) {
            item {
                ObsidianCard(borderColor = CrimsonAlert.copy(alpha = 0.75f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.GppMaybe, contentDescription = null, tint = CrimsonAlert)
                            Text(
                                text = "Approval Required (${activePendingApprovals.size})",
                                style = MaterialTheme.typography.titleMedium,
                                color = CrimsonAlert
                            )
                        }
                        StatusPill(
                            label = "DESTRUCTIVE GATE",
                            color = CrimsonAlert,
                            containerColor = CrimsonContainer,
                            showDot = true
                        )
                    }
                    activePendingApprovals.take(2).forEach { req ->
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "${req.agentName} (${req.protocol}) wants to delete '${req.targetRecordTitle}'",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onResolveApproval(req.id, true) },
                                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("dashboard_approve_${req.id}")
                                ) {
                                    Text("Approve & Delete")
                                }
                                OutlinedButton(
                                    onClick = { onResolveApproval(req.id, false) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("dashboard_reject_${req.id}")
                                ) {
                                    Text("Reject")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Quick Actions
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onShareMcp,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("dashboard_share_mcp_button")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share Access")
                }
                FilledTonalButton(
                    onClick = onNewRecord,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("dashboard_new_record_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("New Record")
                }
            }
        }

        // Active AI Character & Cross-LLM Continuity Card
        item {
            ObsidianCard(
                borderColor = VioletSemantic.copy(alpha = 0.55f),
                onClick = onOpenIdentity,
                modifier = Modifier.testTag("dashboard_identity_continuity_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "AI character and cross-LLM continuity",
                            tint = VioletSemantic,
                            modifier = Modifier.size(22.dp)
                        )
                        Column {
                            Text(
                                text = activePersona?.name ?: "Define Your AI Character",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = activePersona?.role?.ifBlank { "Portable Character & Memory" }
                                    ?: "Give any LLM your friend's voice & memory",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (activePersona != null) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    StatusPill(
                        label = if (activePersona != null) "ZERO AMNESIA" else "SETUP",
                        color = VioletSemantic,
                        containerColor = VioletContainer,
                        showDot = activePersona != null
                    )
                }
                Text(
                    text = if (latestCheckpoint != null) {
                        "Last handoff: ${latestCheckpoint.llmSource} • ${latestCheckpoint.sessionTitle}"
                    } else {
                        "Tap to configure character, copy Universal Wake-Up Charter, or track cross-LLM handoffs."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Core Infrastructure Metrics Grid
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricTile(
                    label = "Knowledge Records",
                    value = records.size.toString(),
                    icon = Icons.Outlined.Description,
                    accent = ElectricCyan,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenKnowledge
                )
                MetricTile(
                    label = "Active Profiles",
                    value = activeProfiles.toString(),
                    icon = Icons.Outlined.VpnKey,
                    accent = EmeraldSignal,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenConnections
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricTile(
                    label = "Open Conflicts",
                    value = openConflicts.toString(),
                    icon = Icons.Outlined.WarningAmber,
                    accent = if (openConflicts > 0) AmberWarn else EmeraldSignal,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenKnowledge
                )
                MetricTile(
                    label = "Blocked Requests",
                    value = deniedCount.toString(),
                    icon = Icons.Outlined.Security,
                    accent = if (deniedCount > 0) CrimsonAlert else VioletSemantic,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenSecurity
                )
            }
        }

        // Control Center Modules (Direct access to all 12 screens)
        item {
            SectionHeader(
                title = "Control Modules",
                subtitle = "Direct access to administration, security, and telemetry"
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenActivity,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("nav_agent_activity")
                    ) {
                        Icon(Icons.Outlined.Timeline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Activity")
                    }
                    OutlinedButton(
                        onClick = onOpenSecurity,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("nav_security_logs")
                    ) {
                        Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Security")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenBackup,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("nav_backup_restore")
                    ) {
                        Icon(Icons.Outlined.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import / Export")
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("nav_settings")
                    ) {
                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Plugins & Settings")
                    }
                }
                OutlinedButton(
                    onClick = onOpenGraph,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("nav_knowledge_graph")
                ) {
                    Icon(Icons.Outlined.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Interactive Knowledge Graph")
                }
            }
        }

        // Recent Audit Activity
        item {
            SectionHeader(
                title = "Recent Operations",
                subtitle = "Every authorization decision and tool call is logged"
            )
        }

        if (auditLogs.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Filled.Hub,
                    title = "No Agent Traffic Yet",
                    body = "Start the MCP server and use Share MCP to mint a scoped access profile for OpenCode, Claude, Gemini, or custom agents.",
                    actionLabel = "Configure Server",
                    actionTag = "dashboard_configure_server",
                    onAction = onOpenServer
                )
            }
        } else {
            items(auditLogs.take(6), key = { it.id }) { log ->
                val (fg, bg) = when (log.outcome) {
                    AuditOutcome.ALLOWED -> EmeraldSignal to EmeraldContainer
                    AuditOutcome.DENIED -> CrimsonAlert to CrimsonContainer
                    AuditOutcome.ERROR -> AmberWarn to AmberContainer
                }
                ObsidianCard(containerColor = ObsidianSurface) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = log.toolName ?: log.action,
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily)
                        )
                        StatusPill(label = log.outcome.label, color = fg, containerColor = bg, showDot = false)
                    }
                    Text(
                        text = "${log.actor} • ${log.reason}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${formatTimestamp(log.timestamp)} • ${log.clientIp}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
