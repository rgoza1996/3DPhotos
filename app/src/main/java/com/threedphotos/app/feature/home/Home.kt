package com.threedphotos.app.feature.home
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.threedphotos.app.di.AppContainer

@Composable
fun HomeScreen(onSnap: ()->Unit, onPro: ()->Unit, onPresets: ()->Unit = {}, onAssets: ()->Unit = {}, container: AppContainer? = null, modifier: Modifier = Modifier) {
    val snapState = container?.usageTracker?.snapshot?.collectAsState(initial = com.threedphotos.app.provider.ember.MetaUsageTracker.Snapshot(0,0,0,0,0.0))
    val cost = snapState?.value?.costUsd ?: 0.0
    val configuredState = container?.isEmberConfigured?.collectAsState(initial = false)
    val configured = configuredState?.value ?: false
    Column(modifier = modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("3DPhotos", style = MaterialTheme.typography.displayLarge)
            Text("Photo & Walkaround to Interactive 3D", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AssistChip(onClick = {}, label = { Text("Meta Muse Ember · muse-ember-1.0") })
                AssistChip(onClick = {}, label = { Text("$" + String.format("%.2f", cost) + " / $10.00") })
                AssistChip(onClick = {}, label = { Text(if (configured) "API ready" else "API not set") })
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), elevation = CardDefaults.cardElevation(4.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Snap Photo → 3D", style = MaterialTheme.typography.titleMedium)
                Text("Capture one photo and build an interactive model with Ember.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onSnap, modifier = Modifier.fillMaxWidth()) { Text("Snap Photo → 3D") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), elevation = CardDefaults.cardElevation(4.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pro Walkaround → 3D", style = MaterialTheme.typography.titleMedium)
                Text("Record a short silent walkaround and let Ember build from frames.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onPro, modifier = Modifier.fillMaxWidth()) { Text("Pro Walkaround → 3D") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Card(modifier = Modifier.weight(1f)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Style Presets", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = onPresets, modifier = Modifier.fillMaxWidth()) { Text("Open Presets") }
                }
            }
            val count = container?.projectRepository?.list()?.size ?: 0
            Card(modifier = Modifier.weight(1f)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Saved Assets", style = MaterialTheme.typography.titleSmall)
                    Text(count.toString(), style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = onAssets, modifier = Modifier.fillMaxWidth()) { Text("Browse") }
                }
            }
        }
    }
}
