package com.threedphotos.app.ui.navigation
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
sealed class AppDestination(val route: String) {
    object Home : AppDestination("home")
    object Snap : AppDestination("snap")
    object Pro : AppDestination("pro")
    object Assets : AppDestination("assets")
    object Presets : AppDestination("presets")
    object Settings : AppDestination("settings")
    object Preview : AppDestination("preview/{jobId}")
    object AssetDetail : AppDestination("asset_detail/{assetId}")
}
@Composable
fun ThreeDPhotosNavHost() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = AppDestination.Home.route) {
        composable(AppDestination.Home.route) { Text("Home") }
        composable(AppDestination.Snap.route) { Text("Snap") }
        composable(AppDestination.Pro.route) { Text("Pro") }
        composable(AppDestination.Assets.route) { Text("Assets") }
        composable(AppDestination.Presets.route) { Text("Presets") }
        composable(AppDestination.Settings.route) { Text("Settings") }
        composable(AppDestination.Preview.route) { Text("Preview") }
        composable(AppDestination.AssetDetail.route) { Text("Asset") }
    }
}
