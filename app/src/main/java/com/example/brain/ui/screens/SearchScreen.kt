package com.example.brain.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Project
import com.example.brain.intelligence.DetailLevel
import com.example.brain.intelligence.NeedleSearchPackage
import com.example.brain.intelligence.TokenSavingsSnapshot
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.EpistemicBadge
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletSemantic

private val TOKEN_BUDGET_OPTIONS: List<Pair<String, Int?>> = listOf(
    "300 tok" to 300,
    "600 tok" to 600,
    "1200 tok" to 1200,
    "Unlimited" to null
)

@Composable
fun SearchScreen(
    projects: List<Project>,
    results: List<HybridSearchResult>,
    needlePackage: NeedleSearchPackage?,
    tokenSavings: TokenSavingsSnapshot,
    onSearch: (
        query: String,
        projectId: String?,
        type: KnowledgeType?,
        semanticEnabled: Boolean,
        detail: DetailLevel,
        maxTokens: Int?
    ) -> Unit,
    onOpenRecord: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selectedProject by remember { mutableStateOf<String?>(null) }
    var selectedType by remember { mutableStateOf<KnowledgeType?>(null) }
    var semanticEnabled by remember { mutableStateOf(true) }
    var detailLevel by remember { mutableStateOf(DetailLevel.SNIPPET) }
    var maxTokens by remember { mutableStateOf<Int?>(600) }

    LaunchedEffect(query, selectedProject, selectedType, semanticEnabled, detailLevel, maxTokens) {
        onSearch(query, selectedProject, selectedType, semanticEnabled, detailLevel, maxTokens)
    }

    val hits = needlePackage?.hits.orEmpty()
    val budget = needlePackage?.budget

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionHeader(
                title = "Atomic Needle Search",
                subtitle = "Token-Saving Progressive Disclosure • FTS4 + Semantic + Graph"
            )
        }

        // Token Savings Telemetry Strip
        item {
            ObsidianCard(
                containerColor = ObsidianSurface,
                borderColor = EmeraldSignal.copy(alpha = 0.45f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Filled.Bolt,
                            contentDescription = null,
                            tint = EmeraldSignal,
                            modifier = Modifier.size(20.dp)
                        )
                        Text("Token-Saving Engine", style = MaterialTheme.typography.titleSmall)
                    }
                    StatusPill(
                        label = if (budget != null && budget.fullContentTokens > 0) {
                            "SAVED ${budget.savingsPercent}% THIS QUERY"
                        } else {
                            "AGENT SAVED ${tokenSavings.tokensSaved} TOK"
                        },
                        color = EmeraldSignal,
                        containerColor = EmeraldContainer,
                        showDot = false
                    )
                }
                if (budget != null && budget.totalMatched > 0) {
                    Text(
                        text = "Packing ${budget.returnedCount}/${budget.totalMatched} hits in ~${budget.deliveredTokens} tokens instead of ~${budget.fullContentTokens} full tokens (${budget.tokensSaved} saved).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "Agents use needle_search, get_record_slice, and batch_get_records to pull only exact matching lines under a strict token budget.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "Agent telemetry: ${tokenSavings.searchesOptimized} searches • ${tokenSavings.slicesServed} slices • ${tokenSavings.batchCallsServed} batches • ${tokenSavings.tokensSaved} total tok saved (${tokenSavings.savingsPercent}%)",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = ElectricCyan
                )
            }
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Find exact needle in memories, docs, decisions...") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_query_input")
            )
        }

        item {
            ObsidianCard(containerColor = ObsidianSurface) {
                Text("Progressive Disclosure Mode", style = MaterialTheme.typography.labelMedium, color = ElectricCyan)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(DetailLevel.entries) { mode ->
                        FilterChip(
                            selected = detailLevel == mode,
                            onClick = { detailLevel = mode },
                            label = { Text(mode.label) },
                            modifier = Modifier.testTag("search_detail_${mode.wireName}")
                        )
                    }
                }
                Text("Token Budget Cap", style = MaterialTheme.typography.labelMedium, color = ElectricCyan)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(TOKEN_BUDGET_OPTIONS) { (label, cap) ->
                        FilterChip(
                            selected = maxTokens == cap,
                            onClick = { maxTokens = cap },
                            label = { Text(label) }
                        )
                    }
                }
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

        if (hits.isEmpty() && results.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Filled.Search,
                    title = "No Matching Knowledge",
                    body = "Try another query or add documents and memories in the Knowledge tab to index them automatically."
                )
            }
        } else {
            items(hits, key = { it.record.id }) { hit ->
                ObsidianCard(
                    containerColor = ObsidianSurface,
                    onClick = { onOpenRecord(hit.record.id) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = hit.record.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        StatusPill(
                            label = "${hit.deliveredTokens}/${hit.fullTokens} tok",
                            color = if (hit.tokensSaved > 0) EmeraldSignal else ElectricCyan,
                            containerColor = if (hit.tokensSaved > 0) EmeraldContainer else ElectricCyanContainer,
                            showDot = false
                        )
                    }

                    when (detailLevel) {
                        DetailLevel.INDEX -> {
                            val headings = hit.outlineHeadings.ifEmpty { listOf("Overview") }
                            Text(
                                text = "Sections (${hit.sections.size}): ${headings.joinToString(" • ")}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        DetailLevel.OUTLINE -> {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                hit.sections.take(6).forEach { sec ->
                                    Text(
                                        text = "[${sec.index}] ${sec.heading}  (L${sec.lineStart}-${sec.lineEnd} • ~${sec.estimatedTokens} tok)",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        DetailLevel.SNIPPET -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                hit.needles.forEach { needle ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(MaterialTheme.shapes.small)
                                            .background(ObsidianCanvas)
                                            .border(1.dp, ObsidianBorder, MaterialTheme.shapes.small)
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "§ ${needle.heading}  (L${needle.lineStart}-${needle.lineEnd})",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                fontWeight = FontWeight.SemiBold,
                                                color = ElectricCyan,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                text = "~${needle.estimatedTokens} tok",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                color = EmeraldSignal
                                            )
                                        }
                                        Text(
                                            text = needle.excerpt,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                        DetailLevel.FULL -> {
                            Text(
                                text = hit.content ?: hit.record.content,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EpistemicBadge(status = hit.record.epistemicStatus)
                        Text(
                            text = "SCORE ${(hit.totalScore * 100).toInt()}% • FTS ${(hit.ftsScore * 100).toInt()} • SEM ${(hit.semanticScore * 100).toInt()}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = VioletSemantic
                        )
                    }
                    LinearProgressIndicator(
                        progress = { hit.totalScore },
                        color = EmeraldSignal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }

            if (budget != null && budget.truncatedByBudget) {
                item {
                    ObsidianCard(
                        containerColor = ObsidianSurface,
                        borderColor = AmberWarn.copy(alpha = 0.45f)
                    ) {
                        StatusPill(
                            label = "TOKEN BUDGET CAP REACHED (${budget.maxTokens} TOK)",
                            color = AmberWarn,
                            containerColor = AmberContainer,
                            showDot = false
                        )
                        Text(
                            text = "${budget.omittedRecords.size} additional match(es) omitted to prevent context overflow. Switch to 'Index Only' or raise the token budget to inspect them.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
