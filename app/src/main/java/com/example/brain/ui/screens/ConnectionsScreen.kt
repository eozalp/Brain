package com.example.brain.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.CreatedProfileResult
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.ProfileStatus
import com.example.brain.core.model.ServerConfig
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.MultiLlmConnectionKitCard
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.brain.ui.components.copyToClipboard
import com.example.brain.ui.components.formatTimestamp
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionsScreen(
    profiles: List<AccessProfile>,
    serverConfig: ServerConfig,
    diagnostics: NetworkDiagnosticsInfo,
    rotatedTokenDialog: CreatedProfileResult?,
    onShareMcp: () -> Unit,
    onPauseResume: (String, ProfileStatus) -> Unit,
    onRevoke: (String) -> Unit,
    onRotateToken: (String) -> Unit,
    onEditPermissions: (String) -> Unit,
    onViewLogs: () -> Unit,
    onNotifyCopied: (String) -> Unit,
    onDismissRotatedToken: () -> Unit
) {
    val context = LocalContext.current
    var activeKitProfile by remember { mutableStateOf<AccessProfile?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionHeader(
                title = "Agent Connections",
                subtitle = "1-tap multi-LLM kits, scoped tokens & instant revocation",
                trailing = {
                    Button(
                        onClick = onShareMcp,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("connections_share_button")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Share")
                    }
                }
            )
        }

        if (profiles.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Outlined.VpnKey,
                    title = "No Shared Agent Profiles",
                    body = "Create an independent access profile for Claude Desktop, Cursor, OpenCode, Gemini CLI, or ChatGPT Actions. Each key has its own protocol, permissions, scope, and instant revocation.",
                    actionLabel = "Share Agent Access",
                    actionTag = "connections_empty_share",
                    onAction = onShareMcp
                )
            }
        } else {
            items(profiles, key = { it.id }) { profile ->
                val expired = profile.isExpired()
                val online = profile.isOnline()
                val (statusLabel, fg, bg) = when {
                    profile.status == ProfileStatus.REVOKED -> Triple("REVOKED", CrimsonAlert, CrimsonContainer)
                    expired -> Triple("EXPIRED", CrimsonAlert, CrimsonContainer)
                    profile.status == ProfileStatus.PAUSED -> Triple("PAUSED", AmberWarn, AmberContainer)
                    online -> Triple("ONLINE", EmeraldSignal, EmeraldContainer)
                    else -> Triple("READY • OFFLINE", ElectricCyan, ObsidianSurface)
                }

                ObsidianCard(
                    containerColor = ObsidianSurface,
                    borderColor = if (profile.status == ProfileStatus.REVOKED) CrimsonAlert.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outline
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.agentName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "${profile.allowedProtocol.shortLabel} • ${profile.preset.label} • ${profile.networkMethod.label}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(label = statusLabel, color = fg, containerColor = bg)
                    }

                    Text(
                        text = "Token: ${profile.tokenPrefix}  |  Expires: ${if (profile.expiresAt == null) "Never" else formatTimestamp(profile.expiresAt)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Permissions: ${profile.permissions.size} active  •  Scope: ${profile.scope.summary()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Last tool: ${profile.lastTool ?: "None"}  •  Last active: ${formatTimestamp(profile.lastUsedAt)}  •  Reads: ${profile.readCount}  •  Writes: ${profile.writeCount}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Primary 1-Tap Connection Kit button
                    FilledTonalButton(
                        onClick = { activeKitProfile = profile },
                        enabled = profile.status != ProfileStatus.REVOKED,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("conn_kit_${profile.id}")
                    ) {
                        Icon(
                            Icons.Outlined.QrCode2,
                            contentDescription = stringResource(R.string.cd_connection_kit),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("1-Tap Connect Kit (Claude, Cursor, Gemini, ChatGPT)")
                    }

                    // Row 1: Pause/Resume, Rotate Token
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val nextStatus = if (profile.status == ProfileStatus.ACTIVE) ProfileStatus.PAUSED else ProfileStatus.ACTIVE
                        OutlinedButton(
                            onClick = { onPauseResume(profile.id, nextStatus) },
                            enabled = profile.status != ProfileStatus.REVOKED,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("conn_pause_${profile.id}")
                        ) {
                            Icon(
                                if (profile.status == ProfileStatus.ACTIVE) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (profile.status == ProfileStatus.ACTIVE) "Pause" else "Resume")
                        }
                        OutlinedButton(
                            onClick = { onRotateToken(profile.id) },
                            enabled = profile.status != ProfileStatus.REVOKED,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("conn_rotate_${profile.id}")
                        ) {
                            Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Rotate")
                        }
                    }

                    // Row 2: Edit Permissions, Logs, Revoke
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onEditPermissions(profile.id) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("conn_edit_${profile.id}")
                        ) {
                            Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Perms")
                        }
                        OutlinedButton(
                            onClick = onViewLogs,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.Outlined.ReceiptLong, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Logs")
                        }
                        Button(
                            onClick = { onRevoke(profile.id) },
                            enabled = profile.status != ProfileStatus.REVOKED,
                            colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("conn_revoke_${profile.id}")
                        ) {
                            Icon(Icons.Outlined.Block, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Revoke")
                        }
                    }
                }
            }
        }
    }

    // Bottom sheet: 1-Tap Multi-LLM Connection Kit for an existing profile
    val kitTarget = activeKitProfile
    if (kitTarget != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { activeKitProfile = null },
            sheetState = sheetState,
            containerColor = ObsidianCanvas
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(kitTarget.agentName, style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "${kitTarget.allowedProtocol.label} • Token ${kitTarget.tokenPrefix}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusPill(
                        label = kitTarget.preset.label,
                        color = ElectricCyan,
                        containerColor = ObsidianSurface,
                        showDot = false
                    )
                }

                MultiLlmConnectionKitCard(
                    agentName = kitTarget.agentName,
                    allowedProtocol = kitTarget.allowedProtocol,
                    defaultNetworkMethod = kitTarget.networkMethod,
                    serverConfig = serverConfig,
                    diagnostics = diagnostics,
                    oneTimePlaintextToken = null,
                    showQrByDefault = false,
                    onCopied = onNotifyCopied,
                    onRotateRequested = {
                        val id = kitTarget.id
                        activeKitProfile = null
                        onRotateToken(id)
                    }
                )

                Button(
                    onClick = { activeKitProfile = null },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("conn_kit_sheet_close")
                ) {
                    Text("Close")
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    // Bottom sheet: Rotated One-Time Key + Immediate 1-Tap Multi-LLM Connection Kit
    if (rotatedTokenDialog != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismissRotatedToken,
            sheetState = sheetState,
            containerColor = ObsidianCanvas
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ObsidianCard(borderColor = AmberWarn.copy(alpha = 0.6f)) {
                    Text(
                        text = "New Rotated Key (Shown Once)",
                        style = MaterialTheme.typography.titleMedium,
                        color = AmberWarn
                    )
                    Text(
                        text = "Prior token for ${rotatedTokenDialog.profile.agentName} has been invalidated immediately. Copy your key or grab a ready-to-paste client kit below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = rotatedTokenDialog.oneTimePlaintextToken,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = ElectricCyan
                    )
                    OutlinedButton(
                        onClick = {
                            copyToClipboard(context, "Brain Rotated Key", rotatedTokenDialog.oneTimePlaintextToken)
                            onNotifyCopied("Rotated API Key")
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("rotated_copy_key_button")
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Raw Key Only")
                    }
                }

                MultiLlmConnectionKitCard(
                    agentName = rotatedTokenDialog.profile.agentName,
                    allowedProtocol = rotatedTokenDialog.profile.allowedProtocol,
                    defaultNetworkMethod = rotatedTokenDialog.profile.networkMethod,
                    serverConfig = serverConfig,
                    diagnostics = diagnostics,
                    oneTimePlaintextToken = rotatedTokenDialog.oneTimePlaintextToken,
                    showQrByDefault = false,
                    onCopied = onNotifyCopied
                )

                Button(
                    onClick = onDismissRotatedToken,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("rotated_done_button")
                ) {
                    Text("Done & Conceal Key")
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
