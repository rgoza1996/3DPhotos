package com.threedphotos.app.feature.assets
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.storage.ProjectRepository
import kotlinx.coroutines.flow.*
import java.io.File

class AssetLibraryViewModel(private val repo: ProjectRepository) : ViewModel() {
    private val _assets = MutableStateFlow<List<SavedAssetRecord>>(emptyList())
    val assets: StateFlow<List<SavedAssetRecord>> = _assets
    init { refresh() }
    fun refresh() { _assets.value = repo.list().sortedByDescending { it.createdAtEpochMs } }
    fun rename(assetId: String, newTitle: String) { if (newTitle.isBlank()) return; repo.renameAsset(assetId, newTitle); refresh() }
    fun delete(assetId: String) { repo.deleteAsset(assetId); refresh() }
    fun cachedGlbValid(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val f = File(path)
        if (!f.exists() || f.length() < 12) return false
        val b = f.readBytes()
        return b[0]==0x67.toByte() && b[1]==0x6C.toByte()
    }
    fun verifyMediaExists(projectId: String): Boolean = repo.verifyMediaExists(projectId)
}

@Composable
fun AssetLibraryScreen(vm: AssetLibraryViewModel, modifier: Modifier = Modifier, onAssetClick: (String) -> Unit = {}) {
    val list by vm.assets.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }
    Column(modifier = modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Saved Assets", style = MaterialTheme.typography.headlineSmall)
        Text(list.size.toString() + " saved", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (list.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            Text("No saved assets yet. Build with Ember Agent to create your first model.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        LazyColumn(modifier = modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list) { rec ->
                Card(onClick = { onAssetClick(rec.assetId) }, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(rec.title, style = MaterialTheme.typography.titleSmall)
                        Text(rec.summary, maxLines = 2, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AssistChip(onClick = {}, label = { Text(rec.styleId.name) })
                            AssistChip(onClick = {}, label = { Text(rec.modelId) })
                            AssistChip(onClick = {}, label = { Text(rec.meshCount.toString() + " meshes") })
                        }
                    }
                }
            }
        }
    }
}
@Composable
fun AssetDetailScreen(record: SavedAssetRecord, assetCode: String = "", onBack: ()->Unit = {}, onRename: (String) -> Unit = {}, onDelete: ()->Unit = {}, onRefine: ()->Unit = {}, onExport: ()->Unit = {}, modifier: Modifier = Modifier) {
    var showRename by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf(record.title) }
    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename asset") },
            text = { OutlinedTextField(value = newTitle, onValueChange = { newTitle = it }, label = { Text("Title") }) },
            confirmButton = {
                TextButton(onClick = { if (newTitle.isNotBlank()) onRename(newTitle.trim()); showRename = false }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } }
        )
    }
    Column(modifier = modifier.padding(0.dp)) {
        Row(modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text(record.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1)
        }
        if (assetCode.isNotBlank()) {
            com.threedphotos.app.feature.renderer.ThreeJsSandboxWebView(code = assetCode, modifier = Modifier.fillMaxWidth().height(320.dp))
        } else {
            Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                Text("No saved code for this asset.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(record.summary, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = {}, label = { Text(record.providerId) })
                AssistChip(onClick = {}, label = { Text(record.modelId) })
                AssistChip(onClick = {}, label = { Text(record.styleId.name) })
            }
            Text("This is an artistic approximation; not a biometric clone.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onExport, modifier = Modifier.fillMaxWidth()) { Text("Export GLB") }
            Button(onClick = onRefine, modifier = Modifier.fillMaxWidth()) { Text("Refine with Ember Agent") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showRename = true }, modifier = Modifier.weight(1f)) { Text("Rename") }
                OutlinedButton(onClick = onDelete, modifier = Modifier.weight(1f)) { Text("Delete") }
            }
        }
    }
}
