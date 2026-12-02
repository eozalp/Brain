package com.example.brain.ui.screens

import android.net.Uri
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.AttachmentKind
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.KnowledgeAttachment
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Project
import com.example.brain.core.model.RecordVersion
import com.example.brain.ui.components.AttachmentsSectionCard
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.formatTimestamp
import java.io.File
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentEditorScreen(
    existingRecord: KnowledgeRecord?,
    projects: List<Project>,
    allRecords: List<KnowledgeRecord>,
    versions: List<RecordVersion>,
    attachments: List<KnowledgeAttachment>,
    onSave: (
        existingId: String?,
        projectId: String,
        folder: String,
        category: String,
        title: String,
        content: String,
        type: KnowledgeType,
        epistemicStatus: EpistemicStatus,
        source: String,
        confidence: Float,
        tagsCsv: String,
        changeSummary: String
    ) -> Unit,
    onDelete: (String) -> Unit,
    onLinkEntity: (sourceId: String, targetId: String, relationType: String) -> Unit,
    onExtractMemories: (recordId: String) -> Unit,
    onAttachUri: (uri: Uri, kind: AttachmentKind, projectId: String, recordId: String?, caption: String) -> Unit,
    onDeleteAttachment: (String) -> Unit,
    getBlobFile: (String) -> File,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    var title by remember(existingRecord?.id) { mutableStateOf(existingRecord?.title.orEmpty()) }
    var content by remember(existingRecord?.id) { mutableStateOf(existingRecord?.content.orEmpty()) }
    var projectId by remember(existingRecord?.id) {
        mutableStateOf(existingRecord?.projectId ?: projects.firstOrNull()?.id ?: "default")
    }
    var folder by remember(existingRecord?.id) { mutableStateOf(existingRecord?.folder ?: "/") }
    var category by remember(existingRecord?.id) { mutableStateOf(existingRecord?.category ?: "general") }
    var type by remember(existingRecord?.id) { mutableStateOf(existingRecord?.type ?: KnowledgeType.DOCUMENT) }
    var epistemic by remember(existingRecord?.id) {
        mutableStateOf(existingRecord?.epistemicStatus ?: EpistemicStatus.VERIFIED_FACT)
    }
    var source by remember(existingRecord?.id) { mutableStateOf(existingRecord?.source ?: "manual") }
    var confidence by remember(existingRecord?.id) { mutableFloatStateOf(existingRecord?.confidence ?: 0.9f) }
    var tagsCsv by remember(existingRecord?.id) { mutableStateOf(existingRecord?.tags?.joinToString(", ").orEmpty()) }
    var changeSummary by remember { mutableStateOf("") }
    var relationType by remember { mutableStateOf("references") }
    var linkTargetId by remember { mutableStateOf("") }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = {
                    Text(if (existingRecord == null) "New Knowledge Record" else "Edit Record (v${existingRecord.version})")
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("editor_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
                actions = {
                    if (existingRecord != null) {
                        IconButton(
                            onClick = {
                                onDelete(existingRecord.id)
                                onBack()
                            },
                            modifier = Modifier.testTag("editor_delete_button")
                        ) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Delete record", tint = CrimsonAlert)
                        }
                    }
                    IconButton(
                        onClick = {
                            onSave(
                                existingRecord?.id,
                                projectId,
                                folder,
                                category,
                                title,
                                content,
                                type,
                                epistemic,
                                source,
                                confidence,
                                tagsCsv,
                                changeSummary
                            )
                            onBack()
                        },
                        modifier = Modifier.testTag("editor_save_button")
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = "Save record")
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
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_title_input")
                )
            }

            item {
                Text("Knowledge Type", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(KnowledgeType.entries) { candidate ->
                        FilterChip(
                            selected = type == candidate,
                            onClick = { type = candidate },
                            label = { Text(candidate.label) }
                        )
                    }
                }
            }

            item {
                Text("Epistemic Classification", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(EpistemicStatus.entries) { candidate ->
                        FilterChip(
                            selected = epistemic == candidate,
                            onClick = { epistemic = candidate },
                            label = { Text(candidate.label) }
                        )
                    }
                }
            }

            item {
                Text("Project Scope", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(projects, key = { it.id }) { proj ->
                        FilterChip(
                            selected = projectId == proj.id,
                            onClick = { projectId = proj.id },
                            label = { Text(proj.name) }
                        )
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Markdown Content (supports #tags and [[WikiLinks]])") },
                    minLines = 8,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_content_input")
                )
            }

            item {
                AttachmentsSectionCard(
                    attachments = attachments,
                    projectId = projectId,
                    recordId = existingRecord?.id,
                    onAttachUri = onAttachUri,
                    onDeleteAttachment = onDeleteAttachment,
                    getBlobFile = getBlobFile
                )
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = folder,
                        onValueChange = { folder = it },
                        label = { Text("Folder") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = category,
                        onValueChange = { category = it },
                        label = { Text("Category") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item {
                OutlinedTextField(
                    value = tagsCsv,
                    onValueChange = { tagsCsv = it },
                    label = { Text("Tags (comma separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                OutlinedTextField(
                    value = source,
                    onValueChange = { source = it },
                    label = { Text("Original Source / Provenance") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                ObsidianCard(containerColor = ObsidianSurface) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Confidence Score", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${(confidence * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    Slider(
                        value = confidence,
                        onValueChange = { confidence = it },
                        valueRange = 0.1f..1.0f
                    )
                    if (existingRecord != null) {
                        OutlinedTextField(
                            value = changeSummary,
                            onValueChange = { changeSummary = it },
                            label = { Text("Version Change Note") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // Link to another entity when editing an existing record
            if (existingRecord != null) {
                val linkCandidates = allRecords.filter { it.id != existingRecord.id }
                if (linkCandidates.isNotEmpty()) {
                    item {
                        ObsidianCard(containerColor = ObsidianSurface) {
                            Text("Link Entity Relationship", style = MaterialTheme.typography.titleSmall)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(linkCandidates.take(8), key = { it.id }) { target ->
                                    FilterChip(
                                        selected = linkTargetId == target.id,
                                        onClick = { linkTargetId = target.id },
                                        label = { Text(target.title.take(24)) }
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = relationType,
                                    onValueChange = { relationType = it },
                                    label = { Text("Relation") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = {
                                        if (linkTargetId.isNotBlank()) {
                                            onLinkEntity(existingRecord.id, linkTargetId, relationType)
                                        }
                                    },
                                    enabled = linkTargetId.isNotBlank()
                                ) {
                                    Text("Link")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = {
                        onSave(
                            existingRecord?.id,
                            projectId,
                            folder,
                            category,
                            title,
                            content,
                            type,
                            epistemic,
                            source,
                            confidence,
                            tagsCsv,
                            changeSummary
                        )
                        onBack()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("editor_primary_save_button")
                ) {
                    Text(if (existingRecord == null) "Save Record" else "Commit New Version")
                }
            }

            if (existingRecord != null) {
                item {
                    OutlinedButton(
                        onClick = { onExtractMemories(existingRecord.id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("editor_extract_memories_button")
                    ) {
                        Icon(Icons.Outlined.AutoAwesome, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Extract Atomic Memories")
                    }
                }
            }

            // Immutable Version History
            if (versions.isNotEmpty()) {
                item {
                    ObsidianCard(containerColor = ObsidianSurface) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.History, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Immutable Version History (${versions.size})", style = MaterialTheme.typography.titleSmall)
                        }
                        versions.take(6).forEach { ver ->
                            Column {
                                Text(
                                    text = "v${ver.version} • ${ver.editedBy} • ${formatTimestamp(ver.createdAt)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily)
                                )
                                Text(
                                    text = ver.changeSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
