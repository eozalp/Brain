package com.example.brain.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.Button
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.Project
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.EpistemicBadge
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.StatusPill
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletSemantic
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

private data class GraphNodePosition(
    val record: KnowledgeRecord,
    val normalizedX: Float,
    val normalizedY: Float,
    val degree: Int
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnowledgeGraphScreen(
    projects: List<Project>,
    records: List<KnowledgeRecord>,
    relationships: List<EntityRelationship>,
    onOpenRecord: (String) -> Unit,
    onLinkRecords: (sourceId: String, targetId: String, relationType: String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    var selectedProjectId by remember { mutableStateOf<String?>(null) }
    var selectedRecordId by remember { mutableStateOf<String?>(null) }
    var quickLinkTargetId by remember { mutableStateOf("") }
    var quickRelation by remember { mutableStateOf("related_to") }

    val filteredRecords = remember(records, selectedProjectId) {
        records.filter { selectedProjectId == null || it.projectId == selectedProjectId }
            .take(40)
    }
    val visibleIds = remember(filteredRecords) { filteredRecords.map { it.id }.toSet() }
    val filteredEdges = remember(relationships, visibleIds) {
        relationships.filter { it.sourceId in visibleIds && it.targetId in visibleIds }
    }

    val nodePositions = remember(filteredRecords, filteredEdges) {
        val degrees = mutableMapOf<String, Int>()
        filteredEdges.forEach {
            degrees[it.sourceId] = (degrees[it.sourceId] ?: 0) + 1
            degrees[it.targetId] = (degrees[it.targetId] ?: 0) + 1
        }
        val sorted = filteredRecords.sortedByDescending { degrees[it.id] ?: 0 }
        val count = sorted.size
        sorted.mapIndexed { idx, rec ->
            if (count == 1) {
                GraphNodePosition(rec, 0.5f, 0.5f, degrees[rec.id] ?: 0)
            } else {
                // Dual-ring radial layout: hubs on inner ring, leaves on outer ring
                val innerRingCount = min(6, count / 3).coerceAtLeast(if (count > 8) 3 else 0)
                val (nx, ny) = if (idx < innerRingCount && innerRingCount > 0) {
                    val angle = (2.0 * PI * idx / innerRingCount) - PI / 2.0
                    (0.5 + 0.18 * cos(angle)).toFloat() to (0.5 + 0.18 * sin(angle)).toFloat()
                } else {
                    val outerIdx = idx - innerRingCount
                    val outerTotal = (count - innerRingCount).coerceAtLeast(1)
                    val angle = (2.0 * PI * outerIdx / outerTotal) - PI / 2.0
                    (0.5 + 0.39 * cos(angle)).toFloat() to (0.5 + 0.39 * sin(angle)).toFloat()
                }
                GraphNodePosition(rec, nx, ny, degrees[rec.id] ?: 0)
            }
        }
    }

    val selectedRecord = remember(filteredRecords, selectedRecordId) {
        filteredRecords.firstOrNull { it.id == selectedRecordId } ?: filteredRecords.firstOrNull()
    }
    val recordById = remember(records) { records.associateBy { it.id } }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = { Text("Knowledge Graph") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("graph_back_button")) {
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        label = "${filteredRecords.size} Nodes • ${filteredEdges.size} Edges",
                        color = ElectricCyan,
                        containerColor = ElectricCyanContainer,
                        showDot = true
                    )
                    StatusPill(
                        label = "[[WikiLink]] Auto-Graph",
                        color = EmeraldSignal,
                        containerColor = EmeraldContainer,
                        showDot = false
                    )
                }
            }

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

            if (filteredRecords.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Outlined.Hub,
                        title = "Graph Waiting for Knowledge",
                        body = "Create records and reference titles using [[WikiLinks]] or link_entities to visualize relationships here."
                    )
                }
            } else {
                // Interactive Canvas
                item {
                    ObsidianCard(
                        containerColor = ObsidianSurface,
                        borderColor = ElectricCyan.copy(alpha = 0.35f)
                    ) {
                        Text(
                            text = "Tap any node to inspect links and provenance",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(300.dp)
                                .testTag("knowledge_graph_canvas")
                        ) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(nodePositions) {
                                        detectTapGestures { tapOffset ->
                                            val w = size.width.toFloat()
                                            val h = size.height.toFloat()
                                            var nearest: GraphNodePosition? = null
                                            var bestDist = Float.MAX_VALUE
                                            nodePositions.forEach { pos ->
                                                val cx = pos.normalizedX * w
                                                val cy = pos.normalizedY * h
                                                val dist = hypot(tapOffset.x - cx, tapOffset.y - cy)
                                                if (dist < bestDist) {
                                                    bestDist = dist
                                                    nearest = pos
                                                }
                                            }
                                            if (nearest != null && bestDist <= 68f) {
                                                selectedRecordId = nearest!!.record.id
                                            }
                                        }
                                    }
                            ) {
                                val w = size.width
                                val h = size.height
                                val centerMap = nodePositions.associate { pos ->
                                    pos.record.id to Offset(pos.normalizedX * w, pos.normalizedY * h)
                                }

                                // Draw subtle concentric guide rings
                                val cx = w / 2f
                                val cy = h / 2f
                                drawCircle(
                                    color = ElectricCyan.copy(alpha = 0.08f),
                                    radius = min(w, h) * 0.18f,
                                    center = Offset(cx, cy),
                                    style = Stroke(width = 1.5f)
                                )
                                drawCircle(
                                    color = ElectricCyan.copy(alpha = 0.08f),
                                    radius = min(w, h) * 0.39f,
                                    center = Offset(cx, cy),
                                    style = Stroke(width = 1.5f)
                                )

                                // Draw directed edges with arrowheads
                                filteredEdges.forEach { edge ->
                                    val start = centerMap[edge.sourceId] ?: return@forEach
                                    val end = centerMap[edge.targetId] ?: return@forEach
                                    val isHighlighted = selectedRecord != null &&
                                        (edge.sourceId == selectedRecord.id || edge.targetId == selectedRecord.id)
                                    val edgeColor = when {
                                        edge.relationType == "mentions" && isHighlighted -> EmeraldSignal
                                        edge.relationType == "extracted_from" && isHighlighted -> VioletSemantic
                                        isHighlighted -> ElectricCyan
                                        else -> Color.White.copy(alpha = 0.18f)
                                    }
                                    val strokeWidth = if (isHighlighted) 3.5f else 1.8f
                                    drawLine(
                                        color = edgeColor,
                                        start = start,
                                        end = end,
                                        strokeWidth = strokeWidth
                                    )
                                    // Arrowhead near target node
                                    val angle = atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
                                    val arrowDist = 20f
                                    val tip = Offset(
                                        end.x - (arrowDist * cos(angle)).toFloat(),
                                        end.y - (arrowDist * sin(angle)).toFloat()
                                    )
                                    val headLen = 10f
                                    val left = Offset(
                                        tip.x - (headLen * cos(angle - 0.5)).toFloat(),
                                        tip.y - (headLen * sin(angle - 0.5)).toFloat()
                                    )
                                    val right = Offset(
                                        tip.x - (headLen * cos(angle + 0.5)).toFloat(),
                                        tip.y - (headLen * sin(angle + 0.5)).toFloat()
                                    )
                                    val arrowPath = Path().apply {
                                        moveTo(tip.x, tip.y)
                                        lineTo(left.x, left.y)
                                        lineTo(right.x, right.y)
                                        close()
                                    }
                                    drawPath(arrowPath, color = edgeColor)
                                }

                                // Draw nodes color-coded by KnowledgeType
                                nodePositions.forEach { pos ->
                                    val center = Offset(pos.normalizedX * w, pos.normalizedY * h)
                                    val isSelected = pos.record.id == selectedRecord?.id
                                    val nodeColor = nodeColorForType(pos.record.type)
                                    val radius = (11f + (pos.degree.coerceAtMost(6) * 2.2f))

                                    if (isSelected) {
                                        drawCircle(
                                            color = nodeColor.copy(alpha = 0.28f),
                                            radius = radius + 12f,
                                            center = center
                                        )
                                        drawCircle(
                                            color = Color.White,
                                            radius = radius + 3f,
                                            center = center,
                                            style = Stroke(width = 2.5f)
                                        )
                                    }
                                    drawCircle(
                                        color = nodeColor,
                                        radius = radius,
                                        center = center
                                    )
                                }
                            }
                        }

                        // Compact node legend
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(
                                listOf(
                                    "Doc" to ElectricCyan,
                                    "Memory" to VioletSemantic,
                                    "Decision" to EmeraldSignal,
                                    "Observation" to AmberWarn,
                                    "Task/Entity" to CrimsonAlert
                                )
                            ) { (label, color) ->
                                StatusPill(
                                    label = label,
                                    color = color,
                                    containerColor = color.copy(alpha = 0.14f),
                                    showDot = true
                                )
                            }
                        }
                    }
                }

                // Selected Node Inspector
                if (selectedRecord != null) {
                    val connectedEdges = filteredEdges.filter {
                        it.sourceId == selectedRecord.id || it.targetId == selectedRecord.id
                    }
                    item {
                        ObsidianCard(borderColor = nodeColorForType(selectedRecord.type).copy(alpha = 0.55f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StatusPill(
                                    label = selectedRecord.type.label,
                                    color = nodeColorForType(selectedRecord.type),
                                    containerColor = nodeColorForType(selectedRecord.type).copy(alpha = 0.16f),
                                    showDot = false
                                )
                                EpistemicBadge(status = selectedRecord.epistemicStatus)
                            }
                            Text(
                                text = selectedRecord.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${selectedRecord.projectId}${selectedRecord.folder} • v${selectedRecord.version} • ${connectedEdges.size} link(s)",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = selectedRecord.content.ifBlank { "(Empty content)" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )

                            if (connectedEdges.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Connected Edges", style = MaterialTheme.typography.labelLarge)
                                    connectedEdges.take(8).forEach { edge ->
                                        val isOutgoing = edge.sourceId == selectedRecord.id
                                        val peerId = if (isOutgoing) edge.targetId else edge.sourceId
                                        val peerTitle = recordById[peerId]?.title ?: peerId
                                        val arrow = if (isOutgoing) "──[${edge.relationType}]──>" else "<──[${edge.relationType}]──"
                                        Text(
                                            text = "$arrow $peerTitle",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = ElectricCyan,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Button(
                                onClick = { onOpenRecord(selectedRecord.id) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("graph_open_selected_record")
                            ) {
                                Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Open in Editor")
                            }

                            // Quick link creator from selected node
                            val linkPeers = filteredRecords.filter { it.id != selectedRecord.id }
                            if (linkPeers.isNotEmpty()) {
                                Text("Create Directed Edge", style = MaterialTheme.typography.labelLarge)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(linkPeers.take(8), key = { it.id }) { peer ->
                                        FilterChip(
                                            selected = quickLinkTargetId == peer.id,
                                            onClick = { quickLinkTargetId = peer.id },
                                            label = { Text(peer.title.take(20)) }
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = quickRelation,
                                        onValueChange = { quickRelation = it },
                                        label = { Text("Relation") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            if (quickLinkTargetId.isNotBlank()) {
                                                onLinkRecords(selectedRecord.id, quickLinkTargetId, quickRelation.ifBlank { "related_to" })
                                                quickLinkTargetId = ""
                                            }
                                        },
                                        enabled = quickLinkTargetId.isNotBlank(),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("graph_link_button")
                                    ) {
                                        Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Link")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun nodeColorForType(type: KnowledgeType): Color = when (type) {
    KnowledgeType.DOCUMENT -> ElectricCyan
    KnowledgeType.MEMORY -> VioletSemantic
    KnowledgeType.DECISION -> EmeraldSignal
    KnowledgeType.OBSERVATION -> AmberWarn
    KnowledgeType.CONVERSATION_SUMMARY -> ElectricCyan
    KnowledgeType.ENTITY, KnowledgeType.TASK -> CrimsonAlert
}
