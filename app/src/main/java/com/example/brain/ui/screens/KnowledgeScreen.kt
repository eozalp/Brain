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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.AutoAwesomeMotion
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.ConflictStatus
import com.example.brain.core.model.DuplicateCandidate
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Project
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.EpistemicBadge
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.brain.ui.components.formatTimestamp
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface

@Composable
fun KnowledgeScreen(
    projects: List<Project>,
    records: List<KnowledgeRecord>,
    conflicts: List<ConflictRecord>,
    duplicateCandidates: List<DuplicateCandidate>,
    onOpenRecord: (String) -> Unit,
    onCreateRecord: () -> Unit,
    onCreateProject: (String, String) -> Unit,
    onConsolidate: () -> Unit,
    onScanConflicts: () -> Unit,
    onResolveConflict: (String, ConflictStatus) -> Unit,
    onOpenGraph: () -> Unit,
    onScanDuplicates: () -> Unit,
    onMergeDuplicate: (primaryId: String, duplicateId: String) -> Unit
) {
    var selectedProjectId by remember { mutableStateOf<String?>(null) }
    var selectedType by remember { mutableStateOf<KnowledgeType?>(null) }
    var showNewProjectDialog by remember { mutableStateOf(false) }

    val openConflicts = remember(conflicts) { conflicts.filter { it.status == ConflictStatus.OPEN } }
    val filteredRecords = remember(records, selectedProjectId, selectedType) {
        records.filter { rec ->
            (selectedProjectId == null || rec.projectId == selectedProjectId) &&
                (selectedType == null || rec.type == selectedType)
        }
    }

    Scaffold(
        containerColor = ObsidianCanvas,
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateRecord,
                containerColor = ElectricCyan,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("knowledge_fab_add")
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.cd_add_record))
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SectionHeader(
                    title = "Knowledge Base",
                    subtitle = "${records.size} records across ${projects.size} project(s)",
                    trailing = {
                        OutlinedButton(
                            onClick = { showNewProjectDialog = true },
                            modifier = Modifier.testTag("knowledge_new_project_button")
                        ) {
                            Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Project")
                        }
                    }
                )
            }

            // Intelligence action bar (Phase 1 & Phase 2 actions)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onConsolidate,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("knowledge_consolidate_button")
                        ) {
                            Icon(Icons.Outlined.AutoAwesomeMotion, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Consolidate")
                        }
                        OutlinedButton(
                            onClick = onScanConflicts,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("knowledge_scan_conflicts_button")
                        ) {
                            Icon(Icons.Outlined.WarningAmber, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Conflicts")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenGraph,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("knowledge_open_graph_button")
                        ) {
                            Icon(Icons.Outlined.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Knowledge Graph")
                        }
                        OutlinedButton(
                            onClick = onScanDuplicates,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("knowledge_scan_duplicates_button")
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Duplicates")
                        }
                    }
                }
            }

            // Project filters
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedProjectId == null,
                            onClick = { selectedProjectId = null },
                            label = { Text("All Projects") }
                        )
                    }
                    items(projects, key = { it.id }) { proj ->
                        FilterChip(
                            selected = selectedProjectId == proj.id,
                            onClick = { selectedProjectId = if (selectedProjectId == proj.id) null else proj.id },
                            label = { Text(proj.name) }
                        )
                    }
                }
            }

            // Knowledge type filters
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedType == null,
                            onClick = { selectedType = null },
                            label = { Text("All Types") }
                        )
                    }
                    items(KnowledgeType.entries) { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = if (selectedType == type) null else type },
                            label = { Text(type.label) }
                        )
                    }
                }
            }

            // Open conflicts section (never silently overwrites conflicting knowledge)
            if (openConflicts.isNotEmpty()) {
                item {
                    ObsidianCard(borderColor = AmberWarn.copy(alpha = 0.6f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = AmberWarn)
                            Text(
                                text = "${openConflicts.size} Knowledge Conflict(s) Need Review",
                                style = MaterialTheme.typography.titleMedium,
                                color = AmberWarn
                            )
                        }
                        openConflicts.take(3).forEach { conflict ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = conflict.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { onResolveConflict(conflict.id, ConflictStatus.RESOLVED_KEEP_BOTH) }) {
                                        Text("Keep Both")
                                    }
                                    TextButton(onClick = { onResolveConflict(conflict.id, ConflictStatus.RESOLVED_KEEP_PRIMARY) }) {
                                        Text("Keep Primary")
                                    }
                                    TextButton(onClick = { onResolveConflict(conflict.id, ConflictStatus.DISMISSED) }) {
                                        Text("Dismiss")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Proactive deduplication candidates with one-tap safe merge
            if (duplicateCandidates.isNotEmpty()) {
                item {
                    ObsidianCard(borderColor = ElectricCyan.copy(alpha = 0.6f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.Merge, contentDescription = null, tint = ElectricCyan)
                            Text(
                                text = "${duplicateCandidates.size} Near-Duplicate Pair(s) Detected",
                                style = MaterialTheme.typography.titleMedium,
                                color = ElectricCyan
                            )
                        }
                        duplicateCandidates.take(4).forEach { dup ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "Primary: ${dup.primaryRecord.title}  ⇄  Duplicate: ${dup.duplicateRecord.title}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${(dup.similarity * 100).toInt()}% similarity • ${dup.reason}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedButton(
                                    onClick = { onMergeDuplicate(dup.primaryRecord.id, dup.duplicateRecord.id) },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("merge_duplicate_${dup.duplicateRecord.id}")
                                ) {
                                    Icon(Icons.Outlined.Merge, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Merge into Primary")
                                }
                            }
                        }
                    }
                }
            }

            if (filteredRecords.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Outlined.Description,
                        title = "Knowledge Vault Ready",
                        body = "Create Markdown documents, atomic memories, decisions, tasks, or entities. Every record preserves provenance, confidence, and version history.",
                        actionLabel = "Create First Record",
                        actionTag = "knowledge_empty_create",
                        onAction = onCreateRecord
                    )
                }
            } else {
                items(filteredRecords, key = { it.id }) { rec ->
                    ObsidianCard(
                        containerColor = ObsidianSurface,
                        onClick = { onOpenRecord(rec.id) },
                        modifier = Modifier.testTag("knowledge_record_${rec.id}")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(
                                label = rec.type.label,
                                color = ElectricCyan,
                                containerColor = ElectricCyanContainer,
                                showDot = false
                            )
                            EpistemicBadge(status = rec.epistemicStatus)
                        }
                        Text(
                            text = rec.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = rec.content.ifBlank { "(Empty content)" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${rec.projectId}${rec.folder} • v${rec.version} • ${(rec.confidence * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = formatTimestamp(rec.updatedAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNewProjectDialog) {
        var projName by remember { mutableStateOf("") }
        var projDesc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewProjectDialog = false },
            title = { Text("Create Project Namespace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = projName,
                        onValueChange = { projName = it },
                        label = { Text("Project Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = projDesc,
                        onValueChange = { projDesc = it },
                        label = { Text("Description") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (projName.isNotBlank()) {
                            onCreateProject(projName, projDesc)
                            showNewProjectDialog = false
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewProjectDialog = false }) { Text("Cancel") }
            }
        )
    }
}
