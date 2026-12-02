package com.example.brain.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.ApprovalStatus
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.AuditOutcome
import com.example.brain.core.model.PendingApproval
import com.example.brain.ui.SecurityCheckResult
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
fun SecurityAuditScreen(
    auditLogs: List<AuditLogEntry>,
    pendingApprovals: List<PendingApproval>,
    selfTestResults: List<SecurityCheckResult>,
    isRunningSelfTest: Boolean,
    onRunSelfTest: () -> Unit,
    onResolveApproval: (id: String, approve: Boolean) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    var outcomeFilter by remember { mutableStateOf<AuditOutcome?>(null) }
    var search by remember { mutableStateOf("") }
    val activeApprovals = remember(pendingApprovals) {
        pendingApprovals.filter { it.status == ApprovalStatus.PENDING }
    }

    val filtered = remember(auditLogs, outcomeFilter, search) {
        auditLogs.filter { entry ->
            (outcomeFilter == null || entry.outcome == outcomeFilter) &&
                (search.isBlank() ||
                    entry.actor.contains(search, true) ||
                    entry.reason.contains(search, true) ||
                    (entry.toolName?.contains(search, true) == true))
        }
    }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = { Text("Security & Audit Logs") },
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
            // Live Direct MCP HTTP Security Verification Harness
            item {
                ObsidianCard(borderColor = ElectricCyan.copy(alpha = 0.45f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Security, contentDescription = null, tint = ElectricCyan)
                        Text("Direct MCP Authorization Self-Test", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "Sends real unauthorized, out-of-permission, and revoked HTTP POST requests directly to /mcp on loopback and verifies server-side enforcement.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onRunSelfTest,
                        enabled = !isRunningSelfTest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("security_run_self_test_button")
                    ) {
                        if (isRunningSelfTest) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Running Direct HTTP Security Checks...")
                        } else {
                            Text("Run Direct MCP Security Test")
                        }
                    }
                    if (selfTestResults.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            selfTestResults.forEach { check ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (check.passed) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                        contentDescription = null,
                                        tint = if (check.passed) EmeraldSignal else CrimsonAlert,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column {
                                        Text(check.name, style = MaterialTheme.typography.bodySmall)
                                        Text(
                                            text = check.detail,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Human-in-the-loop Pending Destructive Approvals
            if (activeApprovals.isNotEmpty()) {
                item {
                    ObsidianCard(borderColor = CrimsonAlert.copy(alpha = 0.65f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Outlined.GppMaybe, contentDescription = null, tint = CrimsonAlert)
                                Text(
                                    text = "Pending Destructive Approvals (${activeApprovals.size})",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = CrimsonAlert
                                )
                            }
                            StatusPill(
                                label = "ACTION REQUIRED",
                                color = CrimsonAlert,
                                containerColor = CrimsonContainer,
                                showDot = true
                            )
                        }
                        activeApprovals.forEach { approval ->
                            ObsidianCard(containerColor = ObsidianSurface) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${approval.agentName} • ${approval.protocol}",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = formatTimestamp(approval.requestedAt),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "Target: ${approval.targetRecordTitle} (${approval.action})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "IP ${approval.clientIp} • ID ${approval.targetRecordId}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = { onResolveApproval(approval.id, true) },
                                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("approve_destructive_${approval.id}")
                                    ) {
                                        Text("Approve & Delete")
                                    }
                                    OutlinedButton(
                                        onClick = { onResolveApproval(approval.id, false) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("reject_destructive_${approval.id}")
                                    ) {
                                        Text("Reject")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(
                    title = "Audit Trail (${filtered.size})",
                    subtitle = "Plaintext authentication tokens are strictly redacted from all logs"
                )
            }

            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Filter by actor, tool, or reason") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = outcomeFilter == null,
                            onClick = { outcomeFilter = null },
                            label = { Text("All") }
                        )
                    }
                    items(AuditOutcome.entries) { outcome ->
                        FilterChip(
                            selected = outcomeFilter == outcome,
                            onClick = { outcomeFilter = if (outcomeFilter == outcome) null else outcome },
                            label = { Text(outcome.label) }
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Outlined.Security,
                        title = "No Audit Entries Match",
                        body = "Run the Direct MCP Security Test above or connect an agent to populate verifiable audit records."
                    )
                }
            } else {
                items(filtered.take(100), key = { it.id }) { log ->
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
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${formatTimestamp(log.timestamp)} • IP ${log.clientIp} • ${log.bytesTransferred} bytes",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
