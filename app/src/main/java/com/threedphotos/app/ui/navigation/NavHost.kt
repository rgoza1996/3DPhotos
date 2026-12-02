package com.threedphotos.app.ui.navigation
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.currentBackStackEntryAsState
import kotlinx.coroutines.launch

import com.threedphotos.app.di.AppContainer
import com.threedphotos.app.feature.assets.AssetLibraryScreen
import com.threedphotos.app.feature.capture.ProVideoScreen
import com.threedphotos.app.feature.capture.SnapScreen
import com.threedphotos.app.feature.home.HomeScreen
import com.threedphotos.app.feature.presets.PresetsScreen
import com.threedphotos.app.feature.settings.SettingsScreen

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
    val TABS = listOf(AppDestination.Home, AppDestination.Snap, AppDestination.Pro, AppDestination.Assets, AppDestination.Settings)
    val START = AppDestination.Home.route
    val FULLSCREEN_ROUTES = setOf(AppDestination.AgentStudio.route, AppDestination.Preview.route, AppDestination.AssetDetail.route)
}

/**
 * Pop up to the start destination (inclusive = false) and navigate to [route].
 * When [route] is Home, restoreState is disabled so tapping Home while on
 * Presets (or returning from Settings after visiting Presets) actually returns
 * to Home instead of restoring the Presets back stack.
 */
fun shouldRestoreStateFor(route: String): Boolean = route != AppDestination.Home.route

@Composable
fun ThreeDPhotosNavHost(container: AppContainer? = null) {
    val nav = rememberNavController()
    val navBackStackEntry = nav.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry.value?.destination?.route
    val showBar = currentRoute !in AppDestinations.FULLSCREEN_ROUTES
    Scaffold(
        bottomBar = {
            if (showBar) {
                NavigationBar {
                    AppDestinations.TABS.forEach { dest ->
                        NavigationBarItem(
                            selected = currentRoute == dest.route,
                            onClick = {
                                if (dest == AppDestination.Home) {
                                    nav.popBackStack(AppDestination.Home.route, inclusive = false)
                                } else {
                                    nav.navigate(dest.route) {
                                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            label = { Text(dest.label) },
                            icon = {
                                val icon = when (dest) {
                                    is AppDestination.Home -> Icons.Default.Home
                                    is AppDestination.Snap -> Icons.Default.Camera
                                    is AppDestination.Pro -> Icons.Default.Videocam
                                    is AppDestination.Assets -> Icons.Default.PhotoLibrary
                                    is AppDestination.Settings -> Icons.Default.Settings
                                    else -> Icons.Default.Home
                                }
                                Icon(icon, contentDescription = dest.label)
                            }
                        )
                    }
                }
            }
        }
    ) { padding ->
        NavHost(navController = nav, startDestination = AppDestinations.START, modifier = Modifier.padding(padding)) {
            composable(AppDestination.Home.route) { HomeScreen(onSnap = { nav.navigate(AppDestination.Snap.route) }, onPro = { nav.navigate(AppDestination.Pro.route) }, onPresets = { nav.navigate(AppDestination.Presets.route) }, onAssets = { nav.navigate(AppDestination.Assets.route) }, container = container) }
            composable(AppDestination.Snap.route) {
                val vm = remember { container?.getOrCreateSnapViewModel() }
                if (vm != null) SnapScreen(
                    vm,
                    jobCoordinator = container?.generationJobCoordinator,
                    onPreview = { nav.navigate("preview/" + it) },
                    onBuildAgent = { images, styleLabel, userGoal, styleId, captureMode ->
                        val sessionId = java.util.UUID.randomUUID().toString()
                        container?.stashAgentLaunch(sessionId, images, styleLabel, userGoal, styleId, captureMode)
                        nav.navigate("agent_studio/" + sessionId)
                    }
                ) else Text("Snap")
            }
            composable(AppDestination.Pro.route) {
                val vm = remember { container?.getOrCreateProVideoViewModel() }
                val proInitialStyle = remember { try { container?.presetRepository?.active()?.baseStyleId } catch (_: Exception) { com.threedphotos.app.core.model.ArtStyleId.LOW_POLY } }
                if (vm != null) ProVideoScreen(
                    vm,
                    initialStyle = proInitialStyle ?: com.threedphotos.app.core.model.ArtStyleId.LOW_POLY,
                    jobCoordinator = container?.generationJobCoordinator,
                    onPreview = { nav.navigate("preview/" + it) },
                    onBuildAgent = { images, styleLabel, userGoal, styleId, captureMode ->
                        val sessionId = java.util.UUID.randomUUID().toString()
                        container?.stashAgentLaunch(sessionId, images, styleLabel, userGoal, styleId, captureMode)
                        nav.navigate("agent_studio/" + sessionId)
                    }
                ) else Text("Pro")
            }
            composable(AppDestination.Assets.route) {
                val vm = remember { container?.getOrCreateAssetLibraryViewModel() }
                if (vm != null) AssetLibraryScreen(vm, onAssetClick = { nav.navigate("asset_detail/$it") }) else Text("Assets")
            }
            composable(AppDestination.Presets.route) {
                val vm = remember { container?.getOrCreatePresetsViewModel() }
                if (vm != null) PresetsScreen(vm, onBack = { nav.popBackStack() }) else Text("Presets")
            }
            composable(AppDestination.Settings.route) {
                val vm = remember { container?.getOrCreateSettingsViewModel() }
                if (vm != null) SettingsScreen(vm) else Text("Settings")
            }
            /** Legacy preview route kept compiling; prefer Agent Studio for new flows. */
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
                    com.threedphotos.app.feature.assets.AssetDetailScreen(
                        record = record,
                        assetCode = assetCode,
                        onBack = { nav.popBackStack() },
                        onRename = { newTitle -> projectRepo?.renameAsset(assetId, newTitle) },
                        onDelete = {
                            projectRepo?.deleteAsset(assetId)
                            nav.popBackStack()
                        },
                        onRefine = {
                            val b64 = try {
                                val m = java.io.File(c.mediaFileStore.mediaDir(record.projectId), "photo_upload.jpg")
                                if (m.exists()) listOf(java.util.Base64.getEncoder().encodeToString(m.readBytes())) else emptyList()
                            } catch (_: Exception) { emptyList() }
                            val sessionId = java.util.UUID.randomUUID().toString()
                            container?.stashAgentLaunch(sessionId, b64, record.styleId.name, null, record.styleId, record.captureMode, assetCode, record.title, record.summary, record.approximations)
                            nav.navigate("agent_studio/" + sessionId)
                        }
                    )
                } else {
                    Text("Asset not found: " + assetId)
                }
            }
            composable(AppDestination.AgentStudio.route) { backStackEntry ->
                val sessionId = backStackEntry.arguments?.getString("sessionId") ?: ""
                val data = remember(sessionId) { container?.peekAgentLaunch(sessionId) ?: container?.consumeAgentLaunch(sessionId) }
                if (data != null && container != null) {
                    val viewModel = remember(sessionId, data) { container.getOrCreateAgentViewModel(sessionId, data.images, data.styleLabel) }
                    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel.controller.start(sessionId, data.images, data.styleLabel, data.userGoal, data.styleId, data.captureMode, data.initialCode, data.initialTitle, data.initialSummary, data.initialApproximations) }
                    com.threedphotos.app.feature.agent.AgentStudioScreen(
                        viewModel,
                        bridge = viewModel.bridge,
                        onBack = {
                            viewModel.controller.cancel()
                            container.releaseAgentViewModel(sessionId)
                            nav.popBackStack()
                        }
                    )
                } else {
                    Text("No agent launch data for session " + sessionId)
                }
            }
        }
    }
}
