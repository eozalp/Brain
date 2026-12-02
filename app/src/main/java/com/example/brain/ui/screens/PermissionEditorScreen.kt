package com.example.brain.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.Permission
import com.example.brain.core.model.PermissionCategory
import com.example.brain.core.model.PermissionPreset
import com.example.brain.core.model.Project
import com.example.brain.ui.components.ObsidianCard
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionEditorScreen(
    profile: AccessProfile?,
    projects: List<Project>,
    onSaveProfile: (AccessProfile) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    if (profile == null) {
        Scaffold(containerColor = ObsidianCanvas) { p ->
            Column(modifier = Modifier.padding(p).padding(16.dp)) {
                Text("Access profile not found.")
                Button(onClick = onBack) { Text("Back") }
            }
        }
        return
    }

    var allowedProtocol by remember(profile.id) { mutableStateOf(profile.allowedProtocol) }
    var permissions by remember(profile.id) { mutableStateOf(profile.permissions) }
    var selectedProjects by remember(profile.id) { mutableStateOf(profile.scope.allowedProjects) }
    var foldersCsv by remember(profile.id) { mutableStateOf(profile.scope.allowedFolders.joinToString(", ")) }
    var tagsCsv by remember(profile.id) { mutableStateOf(profile.scope.allowedTags.joinToString(", ")) }
    var rateLimit by remember(profile.id) { mutableStateOf(profile.limits.rateLimitPerMinute.toString()) }
    var maxItems by remember(profile.id) { mutableStateOf(profile.limits.maxRetrievalItems.toString()) }
    var cidrsCsv by remember(profile.id) { mutableStateOf(profile.limits.allowedCidrs.joinToString(", ")) }
    var requireDestructive by remember(profile.id) { mutableStateOf(profile.limits.requireApprovalForDestructive) }

    fun commit() {
        val updated = profile.copy(
            preset = PermissionPreset.CUSTOM,
            allowedProtocol = allowedProtocol,
            permissions = permissions,
            scope = profile.scope.copy(
                allowedProjects = selectedProjects,
                allowedFolders = foldersCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet(),
                allowedTags = tagsCsv.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
            ),
            limits = profile.limits.copy(
                rateLimitPerMinute = rateLimit.toIntOrNull()?.coerceIn(1, 1000) ?: 60,
                maxRetrievalItems = maxItems.toIntOrNull()?.coerceIn(1, 200) ?: 25,
                allowedCidrs = cidrsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() },
                requireApprovalForDestructive = requireDestructive
            )
        )
        onSaveProfile(updated)
        onBack()
    }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = { Text("Permissions: ${profile.agentName}") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
                actions = {
                    IconButton(onClick = { commit() }, modifier = Modifier.testTag("perm_editor_save")) {
                        Icon(Icons.Filled.Check, contentDescription = "Save permissions")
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
                ObsidianCard(containerColor = ObsidianSurface) {
                    Text("Allowed Protocol", style = MaterialTheme.typography.titleSmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(AccessProtocol.entries) { proto ->
                            FilterChip(
                                selected = allowedProtocol == proto,
                                onClick = { allowedProtocol = proto },
                                label = { Text(proto.label) }
                            )
                        }
                    }
                    Text("Quick Apply Preset", style = MaterialTheme.typography.titleSmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PermissionPreset.entries) { p ->
                            FilterChip(
                                selected = false,
                                onClick = { permissions = p.defaultPermissions },
                                label = { Text(p.label) }
                            )
                        }
                    }
                }
            }

            item {
                ObsidianCard(containerColor = ObsidianSurface) {
                    Text("Scope & Rate Controls", style = MaterialTheme.typography.titleMedium, color = ElectricCyan)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(projects, key = { it.id }) { proj ->
                            val sel = proj.id in selectedProjects
                            FilterChip(
                                selected = sel,
                                onClick = { selectedProjects = if (sel) selectedProjects - proj.id else selectedProjects + proj.id },
                                label = { Text(proj.name) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = foldersCsv,
                        onValueChange = { foldersCsv = it },
                        label = { Text("Allowed Folders") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = tagsCsv,
                        onValueChange = { tagsCsv = it },
                        label = { Text("Allowed Tags") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = rateLimit,
                            onValueChange = { rateLimit = it.filter { c -> c.isDigit() } },
                            label = { Text("Req/Min") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = maxItems,
                            onValueChange = { maxItems = it.filter { c -> c.isDigit() } },
                            label = { Text("Max Items") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = cidrsCsv,
                        onValueChange = { cidrsCsv = it },
                        label = { Text("Allowed IP CIDRs") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Require approval for destructive ops", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = requireDestructive, onCheckedChange = { requireDestructive = it })
                    }
                }
            }

            PermissionCategory.entries.forEach { category ->
                item {
                    ObsidianCard(containerColor = ObsidianSurface) {
                        Text("${category.label} Capabilities", style = MaterialTheme.typography.titleMedium, color = ElectricCyan)
                        Permission.entries.filter { it.category == category }.forEach { perm ->
                            val blocked = perm == Permission.CREATE_TOKENS || perm == Permission.MANAGE_PERMISSIONS
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = perm in permissions,
                                    enabled = !blocked,
                                    onCheckedChange = { checked ->
                                        permissions = if (checked) permissions + perm else permissions - perm
                                    }
                                )
                                Column {
                                    Text(perm.label, style = MaterialTheme.typography.bodyMedium)
                                    if (blocked) {
                                        Text(
                                            text = "Locked server-side to prevent self-escalation",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AmberWarn
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = { commit() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("perm_editor_apply_button")
                ) {
                    Text("Apply Effective Permissions (${permissions.size})")
                }
            }
        }
    }
}
