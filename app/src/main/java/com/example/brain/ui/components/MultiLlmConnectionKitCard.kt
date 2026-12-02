package com.example.brain.ui.components

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.NetworkMethod
import com.example.brain.core.model.ServerConfig
import com.example.brain.protocol.ClientConnectionKitGenerator
import com.example.brain.protocol.LlmClientTarget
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
import com.example.ui.theme.ObsidianSurfaceElevated

@Composable
fun MultiLlmConnectionKitCard(
    agentName: String,
    allowedProtocol: AccessProtocol,
    defaultNetworkMethod: NetworkMethod,
    serverConfig: ServerConfig,
    diagnostics: NetworkDiagnosticsInfo,
    oneTimePlaintextToken: String? = null,
    showQrByDefault: Boolean = false,
    onCopied: ((String) -> Unit)? = null,
    onRotateRequested: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val targets = remember(allowedProtocol) {
        ClientConnectionKitGenerator.availableTargets(allowedProtocol)
    }

    val initialMethod = remember(defaultNetworkMethod, diagnostics, serverConfig.publicProxyBaseUrl) {
        ClientConnectionKitGenerator.recommendedMethod(defaultNetworkMethod, diagnostics, serverConfig)
    }
    var selectedMethod by remember(initialMethod) { mutableStateOf(initialMethod) }

    val initialTarget = remember(agentName, targets) {
        inferInitialTarget(agentName, targets)
    }
    var selectedTarget by remember(initialTarget) { mutableStateOf(initialTarget) }
    val activeTarget = if (selectedTarget in targets) selectedTarget else targets.first()

    var includeLiveKey by remember(oneTimePlaintextToken) {
        mutableStateOf(!oneTimePlaintextToken.isNullOrBlank())
    }
    var showQr by remember(showQrByDefault) { mutableStateOf(showQrByDefault) }

    val endpointBundle = remember(selectedMethod, diagnostics, serverConfig) {
        ClientConnectionKitGenerator.resolveEndpointBundle(selectedMethod, diagnostics, serverConfig)
    }
    val effectiveKey = if (!oneTimePlaintextToken.isNullOrBlank() && includeLiveKey) {
        oneTimePlaintextToken
    } else {
        ClientConnectionKitGenerator.TOKEN_PLACEHOLDER
    }
    val kit = remember(activeTarget, endpointBundle, effectiveKey, agentName, allowedProtocol) {
        ClientConnectionKitGenerator.buildKit(
            target = activeTarget,
            mcpEndpoint = endpointBundle.mcpEndpoint,
            restBaseUrl = endpointBundle.restBaseUrl,
            apiKeyOrPlaceholder = effectiveKey,
            agentName = agentName.ifBlank { "Brain" },
            allowedProtocol = allowedProtocol
        )
    }

    ObsidianCard(
        modifier = modifier,
        containerColor = ObsidianSurface,
        borderColor = ElectricCyan.copy(alpha = 0.35f)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "1-Tap Multi-LLM Connection Kit",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Ready-to-paste configs & credential-free QR codes",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusPill(
                label = kit.protocolBadge,
                color = ElectricCyan,
                containerColor = ElectricCyanContainer,
                showDot = false
            )
        }

        // Transport route picker (Cloudflare HTTPS / Tailscale / Local Wi-Fi)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Endpoint Route",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(
                    listOf(
                        NetworkMethod.PUBLIC_HTTPS to "Public HTTPS",
                        NetworkMethod.TAILSCALE to "Tailscale",
                        NetworkMethod.LOCAL_NETWORK to "Local Wi-Fi"
                    )
                ) { (method, shortLabel) ->
                    FilterChip(
                        selected = selectedMethod == method,
                        onClick = { selectedMethod = method },
                        label = { Text(shortLabel) },
                        modifier = Modifier.testTag("kit_route_${method.name.lowercase()}")
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(ObsidianCanvas)
                    .border(
                        1.dp,
                        if (endpointBundle.isConfigured) EmeraldSignal.copy(alpha = 0.3f) else AmberWarn.copy(alpha = 0.35f),
                        MaterialTheme.shapes.small
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill(
                    label = if (endpointBundle.isConfigured) "READY" else "SETUP",
                    color = if (endpointBundle.isConfigured) EmeraldSignal else AmberWarn,
                    containerColor = if (endpointBundle.isConfigured) EmeraldContainer else AmberContainer
                )
                Text(
                    text = endpointBundle.statusNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // LLM client picker
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Target AI Client",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(targets, key = { it.id }) { target ->
                    FilterChip(
                        selected = activeTarget == target,
                        onClick = { selectedTarget = target },
                        label = { Text(target.label) },
                        modifier = Modifier.testTag("kit_client_${target.id}")
                    )
                }
            }
        }

        // One-time key interpolation toggle OR zero-trust placeholder hint
        if (!oneTimePlaintextToken.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(ObsidianSurfaceElevated)
                    .border(1.dp, ObsidianBorder, MaterialTheme.shapes.small)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Embed one-time key in snippet",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (includeLiveKey) {
                            "Ready for 1-tap paste. Turn off before sharing publicly."
                        } else {
                            "Redacted to ${ClientConnectionKitGenerator.TOKEN_PLACEHOLDER}."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = includeLiveKey,
                    onCheckedChange = { includeLiveKey = it },
                    modifier = Modifier.testTag("kit_embed_key_switch")
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(ObsidianSurfaceElevated)
                    .border(1.dp, AmberWarn.copy(alpha = 0.35f), MaterialTheme.shapes.small)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Brain stores only a salted key hash. Paste your saved key in place of ${ClientConnectionKitGenerator.TOKEN_PLACEHOLDER}.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (onRotateRequested != null) {
                    Spacer(Modifier.width(6.dp))
                    TextButton(
                        onClick = onRotateRequested,
                        modifier = Modifier.testTag("kit_rotate_key_button")
                    ) {
                        Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Rotate")
                    }
                }
            }
        }

        // Target path & quick 3-step guide
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(ObsidianCanvas)
                .border(1.dp, ObsidianBorder, MaterialTheme.shapes.small)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = kit.title,
                style = MaterialTheme.typography.titleSmall,
                color = ElectricCyan
            )
            Text(
                text = kit.configFilePath,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface
            )
            kit.quickSteps.forEachIndexed { idx, stepText ->
                Text(
                    text = "${idx + 1}. $stepText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Code block
        MonoCodeBlock(
            label = kit.snippetLabel,
            text = kit.configSnippet,
            copyTag = "kit_inline_copy_button",
            onCopied = { onCopied?.invoke(kit.target.label) }
        )

        // Primary Action Row: Copy Kit / Share Sheet / Endpoint QR
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    copyToClipboard(context, kit.shareSubject, kit.configSnippet)
                    onCopied?.invoke("${kit.target.label} config")
                },
                modifier = Modifier
                    .weight(1.3f)
                    .height(48.dp)
                    .testTag("kit_copy_config_button")
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy Kit")
            }
            OutlinedButton(
                onClick = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, kit.shareSubject)
                        putExtra(Intent.EXTRA_TEXT, kit.configSnippet)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, kit.shareSubject))
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("kit_share_config_button")
            ) {
                Icon(
                    Icons.Outlined.Share,
                    contentDescription = stringResource(R.string.cd_share_kit),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("Share")
            }
            OutlinedButton(
                onClick = { showQr = !showQr },
                modifier = Modifier
                    .weight(0.9f)
                    .height(48.dp)
                    .testTag("kit_toggle_qr_button")
            ) {
                Icon(
                    Icons.Outlined.QrCode2,
                    contentDescription = stringResource(R.string.cd_toggle_qr),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(if (showQr) "Hide" else "QR")
            }
        }

        // Collapsible Credential-Free Endpoint QR Code
        AnimatedVisibility(visible = showQr) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(ObsidianCanvas)
                    .border(1.dp, EmeraldSignal.copy(alpha = 0.3f), MaterialTheme.shapes.small)
                    .padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.VerifiedUser,
                        contentDescription = null,
                        tint = EmeraldSignal,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "${kit.qrLabel} • No Credentials Embedded",
                        style = MaterialTheme.typography.labelMedium,
                        color = EmeraldSignal
                    )
                }
                QrCodeDisplay(payload = kit.qrSafeUrl)
                Text(
                    text = kit.qrSafeUrl,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = ElectricCyan
                )
                TextButton(
                    onClick = {
                        copyToClipboard(context, kit.qrLabel, kit.qrSafeUrl)
                        onCopied?.invoke("Endpoint URL")
                    },
                    modifier = Modifier.testTag("kit_copy_qr_url_button")
                ) {
                    Text("Copy Endpoint URL")
                }
            }
        }
    }
}

private fun inferInitialTarget(agentName: String, targets: List<LlmClientTarget>): LlmClientTarget {
    val lower = agentName.lowercase()
    val preferred = when {
        lower.contains("cursor") -> LlmClientTarget.CURSOR
        lower.contains("claude code") -> LlmClientTarget.CLAUDE_CODE
        lower.contains("claude") -> LlmClientTarget.CLAUDE_DESKTOP
        lower.contains("opencode") -> LlmClientTarget.OPENCODE
        lower.contains("gemini") -> LlmClientTarget.GEMINI_CLI
        lower.contains("chatgpt") || lower.contains("gpt") || lower.contains("openai") -> LlmClientTarget.CHATGPT_ACTIONS
        lower.contains("curl") || lower.contains("rest") -> LlmClientTarget.REST_CURL
        else -> targets.first()
    }
    return if (preferred in targets) preferred else targets.first()
}
