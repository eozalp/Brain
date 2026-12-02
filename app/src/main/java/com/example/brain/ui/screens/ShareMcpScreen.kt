package com.example.brain.ui.screens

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
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.brain.core.model.AccessLimits
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.CreatedProfileResult
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.NetworkMethod
import com.example.brain.core.model.Permission
import com.example.brain.core.model.PermissionCategory
import com.example.brain.core.model.PermissionPreset
import com.example.brain.core.model.Project
import com.example.brain.core.model.ScopeRestriction
import com.example.brain.core.model.ServerConfig
import com.example.brain.core.model.ServerRuntimeState
import com.example.brain.protocol.NetworkDiagnostics
import com.example.brain.ui.components.MonoCodeBlock
import com.example.brain.ui.components.ObsidianCard
import com.example.brain.ui.components.QrCodeDisplay
import com.example.brain.ui.components.StatusPill
import com.example.brain.ui.components.copyToClipboard
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldSignal
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface

private enum class ExpirationOption(val label: String, val durationMs: Long?) {
    ONE_HOUR("1 Hour", 3_600_000L),
    ONE_DAY("24 Hours", 86_400_000L),
    SEVEN_DAYS("7 Days", 7 * 86_400_000L),
    THIRTY_DAYS("30 Days", 30 * 86_400_000L),
    NEVER("No Expiry", null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareMcpScreen(
    projects: List<Project>,
    serverConfig: ServerConfig,
    serverState: ServerRuntimeState,
    diagnostics: NetworkDiagnosticsInfo,
    onCreateProfile: (
        agentName: String,
        preset: PermissionPreset,
        networkMethod: NetworkMethod,
        allowedProtocol: AccessProtocol,
        permissions: Set<Permission>,
        scope: ScopeRestriction,
        limits: AccessLimits,
        expiresAt: Long?,
        onCreated: (CreatedProfileResult) -> Unit
    ) -> Unit,
    onDismissToken: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current

    // 8-Step Guided Share Access Workflow
    var step by remember { mutableIntStateOf(1) }
    var networkMethod by remember { mutableStateOf(NetworkMethod.LOCAL_NETWORK) }
    var allowedProtocol by remember { mutableStateOf(AccessProtocol.BOTH) }
    var agentName by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf(PermissionPreset.READ_ONLY) }
    var selectedPermissions by remember { mutableStateOf(PermissionPreset.READ_ONLY.defaultPermissions) }
    var selectedProjects by remember { mutableStateOf(setOf("default")) }
    var foldersCsv by remember { mutableStateOf("") }
    var tagsCsv by remember { mutableStateOf("") }
    var selectedTypes by remember { mutableStateOf(emptySet<KnowledgeType>()) }
    var expiration by remember { mutableStateOf(ExpirationOption.SEVEN_DAYS) }
    var rateLimitText by remember { mutableStateOf(serverConfig.defaultRateLimitPerMinute.toString()) }
    var maxWriteKbText by remember { mutableStateOf("64") }
    var allowedCidrsText by remember { mutableStateOf(NetworkMethod.LOCAL_NETWORK.defaultCidr) }
    var requireDestructiveApproval by remember { mutableStateOf(true) }

    var createdResult by remember { mutableStateOf<CreatedProfileResult?>(null) }
    var tokenRevealedOnce by remember { mutableStateOf(false) }
    var tokenConcealedPermanently by remember { mutableStateOf(false) }
    var selectedClientConfig by remember { mutableStateOf("opencode") }

    val stepTitles = listOf(
        "1. Network & API Protocol",
        "2. Agent Identity",
        "3. Permission Preset",
        "4. Granular Permissions",
        "5. Project & Knowledge Scope",
        "6. Expiration & Limits",
        "7. Review Effective Access",
        "8. Connection Generated"
    )

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = ObsidianSurface),
                title = { Text("Share Agent Access") },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            onDismissToken()
                            onBack()
                        },
                        modifier = Modifier.testTag("share_mcp_back")
                    ) {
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
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stepTitles[(step - 1).coerceIn(0, stepTitles.lastIndex)],
                        style = MaterialTheme.typography.titleLarge,
                        color = ElectricCyan
                    )
                    LinearProgressIndicator(
                        progress = { step / 8f },
                        color = ElectricCyan,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                    )
                }
            }

            when (step) {
                1 -> {
                    item {
                        ObsidianCard(containerColor = ObsidianSurface) {
                            Text("Choose how the AI agent will reach Brain", style = MaterialTheme.typography.titleSmall)
                            NetworkMethod.entries.forEach { method ->
                                val selected = networkMethod == method
                                ObsidianCard(
                                    borderColor = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline,
                                    onClick = {
                                        networkMethod = method
                                        allowedCidrsText = method.defaultCidr
                                    }
                                ) {
                                    Text(method.label, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = when (method) {
                                            NetworkMethod.LOCAL_NETWORK -> "Fast local Wi-Fi / LAN access. Restricts IPs to RFC1918 subnets by default."
                                            NetworkMethod.TAILSCALE -> "Zero-port-exposure private tailnet via 100.64.0.0/10. Recommended for remote agents."
                                            NetworkMethod.PUBLIC_HTTPS -> "Requires TLS 1.3 reverse proxy (Caddy/Cloudflare) + strict token/API-key auth."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    item {
                        ObsidianCard(containerColor = ObsidianSurface) {
                            Text("Choose API Protocol for this Profile", style = MaterialTheme.typography.titleSmall)
                            AccessProtocol.entries.forEach { proto ->
                                val selected = allowedProtocol == proto
                                ObsidianCard(
                                    borderColor = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline,
                                    onClick = {
                                        allowedProtocol = proto
                                        selectedClientConfig = if (proto == AccessProtocol.REST_API) "rest_curl" else "opencode"
                                    }
                                ) {
                                    Text(proto.label, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = when (proto) {
                                            AccessProtocol.MCP_STREAMABLE_HTTP -> "MCP JSON-RPC (/mcp) only. Sends first-contact instructions in initialize + brain://navigation/guide."
                                            AccessProtocol.REST_API -> "REST API v1 (/api/v1) with X-API-Key only. Includes /api/v1/guide & /api/v1/openapi.json discovery."
                                            AccessProtocol.BOTH -> "Allows both MCP (/mcp) and REST API v1 (/api/v1) using the same scoped key."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                2 -> {
                    item {
                        ObsidianCard(containerColor = ObsidianSurface) {
                            Text("Name the AI client or agent receiving this independent profile", style = MaterialTheme.typography.titleSmall)
                            OutlinedTextField(
                                value = agentName,
                                onValueChange = { agentName = it },
                                label = { Text("Agent Name (e.g., OpenCode Dev, Claude Research)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("share_agent_name_input")
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(listOf("OpenCode", "Claude", "Gemini", "Research Agent")) { suggestion ->
                                    FilterChip(
                                        selected = agentName == suggestion,
                                        onClick = { agentName = suggestion },
                                        label = { Text(suggestion) }
                                    )
                                }
                            }
                        }
                    }
                }

                3 -> {
                    item {
                        ObsidianCard(containerColor = ObsidianSurface) {
                            Text("Select a least-privilege starting preset", style = MaterialTheme.typography.titleSmall)
                            PermissionPreset.entries.forEach { candidate ->
                                val selected = preset == candidate
                                ObsidianCard(
                                    borderColor = if (selected) ElectricCyan else MaterialTheme.colorScheme.outline,
                                    onClick = {
                                        preset = candidate
                                        selectedPermissions = candidate.defaultPermissions
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(candidate.label, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            text = "${candidate.defaultPermissions.size} perms",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = ElectricCyan
                                        )
                                    }
                                    Text(
                                        text = candidate.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                4 -> {
                    PermissionCategory.entries.forEach { category ->
                        item {
                            ObsidianCard(containerColor = ObsidianSurface) {
                                Text("${category.label} Permissions", style = MaterialTheme.typography.titleMedium, color = ElectricCyan)
                                Permission.entries.filter { it.category == category }.forEach { perm ->
                                    val blockedSelfEscalation = perm == Permission.CREATE_TOKENS || perm == Permission.MANAGE_PERMISSIONS
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = perm in selectedPermissions,
                                            enabled = !blockedSelfEscalation,
                                            onCheckedChange = { checked ->
                                                selectedPermissions = if (checked) selectedPermissions + perm else selectedPermissions - perm
                                                preset = PermissionPreset.CUSTOM
                                            }
                                        )
                                        Column {
                                            Text(perm.label, style = MaterialTheme.typography.bodyMedium)
                                            if (blockedSelfEscalation) {
                                                Text(
                                                    text = "Blocked for MCP agents (anti-escalation guard)",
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
                }

                5 -> {
                    item {
                        ObsidianCard(containerColor = ObsidianSurface) {
                            Text("Restrict Knowledge Scope (Deny outside scope)", style = MaterialTheme.typography.titleMedium)
                            Text("Allowed Projects", style = MaterialTheme.typography.labelLarge)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(projects, key = { it.id }) { proj ->
                                    val selected = proj.id in selectedProjects
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            selectedProjects = if (selected) selectedProjects - proj.id else selectedProjects + proj.id
                                        },
                                        label = { Text(proj.name) }
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = foldersCsv,
                                onValueChange = { foldersCsv = it },
                                label = { Text("Allowed Folders (optional, comma separated, e.g. /docs, /memories)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = tagsCsv,
                                onValueChange = { tagsCsv = it },
                                label = { Text("Allowed Tags (optional, comma separated)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("Allowed Knowledge Types (empty = all)", style = MaterialTheme.typography.labelLarge)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(KnowledgeType.entries) { kt ->
                                    val sel = kt in selectedTypes
                                    FilterChip(
                                        selected = sel,
                                        onClick = { selectedTypes = if (sel) selectedTypes - kt else selectedTypes + kt },
                                        label = { Text(kt.label) }
                                    )
                                }
                            }
                        }
                    }
                }

                6 -> {
                    item {
                        ObsidianCard(containerColor = ObsidianSurface) {
                            Text("Expiration, Rate Limits & Network Controls", style = MaterialTheme.typography.titleMedium)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(ExpirationOption.entries) { opt ->
                                    FilterChip(
                                        selected = expiration == opt,
                                        onClick = { expiration = opt },
                                        label = { Text(opt.label) }
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = rateLimitText,
                                onValueChange = { rateLimitText = it.filter { c -> c.isDigit() } },
                                label = { Text("Max Requests per Minute") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = maxWriteKbText,
                                onValueChange = { maxWriteKbText = it.filter { c -> c.isDigit() } },
                                label = { Text("Max Write Size (KB)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = allowedCidrsText,
                                onValueChange = { allowedCidrsText = it },
                                label = { Text("Allowed IP CIDRs (comma separated)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Require approval for destructive tools", style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = requireDestructiveApproval,
                                    onCheckedChange = { requireDestructiveApproval = it }
                                )
                            }
                        }
                    }
                }

                7 -> {
                    val scope = buildScope(selectedProjects, foldersCsv, tagsCsv, selectedTypes)
                    val limits = buildLimits(rateLimitText, maxWriteKbText, allowedCidrsText, requireDestructiveApproval)
                    item {
                        ObsidianCard(borderColor = ElectricCyan.copy(alpha = 0.5f)) {
                            Text("Review Effective Access Before Minting Token", style = MaterialTheme.typography.titleMedium)
                            Text("Agent: ${agentName.ifBlank { "Unnamed Agent" }}", style = MaterialTheme.typography.bodyMedium)
                            Text("Transport: ${networkMethod.label}  •  Protocol: ${allowedProtocol.label}", style = MaterialTheme.typography.bodySmall)
                            Text("Preset: ${preset.label} (${selectedPermissions.size} permissions)", style = MaterialTheme.typography.bodySmall)
                            Text("Scope: ${scope.summary()}", style = MaterialTheme.typography.bodySmall)
                            Text("Expiration: ${expiration.label}", style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = "Limits: ${limits.rateLimitPerMinute}/min • ${limits.maxWriteBytes / 1024}KB max write • CIDRs: ${limits.allowedCidrs.joinToString()}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            StatusPill(
                                label = "Enforced Server-Side • Deny-by-Default",
                                color = EmeraldSignal,
                                containerColor = EmeraldContainer,
                                showDot = false
                            )
                        }
                    }
                }

                8 -> {
                    val minted = createdResult
                    if (minted != null) {
                        val mcpEndpoint = NetworkDiagnostics.resolveEndpointUrl(
                            method = networkMethod,
                            diagnostics = diagnostics,
                            port = serverConfig.port,
                            publicProxyBaseUrl = serverConfig.publicProxyBaseUrl
                        )
                        val restBaseUrl = NetworkDiagnostics.resolveRestBaseUrl(
                            method = networkMethod,
                            diagnostics = diagnostics,
                            port = serverConfig.port,
                            publicProxyBaseUrl = serverConfig.publicProxyBaseUrl
                        )
                        val qrEndpoint = if (minted.profile.allowedProtocol == AccessProtocol.REST_API) {
                            "$restBaseUrl/guide"
                        } else {
                            mcpEndpoint
                        }
                        val displayedSecret = when {
                            tokenConcealedPermanently -> "<ALREADY_SHOWN_ONCE_ROTATE_IF_LOST>"
                            tokenRevealedOnce -> minted.oneTimePlaintextToken
                            else -> "••••••••••••••••••••••••••••••••••••"
                        }

                        item {
                            ObsidianCard(borderColor = EmeraldSignal.copy(alpha = 0.5f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Profile Active: ${minted.profile.agentName}", style = MaterialTheme.typography.titleMedium)
                                    StatusPill(
                                        label = if (serverState.isRunning) "SERVER ONLINE" else "SERVER IDLE",
                                        color = if (serverState.isRunning) EmeraldSignal else AmberWarn,
                                        containerColor = if (serverState.isRunning) EmeraldContainer else AmberContainer
                                    )
                                }
                                Text("Protocol: ${minted.profile.allowedProtocol.label}", style = MaterialTheme.typography.bodySmall)
                                if (minted.profile.allowedProtocol != AccessProtocol.REST_API) {
                                    Text("MCP Endpoint: $mcpEndpoint", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily), color = ElectricCyan)
                                }
                                if (minted.profile.allowedProtocol != AccessProtocol.MCP_STREAMABLE_HTTP) {
                                    Text("REST Base: $restBaseUrl", style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily), color = ElectricCyan)
                                    Text("First-Contact Guide: $restBaseUrl/guide", style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily), color = EmeraldSignal)
                                }
                                Text(
                                    text = when (minted.profile.allowedProtocol) {
                                        AccessProtocol.REST_API -> "Auth Header: X-API-Key: <key> (or Authorization: Bearer <key>)"
                                        AccessProtocol.MCP_STREAMABLE_HTTP -> "Auth Header: Authorization: Bearer <token>"
                                        AccessProtocol.BOTH -> "Auth Headers: X-API-Key: <key> (REST) or Authorization: Bearer <token>"
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        // One-time token / API key reveal card
                        item {
                            ObsidianCard(borderColor = AmberWarn.copy(alpha = 0.55f)) {
                                Text(
                                    text = if (minted.profile.allowedProtocol == AccessProtocol.REST_API) "One-Time API Key" else "One-Time Access Token / API Key",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = AmberWarn
                                )
                                Text(
                                    text = "Brain stores only a salted SHA-256 hash. Reveal and copy this secret once now.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = displayedSecret,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!tokenConcealedPermanently) {
                                        OutlinedButton(
                                            onClick = {
                                                if (!tokenRevealedOnce) {
                                                    tokenRevealedOnce = true
                                                } else {
                                                    tokenConcealedPermanently = true
                                                    onDismissToken()
                                                }
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("share_reveal_token_button")
                                        ) {
                                            Icon(
                                                if (tokenRevealedOnce) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                                contentDescription = null
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (tokenRevealedOnce) "Hide Permanently" else "Reveal Once")
                                        }
                                        Button(
                                            onClick = {
                                                copyToClipboard(context, "Brain API Key", minted.oneTimePlaintextToken)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("share_copy_token_button")
                                        ) {
                                            Text("Copy Key")
                                        }
                                    }
                                }
                            }
                        }

                        // Credential-Free QR Code (strictly endpoint URL only)
                        item {
                            ObsidianCard(containerColor = ObsidianSurface) {
                                Text("Endpoint QR Code (No Credentials Embedded)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Safe to scan across devices: contains only the endpoint URL, never your API key or token.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    QrCodeDisplay(payload = qrEndpoint)
                                }
                            }
                        }

                        // Client Configuration & First-Contact Navigation Snippets
                        item {
                            val snippetTabs = buildList {
                                if (minted.profile.allowedProtocol != AccessProtocol.REST_API) {
                                    add("opencode" to "OpenCode")
                                    add("claude" to "Claude")
                                    add("gemini" to "Gemini")
                                }
                                if (minted.profile.allowedProtocol != AccessProtocol.MCP_STREAMABLE_HTTP) {
                                    add("rest_curl" to "REST cURL")
                                }
                                add("agent_prompt" to "Agent Prompt")
                            }
                            val activeTab = if (snippetTabs.any { it.first == selectedClientConfig }) {
                                selectedClientConfig
                            } else {
                                snippetTabs.first().first
                            }
                            ObsidianCard(containerColor = ObsidianSurface) {
                                Text("Client Config & First-Contact Guide", style = MaterialTheme.typography.titleSmall)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(snippetTabs) { (key, label) ->
                                        FilterChip(
                                            selected = activeTab == key,
                                            onClick = { selectedClientConfig = key },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                                val configToken = if (tokenRevealedOnce && !tokenConcealedPermanently) {
                                    minted.oneTimePlaintextToken
                                } else {
                                    "<PASTE_ONE_TIME_API_KEY>"
                                }
                                val snippetBody = when (activeTab) {
                                    "rest_curl" -> NetworkDiagnostics.buildRestCurlSnippet(restBaseUrl, configToken)
                                    "agent_prompt" -> NetworkDiagnostics.buildFirstContactAgentPrompt(restBaseUrl, mcpEndpoint, configToken)
                                    else -> NetworkDiagnostics.buildClientConfigSnippet(activeTab, mcpEndpoint, configToken)
                                }
                                val snippetLabel = when (activeTab) {
                                    "rest_curl" -> "REST API FIRST-CONTACT CURL"
                                    "agent_prompt" -> "FIRST-CONTACT AGENT NAVIGATION PROMPT"
                                    else -> "${activeTab.uppercase()} MCP CONFIG"
                                }
                                MonoCodeBlock(
                                    label = snippetLabel,
                                    text = snippetBody,
                                    copyTag = "share_copy_config_button"
                                )
                            }
                        }
                    }
                }
            }

            // Wizard Navigation Footer
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (step in 2..7) {
                        OutlinedButton(
                            onClick = { step -= 1 },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Text("Previous")
                        }
                    }
                    if (step < 7) {
                        Button(
                            onClick = { step += 1 },
                            enabled = step != 2 || agentName.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("share_next_step_button")
                        ) {
                            Text("Continue")
                        }
                    } else if (step == 7) {
                        Button(
                            onClick = {
                                val scope = buildScope(selectedProjects, foldersCsv, tagsCsv, selectedTypes)
                                val limits = buildLimits(rateLimitText, maxWriteKbText, allowedCidrsText, requireDestructiveApproval)
                                val expiresAt = expiration.durationMs?.let { System.currentTimeMillis() + it }
                                onCreateProfile(
                                    agentName.ifBlank { "Unnamed Agent" },
                                    preset,
                                    networkMethod,
                                    allowedProtocol,
                                    selectedPermissions,
                                    scope,
                                    limits,
                                    expiresAt
                                ) { created ->
                                    createdResult = created
                                    step = 8
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("share_create_profile_button")
                        ) {
                            Text("Create Access Profile")
                        }
                    } else {
                        Button(
                            onClick = {
                                onDismissToken()
                                onBack()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("share_done_button")
                        ) {
                            Text("Done")
                        }
                    }
                }
            }
        }
    }
}

private fun buildScope(
    projects: Set<String>,
    foldersCsv: String,
    tagsCsv: String,
    types: Set<KnowledgeType>
): ScopeRestriction = ScopeRestriction(
    allowedProjects = projects,
    allowedFolders = foldersCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet(),
    allowedTags = tagsCsv.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet(),
    allowedTypes = types
)

private fun buildLimits(
    rateLimitText: String,
    maxWriteKbText: String,
    cidrsText: String,
    requireApproval: Boolean
): AccessLimits = AccessLimits(
    rateLimitPerMinute = rateLimitText.toIntOrNull()?.coerceIn(1, 1000) ?: 60,
    maxWriteBytes = (maxWriteKbText.toIntOrNull()?.coerceIn(1, 1024) ?: 64) * 1024,
    allowedCidrs = cidrsText.split(",").map { it.trim() }.filter { it.isNotBlank() }
        .ifEmpty { listOf("127.0.0.1/32") },
    requireApprovalForDestructive = requireApproval
)
