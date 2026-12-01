package com.threedphotos.app.ui.navigation
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.threedphotos.app.di.AppContainer
import com.threedphotos.app.feature.assets.AssetLibraryScreen
import com.threedphotos.app.feature.capture.ProVideoScreen
import com.threedphotos.app.feature.capture.SnapScreen
import com.threedphotos.app.feature.home.HomeScreen
import com.threedphotos.app.feature.presets.PresetsScreen
import com.threedphotos.app.feature.settings.SettingsScreen
import com.threedphotos.app.core.model.GenerationOutput

sealed class AppDestination(val route: String, val label: String) {
    object Home : AppDestination("home", "Home")
    object Snap : AppDestination("snap", "Snap")
    object Pro : AppDestination("pro", "Pro")
    object Assets : AppDestination("assets", "Assets")
    object Presets : AppDestination("presets", "Presets")
    object Settings : AppDestination("settings", "Settings")
    object Preview : AppDestination("preview/{jobId}", "Preview")
    object AssetDetail : AppDestination("asset_detail/{assetId}", "Asset")
}
object AppDestinations {
    val TABS = listOf(AppDestination.Home, AppDestination.Snap, AppDestination.Pro, AppDestination.Assets, AppDestination.Presets, AppDestination.Settings)
    val START = AppDestination.Home.route
}

@Composable
fun ThreeDPhotosNavHost(container: AppContainer? = null) {
    val nav = rememberNavController()
    Scaffold(
        bottomBar = {
            NavigationBar {
                AppDestinations.TABS.forEach { dest ->
                    NavigationBarItem(
                        selected = false,
                        onClick = {
                            nav.navigate(dest.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        label = { Text(dest.label) },
                        icon = { Text(dest.label.take(1)) }
                    )
                }
            }
        }
    ) { padding ->
        NavHost(navController = nav, startDestination = AppDestinations.START, modifier = Modifier.padding(padding)) {
            composable(AppDestination.Home.route) { HomeScreen(onSnap = { nav.navigate(AppDestination.Snap.route) }, onPro = { nav.navigate(AppDestination.Pro.route) }) }
            composable(AppDestination.Snap.route) {
                if (container != null) SnapScreen(container.createSnapViewModel()) else Text("Snap")
            }
            composable(AppDestination.Pro.route) {
                if (container != null) ProVideoScreen(container.createProVideoViewModel()) else Text("Pro")
            }
            composable(AppDestination.Assets.route) {
                if (container != null) AssetLibraryScreen(container.createAssetLibraryViewModel()) else Text("Assets")
            }
            composable(AppDestination.Presets.route) {
                if (container != null) PresetsScreen(container.createPresetsViewModel()) else Text("Presets")
            }
            composable(AppDestination.Settings.route) {
                if (container != null) SettingsScreen(container.createSettingsViewModel()) else Text("Settings")
            }
            composable(AppDestination.Preview.route) { Text("Preview") }
            composable(AppDestination.AssetDetail.route) { Text("Asset") }
        }
    }
}
