package com.threedphotos.app.feature.home
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun HomeScreen(onSnap: ()->Unit, onPro: ()->Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(16.dp)) {
        Text("3DPhotos", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onSnap, modifier = Modifier.fillMaxWidth()) { Text("Snap") }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onPro, modifier = Modifier.fillMaxWidth()) { Text("Pro") }
    }
}
