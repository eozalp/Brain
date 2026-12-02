package com.example.brain.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.brain.core.model.AttachmentKind
import com.example.brain.core.model.KnowledgeAttachment
import com.example.brain.storage.AttachmentBlobStore
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBorder
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletSemantic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AttachmentsSectionCard(
    attachments: List<KnowledgeAttachment>,
    projectId: String,
    recordId: String?,
    onAttachUri: (uri: Uri, kind: AttachmentKind, projectId: String, recordId: String?, caption: String) -> Unit,
    onDeleteAttachment: (String) -> Unit,
    getBlobFile: (String) -> File,
    modifier: Modifier = Modifier
) {
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var pendingKind by remember { mutableStateOf(AttachmentKind.PICTURE) }
    var captionInput by remember { mutableStateOf("") }

    // Play-policy-compliant zero-permission Android Photo Picker for pictures
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pendingUri = uri
            pendingKind = AttachmentKind.PICTURE
            captionInput = ""
        }
    }

    // Play-policy-compliant zero-permission SAF picker for diagrams (SVG, Mermaid, Draw.io, PNG/WebP)
    val diagramPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingUri = uri
            pendingKind = AttachmentKind.DIAGRAM
            captionInput = ""
        }
    }

    // Play-policy-compliant zero-permission SAF picker for relevant files (PDF, JSON, CSV, code, logs)
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingUri = uri
            pendingKind = AttachmentKind.DOCUMENT_FILE
            captionInput = ""
        }
    }

    val totalOriginal = attachments.sumOf { it.originalBytes }
    val totalStored = attachments.sumOf { it.storedBytes }
    val savedPercent = if (totalOriginal > 0L) {
        (((totalOriginal - totalStored).coerceAtLeast(0L) * 100L) / totalOriginal).toInt()
    } else 0

    ObsidianCard(
        modifier = modifier,
        containerColor = ObsidianSurface,
        borderColor = ElectricCyan.copy(alpha = 0.35f)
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
                Icon(Icons.Outlined.Compress, contentDescription = null, tint = ElectricCyan)
                Text(
                    text = "Pictures, Diagrams & Files (${attachments.size})",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            if (totalOriginal > 0L) {
                StatusPill(
                    label = if (savedPercent > 0) "-$savedPercent% SAVED" else AttachmentBlobStore.formatBytes(totalStored),
                    color = EmeraldSignal,
                    containerColor = EmeraldContainer,
                    showDot = false
                )
            }
        }

        Text(
            text = if (recordId != null) {
                "Auto-optimized (WebP downscale, SVG minify + GZIP, SHA-256 deduplication) and bundled into .brainvault & JSON backups."
            } else {
                "Attaches to project '$projectId' with automatic WebP/GZIP optimization & deduplication. Save record first to link directly to this note."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("attach_picture_button")
            ) {
                Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Picture", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            OutlinedButton(
                onClick = {
                    diagramPickerLauncher.launch(arrayOf("image/*", "text/*", "application/xml", "application/json", "*/*"))
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("attach_diagram_button")
            ) {
                Icon(Icons.Outlined.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Diagram", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            OutlinedButton(
                onClick = {
                    filePickerLauncher.launch(arrayOf("*/*"))
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("attach_file_button")
            ) {
                Icon(Icons.Outlined.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("File", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (attachments.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            attachments.forEach { att ->
                AttachmentRowItem(
                    attachment = att,
                    blobFile = remember(att.sha256) { getBlobFile(att.sha256) },
                    onDelete = { onDeleteAttachment(att.id) }
                )
            }
        }
    }

    if (pendingUri != null) {
        AlertDialog(
            onDismissRequest = { pendingUri = null },
            title = { Text("Optimize & Attach ${pendingKind.label}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Add an optional short caption so AI agents can understand this ${pendingKind.label.lowercase()} without burning tokens on binary bytes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = captionInput,
                        onValueChange = { captionInput = it },
                        label = { Text("Caption (optional)") },
                        placeholder = { Text("e.g., Auth service architecture diagram") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("attachment_caption_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val uri = pendingUri
                        pendingUri = null
                        if (uri != null) {
                            onAttachUri(uri, pendingKind, projectId, recordId, captionInput)
                        }
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("attachment_confirm_button")
                ) {
                    Text("Optimize & Save")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingUri = null },
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun AttachmentRowItem(
    attachment: KnowledgeAttachment,
    blobFile: File,
    onDelete: () -> Unit
) {
    val isRasterPreviewable = attachment.mimeType.startsWith("image/") &&
        attachment.mimeType != "image/svg+xml" &&
        !attachment.compressionCodec.contains("gzip", ignoreCase = true)

    var previewBitmap by remember(attachment.sha256) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(attachment.sha256, isRasterPreviewable) {
        if (isRasterPreviewable && blobFile.exists()) {
            previewBitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    BitmapFactory.decodeFile(blobFile.absolutePath, opts)
                }.getOrNull()
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ObsidianCanvas)
            .border(1.dp, ObsidianBorder, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(ObsidianSurface),
            contentAlignment = Alignment.Center
        ) {
            val bmp = previewBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = attachment.caption.ifBlank { attachment.fileName },
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(48.dp)
                )
            } else {
                Icon(
                    imageVector = when (attachment.kind) {
                        AttachmentKind.PICTURE -> Icons.Outlined.Image
                        AttachmentKind.DIAGRAM -> Icons.Outlined.AccountTree
                        AttachmentKind.DOCUMENT_FILE -> Icons.Outlined.InsertDriveFile
                    },
                    contentDescription = attachment.kind.label,
                    tint = when (attachment.kind) {
                        AttachmentKind.PICTURE -> ElectricCyan
                        AttachmentKind.DIAGRAM -> VioletSemantic
                        AttachmentKind.DOCUMENT_FILE -> EmeraldSignal
                    }
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = attachment.fileName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val dims = if (attachment.width != null && attachment.height != null) {
                " • ${attachment.width}×${attachment.height}"
            } else ""
            Text(
                text = "${AttachmentBlobStore.formatBytes(attachment.originalBytes)} → ${AttachmentBlobStore.formatBytes(attachment.storedBytes)} (${attachment.compressionCodec}$dims)",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = EmeraldSignal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (attachment.caption.isNotBlank()) {
                Text(
                    text = attachment.caption,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (attachment.extractedText.isNotBlank()) {
                Text(
                    text = attachment.extractedText.take(90),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    label = attachment.kind.label.uppercase(),
                    color = VioletSemantic,
                    containerColor = VioletContainer,
                    showDot = false
                )
                if (attachment.savingsPercent > 0) {
                    StatusPill(
                        label = "-${attachment.savingsPercent}%",
                        color = EmeraldSignal,
                        containerColor = EmeraldContainer,
                        showDot = false
                    )
                }
            }
        }

        IconButton(
            onClick = onDelete,
            modifier = Modifier
                .size(48.dp)
                .testTag("delete_attachment_${attachment.id}")
        ) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = "Delete attachment ${attachment.fileName}",
                tint = CrimsonAlert
            )
        }
    }
}
