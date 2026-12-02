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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.AgentRecord
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.AuditOutcome
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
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
fun AgentActivityScreen(
    agents: List<AgentRecord>,
    auditLogs: List<AuditLogEntry>,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    var selectedAgent by remember { mutableStateOf<String?>(null) }

    val filteredLogs = remember(auditLogs, selectedAgent) {
        auditLogs.filter { log ->
            selectedAgent == null || log.actor.equals(selectedAgent, ignoreCase = true)
        }
    }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = { Text("Agent Activity") },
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SectionHeader(
                    title = "Registered Agents (${agents.size})",
                    subtitle = "Live read/write telemetry and MCP tool call history"
                )
            }

            if (agents.isNotEmpty()) {
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = selectedAgent == null,
                                onClick = { selectedAgent = null },
                                label = { Text("All Agents") }
                            )
                        }
                        items(agents, key = { it.id }) { agent ->
                            FilterChip(
                                selected = selectedAgent == agent.name,
                                onClick = { selectedAgent = if (selectedAgent == agent.name) null else agent.name },
                                label = { Text(agent.name) }
                            )
                        }
                    }
                }

                items(agents, key = { it.id }) { agent ->
                    ObsidianCard(containerColor = ObsidianSurface) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(agent.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "${agent.clientType} • Last tool: ${agent.lastTool ?: "None"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            StatusPill(
                                label = "R:${agent.readOps} W:${agent.writeOps}",
                                color = ElectricCyan,
                                containerColor = ObsidianCanvas,
                                showDot = false
                            )
                        }
                        Text(
                            text = "Last seen: ${formatTimestamp(agent.lastSeenAt)} • Capabilities: ${agent.capabilities.joinToString()}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item {
                SectionHeader(
                    title = "Activity Stream",
                    subtitle = "${filteredLogs.size} chronological event(s)"
                )
            }

            if (filteredLogs.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Outlined.Timeline,
                        title = "No Agent Events Yet",
                        body = "When MCP clients connect or execute tools, every read, write, observation, and decision appears here in real time."
                    )
                }
            } else {
                items(filteredLogs.take(60), key = { it.id }) { log ->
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
                                text = "${log.actor} → ${log.toolName ?: log.action}",
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                modifier = Modifier.weight(1f)
                            )
                            StatusPill(label = log.outcome.label, color = fg, containerColor = bg, showDot = false)
                        }
                        Text(
                            text = log.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${formatTimestamp(log.timestamp)} • ${log.clientIp} • ${log.bytesTransferred} B",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
