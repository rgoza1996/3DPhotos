package com.threedphotos.app.ui.navigation
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Palette
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.ui.res.painterResource

import com.threedphotos.app.di.AppContainer
import com.threedphotos.app.feature.assets.AssetLibraryScreen
import com.threedphotos.app.feature.capture.ProVideoScreen
import com.threedphotos.app.feature.capture.SnapScreen
import com.threedphotos.app.feature.home.HomeScreen
import com.threedphotos.app.feature.presets.PresetsScreen
import com.threedphotos.app.feature.settings.SettingsScreen
import com.threedphotos.app.core.model.GenerationOutput
import kotlinx.coroutines.launch

sealed class AppDestination(val route: String, val label: String) {
    object Home : AppDestination("home", "Home")
    object Snap : AppDestination("snap", "Snap")
    object Pro : AppDestination("pro", "Pro")
    object Assets : AppDestination("assets", "Assets")
    object Presets : AppDestination("presets", "Presets")
    object Settings : AppDestination("settings", "Settings")
    object Preview : AppDestination("preview/{jobId}", "Preview")
    object AssetDetail : AppDestination("asset_detail/{assetId}", "Asset")
    object AgentStudio : AppDestination("agent_studio/{sessionId}", "Agent Studio")
}
object AppDestinations {
    val TABS = listOf(AppDestination.Home, AppDestination.Snap, AppDestination.Pro, AppDestination.Assets, AppDestination.Presets, AppDestination.Settings)
    val START = AppDestination.Home.route
}

@Composable
fun ThreeDPhotosNavHost(container: AppContainer? = null) {
    val nav = rememberNavController()
    val navBackStackEntry = nav.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry.value?.destination?.route
    Scaffold(
        bottomBar = {
            NavigationBar {
                AppDestinations.TABS.forEach { dest ->
                    NavigationBarItem(
                        selected = currentRoute == dest.route,
                        onClick = {
                            nav.navigate(dest.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        label = { Text(dest.label) },
                        icon = {
                            val icon = when (dest) {
                                is AppDestination.Home -> Icons.Default.Home
                                is AppDestination.Snap -> Icons.Default.Camera
                                is AppDestination.Pro -> Icons.Default.Videocam
                                is AppDestination.Assets -> Icons.Default.PhotoLibrary
                                is AppDestination.Presets -> Icons.Default.Palette
                                is AppDestination.Settings -> Icons.Default.Settings
                                else -> Icons.Default.Home
                            }
                            Icon(icon, contentDescription = dest.label)
                        }
                    )
                }
            }
        }
    ) { padding ->
        NavHost(navController = nav, startDestination = AppDestinations.START, modifier = Modifier.padding(padding)) {
            composable(AppDestination.Home.route) { HomeScreen(onSnap = { nav.navigate(AppDestination.Snap.route) }, onPro = { nav.navigate(AppDestination.Pro.route) }) }
            composable(AppDestination.Snap.route) {
                val vm = remember { container?.createSnapViewModel() }
                if (vm != null) SnapScreen(
                    vm,
                    jobCoordinator = container?.generationJobCoordinator,
                    onPreview = { nav.navigate("preview/" + it) },
                    onBuildAgent = { images, styleLabel ->
                        val sessionId = java.util.UUID.randomUUID().toString()
                        container?.stashAgentLaunch(sessionId, images, styleLabel)
                        nav.navigate("agent_studio/" + sessionId)
                    }
                ) else Text("Snap")
            }
            composable(AppDestination.Pro.route) {
                val vm = remember { container?.createProVideoViewModel() }
                if (vm != null) ProVideoScreen(
                    vm,
                    jobCoordinator = container?.generationJobCoordinator,
                    onPreview = { nav.navigate("preview/" + it) },
                    onBuildAgent = { images, styleLabel ->
                        val sessionId = java.util.UUID.randomUUID().toString()
                        container?.stashAgentLaunch(sessionId, images, styleLabel)
                        nav.navigate("agent_studio/" + sessionId)
                    }
                ) else Text("Pro")
            }
            composable(AppDestination.Assets.route) {
                val vm = remember { container?.createAssetLibraryViewModel() }
                if (vm != null) AssetLibraryScreen(vm, onAssetClick = { nav.navigate("asset_detail/$it") }) else Text("Assets")
            }
            composable(AppDestination.Presets.route) {
                val vm = remember { container?.createPresetsViewModel() }
                if (vm != null) PresetsScreen(vm) else Text("Presets")
            }
            composable(AppDestination.Settings.route) {
                val vm = remember { container?.createSettingsViewModel() }
                if (vm != null) SettingsScreen(vm) else Text("Settings")
            }
            composable(AppDestination.Preview.route) { backStackEntry ->
                val jobId = backStackEntry.arguments?.getString("jobId") ?: ""
                val jobs = container?.generationJobCoordinator?.jobsFlow?.collectAsState()?.value ?: emptyList()
                val job = jobs.firstOrNull { it.id == jobId }
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                com.threedphotos.app.feature.renderer.PreviewComparisonScreen(
                    outputs = job?.outputs ?: emptyList(),
                    onRetryOutput = { outputId -> scope.launch { container?.generationJobCoordinator?.retryOutput(jobId, outputId) } }
                )
            }
            composable(AppDestination.AssetDetail.route) { backStackEntry ->
                val assetId = backStackEntry.arguments?.getString("assetId") ?: ""
                val c = container
                val projectRepo = c?.projectRepository
                val record = if (projectRepo != null) projectRepo.getAsset(assetId) else null
                if (record != null && c != null && projectRepo != null) {
                    val assetCode = try {
                        val p = java.io.File(c.mediaFileStore.outputDir(record.projectId, record.assetId), "asset.js")
                        if (p.exists()) p.readText() else ""
                    } catch (_: Exception) { "" }
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    com.threedphotos.app.feature.assets.AssetDetailScreen(
                        record = record,
                        assetCode = assetCode,
                        onRename = { newTitle -> projectRepo?.renameAsset(assetId, newTitle) },
                        onDelete = {
                            projectRepo?.deleteAsset(assetId)
                            nav.popBackStack()
                        },
                        onRegenerate = {
                            if (!projectRepo.verifyMediaExists(record.projectId)) return@AssetDetailScreen
                            scope.launch {
                                val b64 = try {
                                    val m = java.io.File(c.mediaFileStore.mediaDir(record.projectId), "photo_upload.jpg")
                                    if (m.exists()) listOf(java.util.Base64.getEncoder().encodeToString(m.readBytes())) else emptyList()
                                } catch (_: Exception) { emptyList() }
                                val plan = com.threedphotos.app.feature.jobs.OutputPlan.SameStyleVariations(record.styleId, 1)
                                val job = c.generationJobCoordinator.startBatch(record.projectId, plan, record.settings, b64, record.captureMode == com.threedphotos.app.core.model.CaptureMode.PRO_VIDEO)
                                nav.navigate("preview/${job.id}")
                            }
                        }
                    )
                } else {
                    Text("Asset not found: " + assetId)
                }
            }
            composable(AppDestination.AgentStudio.route) { backStackEntry ->
                val sessionId = backStackEntry.arguments?.getString("sessionId") ?: ""
                val data = remember(sessionId) { container?.consumeAgentLaunch(sessionId) }
                if (data != null && container != null) {
                    val viewModel = remember(sessionId, data) { container.createAgentViewModel(sessionId, data.first, data.second) }
                    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel.controller.start(sessionId, data.first, data.second, null) }
                    com.threedphotos.app.feature.agent.AgentStudioScreen(viewModel, bridge = container.agentBridge, onBack = { nav.popBackStack() })
                } else {
                    Text("No agent launch data for session " + sessionId)
                }
            }
        }
    }
}
