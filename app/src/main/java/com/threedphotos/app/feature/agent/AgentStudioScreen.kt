package com.threedphotos.app.feature.agent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    var cameraPreset by remember { mutableStateOf("front") }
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
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text("Agent Studio", style = MaterialTheme.typography.titleMedium)
        }
        Box(modifier = Modifier.weight(0.60f).fillMaxWidth()) {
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
                    } catch (_: Exception) {
                    }
                }
            )
            Row(modifier = Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("3/4" to "three_quarter", "Front" to "front", "Side" to "side", "Top" to "top", "Reset" to "reset").forEach { (label, preset) ->
                    FilterChip(selected = cameraPreset == preset, onClick = { cameraPreset = preset }, label = { Text(label) })
                }
            }
            Row(modifier = Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = backgroundDark, onClick = { backgroundDark = true }, label = { Text("Dark") })
                FilterChip(selected = !backgroundDark, onClick = { backgroundDark = false }, label = { Text("Light") })
            }
            Row(modifier = Modifier.align(Alignment.BottomStart).padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text(phaseText + "  " + String.format("$%.4f", state.estimatedCostUsd)) })
                if (state.phase is AgentPhase.Running) {
                    Button(onClick = { viewModel.controller.cancel() }) { Text("Stop") }
                }
                if (state.glbVerified || state.phase is AgentPhase.Completed) {
                    Button(onClick = { exportTrigger = "export_" + System.currentTimeMillis() }) { Text("Export GLB") }
                }
            }
        }
        Box(modifier = Modifier.weight(0.40f).fillMaxWidth()) {
            Column {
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
    val galleryLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val bytes = stream.readBytes()
                    attachedBase64 = compressToBase64(bytes)
                }
            } catch (_: Exception) {
            }
        }
    }
    Column(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(state.messages) { msg ->
                val align = if (msg.role == "user") Alignment.End else Alignment.Start
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Card(modifier = Modifier.widthIn(max = 300.dp)) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text(if (msg.role == "user") "You" else "Agent", style = MaterialTheme.typography.labelSmall)
                            Text(msg.text)
                            if (msg.imagesBase64.isNotEmpty()) {
                                Text("${msg.imagesBase64.size} image(s) attached", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            if (state.phase is AgentPhase.Running) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.width(8.dp))
                        Text((state.phase as AgentPhase.Running).statusLabel)
                    }
                }
            }
        }
        if (state.phase is AgentPhase.WaitingForUser || state.phase is AgentPhase.Completed) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f), label = { Text("Reply") })
                IconButton(onClick = { galleryLauncher.launch("image/*") }) {
                    Icon(Icons.Default.AttachFile, contentDescription = "Attach photo")
                }
                IconButton(
                    onClick = {
                        val images = attachedBase64?.let { listOf(it) } ?: emptyList()
                        if (state.phase is AgentPhase.WaitingForUser) {
                            controller.submitUserReply(input, images)
                        } else {
                            controller.sendFollowUpInstruction(input, images)
                        }
                        input = ""
                        attachedBase64 = null
                    },
                    enabled = input.isNotBlank()
                ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") }
                if (state.phase is AgentPhase.WaitingForUser) {
                    TextButton(onClick = { controller.skipUserQuestion() }) { Text("Proceed as-is") }
                }
            }
            if (attachedBase64 != null) Text("Photo attached for next reply", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun AgentTraceTab(state: AgentSessionState) {
    LazyColumn(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.trace) { entry ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text("Step ${entry.step} · ${entry.toolName}", style = MaterialTheme.typography.titleSmall)
                    Text(entry.summary, style = MaterialTheme.typography.bodySmall)
                    if (entry.thumbnailBase64.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            entry.thumbnailBase64.forEach { b64 ->
                                val bitmap = remember(b64) { decodeBase64Bitmap(b64) }
                                if (bitmap != null) {
                                    Image(bitmap = bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(64.dp), contentScale = ContentScale.Crop)
                                }
                            }
                        }
                    }
                    Text(
                        "mesh=${state.currentStats?.meshCount ?: 0} tri=${state.currentStats?.triangleCount ?: 0} · tokens ${entry.promptTokens}+${entry.completionTokens} · USD ${String.format("$%.4f", entry.costUsd)}",
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (entry.error != null) Text("Error: ${entry.error}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun AgentDetailsTab(state: AgentSessionState) {
    Column(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(state.currentTitle.ifBlank { "Untitled asset" }, style = MaterialTheme.typography.titleMedium)
        Text(state.currentSummary.ifBlank { "No summary yet" }, style = MaterialTheme.typography.bodyMedium)
        if (state.currentApproximations.isNotEmpty()) {
            Text("Approximations:", style = MaterialTheme.typography.titleSmall)
            state.currentApproximations.forEach { Text("• $it") }
        }
        HorizontalDivider()
        Text("Meta Muse Ember · muse-ember-1.0", style = MaterialTheme.typography.labelMedium)
        Text("This is an artistic approximation, not a biometric or engineering replica.", style = MaterialTheme.typography.bodySmall)
        Text(
            "tokens ${state.totalPromptTokens}+${state.totalCompletionTokens} · cost ${String.format("$%.4f", state.estimatedCostUsd)} · GLB verified=${state.glbVerified} bytes=${state.glbByteLength ?: "-"}",
            style = MaterialTheme.typography.labelSmall
        )
    }
}

private fun decodeBase64Bitmap(b64: String): Bitmap? {
    return try {
        val bytes = java.util.Base64.getMimeDecoder().decode(b64)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }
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
    } catch (_: Exception) {
        null
    }
}
