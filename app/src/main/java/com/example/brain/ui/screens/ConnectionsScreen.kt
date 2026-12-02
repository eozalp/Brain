package com.example.brain.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.CreatedProfileResult
import com.example.brain.core.model.ProfileStatus
import com.example.brain.ui.components.EmptyStateCard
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
import com.example.ui.theme.ObsidianSurface

@Composable
fun ConnectionsScreen(
    profiles: List<AccessProfile>,
    rotatedTokenDialog: CreatedProfileResult?,
    onShareMcp: () -> Unit,
    onPauseResume: (String, ProfileStatus) -> Unit,
    onRevoke: (String) -> Unit,
    onRotateToken: (String) -> Unit,
    onEditPermissions: (String) -> Unit,
    onViewLogs: () -> Unit,
    onDismissRotatedToken: () -> Unit
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionHeader(
                title = "Agent Connections",
                subtitle = "Independent MCP & REST API profiles with instant revocation",
                trailing = {
                    Button(
                        onClick = onShareMcp,
                        modifier = Modifier.testTag("connections_share_button")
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
                    body = "Create an independent access profile for OpenCode, Claude, Gemini, or REST API clients. Each key has its own protocol, permissions, scope, and instant revocation.",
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

                    // Row 1: Pause/Resume, Rotate Token, Edit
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
                                .height(44.dp)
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
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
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
                                .height(44.dp)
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
                                .height(44.dp)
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
                                .height(44.dp)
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

    if (rotatedTokenDialog != null) {
        AlertDialog(
            onDismissRequest = onDismissRotatedToken,
            title = { Text("New Rotated Token (Shown Once)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Prior token for ${rotatedTokenDialog.profile.agentName} has been invalidated immediately.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = rotatedTokenDialog.oneTimePlaintextToken,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = ElectricCyan
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        copyToClipboard(context, "Brain Rotated Token", rotatedTokenDialog.oneTimePlaintextToken)
                        onDismissRotatedToken()
                    }
                ) { Text("Copy & Close") }
            },
            dismissButton = {
                TextButton(onClick = onDismissRotatedToken) { Text("Dismiss") }
            }
        )
    }
}
