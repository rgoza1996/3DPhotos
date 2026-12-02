package com.threedphotos.app
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.threedphotos.app.ui.navigation.ThreeDPhotosNavHost
import com.threedphotos.app.ui.theme.ThreeDPhotosTheme
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        val container = (application as ThreeDPhotosApplication).container
        setContent { ThreeDPhotosTheme { ThreeDPhotosNavHost(container) } }
    }
}
