package com.threedphotos.app.feature.agent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.threedphotos.app.feature.renderer.ThreeJsSandboxWebView
import com.threedphotos.app.feature.renderer.WebViewSandboxBridge
import java.io.ByteArrayOutputStream
import java.io.File

@Composable
fun AgentStudioScreen(viewModel: AgentViewModel, bridge: WebViewSandboxBridge? = null, onBack: () -> Unit = {}) {
    val state by viewModel.state.collectAsState()
    var cameraPreset by remember { mutableStateOf("three_quarter") }
    var backgroundDark by remember { mutableStateOf(true) }
    var exportTrigger by remember { mutableStateOf<String?>(null) }
    var selectedTab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val phaseText = when (val p = state.phase) {
        is AgentPhase.Running -> p.statusLabel
        is AgentPhase.WaitingForUser -> "Waiting for you"
        is AgentPhase.Completed -> "Completed"
        is AgentPhase.Canceled -> "Canceled"
        is AgentPhase.Failed -> p.message
        is AgentPhase.Idle -> "Idle"
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text("Ember 3D Studio", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            AssistChip(onClick = {}, label = { Text("$" + String.format("%.4f", state.estimatedCostUsd)) })
            TextButton(onClick = { backgroundDark = !backgroundDark }) { Icon(if (backgroundDark) Icons.Default.DarkMode else Icons.Default.LightMode, contentDescription = "Toggle theme") }
        }
        Box(modifier = Modifier.weight(0.56f).fillMaxWidth()) {
            ThreeJsSandboxWebView(
                code = state.currentCodeJs ?: "",
                bridge = bridge,
                cameraPreset = cameraPreset,
                backgroundDark = backgroundDark,
                exportTrigger = exportTrigger,
                onStats = {},
                onGlbExported = { bytes ->
                    try {
                        val dir = File(context.cacheDir, "exports")
                        dir.mkdirs()
                        val safeTitle = (state.currentTitle.ifBlank { "model" }).replace(Regex("[^a-zA-Z0-9_-]+"), "_").take(48)
                        val out = File(dir, safeTitle + ".glb")
                        out.writeBytes(bytes)
                        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", out)
                        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "model/gltf-binary"
                            putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(android.content.Intent.createChooser(intent, "Share GLB"))
                    } catch (_: Exception) {}
                }
            )
            Row(modifier = Modifier.align(Alignment.TopStart).padding(8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("3/4" to "three_quarter", "Front" to "front", "Side" to "side", "Top" to "top", "Reset" to "reset").forEach { (label, preset) ->
                    FilterChip(selected = cameraPreset == preset, onClick = { cameraPreset = preset }, label = { Text(label) })
                }
            }
            Row(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text(phaseText) })
                if (state.phase is AgentPhase.Running) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    TextButton(onClick = { viewModel.controller.cancel() }) { Text("Stop") }
                }
                if (state.currentCodeJs != null) {
                    Button(onClick = { exportTrigger = "export_" + System.currentTimeMillis() }) { Text("Export GLB") }
                }
            }
        }
        Box(modifier = Modifier.weight(0.44f).fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxSize()) {
                PrimaryTabRow(selectedTabIndex = selectedTab) {
                    listOf("Agent", "Trace", "Details").forEachIndexed { i, label ->
                        Tab(selected = selectedTab == i, onClick = { selectedTab = i }) { Text(label) }
                    }
                }
                when (selectedTab) {
                    0 -> AgentChatTab(state, viewModel.controller)
                    1 -> AgentTraceTab(state)
                    else -> AgentDetailsTab(state)
                }
            }
        }
    }
}

@Composable
private fun AgentChatTab(state: AgentSessionState, controller: AgentSessionController) {
    var input by remember { mutableStateOf("") }
    var attachedBase64 by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size) { if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.size - 1) }
    val galleryLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val bytes = stream.readBytes()
                    attachedBase64 = compressToBase64(bytes)
                }
            } catch (_: Exception) {}
        }
    }
    val placeholder = when (state.phase) {
        is AgentPhase.Running -> "Steer or queue a note while building..."
        is AgentPhase.WaitingForUser -> "Reply to Ember..."
        else -> "Ask about the model or request changes..."
    }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LazyColumn(state = listState, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(state.messages, key = { it.id }) { msg ->
                val isUser = msg.role == "user"
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start) {
                    Card(colors = if (isUser) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.elevatedCardColors(), modifier = Modifier.widthIn(max = 300.dp)) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(if (isUser) "You" else "Ember", style = MaterialTheme.typography.labelSmall)
                            Text(msg.text, style = MaterialTheme.typography.bodySmall)
                            if (msg.imagesBase64.isNotEmpty()) Text("${msg.imagesBase64.size} image(s) attached", style = MaterialTheme.typography.labelSmall)
                            if (msg.isQueued) AssistChip(onClick = {}, label = { Text("Queued for next step") })
                        }
                    }
                }
            }
            if (state.phase is AgentPhase.Running) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp))
                        Text((state.phase as AgentPhase.Running).statusLabel, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        if (state.phase is AgentPhase.WaitingForUser) {
            AssistChip(onClick = { controller.skipUserQuestion() }, label = { Text("Proceed as-is") })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f), placeholder = { Text(placeholder) }, singleLine = true)
            IconButton(onClick = { galleryLauncher.launch("image/*") }) { Icon(Icons.Default.AttachFile, contentDescription = "Attach photo") }
            IconButton(
                onClick = {
                    val images = attachedBase64?.let { listOf(it) } ?: emptyList()
                    if (input.isNotBlank()) controller.sendUserMessage(input, images)
                    input = ""; attachedBase64 = null
                },
                enabled = input.isNotBlank()
            ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") }
        }
        if (attachedBase64 != null) Text("Photo attached for next reply", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun AgentTraceTab(state: AgentSessionState) {
    LazyColumn(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.trace) { entry ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AssistChip(onClick = {}, label = { Text("Step ${entry.step}") })
                        Text(entry.toolName, style = MaterialTheme.typography.titleSmall)
                    }
                    Text(entry.summary, style = MaterialTheme.typography.bodySmall)
                    if (entry.thumbnailBase64.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            entry.thumbnailBase64.take(4).forEach { b64 ->
                                val bitmap = remember(b64) { decodeBase64Bitmap(b64) }
                                if (bitmap != null) {
                                    Image(bitmap = bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(64.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                                }
                            }
                        }
                    }
                    val statsLine = if (entry.meshCount != null && entry.triangleCount != null) "meshes=${entry.meshCount} tris=${entry.triangleCount} · " else ""
                    Text(statsLine + "tokens ${entry.promptTokens}+${entry.completionTokens} · USD " + String.format("$%.4f", entry.costUsd), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (entry.error != null) Text("Error: ${entry.error}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun AgentDetailsTab(state: AgentSessionState) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(state.currentTitle.ifBlank { "Untitled asset" }, style = MaterialTheme.typography.titleMedium)
                Text(state.currentSummary.ifBlank { "No summary yet" }, style = MaterialTheme.typography.bodySmall)
                if (state.currentApproximations.isNotEmpty()) {
                    Text("Approximations:", style = MaterialTheme.typography.titleSmall)
                    state.currentApproximations.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                }
                HorizontalDivider()
                Text("Meta Muse Ember · muse-ember-1.0", style = MaterialTheme.typography.labelMedium)
                Text("GLB verified=${state.glbVerified} bytes=${state.glbByteLength ?: "-"}", style = MaterialTheme.typography.labelSmall)
                Text("tokens ${state.totalPromptTokens}+${state.totalCompletionTokens} · cost " + String.format("$%.4f", state.estimatedCostUsd), style = MaterialTheme.typography.labelSmall)
                Text("This is an artistic approximation, not a biometric or engineering replica.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun decodeBase64Bitmap(b64: String): Bitmap? {
    return try {
        val bytes = java.util.Base64.getMimeDecoder().decode(b64)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) { null }
}

private fun compressToBase64(rawBytes: ByteArray): String? {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / sample > 1024) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
        val maxEdge = maxOf(bmp.width, bmp.height)
        if (maxEdge > 1024) {
            val scale = 1024f / maxEdge
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        }
        for (quality in listOf(80, 70, 60, 50, 40)) {
            val baos = ByteArrayOutputStream()
            if (bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos) && baos.size() <= 512 * 1024) {
                return java.util.Base64.getEncoder().encodeToString(baos.toByteArray())
            }
        }
        null
    } catch (_: Exception) { null }
}
