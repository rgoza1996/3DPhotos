package com.threedphotos.app.feature.assets
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.prompts.BuiltInArtStyles
import com.threedphotos.app.core.storage.ProjectRepository
import kotlinx.coroutines.flow.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

private fun formatAssetTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return try {
        SimpleDateFormat("MMM d, h:mm aa", Locale.US).format(Date(epochMs))
    } catch (_: Exception) { "" }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetadataPill(text: String) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), maxLines = 1)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssetLibraryScreen(vm: AssetLibraryViewModel, modifier: Modifier = Modifier, onAssetClick: (String) -> Unit = {}) {
    val list by vm.assets.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }
    Column(modifier = modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Saved Assets", style = MaterialTheme.typography.headlineSmall)
        Text(list.size.toString() + " saved", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (list.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("No saved assets yet. Build with Ember Agent to create your first model.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(list) { rec ->
                    Card(onClick = { onAssetClick(rec.assetId) }, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(rec.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(rec.summary, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(formatAssetTimestamp(rec.createdAtEpochMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                MetadataPill(BuiltInArtStyles.displayName(rec.styleId))
                                MetadataPill(rec.modelId)
                                MetadataPill(rec.meshCount.toString() + " meshes")
                            }
                        }
                    }
                }
            }
        }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssetDetailScreen(record: SavedAssetRecord, assetCode: String = "", onBack: ()->Unit = {}, onRename: (String) -> Unit = {}, onDelete: ()->Unit = {}, onRefine: ()->Unit = {}, onExport: ()->Unit = {}, modifier: Modifier = Modifier) {
    var showRename by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var newTitle by remember(record.assetId) { mutableStateOf(record.title) }
    var currentTitle by remember(record.assetId) { mutableStateOf(record.title) }
    var exportTrigger by remember { mutableStateOf<String?>(null) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var cameraPreset by remember { mutableStateOf("three_quarter") }
    var cameraCommandNonce by remember { mutableStateOf(0) }
    var backgroundDark by remember { mutableStateOf(true) }
    val context = LocalContext.current
    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename asset") },
            text = { OutlinedTextField(value = newTitle, onValueChange = { newTitle = it }, label = { Text("Title") }) },
            confirmButton = {
                TextButton(onClick = {
                    if (newTitle.isNotBlank()) {
                        val clean = newTitle.trim()
                        onRename(clean)
                        currentTitle = clean
                    }
                    showRename = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } }
        )
    }
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete this asset?") },
            text = { Text("This permanently removes \"" + currentTitle + "\" and its saved code.") },
            confirmButton = { TextButton(onClick = { showDeleteConfirm = false; onDelete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } }
        )
    }
    Column(modifier = modifier.fillMaxSize().padding(0.dp)) {
        Row(modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text(currentTitle, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { backgroundDark = !backgroundDark }) {
                Icon(if (backgroundDark) Icons.Default.DarkMode else Icons.Default.LightMode, contentDescription = "Toggle theme")
            }
        }
        if (assetCode.isNotBlank()) {
            Box(modifier = Modifier.fillMaxWidth().height(320.dp)) {
                com.threedphotos.app.feature.renderer.ThreeJsSandboxWebView(
                    code = assetCode,
                    cameraPreset = cameraPreset,
                    cameraCommandNonce = cameraCommandNonce,
                    backgroundDark = backgroundDark,
                    exportTrigger = exportTrigger,
                    onGlbExported = { bytes ->
                        exporting = false
                        try {
                            val dir = File(context.cacheDir, "exports")
                            dir.mkdirs()
                            val safeTitle = (currentTitle.ifBlank { "model" }).replace(Regex("[^a-zA-Z0-9_-]+"), "_").take(48)
                            val out = File(dir, safeTitle + ".glb")
                            out.writeBytes(bytes)
                            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", out)
                            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "model/gltf-binary"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(android.content.Intent.createChooser(intent, "Share GLB"))
                        } catch (e: Exception) {
                            exportMessage = "Export failed: " + (e.message ?: "share failed")
                        }
                    },
                    onExportError = { msg -> exporting = false; exportMessage = "Export failed: " + msg },
                    modifier = Modifier.fillMaxSize()
                )
                Row(
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("3/4" to "three_quarter", "Front" to "front", "Side" to "side", "Top" to "top", "Reset" to "reset").forEach { (label, preset) ->
                        val selected = cameraPreset == preset
                        val pillContainer = Color(0xD9161B22)
                        val pillText = Color(0xFFF1F5F9)
                        Surface(
                            onClick = { cameraPreset = preset; cameraCommandNonce++ },
                            modifier = Modifier.border(
                                0.5.dp,
                                if (selected) MaterialTheme.colorScheme.primary else pillText.copy(alpha = 0.25f),
                                RoundedCornerShape(16.dp)
                            ),
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else pillContainer,
                            tonalElevation = 4.dp
                        ) {
                            Text(
                                label,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else pillText,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        } else {
            Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                Text("No saved code for this asset.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(record.summary, style = MaterialTheme.typography.bodySmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MetadataPill(record.providerId)
                MetadataPill(record.modelId)
                MetadataPill(BuiltInArtStyles.displayName(record.styleId))
            }
            Text(
                record.meshCount.toString() + " meshes · " + record.triangleCount.toString() + " tris",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (record.approximations.isNotEmpty()) {
                Text("Approximations:", style = MaterialTheme.typography.titleSmall)
                record.approximations.forEach { Text("• " + it, style = MaterialTheme.typography.bodySmall) }
            }
            Text("This is an artistic approximation; not a biometric clone.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (exportMessage != null) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(exportMessage!!, modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.labelSmall)
                }
            }
            Button(
                onClick = {
                    if (assetCode.isNotBlank() && !exporting) {
                        exporting = true
                        exportMessage = null
                        exportTrigger = "export_" + System.currentTimeMillis()
                    }
                },
                enabled = assetCode.isNotBlank() && !exporting,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Export GLB") }
            Button(onClick = onRefine, modifier = Modifier.fillMaxWidth()) { Text("Refine with Ember Agent") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showRename = true }, modifier = Modifier.weight(1f)) { Text("Rename") }
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            }
        }
    }
}
