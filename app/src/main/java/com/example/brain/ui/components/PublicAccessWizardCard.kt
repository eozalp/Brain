package com.example.brain.ui.components

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import com.example.brain.core.model.BindMode
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.ServerConfig
import com.example.brain.core.model.ServerRuntimeState
import com.example.brain.ui.PublicEndpointProbeState
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanContainer
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.VioletContainer
import com.example.ui.theme.VioletSemantic

private enum class PublicExposureMethod(
    val label: String,
    val badge: String,
    val summary: String,
    val needsTailscale: Boolean
) {
    CLOUDFLARE_PHONE(
        label = "Cloudflare (Phone Only)",
        badge = "NO PC NEEDED",
        summary = "Run Cloudflare Tunnel right inside Termux on this phone. Instant free https:// link or your own permanent domain.",
        needsTailscale = false
    ),
    TAILSCALE_FUNNEL(
        label = "Tailscale Funnel",
        badge = "FREE .TS.NET",
        summary = "Use any PC, Raspberry Pi, or VPS on your Tailnet as a tiny relay for a free permanent https://<box>.ts.net URL.",
        needsTailscale = true
    ),
    CLOUDFLARE_TAILSCALE(
        label = "Cloudflare + Tailscale",
        badge = "BEST ALWAYS-ON",
        summary = "Run Cloudflare Tunnel on a PC/Pi/VPS pointing to your phone's Tailscale IP. Keeps working across Wi-Fi & 5G!",
        needsTailscale = true
    ),
    CADDY_VPS(
        label = "Caddy Reverse Proxy",
        badge = "SELF-HOSTED",
        summary = "3-line Caddyfile with automatic HTTPS certificates forwarding over Tailscale to your phone.",
        needsTailscale = true
    )
}

private enum class TailscaleForwardTool(val label: String) {
    CADDY("Caddy (Win/Mac/Linux)"),
    SOCAT("socat (Linux/Mac)"),
    DOCKER("Docker 1-Liner")
}

private enum class CloudflareMode(val label: String) {
    QUICK_FREE("Instant Free URL (No Account)"),
    PERMANENT_DOMAIN("Permanent Domain (Token)")
}

@Composable
fun PublicAccessWizardCard(
    config: ServerConfig,
    state: ServerRuntimeState,
    diagnostics: NetworkDiagnosticsInfo,
    probeState: PublicEndpointProbeState,
    onPrepareForTunnel: (BindMode) -> Unit,
    onSaveAndTestPublicUrl: (String) -> Unit,
    onShareMcp: () -> Unit,
    onCopied: (String) -> Unit
) {
    val context = LocalContext.current
    var method by remember {
        mutableStateOf(
            if (diagnostics.tailscaleDetected) PublicExposureMethod.TAILSCALE_FUNNEL
            else PublicExposureMethod.CLOUDFLARE_PHONE
        )
    }
    var tailscaleTool by remember { mutableStateOf(TailscaleForwardTool.CADDY) }
    var cloudflareMode by remember { mutableStateOf(CloudflareMode.QUICK_FREE) }
    var publicUrlText by remember(config.publicProxyBaseUrl) { mutableStateOf(config.publicProxyBaseUrl) }

    val tsIp = diagnostics.tailscaleAddress ?: "100.x.y.z"
    val port = config.port
    val targetBindMode = if (method.needsTailscale) BindMode.TAILSCALE else BindMode.LOOPBACK
    val bindOk = if (method.needsTailscale) {
        config.bindMode == BindMode.TAILSCALE || config.bindMode == BindMode.LAN
    } else {
        true // Loopback, LAN, and Tailscale all serve 127.0.0.1 locally
    }
    val phoneReady = state.isRunning && bindOk && (!method.needsTailscale || diagnostics.tailscaleDetected)

    ObsidianCard(
        containerColor = ObsidianSurface,
        borderColor = when (probeState.reachable) {
            true -> EmeraldSignal.copy(alpha = 0.65f)
            else -> ElectricCyan.copy(alpha = 0.45f)
        }
    ) {
        // Header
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
                Icon(Icons.Filled.Public, contentDescription = null, tint = ElectricCyan)
                Column {
                    Text("Easy Public Access Wizard", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Open Brain to Claude, ChatGPT & Gemini in 3 easy steps",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            StatusPill(
                label = when {
                    probeState.isChecking -> "CHECKING..."
                    probeState.reachable == true -> "LIVE HTTPS"
                    config.publicProxyBaseUrl.isNotBlank() -> "CONFIGURED"
                    else -> "LOCAL ONLY"
                },
                color = when {
                    probeState.reachable == true -> EmeraldSignal
                    probeState.isChecking -> ElectricCyan
                    config.publicProxyBaseUrl.isNotBlank() -> VioletSemantic
                    else -> AmberWarn
                },
                containerColor = when {
                    probeState.reachable == true -> EmeraldContainer
                    probeState.isChecking -> ElectricCyanContainer
                    config.publicProxyBaseUrl.isNotBlank() -> VioletContainer
                    else -> AmberContainer
                }
            )
        }

        // Method Selector Chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(PublicExposureMethod.entries) { option ->
                FilterChip(
                    selected = method == option,
                    onClick = { method = option },
                    label = { Text(option.label) },
                    modifier = Modifier.testTag("public_method_${option.name.lowercase()}")
                )
            }
        }

        // Method summary box
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(ObsidianCanvas)
                .border(1.dp, ElectricCyan.copy(alpha = 0.25f), MaterialTheme.shapes.small)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Filled.CloudQueue,
                contentDescription = null,
                tint = ElectricCyan,
                modifier = Modifier.size(20.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusPill(
                    label = method.badge,
                    color = ElectricCyan,
                    containerColor = ElectricCyanContainer,
                    showDot = false
                )
                Text(
                    text = method.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // STEP 1: Prepare Phone
        WizardStepHeader(
            stepNumber = "1",
            title = "Prepare This Phone",
            done = phoneReady
        )
        if (phoneReady) {
            Text(
                text = if (method.needsTailscale) {
                    "Ready! Brain is running on port $port and Tailscale IP $tsIp is active."
                } else {
                    "Ready! Brain is running locally on http://127.0.0.1:$port."
                },
                style = MaterialTheme.typography.bodySmall,
                color = EmeraldSignal
            )
        } else {
            val missingHint = buildList {
                if (!state.isRunning) add("Server stopped")
                if (!bindOk) add("Switch bind mode to ${targetBindMode.label}")
                if (method.needsTailscale && !diagnostics.tailscaleDetected) {
                    add("Turn on the Tailscale Android app")
                }
            }.joinToString(" • ")
            Text(
                text = missingHint,
                style = MaterialTheme.typography.bodySmall,
                color = AmberWarn
            )
            FilledTonalButton(
                onClick = { onPrepareForTunnel(targetBindMode) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("public_wizard_prepare_button")
            ) {
                Icon(Icons.Filled.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (method.needsTailscale) "1-Tap Prepare & Start for Tailscale"
                    else "1-Tap Start Local Server (Port $port)"
                )
            }
        }

        // STEP 2: Copy & Run Tunnel Command
        WizardStepHeader(
            stepNumber = "2",
            title = when (method) {
                PublicExposureMethod.CLOUDFLARE_PHONE -> "Run Cloudflare Tunnel in Termux"
                PublicExposureMethod.TAILSCALE_FUNNEL -> "Run Relay + Funnel on Any Tailnet PC/Pi"
                PublicExposureMethod.CLOUDFLARE_TAILSCALE -> "Run Cloudflare Tunnel on Any Tailnet PC/Pi"
                PublicExposureMethod.CADDY_VPS -> "Add Caddy Reverse Proxy on Your VPS"
            },
            done = config.publicProxyBaseUrl.startsWith("https://")
        )

        when (method) {
            PublicExposureMethod.CLOUDFLARE_PHONE -> {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(CloudflareMode.entries) { cfOption ->
                        FilterChip(
                            selected = cloudflareMode == cfOption,
                            onClick = { cloudflareMode = cfOption },
                            label = { Text(cfOption.label) }
                        )
                    }
                }
                if (cloudflareMode == CloudflareMode.QUICK_FREE) {
                    MonoCodeBlock(
                        label = "FIRST TIME IN TERMUX (INSTALL + GO LIVE)",
                        text = "pkg update -y && pkg install -y cloudflared && cloudflared tunnel --url http://127.0.0.1:$port",
                        copyTag = "copy_cf_phone_install",
                        onCopied = { onCopied("Termux Cloudflare install + launch command") }
                    )
                    MonoCodeBlock(
                        label = "NEXT TIME (1-LINE LAUNCH)",
                        text = "cloudflared tunnel --url http://127.0.0.1:$port",
                        copyTag = "copy_cf_phone_quick",
                        onCopied = { onCopied("Cloudflare Quick Tunnel command") }
                    )
                    Text(
                        text = "Look for the https://something.trycloudflare.com link printed in Termux, copy it, and paste it in Step 3 below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "1) Open Cloudflare Zero Trust → Networks → Tunnels → Create Tunnel.\n2) Add Public Hostname (e.g. brain.yourdomain.com) → Service: HTTP → URL: 127.0.0.1:$port.\n3) Run in Termux with your tunnel token:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MonoCodeBlock(
                        label = "TERMUX PERMANENT CLOUDFLARE TUNNEL",
                        text = "pkg install -y cloudflared && cloudflared tunnel run --token PASTE_YOUR_CF_TOKEN",
                        copyTag = "copy_cf_phone_named",
                        onCopied = { onCopied("Cloudflare named tunnel command") }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { openExternalUrl(context, "https://f-droid.org/packages/com.termux/") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.cd_open_external),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Get Termux")
                    }
                    OutlinedButton(
                        onClick = { openExternalUrl(context, "https://one.dash.cloudflare.com/") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.cd_open_external),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("CF Dashboard")
                    }
                }
            }

            PublicExposureMethod.TAILSCALE_FUNNEL -> {
                Text(
                    text = "Because Tailscale Android doesn't host Funnel directly, run this on any PC/Mac/Pi/VPS on your Tailnet (enable MagicDNS, HTTPS & Funnel in Tailscale Admin first):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(TailscaleForwardTool.entries) { tool ->
                        FilterChip(
                            selected = tailscaleTool == tool,
                            onClick = { tailscaleTool = tool },
                            label = { Text(tool.label) }
                        )
                    }
                }
                val forwardCmd = when (tailscaleTool) {
                    TailscaleForwardTool.CADDY ->
                        "caddy reverse-proxy --from 127.0.0.1:$port --to http://$tsIp:$port"
                    TailscaleForwardTool.SOCAT ->
                        "socat TCP-LISTEN:$port,fork,reuseaddr,bind=127.0.0.1 TCP:$tsIp:$port"
                    TailscaleForwardTool.DOCKER ->
                        "docker run -d --name brain-relay --restart unless-stopped --network host alpine/socat TCP-LISTEN:$port,fork,reuseaddr,bind=127.0.0.1 TCP:$tsIp:$port"
                }
                MonoCodeBlock(
                    label = "STEP 2A — FORWARD LOCAL PORT TO YOUR PHONE ($tsIp)",
                    text = forwardCmd,
                    copyTag = "copy_ts_forward",
                    onCopied = { onCopied("Tailscale relay command") }
                )
                MonoCodeBlock(
                    label = "STEP 2B — TURN ON PUBLIC HTTPS FUNNEL",
                    text = "tailscale funnel --bg $port",
                    copyTag = "copy_ts_funnel",
                    onCopied = { onCopied("Tailscale Funnel command") }
                )
                OutlinedButton(
                    onClick = { openExternalUrl(context, "https://login.tailscale.com/admin/dns") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = stringResource(R.string.cd_open_external),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Open Tailscale Admin (Enable HTTPS & Funnel)")
                }
            }

            PublicExposureMethod.CLOUDFLARE_TAILSCALE -> {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(CloudflareMode.entries) { cfOption ->
                        FilterChip(
                            selected = cloudflareMode == cfOption,
                            onClick = { cloudflareMode = cfOption },
                            label = { Text(cfOption.label) }
                        )
                    }
                }
                if (cloudflareMode == CloudflareMode.QUICK_FREE) {
                    MonoCodeBlock(
                        label = "RUN ON ANY TAILNET PC / MAC / PI",
                        text = "cloudflared tunnel --url http://$tsIp:$port",
                        copyTag = "copy_cf_ts_quick",
                        onCopied = { onCopied("Cloudflare + Tailscale quick tunnel command") }
                    )
                } else {
                    Text(
                        text = "In Cloudflare Zero Trust → Tunnels → Public Hostname, point your domain directly to your phone's Tailscale IP:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MonoCodeBlock(
                        label = "CLOUDFLARE SERVICE TARGET URL",
                        text = "http://$tsIp:$port",
                        copyTag = "copy_cf_ts_target",
                        onCopied = { onCopied("Cloudflare Tailscale target URL") }
                    )
                    MonoCodeBlock(
                        label = "RUN ON YOUR ALWAYS-ON TAILNET PC / PI / VPS",
                        text = "cloudflared tunnel run --token PASTE_YOUR_CF_TOKEN",
                        copyTag = "copy_cf_ts_token",
                        onCopied = { onCopied("Cloudflare tunnel run command") }
                    )
                }
                OutlinedButton(
                    onClick = { openExternalUrl(context, "https://one.dash.cloudflare.com/") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = stringResource(R.string.cd_open_external),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Open Cloudflare Zero Trust Dashboard")
                }
            }

            PublicExposureMethod.CADDY_VPS -> {
                MonoCodeBlock(
                    label = "CADDYFILE ON YOUR TAILNET VPS (AUTO TLS 1.3)",
                    text = "brain.yourdomain.com {\n  reverse_proxy http://$tsIp:$port\n}",
                    copyTag = "copy_caddy_snippet",
                    onCopied = { onCopied("Caddyfile snippet") }
                )
            }
        }

        // STEP 3: Paste Public URL & Test Live
        WizardStepHeader(
            stepNumber = "3",
            title = "Paste Public HTTPS Link & Test Live",
            done = probeState.reachable == true
        )
        OutlinedTextField(
            value = publicUrlText,
            onValueChange = { publicUrlText = it },
            label = { Text("Your Public HTTPS Link") },
            placeholder = {
                Text(
                    when (method) {
                        PublicExposureMethod.TAILSCALE_FUNNEL -> "https://my-pc.tailnet.ts.net"
                        PublicExposureMethod.CLOUDFLARE_PHONE -> "https://xxxx.trycloudflare.com"
                        else -> "https://brain.yourdomain.com"
                    }
                )
            },
            singleLine = true,
            trailingIcon = {
                IconButton(
                    onClick = {
                        val pasted = readClipboardText(context)?.trim()
                        if (!pasted.isNullOrBlank()) {
                            publicUrlText = pasted
                        }
                    },
                    modifier = Modifier.testTag("public_wizard_paste_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentPaste,
                        contentDescription = stringResource(R.string.cd_paste),
                        tint = ElectricCyan
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("public_wizard_url_input")
        )

        Button(
            onClick = { onSaveAndTestPublicUrl(publicUrlText) },
            enabled = !probeState.isChecking && publicUrlText.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("public_wizard_save_test_button")
        ) {
            if (probeState.isChecking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text("Testing Live HTTPS Connection...")
            } else {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Save & Test Public Link")
            }
        }

        // Live Probe Feedback Banner
        AnimatedVisibility(visible = probeState.message.isNotBlank()) {
            val isOk = probeState.reachable == true
            val isErr = probeState.reachable == false
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(
                        when {
                            isOk -> EmeraldContainer
                            isErr -> CrimsonContainer
                            else -> ElectricCyanContainer
                        }
                    )
                    .border(
                        1.dp,
                        when {
                            isOk -> EmeraldSignal.copy(alpha = 0.5f)
                            isErr -> CrimsonAlert.copy(alpha = 0.5f)
                            else -> ElectricCyan.copy(alpha = 0.4f)
                        },
                        MaterialTheme.shapes.small
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (isOk) Icons.Filled.CheckCircle else Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = when {
                            isOk -> EmeraldSignal
                            isErr -> CrimsonAlert
                            else -> ElectricCyan
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = probeState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (isOk) {
                    Button(
                        onClick = onShareMcp,
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldSignal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("public_wizard_share_now_button")
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Share This Public Link With Any AI")
                    }
                }
            }
        }

        // Security reminder
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Shield,
                contentDescription = null,
                tint = EmeraldSignal,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Zero-trust protection stays active: every public request still requires an agent token/API key and is locked to its project scope. Leave IP/CIDR allowlists blank on proxied profiles.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun WizardStepHeader(
    stepNumber: String,
    title: String,
    done: Boolean
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(top = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(if (done) EmeraldContainer else ElectricCyanContainer)
                .border(1.dp, if (done) EmeraldSignal else ElectricCyan, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (done) "✓" else stepNumber,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (done) EmeraldSignal else ElectricCyan
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private fun openExternalUrl(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        context.startActivity(intent)
    }
}
