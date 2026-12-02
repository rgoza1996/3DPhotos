package com.threedphotos.app.feature.assets
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.storage.ProjectRepository
import kotlinx.coroutines.flow.*

class AssetLibraryViewModel(private val repo: ProjectRepository) : ViewModel() {
    private val _assets = MutableStateFlow<List<SavedAssetRecord>>(emptyList())
    val assets: StateFlow<List<SavedAssetRecord>> = _assets
    init { refresh() }
    fun refresh() { _assets.value = repo.list().sortedByDescending { it.createdAtEpochMs } }
    fun rename(assetId: String, newTitle: String) { if (newTitle.isBlank()) return; repo.renameAsset(assetId, newTitle); refresh() }
    fun delete(assetId: String) { repo.deleteAsset(assetId); refresh() }
    fun cachedGlbValid(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val f = java.io.File(path)
        if (!f.exists() || f.length() < 12) return false
        val b = f.readBytes()
        return b[0]==0x67.toByte() && b[1]==0x6C.toByte()
    }
    fun verifyMediaExists(projectId: String): Boolean = repo.verifyMediaExists(projectId)
}

@Composable
fun AssetLibraryScreen(vm: AssetLibraryViewModel, modifier: Modifier = Modifier, onAssetClick: (String) -> Unit = {}) {
    val list by vm.assets.collectAsState()
    Column(modifier.padding(16.dp)) {
        Text("Asset Library", style = MaterialTheme.typography.headlineSmall)
        list.forEach { rec ->
            Card(onClick = { onAssetClick(rec.assetId) }, modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Column {
                    Text(rec.title)
                    Text(rec.summary, maxLines = 2)
                    Text(rec.styleId.name + " \u00B7 " + rec.modelId)
                }
            }
        }
    }
}
@Composable
fun AssetDetailScreen(record: SavedAssetRecord, assetCode: String = "", onRegenerate: ()->Unit = {}, onDelete: ()->Unit = {}, onRename: (String) -> Unit = {}) {
    var showRename by remember { mutableStateOf(false) }
    var showRegen by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf(record.title) }
    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename asset") },
            text = { OutlinedTextField(value = newTitle, onValueChange = { newTitle = it }, label = { Text("Title") }) },
            confirmButton = {
                TextButton(onClick = {
                    if (newTitle.isNotBlank()) onRename(newTitle.trim())
                    showRename = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } }
        )
    }
    if (showRegen) {
        RegenerateSheet(onConfirm = { showRegen = false; onRegenerate() }, onDismiss = { showRegen = false })
    }
    Column {
        Text(record.title, style = MaterialTheme.typography.headlineMedium)
        Text(record.summary)
        Text("provider=" + record.providerId + " model=" + record.modelId)
        Text("This is an artistic approximation; not a biometric clone.")
        if (assetCode.isNotBlank()) {
            com.threedphotos.app.feature.renderer.ThreeJsSandboxWebView(code = assetCode, modifier = Modifier.fillMaxWidth().height(280.dp))
        }
        Row {
            Button(onClick = { showRename = true }) { Text("Rename") }
            Button(onClick = { showRegen = true }) { Text("Regenerate") }
            Button(onClick = onDelete) { Text("Delete") }
        }
    }
}
@Composable
fun RegenerateSheet(onConfirm: ()->Unit, onDismiss: ()->Unit = {}) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onConfirm) { Text("Regenerate") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = { Text("Regenerate asset with same media? This will make an API call.") },
        title = { Text("Regenerate") }
    )
}
