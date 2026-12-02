package com.threedphotos.app.feature.home
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.threedphotos.app.di.AppContainer

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusPill(text: String, dotColor: Color) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            androidx.compose.foundation.Canvas(modifier = Modifier.size(8.dp)) {
                drawCircle(color = dotColor)
            }
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(onSnap: ()->Unit, onPro: ()->Unit, onPresets: ()->Unit = {}, onAssets: ()->Unit = {}, container: AppContainer? = null, modifier: Modifier = Modifier) {
    val snapState = container?.usageTracker?.snapshot?.collectAsState(initial = com.threedphotos.app.provider.ember.MetaUsageTracker.Snapshot(0,0,0,0,0.0))
    val cost = snapState?.value?.costUsd ?: 0.0
    val configuredState = container?.isEmberConfigured?.collectAsState(initial = false)
    val configured = configuredState?.value ?: false
    val activePresetName = try { container?.presetRepository?.active()?.name ?: "Low Poly" } catch (_: Exception) { "Low Poly" }
    Column(modifier = modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("3DPhotos", style = MaterialTheme.typography.displayLarge)
            Text("Photo & Walkaround to Interactive 3D", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusPill(text = "muse-ember-1.0", dotColor = MaterialTheme.colorScheme.tertiary)
                StatusPill(text = "$" + String.format("%.2f", cost) + " / $10", dotColor = MaterialTheme.colorScheme.tertiary)
                StatusPill(text = if (configured) "API Ready" else "API not set", dotColor = if (configured) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error)
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), elevation = CardDefaults.cardElevation(4.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Snap Photo → 3D", style = MaterialTheme.typography.titleMedium)
                Text("Capture one photo and build an interactive model with Ember.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onSnap, modifier = Modifier.fillMaxWidth()) { Text("Open Camera") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), elevation = CardDefaults.cardElevation(4.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pro Walkaround → 3D", style = MaterialTheme.typography.titleMedium)
                Text("Record a short silent walkaround and let Ember build from frames.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onPro, modifier = Modifier.fillMaxWidth()) { Text("Start Walkaround") }
            }
        }
        Row(modifier = Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Card(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Style Presets", style = MaterialTheme.typography.titleSmall)
                    Text(activePresetName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    OutlinedButton(onClick = onPresets, modifier = Modifier.fillMaxWidth()) { Text("Open Presets") }
                }
            }
            val count = container?.projectRepository?.list()?.size ?: 0
            Card(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Saved Assets", style = MaterialTheme.typography.titleSmall)
                    Text(count.toString(), style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = onAssets, modifier = Modifier.fillMaxWidth()) { Text("Browse") }
                }
            }
        }
    }
}
