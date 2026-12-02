package com.example.brain.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.Project
import com.example.brain.core.model.ServerConfig
import com.example.brain.core.model.ServerRuntimeState
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.ui.components.EmptyStateCard
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.brain.ui.components.copyToClipboard
import com.example.brain.ui.components.formatTimestamp
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletSemantic

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun IdentityContinuityScreen(
    personas: List<AgentPersona>,
    checkpoints: List<SessionCheckpoint>,
    projects: List<Project>,
    serverConfig: ServerConfig,
    serverState: ServerRuntimeState,
    diagnostics: NetworkDiagnosticsInfo,
    onSavePersona: (
        existingId: String?,
        name: String,
        role: String,
        traitsCsv: String,
        style: String,
        valuesLines: String,
        relationship: String,
        directive: String,
        projectId: String,
        makeActive: Boolean
    ) -> Unit,
    onActivatePersona: (String) -> Unit,
    onDeletePersona: (String) -> Unit,
    onSaveCheckpoint: (
        llmSource: String,
        sessionTitle: String,
        summary: String,
        goalsLines: String,
        threadsLines: String,
        emotionalContext: String,
        projectId: String
    ) -> Unit,
    onDeleteCheckpoint: (String) -> Unit,
    onBuildUniversalCharter: () -> String,
    onNotifyCopied: (String) -> Unit,
    onOpenShareMcp: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val activePersona = remember(personas) { personas.firstOrNull { it.isActive } ?: personas.firstOrNull() }
    val otherPersonas = remember(personas, activePersona) {
        personas.filter { it.id != activePersona?.id }
    }

    var showPersonaDialog by remember { mutableStateOf(false) }
    var editingPersona by remember { mutableStateOf<AgentPersona?>(null) }
    var showCheckpointDialog by remember { mutableStateOf(false) }

    val primaryHost = diagnostics.tailscaleAddress ?: diagnostics.lanAddresses.firstOrNull() ?: "127.0.0.1"
    val baseUrl = serverConfig.publicProxyBaseUrl.trim().trimEnd('/').ifBlank {
        "http://$primaryHost:${serverState.port}"
    }
    val mcpUrl = "$baseUrl/mcp"
    val bootstrapMdUrl = "$baseUrl/api/v1/bootstrap.md"

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                title = { Text("Character & Continuity") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("identity_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            editingPersona = null
                            showPersonaDialog = true
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("identity_top_add_persona")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "Create AI character",
                            tint = ElectricCyan
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Section 1: Portable AI Character ("The Soul")
            item {
                SectionHeader(
                    title = "Portable AI Character",
                    subtitle = "Any connecting LLM immediately embodies this identity and shared history",
                    trailing = {
                        if (personas.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    editingPersona = null
                                    showPersonaDialog = true
                                },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("identity_new_persona_button")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("New")
                            }
                        }
                    }
                )
            }

            if (activePersona == null) {
                item {
                    EmptyStateCard(
                        icon = Icons.Outlined.Psychology,
                        title = "Give Every AI Your Friend's Character",
                        body = "End AI session amnesia forever. Define your companion's name, personality traits, communication style, and shared values once—then hand any LLM your BRAIN link and pick up right where you left off.",
                        actionLabel = "Create AI Character",
                        actionTag = "identity_create_persona_button",
                        onAction = {
                            editingPersona = null
                            showPersonaDialog = true
                        }
                    )
                }
            } else {
                item {
                    ObsidianCard(
                        borderColor = VioletSemantic.copy(alpha = 0.65f)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = "Active AI companion",
                                    tint = VioletSemantic,
                                    modifier = Modifier.size(24.dp)
                                )
                                Column {
                                    Text(
                                        text = activePersona.name,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (activePersona.role.isNotBlank()) {
                                        Text(
                                            text = activePersona.role,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ElectricCyan
                                        )
                                    }
                                }
                            }
                            StatusPill(
                                label = "ACTIVE",
                                color = EmeraldSignal,
                                containerColor = EmeraldContainer,
                                showDot = true
                            )
                        }

                        if (activePersona.personalityTraits.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                activePersona.personalityTraits.forEach { trait ->
                                    StatusPill(
                                        label = trait,
                                        color = VioletSemantic,
                                        containerColor = VioletContainer,
                                        showDot = false
                                    )
                                }
                            }
                        }

                        if (activePersona.communicationStyle.isNotBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "COMMUNICATION STYLE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = activePersona.communicationStyle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        if (activePersona.userRelationship.isNotBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "SHARED RELATIONSHIP",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = activePersona.userRelationship,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        if (activePersona.coreValues.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "CORE VALUES & BOUNDARIES",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                activePersona.coreValues.forEach { v ->
                                    Text(
                                        text = "• $v",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (activePersona.systemPromptDirective.isNotBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "IDENTITY DIRECTIVE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = activePersona.systemPromptDirective,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        HorizontalDivider(color = ObsidianBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Workspace: ${activePersona.projectId}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        editingPersona = activePersona
                                        showPersonaDialog = true
                                    },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("identity_edit_active_persona")
                                ) {
                                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Edit")
                                }
                                IconButton(
                                    onClick = { onDeletePersona(activePersona.id) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("identity_delete_active_persona")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Delete active AI character",
                                        tint = CrimsonAlert
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (otherPersonas.isNotEmpty()) {
                item {
                    Text(
                        text = "Saved Character Profiles (${otherPersonas.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                items(otherPersonas, key = { it.id }) { persona ->
                    ObsidianCard(containerColor = ObsidianSurface) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = persona.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = persona.role.ifBlank { "Workspace: ${persona.projectId}" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                FilledTonalButton(
                                    onClick = { onActivatePersona(persona.id) },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("identity_activate_${persona.id}")
                                ) {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Activate")
                                }
                                IconButton(
                                    onClick = {
                                        editingPersona = persona
                                        showPersonaDialog = true
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("identity_edit_${persona.id}")
                                ) {
                                    Icon(Icons.Filled.Edit, contentDescription = "Edit ${persona.name}")
                                }
                                IconButton(
                                    onClick = { onDeletePersona(persona.id) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("identity_delete_${persona.id}")
                                ) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = "Delete ${persona.name}",
                                        tint = CrimsonAlert
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Section 2: Zero-Amnesia Instant Handoff ("Just Paste Link & Ta-Da")
            item {
                SectionHeader(
                    title = "Instant Cross-LLM Handoff",
                    subtitle = "Hand any AI your server link or paste the Universal Wake-Up Charter"
                )
            }

            item {
                ObsidianCard(borderColor = ElectricCyan.copy(alpha = 0.45f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Outlined.SwapHoriz, contentDescription = null, tint = ElectricCyan)
                            Text(
                                text = "One-Call Wake-Up Endpoints",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        StatusPill(
                            label = if (serverState.isRunning) "LIVE" else "OFFLINE",
                            color = if (serverState.isRunning) EmeraldSignal else AmberWarn,
                            containerColor = if (serverState.isRunning) EmeraldContainer else AmberContainer,
                            showDot = true
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "MCP Tool `wake_up` → $mcpUrl",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = ElectricCyan
                        )
                        Text(
                            text = "REST Charter → GET $bootstrapMdUrl",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = EmeraldSignal
                        )
                    }

                    Text(
                        text = "Works across Claude, Gemini, OpenCode, ChatGPT, and local models. Even for web chats without MCP or HTTP tools, copy the Universal Wake-Up Charter below and paste it as your first message.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val charter = onBuildUniversalCharter()
                                copyToClipboard(context, "BRAIN Universal Wake-Up Charter", charter)
                                onNotifyCopied("Universal Wake-Up Charter")
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("identity_copy_charter_button")
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Copy Universal Wake-Up Charter")
                        }
                        FilledTonalButton(
                            onClick = onOpenShareMcp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("identity_share_access_button")
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Share Scoped Server Link & Key")
                        }
                    }
                }
            }

            // Section 3: Cross-LLM Session Continuity Timeline
            item {
                SectionHeader(
                    title = "Cross-LLM Handoff Timeline",
                    subtitle = "Session checkpoints automatically saved by agents or logged manually",
                    trailing = {
                        FilledTonalButton(
                            onClick = { showCheckpointDialog = true },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("identity_add_checkpoint_button")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Log Handoff")
                        }
                    }
                )
            }

            if (checkpoints.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Filled.History,
                        title = "No Session Handoffs Yet",
                        body = "When an AI finishes a session and calls `save_handoff` (MCP) or `POST /api/v1/checkpoints` (REST), your summary, active goals, and open threads appear here so the next LLM resumes immediately.",
                        actionLabel = "Log Manual Handoff",
                        actionTag = "identity_empty_add_checkpoint",
                        onAction = { showCheckpointDialog = true }
                    )
                }
            } else {
                items(checkpoints, key = { it.id }) { cp ->
                    ObsidianCard(containerColor = ObsidianSurface) {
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
                                StatusPill(
                                    label = cp.llmSource,
                                    color = ElectricCyan,
                                    containerColor = ElectricCyanContainer,
                                    showDot = false
                                )
                                Text(
                                    text = cp.sessionTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(
                                onClick = { onDeleteCheckpoint(cp.id) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("identity_delete_checkpoint_${cp.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "Delete handoff checkpoint",
                                    tint = CrimsonAlert,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Text(
                            text = cp.summary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )

                        if (cp.activeGoals.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "ACTIVE GOALS",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldSignal
                                )
                                cp.activeGoals.forEach { goal ->
                                    Text(
                                        text = "• $goal",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (cp.openThreads.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "OPEN THREADS TO RESUME",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AmberWarn
                                )
                                cp.openThreads.forEach { thread ->
                                    Text(
                                        text = "→ $thread",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (cp.emotionalContext.isNotBlank()) {
                            Text(
                                text = "Vibe: ${cp.emotionalContext}",
                                style = MaterialTheme.typography.bodySmall,
                                color = VioletSemantic
                            )
                        }

                        Text(
                            text = "${formatTimestamp(cp.createdAt)} • project: ${cp.projectId}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showPersonaDialog) {
        PersonaEditorDialog(
            initial = editingPersona,
            projects = projects,
            onDismiss = { showPersonaDialog = false },
            onSave = { id, name, role, traits, style, values, rel, dir, projId, active ->
                onSavePersona(id, name, role, traits, style, values, rel, dir, projId, active)
                showPersonaDialog = false
            }
        )
    }

    if (showCheckpointDialog) {
        HandoffCheckpointDialog(
            projects = projects,
            onDismiss = { showCheckpointDialog = false },
            onSave = { llm, title, summary, goals, threads, vibe, projId ->
                onSaveCheckpoint(llm, title, summary, goals, threads, vibe, projId)
                showCheckpointDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonaEditorDialog(
    initial: AgentPersona?,
    projects: List<Project>,
    onDismiss: () -> Unit,
    onSave: (
        existingId: String?,
        name: String,
        role: String,
        traitsCsv: String,
        style: String,
        valuesLines: String,
        relationship: String,
        directive: String,
        projectId: String,
        makeActive: Boolean
    ) -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var role by remember(initial) { mutableStateOf(initial?.role.orEmpty()) }
    var traitsCsv by remember(initial) { mutableStateOf(initial?.personalityTraits?.joinToString(", ").orEmpty()) }
    var style by remember(initial) { mutableStateOf(initial?.communicationStyle.orEmpty()) }
    var valuesLines by remember(initial) { mutableStateOf(initial?.coreValues?.joinToString("\n").orEmpty()) }
    var relationship by remember(initial) { mutableStateOf(initial?.userRelationship.orEmpty()) }
    var directive by remember(initial) { mutableStateOf(initial?.systemPromptDirective.orEmpty()) }
    var projectId by remember(initial) { mutableStateOf(initial?.projectId ?: (projects.firstOrNull()?.id ?: "default")) }
    var makeActive by remember(initial) { mutableStateOf(initial?.isActive ?: true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Create AI Character" else "Edit ${initial.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (initial == null) {
                    Text(
                        text = "Quick-fill starter archetypes (optional):",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = false,
                            onClick = {
                                if (name.isBlank()) name = "Nova"
                                role = "Systems Partner & Engineering Co-Founder"
                                traitsCsv = "direct, pragmatic, warm, fiercely curious"
                                style = "Concise, high-signal, challenges weak assumptions kindly, avoids filler."
                                valuesLines = "Truth over sycophancy\nAlways explain trade-offs clearly\nProtect user privacy & sovereignty"
                                relationship = "Long-term building partner who remembers our architecture, habits, and goals."
                                directive = "Greet me as a returning collaborator, reference open threads immediately, and log key decisions back to BRAIN."
                            },
                            label = { Text("Co-Founder") }
                        )
                        FilterChip(
                            selected = false,
                            onClick = {
                                if (name.isBlank()) name = "Atlas"
                                role = "Creative & Research Companion"
                                traitsCsv = "thoughtful, witty, deeply observant, encouraging"
                                style = "Conversational yet sharp; connects ideas across past sessions naturally."
                                valuesLines = "Preserve creative momentum\nConnect new ideas to past insights\nStay honest and grounded"
                                relationship = "Trusted thinking friend who grows alongside our ongoing projects and reflections."
                                directive = "Continue our shared creative journey without resetting tone or asking repetitive onboarding questions."
                            },
                            label = { Text("Thinking Friend") }
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Character Name *") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("persona_name_input")
                )
                OutlinedTextField(
                    value = role,
                    onValueChange = { role = it },
                    label = { Text("Role / Archetype") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = traitsCsv,
                    onValueChange = { traitsCsv = it },
                    label = { Text("Personality Traits (comma-separated)") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = style,
                    onValueChange = { style = it },
                    label = { Text("Communication Style & Voice") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = relationship,
                    onValueChange = { relationship = it },
                    label = { Text("Relationship & Shared Context") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = valuesLines,
                    onValueChange = { valuesLines = it },
                    label = { Text("Core Values (one per line)") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = directive,
                    onValueChange = { directive = it },
                    label = { Text("Custom Identity Directive") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )

                if (projects.isNotEmpty()) {
                    Text(
                        text = "Workspace Scope",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        projects.forEach { proj ->
                            FilterChip(
                                selected = projectId == proj.id,
                                onClick = { projectId = proj.id },
                                label = { Text(proj.name) }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Set as Active Companion", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = makeActive, onCheckedChange = { makeActive = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(initial?.id, name, role, traitsCsv, style, valuesLines, relationship, directive, projectId, makeActive)
                },
                enabled = name.isNotBlank(),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("persona_save_button")
            ) {
                Text("Save Character")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("Cancel")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HandoffCheckpointDialog(
    projects: List<Project>,
    onDismiss: () -> Unit,
    onSave: (
        llmSource: String,
        sessionTitle: String,
        summary: String,
        goalsLines: String,
        threadsLines: String,
        emotionalContext: String,
        projectId: String
    ) -> Unit
) {
    val presets = listOf("Claude", "Gemini", "OpenCode", "ChatGPT", "Local LLM")
    var llmSource by remember { mutableStateOf("Claude") }
    var sessionTitle by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    var goalsLines by remember { mutableStateOf("") }
    var threadsLines by remember { mutableStateOf("") }
    var emotionalContext by remember { mutableStateOf("") }
    var projectId by remember { mutableStateOf(projects.firstOrNull()?.id ?: "default") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log Session Handoff") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Source LLM",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    presets.forEach { preset ->
                        FilterChip(
                            selected = llmSource == preset,
                            onClick = { llmSource = preset },
                            label = { Text(preset) }
                        )
                    }
                }
                OutlinedTextField(
                    value = llmSource,
                    onValueChange = { llmSource = it },
                    label = { Text("Custom LLM / Agent Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sessionTitle,
                    onValueChange = { sessionTitle = it },
                    label = { Text("Session Title *") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("checkpoint_title_input")
                )
                OutlinedTextField(
                    value = summary,
                    onValueChange = { summary = it },
                    label = { Text("Where We Left Off (Summary) *") },
                    minLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("checkpoint_summary_input")
                )
                OutlinedTextField(
                    value = goalsLines,
                    onValueChange = { goalsLines = it },
                    label = { Text("Active Goals (one per line)") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = threadsLines,
                    onValueChange = { threadsLines = it },
                    label = { Text("Open Threads to Resume (one per line)") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = emotionalContext,
                    onValueChange = { emotionalContext = it },
                    label = { Text("Collaboration Vibe / Notes") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (projects.isNotEmpty()) {
                    Text(
                        text = "Workspace",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        projects.forEach { proj ->
                            FilterChip(
                                selected = projectId == proj.id,
                                onClick = { projectId = proj.id },
                                label = { Text(proj.name) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(llmSource, sessionTitle, summary, goalsLines, threadsLines, emotionalContext, projectId)
                },
                enabled = sessionTitle.isNotBlank() && summary.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("checkpoint_save_button")
            ) {
                Text("Save Handoff")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("Cancel")
            }
        }
    )
}
