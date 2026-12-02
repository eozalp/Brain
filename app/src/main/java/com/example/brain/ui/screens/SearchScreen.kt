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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Project
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.EpistemicBadge
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletSemantic

@Composable
fun SearchScreen(
    projects: List<Project>,
    results: List<HybridSearchResult>,
    onSearch: (query: String, projectId: String?, type: KnowledgeType?, semanticEnabled: Boolean) -> Unit,
    onOpenRecord: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selectedProject by remember { mutableStateOf<String?>(null) }
    var selectedType by remember { mutableStateOf<KnowledgeType?>(null) }
    var semanticEnabled by remember { mutableStateOf(true) }

    LaunchedEffect(query, selectedProject, selectedType, semanticEnabled) {
        onSearch(query, selectedProject, selectedType, semanticEnabled)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionHeader(
                title = "Hybrid Retrieval",
                subtitle = "Offline SQLite FTS4 + Local Semantic Vectors + Graph + Recency"
            )
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search memories, documents, entities, decisions...") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_query_input")
            )
        }

        item {
            ObsidianCard(containerColor = ObsidianSurface) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Local Semantic Vector Ranking", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Runs 100% locally with zero cloud LLM dependency",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = semanticEnabled,
                        onCheckedChange = { semanticEnabled = it },
                        modifier = Modifier.testTag("search_semantic_switch")
                    )
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedProject == null,
                            onClick = { selectedProject = null },
                            label = { Text("All Projects") }
                        )
                    }
                    items(projects, key = { it.id }) { proj ->
                        FilterChip(
                            selected = selectedProject == proj.id,
                            onClick = { selectedProject = if (selectedProject == proj.id) null else proj.id },
                            label = { Text(proj.name) }
                        )
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedType == null,
                            onClick = { selectedType = null },
                            label = { Text("All Types") }
                        )
                    }
                    items(KnowledgeType.entries) { t ->
                        FilterChip(
                            selected = selectedType == t,
                            onClick = { selectedType = if (selectedType == t) null else t },
                            label = { Text(t.label) }
                        )
                    }
                }
            }
        }

        if (results.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Filled.Search,
                    title = "No Matching Knowledge",
                    body = "Try another query or add documents and memories in the Knowledge tab to index them automatically."
                )
            }
        } else {
            items(results, key = { it.record.id }) { item ->
                ObsidianCard(
                    containerColor = ObsidianSurface,
                    onClick = { onOpenRecord(item.record.id) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.record.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${(item.totalScore * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = ElectricCyan
                        )
                    }
                    Text(
                        text = item.record.content,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EpistemicBadge(status = item.record.epistemicStatus)
                        Text(
                            text = "FTS ${(item.ftsScore * 100).toInt()} • SEM ${(item.semanticScore * 100).toInt()} • GR ${(item.graphScore * 100).toInt()}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = VioletSemantic
                        )
                    }
                    LinearProgressIndicator(
                        progress = { item.totalScore },
                        color = EmeraldSignal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }
        }
    }
}
