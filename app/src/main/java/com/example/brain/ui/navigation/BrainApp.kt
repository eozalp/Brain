package com.example.brain.ui.navigation

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.brain.ui.BrainViewModel
import com.example.brain.ui.screens.AgentActivityScreen
import com.example.brain.ui.screens.BackupRestoreScreen
import com.example.brain.ui.screens.ConnectionsScreen
import com.example.brain.ui.screens.DashboardScreen
import com.example.brain.ui.screens.DocumentEditorScreen
import com.example.brain.ui.screens.IdentityContinuityScreen
import com.example.brain.ui.screens.KnowledgeGraphScreen
import com.example.brain.ui.screens.KnowledgeScreen
import com.example.brain.ui.screens.PermissionEditorScreen
import com.example.brain.ui.screens.SearchScreen
import com.example.brain.ui.screens.SecurityAuditScreen
import com.example.brain.ui.screens.ServerManagementScreen
import com.example.brain.ui.screens.SettingsScreen
import com.example.brain.ui.screens.ShareMcpScreen
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianSurface

object BrainRoutes {
    const val DASHBOARD = "dashboard"
    const val KNOWLEDGE = "knowledge"
    const val EDITOR = "editor?recordId={recordId}"
    const val SEARCH = "search"
    const val SERVER = "server"
    const val SHARE_MCP = "share_mcp"
    const val PERMISSION_EDITOR = "permission_editor/{profileId}"
    const val CONNECTIONS = "connections"
    const val AGENT_ACTIVITY = "agent_activity"
    const val SECURITY_AUDIT = "security_audit"
    const val BACKUP_RESTORE = "backup_restore"
    const val SETTINGS = "settings"
    const val GRAPH = "knowledge_graph"
    const val IDENTITY = "identity_continuity"

    fun editorRoute(recordId: String? = null): String =
        if (recordId.isNullOrBlank()) "editor" else "editor?recordId=$recordId"

    fun permissionEditorRoute(profileId: String): String = "permission_editor/$profileId"
}

private data class TopDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val topDestinations = listOf(
    TopDestination(BrainRoutes.DASHBOARD, "Home", Icons.Filled.Dashboard, Icons.Outlined.Dashboard, "tab_dashboard"),
    TopDestination(BrainRoutes.KNOWLEDGE, "Knowledge", Icons.Filled.FolderCopy, Icons.Outlined.FolderCopy, "tab_knowledge"),
    TopDestination(BrainRoutes.SEARCH, "Search", Icons.Filled.Search, Icons.Outlined.Search, "tab_search"),
    TopDestination(BrainRoutes.SERVER, "Server", Icons.Filled.Dns, Icons.Outlined.Dns, "tab_server"),
    TopDestination(BrainRoutes.CONNECTIONS, "Access", Icons.Filled.VpnKey, Icons.Outlined.VpnKey, "tab_connections")
)

@Composable
fun BrainApp(viewModel: BrainViewModel) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val records by viewModel.records.collectAsStateWithLifecycle()
    val relationships by viewModel.relationships.collectAsStateWithLifecycle()
    val profiles by viewModel.accessProfiles.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
    val conflicts by viewModel.conflicts.collectAsStateWithLifecycle()
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val serverConfig by viewModel.serverConfig.collectAsStateWithLifecycle()
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    val diagnostics by viewModel.networkDiagnostics.collectAsStateWithLifecycle()
    val publicEndpointProbe by viewModel.publicEndpointProbe.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val needlePackage by viewModel.needleSearchPackage.collectAsStateWithLifecycle()
    val tokenSavings by viewModel.tokenSavings.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val oneTimeToken by viewModel.oneTimeTokenResult.collectAsStateWithLifecycle()
    val selfTestResults by viewModel.securitySelfTest.collectAsStateWithLifecycle()
    val isRunningSelfTest by viewModel.isRunningSelfTest.collectAsStateWithLifecycle()
    val lastRestoreSummary by viewModel.lastRestoreSummary.collectAsStateWithLifecycle()
    val lastBackupPreview by viewModel.lastBackupPreview.collectAsStateWithLifecycle()
    val lastImportResult by viewModel.lastImportResult.collectAsStateWithLifecycle()
    val pendingApprovals by viewModel.pendingApprovals.collectAsStateWithLifecycle()
    val duplicateCandidates by viewModel.duplicateCandidates.collectAsStateWithLifecycle()
    val pluginProbeStatus by viewModel.pluginProbeStatus.collectAsStateWithLifecycle()
    val personas by viewModel.personas.collectAsStateWithLifecycle()
    val checkpoints by viewModel.checkpoints.collectAsStateWithLifecycle()
    val liveEvents by viewModel.liveEvents.collectAsStateWithLifecycle()
    val activeSseStreams by viewModel.activeSseStreams.collectAsStateWithLifecycle()
    val allAttachments by viewModel.attachments.collectAsStateWithLifecycle()

    LaunchedEffect(statusBanner) {
        val msg = statusBanner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showTopLevelNav = currentRoute in topDestinations.map { it.route }

    fun navigateTop(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = ObsidianCanvas,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (showTopLevelNav && !useRail) {
                    NavigationBar(
                        containerColor = ObsidianSurface,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        topDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTop(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showTopLevelNav && useRail) {
                    NavigationRail(containerColor = ObsidianSurface) {
                        topDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTop(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = BrainRoutes.DASHBOARD,
                    modifier = Modifier.weight(1f)
                ) {
                    // 1. Dashboard
                    composable(BrainRoutes.DASHBOARD) {
                        DashboardScreen(
                            serverState = serverState,
                            serverConfig = serverConfig,
                            diagnostics = diagnostics,
                            records = records,
                            profiles = profiles,
                            conflicts = conflicts,
                            auditLogs = auditLogs,
                            pendingApprovals = pendingApprovals,
                            personas = personas,
                            checkpoints = checkpoints,
                            onToggleServer = {
                                if (serverState.isRunning) viewModel.stopServer() else viewModel.startServer()
                            },
                            onShareMcp = { navController.navigate(BrainRoutes.SHARE_MCP) },
                            onNewRecord = { navController.navigate(BrainRoutes.editorRoute()) },
                            onOpenConnections = { navigateTop(BrainRoutes.CONNECTIONS) },
                            onOpenActivity = { navController.navigate(BrainRoutes.AGENT_ACTIVITY) },
                            onOpenSecurity = { navController.navigate(BrainRoutes.SECURITY_AUDIT) },
                            onOpenBackup = { navController.navigate(BrainRoutes.BACKUP_RESTORE) },
                            onOpenSettings = { navController.navigate(BrainRoutes.SETTINGS) },
                            onOpenServer = { navigateTop(BrainRoutes.SERVER) },
                            onOpenKnowledge = { navigateTop(BrainRoutes.KNOWLEDGE) },
                            onOpenGraph = { navController.navigate(BrainRoutes.GRAPH) },
                            onOpenIdentity = { navController.navigate(BrainRoutes.IDENTITY) },
                            onResolveApproval = { id, approve -> viewModel.resolveApproval(id, approve) }
                        )
                    }

                    // 2. Knowledge
                    composable(BrainRoutes.KNOWLEDGE) {
                        KnowledgeScreen(
                            projects = projects,
                            records = records,
                            conflicts = conflicts,
                            duplicateCandidates = duplicateCandidates,
                            onOpenRecord = { id -> navController.navigate(BrainRoutes.editorRoute(id)) },
                            onCreateRecord = { navController.navigate(BrainRoutes.editorRoute()) },
                            onCreateProject = { name, desc -> viewModel.createProject(name, desc) },
                            onConsolidate = { viewModel.runConsolidation() },
                            onScanConflicts = { viewModel.scanConflicts() },
                            onResolveConflict = { id, status -> viewModel.resolveConflict(id, status) },
                            onOpenGraph = { navController.navigate(BrainRoutes.GRAPH) },
                            onScanDuplicates = { viewModel.scanDuplicates() },
                            onMergeDuplicate = { primaryId, duplicateId -> viewModel.mergeDuplicates(primaryId, duplicateId) }
                        )
                    }

                    // 3. Document Editor
                    composable(
                        route = BrainRoutes.EDITOR,
                        arguments = listOf(navArgument("recordId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        })
                    ) { entry ->
                        val recordId = entry.arguments?.getString("recordId")
                        val existing = remember(records, recordId) { records.firstOrNull { it.id == recordId } }
                        val versionsFlow = remember(recordId) {
                            if (recordId != null) viewModel.observeRecordVersions(recordId) else null
                        }
                        val versions = versionsFlow?.collectAsStateWithLifecycle(initialValue = emptyList())?.value.orEmpty()
                        val recordAttachmentsFlow = remember(recordId) {
                            if (recordId != null) viewModel.observeAttachmentsForRecord(recordId) else null
                        }
                        val recordAttachments = if (recordAttachmentsFlow != null) {
                            recordAttachmentsFlow.collectAsStateWithLifecycle(initialValue = emptyList()).value
                        } else {
                            remember(allAttachments) { allAttachments.filter { it.recordId == null } }
                        }
                        DocumentEditorScreen(
                            existingRecord = existing,
                            projects = projects,
                            allRecords = records,
                            versions = versions,
                            attachments = recordAttachments,
                            onSave = { id, proj, folder, cat, title, content, type, epistemic, source, conf, tags, summary ->
                                viewModel.saveRecord(id, proj, folder, cat, title, content, type, epistemic, source, conf, tags, summary)
                            },
                            onDelete = { id -> viewModel.deleteRecord(id) },
                            onLinkEntity = { src, dst, rel -> viewModel.linkRecords(src, dst, rel) },
                            onExtractMemories = { id -> viewModel.extractAtomicMemories(id) },
                            onAttachUri = { uri, kind, projId, recId, caption ->
                                viewModel.attachUri(uri, kind, projId, recId, caption)
                            },
                            onDeleteAttachment = { attId -> viewModel.deleteAttachment(attId) },
                            getBlobFile = { sha -> viewModel.getAttachmentBlobFile(sha) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 4. Search
                    composable(BrainRoutes.SEARCH) {
                        SearchScreen(
                            projects = projects,
                            results = searchResults,
                            needlePackage = needlePackage,
                            tokenSavings = tokenSavings,
                            onSearch = { q, proj, type, sem, detail, maxTok ->
                                viewModel.runHybridSearch(q, proj, type, sem, detail, maxTok)
                            },
                            onOpenRecord = { id -> navController.navigate(BrainRoutes.editorRoute(id)) }
                        )
                    }

                    // 5. Server Management
                    composable(BrainRoutes.SERVER) {
                        ServerManagementScreen(
                            config = serverConfig,
                            state = serverState,
                            diagnostics = diagnostics,
                            publicEndpointProbe = publicEndpointProbe,
                            onStartServer = { viewModel.startServer() },
                            onStopServer = { viewModel.stopServer() },
                            onSaveConfig = { viewModel.updateServerConfig(it) },
                            onRefreshDiagnostics = { viewModel.refreshNetworkDiagnostics() },
                            onPrepareForTunnel = { bindMode -> viewModel.prepareHostForTunnel(bindMode) },
                            onSaveAndTestPublicUrl = { url -> viewModel.saveAndTestPublicUrl(url) },
                            onNotifyCopied = { label -> viewModel.notifyCopied(label) },
                            onShareMcp = { navController.navigate(BrainRoutes.SHARE_MCP) }
                        )
                    }

                    // 6. Share Access (MCP & REST)
                    composable(BrainRoutes.SHARE_MCP) {
                        ShareMcpScreen(
                            projects = projects,
                            serverConfig = serverConfig,
                            serverState = serverState,
                            diagnostics = diagnostics,
                            onCreateProfile = { name, preset, net, proto, perms, scope, limits, exp, cb ->
                                viewModel.createAccessProfile(name, preset, net, proto, perms, scope, limits, exp, cb)
                            },
                            onDismissToken = { viewModel.dismissOneTimeToken() },
                            onNotifyCopied = { label -> viewModel.notifyCopied(label) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 7. Permission Editor
                    composable(
                        route = BrainRoutes.PERMISSION_EDITOR,
                        arguments = listOf(navArgument("profileId") { type = NavType.StringType })
                    ) { entry ->
                        val profileId = entry.arguments?.getString("profileId")
                        val profile = remember(profiles, profileId) { profiles.firstOrNull { it.id == profileId } }
                        PermissionEditorScreen(
                            profile = profile,
                            projects = projects,
                            onSaveProfile = { updated -> viewModel.updateAccessProfile(updated) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 8. Connection Management
                    composable(BrainRoutes.CONNECTIONS) {
                        ConnectionsScreen(
                            profiles = profiles,
                            serverConfig = serverConfig,
                            diagnostics = diagnostics,
                            rotatedTokenDialog = oneTimeToken,
                            onShareMcp = { navController.navigate(BrainRoutes.SHARE_MCP) },
                            onPauseResume = { id, status -> viewModel.setProfileStatus(id, status) },
                            onRevoke = { id -> viewModel.setProfileStatus(id, com.example.brain.core.model.ProfileStatus.REVOKED) },
                            onRotateToken = { id -> viewModel.rotateToken(id) },
                            onEditPermissions = { id -> navController.navigate(BrainRoutes.permissionEditorRoute(id)) },
                            onViewLogs = { navController.navigate(BrainRoutes.SECURITY_AUDIT) },
                            onNotifyCopied = { label -> viewModel.notifyCopied(label) },
                            onDismissRotatedToken = { viewModel.dismissOneTimeToken() }
                        )
                    }

                    // 9. Agent Activity
                    composable(BrainRoutes.AGENT_ACTIVITY) {
                        AgentActivityScreen(
                            agents = agents,
                            auditLogs = auditLogs,
                            liveEvents = liveEvents,
                            activeSseStreams = activeSseStreams,
                            onRevokeAgentProfile = { profileId ->
                                viewModel.setProfileStatus(profileId, com.example.brain.core.model.ProfileStatus.REVOKED)
                            },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 10. Security & Audit Logs
                    composable(BrainRoutes.SECURITY_AUDIT) {
                        SecurityAuditScreen(
                            auditLogs = auditLogs,
                            pendingApprovals = pendingApprovals,
                            selfTestResults = selfTestResults,
                            isRunningSelfTest = isRunningSelfTest,
                            onRunSelfTest = { viewModel.runLiveSecuritySelfTest() },
                            onResolveApproval = { id, approve -> viewModel.resolveApproval(id, approve) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 11. Import, Export & Encrypted Vaults
                    composable(BrainRoutes.BACKUP_RESTORE) {
                        BackupRestoreScreen(
                            projects = projects,
                            recordCount = records.size,
                            projectCount = projects.size,
                            relationshipCount = relationships.size,
                            personaCount = personas.size,
                            checkpointCount = checkpoints.size,
                            attachments = allAttachments,
                            lastBackupPreview = lastBackupPreview,
                            lastRestoreSummary = lastRestoreSummary,
                            lastImportResult = lastImportResult,
                            onExportUri = { viewModel.exportBackupToUri(it) },
                            onRestoreUri = { viewModel.restoreBackupFromUri(it) },
                            onExportEncryptedUri = { uri, pass -> viewModel.exportEncryptedVaultToUri(uri, pass) },
                            onRestoreEncryptedUri = { uri, pass -> viewModel.restoreEncryptedVaultFromUri(uri, pass) },
                            onGeneratePreview = { viewModel.generateBackupPreview() },
                            onExportMarkdownUri = { uri, projectId -> viewModel.exportMarkdownToUri(uri, projectId) },
                            onImportKnowledgeUri = { uri, targetProject -> viewModel.importKnowledgeFromUri(uri, targetProject) },
                            onPreviewMarkdown = { projectId -> viewModel.generateMarkdownPreview(projectId) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 12. Settings
                    composable(BrainRoutes.SETTINGS) {
                        SettingsScreen(
                            config = serverConfig,
                            plugins = plugins,
                            pluginProbeStatus = pluginProbeStatus,
                            onTogglePlugin = { id, enabled -> viewModel.setPluginEnabled(id, enabled) },
                            onRegisterPlugin = { name, url, caps -> viewModel.registerExternalPlugin(name, url, caps) },
                            onProbePlugin = { plugin -> viewModel.probePluginHealth(plugin) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 13. Interactive Knowledge Graph
                    composable(BrainRoutes.GRAPH) {
                        KnowledgeGraphScreen(
                            projects = projects,
                            records = records,
                            relationships = relationships,
                            onOpenRecord = { id -> navController.navigate(BrainRoutes.editorRoute(id)) },
                            onLinkRecords = { src, dst, rel -> viewModel.linkRecords(src, dst, rel) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    // 14. Portable Character & Cross-LLM Continuity
                    composable(BrainRoutes.IDENTITY) {
                        IdentityContinuityScreen(
                            personas = personas,
                            checkpoints = checkpoints,
                            projects = projects,
                            serverConfig = serverConfig,
                            serverState = serverState,
                            diagnostics = diagnostics,
                            onSavePersona = { id, name, role, traits, style, values, rel, dir, projId, active ->
                                viewModel.savePersona(id, name, role, traits, style, values, rel, dir, projId, active)
                            },
                            onActivatePersona = { viewModel.activatePersona(it) },
                            onDeletePersona = { viewModel.deletePersona(it) },
                            onSaveCheckpoint = { llm, title, summary, goals, threads, vibe, projId ->
                                viewModel.saveCheckpoint(llm, title, summary, goals, threads, vibe, projId)
                            },
                            onDeleteCheckpoint = { viewModel.deleteCheckpoint(it) },
                            onBuildUniversalCharter = { viewModel.buildUniversalWakeUpCharter() },
                            onNotifyCopied = { viewModel.notifyCopied(it) },
                            onOpenShareMcp = { navController.navigate(BrainRoutes.SHARE_MCP) },
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
