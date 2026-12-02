package com.example.brain.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EnhancedEncryption
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.ImportResult
import com.example.brain.core.auth.VaultCrypto
import com.example.brain.core.model.KnowledgeAttachment
import com.example.brain.core.model.Project
import com.example.brain.storage.AttachmentBlobStore
import com.example.brain.storage.RestoreSummary
import com.example.brain.ui.components.MonoCodeBlock
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.SectionHeader
import com.example.brain.ui.components.StatusPill
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletSemantic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupRestoreScreen(
    projects: List<Project>,
    recordCount: Int,
    projectCount: Int,
    relationshipCount: Int,
    personaCount: Int,
    checkpointCount: Int,
    attachments: List<KnowledgeAttachment>,
    lastBackupPreview: String?,
    lastRestoreSummary: RestoreSummary?,
    lastImportResult: ImportResult?,
    onExportUri: (Uri) -> Unit,
    onRestoreUri: (Uri) -> Unit,
    onExportEncryptedUri: (Uri, String) -> Unit,
    onRestoreEncryptedUri: (Uri, String) -> Unit,
    onGeneratePreview: () -> Unit,
    onExportMarkdownUri: (Uri, String?) -> Unit,
    onImportKnowledgeUri: (Uri, String) -> Unit,
    onPreviewMarkdown: (String?) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val uniqueStoredBytes = remember(attachments) {
        attachments.distinctBy { it.sha256 }.sumOf { it.storedBytes }
    }
    val totalOriginalBytes = remember(attachments) {
        attachments.sumOf { it.originalBytes }
    }
    val totalSavedPercent = if (totalOriginalBytes > 0L) {
        (((totalOriginalBytes - uniqueStoredBytes).coerceAtLeast(0L) * 100L) / totalOriginalBytes).toInt()
    } else 0

    // Null = export all projects / import into default project
    var selectedProjectId by remember { mutableStateOf<String?>(null) }
    var pendingEncryptedPassphrase by remember { mutableStateOf("") }
    var showEncryptExportDialog by remember { mutableStateOf(false) }
    var showDecryptRestoreDialog by remember { mutableStateOf(false) }
    var pendingDecryptUri by remember { mutableStateOf<Uri?>(null) }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) onExportUri(uri)
    }

    val restoreSnapshotLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onRestoreUri(uri)
    }

    val exportEncryptedLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val pass = pendingEncryptedPassphrase
        pendingEncryptedPassphrase = ""
        if (uri != null && pass.length >= VaultCrypto.MIN_PASSPHRASE_LENGTH) {
            onExportEncryptedUri(uri, pass)
        }
    }

    val openEncryptedLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingDecryptUri = uri
            showDecryptRestoreDialog = true
        }
    }

    val exportMarkdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        if (uri != null) onExportMarkdownUri(uri, selectedProjectId)
    }

    val importKnowledgeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportKnowledgeUri(uri, selectedProjectId ?: "default")
    }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = { Text("Import, Export & Vaults") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("backup_back_button")) {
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Section 1: End-to-End Encrypted Portable Brain Vault (.brainvault)
            item {
                SectionHeader(
                    title = "Encrypted Portable Brain Vault",
                    subtitle = "PBKDF2-HMAC-SHA256 (120k) + AES-256-GCM full character & memory archive"
                )
            }

            item {
                ObsidianCard(
                    containerColor = ObsidianSurface,
                    borderColor = VioletSemantic.copy(alpha = 0.55f)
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
                            Icon(Icons.Outlined.EnhancedEncryption, contentDescription = null, tint = VioletSemantic)
                            Text("Zero-Trust .brainvault", style = MaterialTheme.typography.titleMedium)
                        }
                        StatusPill(
                            label = "AES-256-GCM",
                            color = VioletSemantic,
                            containerColor = VioletContainer,
                            showDot = false
                        )
                    }
                    Text(
                        text = "$personaCount character(s) • $checkpointCount handoff(s) • $recordCount record(s) • ${attachments.size} attachment(s) • $relationshipCount link(s)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ElectricCyan
                    )
                    if (attachments.isNotEmpty()) {
                        Text(
                            text = "Media & Files Footprint: ${AttachmentBlobStore.formatBytes(uniqueStoredBytes)} deduplicated (from ${AttachmentBlobStore.formatBytes(totalOriginalBytes)}, -$totalSavedPercent% storage saved)",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldSignal
                        )
                    }
                    Text(
                        text = "Packages your entire AI companion character, cross-LLM handoff timeline, knowledge records, optimized pictures/diagrams/files (deduplicated once by SHA-256), immutable history, and graph into a passphrase-encrypted archive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { showEncryptExportDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = VioletSemantic),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("vault_export_encrypted_button")
                        ) {
                            Icon(Icons.Outlined.EnhancedEncryption, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Encrypt Export")
                        }
                        OutlinedButton(
                            onClick = { openEncryptedLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("vault_restore_encrypted_button")
                        ) {
                            Icon(Icons.Outlined.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Decrypt Restore")
                        }
                    }
                }
            }

            if (lastRestoreSummary != null) {
                item {
                    ObsidianCard(
                        borderColor = if (lastRestoreSummary.valid) EmeraldSignal else CrimsonAlert
                    ) {
                        StatusPill(
                            label = when {
                                !lastRestoreSummary.valid -> "RESTORE REJECTED"
                                lastRestoreSummary.wasEncrypted -> "DECRYPTED & VERIFIED"
                                else -> "CHECKSUM VALID"
                            },
                            color = if (lastRestoreSummary.valid) EmeraldSignal else CrimsonAlert,
                            containerColor = if (lastRestoreSummary.valid) EmeraldContainer else CrimsonContainer
                        )
                        Text(lastRestoreSummary.message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // Section 2: Portable Knowledge Import & Export (Markdown & JSON)
            item {
                SectionHeader(
                    title = "Knowledge Import & Export",
                    subtitle = "Portable Markdown (YAML frontmatter) & JSON via zero-permission Android SAF"
                )
            }

            item {
                ObsidianCard(
                    containerColor = ObsidianSurface,
                    borderColor = ElectricCyan.copy(alpha = 0.35f)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Description, contentDescription = null, tint = ElectricCyan)
                        Text("Markdown & Portable JSON Transfer", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "Filter export by project or pick a target project when importing Markdown (.md) notes, multi-document bundles, or JSON knowledge arrays.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
                                onClick = { selectedProjectId = proj.id },
                                label = { Text(proj.name) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                val slug = selectedProjectId ?: "all"
                                exportMarkdownLauncher.launch("brain-knowledge-$slug-${System.currentTimeMillis()}.md")
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("export_markdown_button")
                        ) {
                            Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export .md")
                        }
                        OutlinedButton(
                            onClick = {
                                importKnowledgeLauncher.launch(arrayOf("text/markdown", "text/plain", "application/json", "*/*"))
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("import_knowledge_button")
                        ) {
                            Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import File")
                        }
                    }
                    OutlinedButton(
                        onClick = { onPreviewMarkdown(selectedProjectId) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("preview_markdown_button")
                    ) {
                        Text("Preview Markdown Frontmatter Export")
                    }
                }
            }

            if (lastImportResult != null) {
                item {
                    ObsidianCard(
                        borderColor = when {
                            !lastImportResult.success -> CrimsonAlert
                            lastImportResult.conflictsDetected > 0 -> AmberWarn
                            else -> EmeraldSignal
                        }
                    ) {
                        StatusPill(
                            label = if (lastImportResult.success) {
                                "IMPORTED ${lastImportResult.importedCount} (${lastImportResult.format.uppercase()})"
                            } else {
                                "IMPORT FAILED"
                            },
                            color = when {
                                !lastImportResult.success -> CrimsonAlert
                                lastImportResult.conflictsDetected > 0 -> AmberWarn
                                else -> EmeraldSignal
                            },
                            containerColor = when {
                                !lastImportResult.success -> CrimsonContainer
                                lastImportResult.conflictsDetected > 0 -> AmberContainer
                                else -> EmeraldContainer
                            }
                        )
                        Text(lastImportResult.message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // Section 3: Plaintext SHA-256 Checksummed Snapshot
            item {
                SectionHeader(
                    title = "Integrity-Verified JSON Snapshots",
                    subtitle = "Plaintext SHA-256 checksummed database backup & restore (excludes token hashes)"
                )
            }

            item {
                ObsidianCard(containerColor = ObsidianSurface) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.VerifiedUser, contentDescription = null, tint = EmeraldSignal)
                        Text("Current Embedded Database", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "$projectCount project(s) • $recordCount record(s) • ${attachments.size} attachment(s) • $personaCount character(s) • $checkpointCount handoff(s)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Snapshots (v3) export knowledge, deduplicated optimized pictures/diagrams/files, immutable version history, entity graphs, AI characters, and cross-LLM checkpoints while excluding sensitive authentication token hashes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { exportJsonLauncher.launch("brain-backup-${System.currentTimeMillis()}.json") },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("backup_export_button")
                        ) {
                            Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Export JSON")
                        }
                        OutlinedButton(
                            onClick = { restoreSnapshotLauncher.launch(arrayOf("application/json", "text/plain")) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("backup_restore_button")
                        ) {
                            Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Restore")
                        }
                    }
                    OutlinedButton(
                        onClick = onGeneratePreview,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("backup_preview_button")
                    ) {
                        Text("Generate In-Memory SHA-256 Snapshot Preview")
                    }
                }
            }

            if (!lastBackupPreview.isNullOrBlank()) {
                item {
                    MonoCodeBlock(
                        label = "EXPORT PREVIEW",
                        text = lastBackupPreview.take(1800) + if (lastBackupPreview.length > 1800) "\n... (truncated preview)" else ""
                    )
                }
            }
        }
    }

    if (showEncryptExportDialog) {
        VaultPassphraseDialog(
            title = "Encrypt Brain Vault",
            subtitle = "Choose a strong passphrase (min ${VaultCrypto.MIN_PASSPHRASE_LENGTH} chars). Without it, the vault cannot be decrypted.",
            confirmLabel = "Choose File & Encrypt",
            requireConfirmField = true,
            onDismiss = { showEncryptExportDialog = false },
            onConfirm = { pass ->
                showEncryptExportDialog = false
                pendingEncryptedPassphrase = pass
                exportEncryptedLauncher.launch("brain-vault-${System.currentTimeMillis()}.brainvault")
            }
        )
    }

    if (showDecryptRestoreDialog && pendingDecryptUri != null) {
        VaultPassphraseDialog(
            title = "Decrypt Brain Vault",
            subtitle = "Enter the passphrase used when exporting this .brainvault archive.",
            confirmLabel = "Decrypt & Restore",
            requireConfirmField = false,
            onDismiss = {
                showDecryptRestoreDialog = false
                pendingDecryptUri = null
            },
            onConfirm = { pass ->
                val uri = pendingDecryptUri
                showDecryptRestoreDialog = false
                pendingDecryptUri = null
                if (uri != null) {
                    onRestoreEncryptedUri(uri, pass)
                }
            }
        )
    }
}

@Composable
private fun VaultPassphraseDialog(
    title: String,
    subtitle: String,
    confirmLabel: String,
    requireConfirmField: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var pass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }

    val valid = if (requireConfirmField) {
        pass.length >= VaultCrypto.MIN_PASSPHRASE_LENGTH && pass == confirm
    } else {
        pass.isNotBlank()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("Vault Passphrase") },
                    singleLine = true,
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { reveal = !reveal }) {
                            Icon(
                                imageVector = if (reveal) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (reveal) "Hide passphrase" else "Show passphrase"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vault_passphrase_input")
                )
                if (requireConfirmField) {
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = { confirm = it },
                        label = { Text("Confirm Passphrase") },
                        singleLine = true,
                        visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                        isError = confirm.isNotEmpty() && confirm != pass,
                        supportingText = {
                            if (confirm.isNotEmpty() && confirm != pass) {
                                Text("Passphrases do not match")
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vault_passphrase_confirm_input")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(pass) },
                enabled = valid,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("vault_passphrase_confirm_button")
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                Text("Cancel")
            }
        }
    )
}
