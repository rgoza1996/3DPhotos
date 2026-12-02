package com.threedphotos.app.feature.capture
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageCapture.OnImageSavedCallback
import androidx.camera.view.PreviewView
import androidx.camera.video.VideoCapture
import androidx.camera.video.Recorder
import androidx.camera.video.QualitySelector
import androidx.camera.video.Quality
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.feature.presets.ArtStyleSelector

import androidx.compose.runtime.collectAsState
import androidx.compose.material3.Button
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.*
import kotlin.math.max

const val MAX_UPLOAD_BYTES = 4 * 1024 * 1024
const val MAX_IMPORT_BYTES = 25_165_824
const val DEFAULT_MAX_LONG_EDGE_PX = 1536
const val MAX_VIDEO_IMPORT_BYTES = 64 * 1024 * 1024
const val MIN_CLIP_DURATION_MS = 800L
const val MAX_CLIP_DURATION_MS = 30_000L
const val AUTO_STOP_THRESHOLD_MS = 29_750L
const val AUTO_STOP_FLUSH_TOLERANCE_MAX_MS = 31_500L
const val DEFAULT_TARGET_FRAME_COUNT = 7
const val MAX_FRAME_LONG_EDGE_PX = 1024
const val MAX_COMBINED_FRAME_BUDGET = 12
const val JPEG_QUALITY = 85

sealed class AnalysisStatus {
    object Idle : AnalysisStatus()
    object Analyzing : AnalysisStatus()
    data class Ready(val result: AnalysisResult) : AnalysisStatus()
    data class Failed(val error: ProviderError) : AnalysisStatus()
}

sealed interface SnapUiState {
    object PermissionRequired : SnapUiState
    data class CameraReady(
        val isCapturing: Boolean = false,
        val flashEnabled: Boolean = false,
        val selectedStyle: ArtStyleId = ArtStyleId.LOW_POLY,
        val isMultiStyleMode: Boolean = false,
        val selectedMultiStyles: List<ArtStyleId> = emptyList(),
        val variationCount: Int = 1,
        val userNotes: String = "",
        val errorMessage: String? = null
    ) : SnapUiState
    data class ReviewCapturedPhoto(
        val projectId: String,
        val photo: ReferenceMedia.Image,
        val analysisState: AnalysisStatus,
        val settings: GenerationSettings = GenerationSettings(),
        val selectedStyle: ArtStyleId = ArtStyleId.LOW_POLY,
        val isMultiStyleMode: Boolean = false,
        val selectedMultiStyles: List<ArtStyleId> = emptyList(),
        val variationCount: Int = 1,
        val userNotes: String = "",
        val activeJobId: String? = null,
        val errorMessage: String? = null
    ) : SnapUiState
}

class SnapViewModel(
    private val provider: AiProvider,
    private val context: Context,
    private val imagePrep: ImagePrepHelper,
    initialStyle: ArtStyleId = ArtStyleId.LOW_POLY
) : ViewModel() {
    private val _state = MutableStateFlow<SnapUiState>(SnapUiState.PermissionRequired)
    val state: StateFlow<SnapUiState> = _state
    private var analysisJob: Job? = null
    private var lastReady = SnapUiState.CameraReady(selectedStyle = initialStyle)
    private var currentProjectId: String? = null
    private var currentUploadBase64: String? = null
    fun onPhotoCapturedOrImported(rawBytes: ByteArray) {
        // Real implementation: prepare, persist project.json, move to Review, analyze
        try {
            val pid = currentProjectId ?: java.util.UUID.randomUUID().toString()
            currentProjectId = pid
            val (orig, upload) = imagePrep.prepare(pid, rawBytes)
            val b64 = java.util.Base64.getEncoder().encodeToString(upload.readBytes())
            currentUploadBase64 = b64
            val photo = ReferenceMedia.Image(orig.absolutePath, upload.absolutePath, 0, 0)
            _state.value = SnapUiState.ReviewCapturedPhoto(pid, photo, AnalysisStatus.Analyzing)
            analysisJob?.cancel()
            analysisJob = viewModelScope.launch {
                val req = AnalysisRequest(pid, CaptureMode.SNAP_PHOTO, listOf(b64))
                val res = provider.analyzeReference(req)
                val cur = _state.value as? SnapUiState.ReviewCapturedPhoto
                if (cur != null) {
                    _state.value = if (res.error == null && res.value != null) cur.copy(analysisState = AnalysisStatus.Ready(res.value!!)) else cur.copy(analysisState = AnalysisStatus.Failed(res.error ?: ProviderError.InvalidResponseFormat()))
                }
            }
        } catch (e: Exception) {}
    }
    fun updateStyle(id: ArtStyleId) { val cur = _state.value; _state.value = when(cur){ is SnapUiState.CameraReady->cur.copy(selectedStyle=id); is SnapUiState.ReviewCapturedPhoto->cur.copy(selectedStyle=id); else->cur } }
    fun updateVariationCount(n: Int) { val cur = _state.value; _state.value = when(cur){ is SnapUiState.CameraReady->cur.copy(variationCount=n.coerceIn(1,3)); is SnapUiState.ReviewCapturedPhoto->cur.copy(variationCount=n.coerceIn(1,3)); else->cur } }
    fun updateNotes(s: String) { val cur = _state.value; _state.value = when(cur){ is SnapUiState.CameraReady->cur.copy(userNotes=s); is SnapUiState.ReviewCapturedPhoto->cur.copy(userNotes=s); else->cur } }
    fun buildOutputPlan(): com.threedphotos.app.feature.jobs.OutputPlan {
        val cur = _state.value
        return when(cur){
            is SnapUiState.CameraReady -> if (cur.isMultiStyleMode) com.threedphotos.app.feature.jobs.OutputPlan.MultiStyle(cur.selectedMultiStyles) else com.threedphotos.app.feature.jobs.OutputPlan.SameStyleVariations(cur.selectedStyle, cur.variationCount)
            is SnapUiState.ReviewCapturedPhoto -> if (cur.isMultiStyleMode) com.threedphotos.app.feature.jobs.OutputPlan.MultiStyle(cur.selectedMultiStyles) else com.threedphotos.app.feature.jobs.OutputPlan.SameStyleVariations(cur.selectedStyle, cur.variationCount)
            else -> com.threedphotos.app.feature.jobs.OutputPlan.SameStyleVariations(ArtStyleId.LOW_POLY, 1)
        }
    }
    fun currentUploadBase64(): String? = currentUploadBase64
    fun retakePhoto() {
        analysisJob?.cancel()
        val cur = _state.value as? SnapUiState.ReviewCapturedPhoto ?: return
        try { File(cur.photo.localPath).delete(); File(cur.photo.uploadPath).delete() } catch (_: Exception) {}
        _state.value = lastReady.copy(errorMessage = null)
    }
    fun onCameraReady() {
        // Preserve previously chosen style (e.g. active preset) across permission resolution.
        val keepStyle = when (val cur = _state.value) {
            is SnapUiState.CameraReady -> cur.selectedStyle
            is SnapUiState.ReviewCapturedPhoto -> cur.selectedStyle
            else -> lastReady.selectedStyle
        }
        lastReady = lastReady.copy(selectedStyle = keepStyle)
        _state.value = SnapUiState.CameraReady(selectedStyle = keepStyle)
    }
}

class ImagePrepHelper(private val filesDir: File) {
    fun normalizeExif(bitmap: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            2 -> m.setScale(-1f, 1f)
            3 -> m.setRotate(180f)
            4 -> m.setScale(1f, -1f)
            5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.setRotate(90f)
            7 -> { m.setRotate(270f); m.postScale(-1f, 1f) }
            8 -> m.setRotate(270f)
        }
        return if (orientation == 1) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }
    fun compressToBound(bitmap: Bitmap, qualitySteps: List<Int> = listOf(85,75,65,55)): ByteArray {
        for (q in qualitySteps) {
            val baos = ByteArrayOutputStream()
            val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, q, baos)
            if (ok && baos.toByteArray().size <= MAX_UPLOAD_BYTES) return baos.toByteArray()
        }
        throw IllegalStateException("exceeds 4MiB")
    }
    fun prepare(projectId: String, rawBytes: ByteArray): Pair<File,File> {
        val dir = File(filesDir, "projects/" + projectId + "/media")
        dir.mkdirs()
        val orig = File(dir, "photo_original.jpg")
        val upload = File(dir, "photo_upload.jpg")
        FileOutputStream(orig).use { it.write(rawBytes); it.flush(); it.fd.sync() }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        var sample = 1
        while (max(opts.outWidth, opts.outHeight) / sample > DEFAULT_MAX_LONG_EDGE_PX) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
        if (bmp == null) throw IllegalStateException("decode failed")
        val exif = android.media.ExifInterface(rawBytes.inputStream())
        val orientation = exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
        bmp = normalizeExif(bmp, orientation)
        val maxEdge = max(bmp.width, bmp.height)
        if (maxEdge > DEFAULT_MAX_LONG_EDGE_PX) {
            val scale = DEFAULT_MAX_LONG_EDGE_PX.toFloat() / maxEdge
            val nw = max(1, (bmp.width * scale).toInt())
            val nh = max(1, (bmp.height * scale).toInt())
            bmp = Bitmap.createScaledBitmap(bmp, nw, nh, true)
        }
        val compressed = compressToBound(bmp)
        val tmp = File(dir, "photo_upload.jpg.tmp")
        FileOutputStream(tmp).use { it.write(compressed); it.flush(); it.fd.sync() }
        try { java.nio.file.Files.move(tmp.toPath(), upload.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        catch (e: java.nio.file.AtomicMoveNotSupportedException) { java.nio.file.Files.move(tmp.toPath(), upload.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        return Pair(orig, upload)
    }
}

class VideoFrameExtractor {
    fun extractFrames(videoPath: String, count: Int = DEFAULT_TARGET_FRAME_COUNT): List<File> {
        require(count in 1..12) { "count 1..12" }
        val r = MediaMetadataRetriever()
        // release in finally even if exception
        try {
            r.setDataSource(videoPath)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (dur == 0L) return emptyList()
            val out = mutableListOf<File>()
            val videoFile = File(videoPath)
            val dir = videoFile.parentFile ?: File("/")
            for (i in 0 until count) {
                val t = if (count == 1) dur / 2 else (dur * 0.05 + (dur * 0.90) * i / (count - 1)).toLong()
                var bmp: Bitmap? = null
                try { bmp = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) } catch (_: Exception) {}
                if (bmp == null) try { bmp = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST) } catch (_: Exception) {}
                if (bmp != null) {
                    val scaled = scaleToMax(bmp, MAX_FRAME_LONG_EDGE_PX)
                    val outFile = File(dir, videoFile.nameWithoutExtension + "_frame_" + String.format("%02d", i+1) + ".jpg")
                    val tmp = File(dir, outFile.name + ".tmp")
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
                    FileOutputStream(tmp).use { it.write(baos.toByteArray()); it.flush(); it.fd.sync() }
                    try { java.nio.file.Files.move(tmp.toPath(), outFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                    catch (e: java.nio.file.AtomicMoveNotSupportedException) { java.nio.file.Files.move(tmp.toPath(), outFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                    out.add(outFile)
                    if (!scaled.isRecycled) scaled.recycle()
                    bmp.recycle()
                }
            }
            return out
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }
    private fun scaleToMax(b: Bitmap, mx: Int): Bitmap {
        val m = max(b.width, b.height)
        if (m <= mx) return b
        val s = mx.toFloat() / m
        return Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true)
    }
}

fun budgetFramePathsAcrossClips(clips: List<List<String>>, maxFrames: Int): List<String> {
    if (clips.isEmpty()) return emptyList()
    val n = clips.size
    val alloc = IntArray(n)
    if (maxFrames >= n) {
        alloc.fill(1)
        var remaining = maxFrames - n
        if (remaining > 0) {
            val weights = DoubleArray(n) { 1.0 + 0.25 * it }
            val total = weights.sum()
            val remainders = DoubleArray(n) { remaining.toDouble() * weights[it] / total }
            for (i in 0 until n) alloc[i] += remainders[i].toInt()
            var left = maxFrames - alloc.sum()
            var idx = n - 1
            while (left > 0 && idx >= 0) { alloc[idx]++; left--; idx-- }
        }
    } else {
        for (i in 0 until n) alloc[i] = if (i >= n - maxFrames) 1 else 0
    }
    val out = mutableListOf<String>()
    for (ci in 0 until n) {
        val k = alloc[ci]
        val paths = clips[ci]
        if (k <= 0) continue
        if (paths.isEmpty()) continue
        if (k == 1) out.add(paths[paths.size / 2])
        else if (k >= paths.size) out.addAll(paths)
        else {
            for (slot in 0 until k) {
                val idx = (slot * (paths.size - 1) / maxOf(1, (k - 1))).toInt()
                out.add(paths[idx])
            }
        }
    }
    return out
}

data class ProVideoUiState(
    val clips: List<String> = emptyList(),
    val isRecording: Boolean = false,
    val recordingMs: Long = 0,
    val analysisState: AnalysisStatus = AnalysisStatus.Idle,
    val canProceedToGeneration: Boolean = false,
    val missingViews: List<MissingViewRequest> = emptyList(),
    val targetMissingView: MissingViewRequest? = null,
    val errorMessage: String? = null
)

class ProVideoViewModel(private val provider: AiProvider, private val context: Context, private val extractor: VideoFrameExtractor) : ViewModel() {
    private val _state = MutableStateFlow(ProVideoUiState())
    val state: StateFlow<ProVideoUiState> = _state
    fun onClipFinalized(path: String, durationMs: Long) {
        if (durationMs < MIN_CLIP_DURATION_MS || durationMs > AUTO_STOP_FLUSH_TOLERANCE_MAX_MS) {
            File(path).delete()
            _state.value = _state.value.copy(errorMessage = "Clip duration invalid")
            return
        }
        val frames = try { extractor.extractFrames(path, DEFAULT_TARGET_FRAME_COUNT) } catch (_: Exception) { emptyList() }
        if (frames.isEmpty()) {
            File(path).delete()
            _state.value = _state.value.copy(errorMessage = "No frames extracted")
            return
        }
        val cur = _state.value
        _state.value = cur.copy(clips = cur.clips + path, canProceedToGeneration = true)
    }
    fun budget(allClips: List<List<String>>): List<String> = budgetFramePathsAcrossClips(allClips, minOf(MAX_COMBINED_FRAME_BUDGET, provider.capabilities.maxImageCount))
    fun selectTargetMissingView(view: MissingViewRequest) { _state.value = _state.value.copy(targetMissingView = view) }
    fun currentBudgetedBase64List(): List<String> {
        val clips = _state.value.clips
        if (clips.isEmpty()) return emptyList()
        val allFrames = clips.map { try { extractor.extractFrames(it, DEFAULT_TARGET_FRAME_COUNT).map { f -> f.absolutePath } } catch (_: Exception) { emptyList() } }
        val picks = budget(allFrames)
        if (picks.isEmpty()) return emptyList()
        return picks.mapNotNull { File(it).takeIf { it.exists() }?.let { p -> java.util.Base64.getEncoder().encodeToString(p.readBytes()) } }
    }
    fun currentBudgetedBase64(): String? = currentBudgetedBase64List().firstOrNull()
    fun analyzeClips() {
        val clips = _state.value.clips.toList()
        if (clips.isEmpty()) return
        _state.value = _state.value.copy(analysisState = AnalysisStatus.Analyzing)
        viewModelScope.launch {
            try {
                val frames = clips.flatMap { try { extractor.extractFrames(it, DEFAULT_TARGET_FRAME_COUNT) } catch (_: Exception) { emptyList() } }
                val budgeted = budget(clips.map { try { extractor.extractFrames(it, DEFAULT_TARGET_FRAME_COUNT).map { f -> f.absolutePath } } catch (_: Exception) { emptyList() } })
                val b64 = budgeted.mapNotNull { p -> File(p).takeIf { it.exists() }?.let { java.util.Base64.getEncoder().encodeToString(it.readBytes()) } }
                val res = provider.analyzeReference(AnalysisRequest("pro", CaptureMode.PRO_VIDEO, b64))
                val cur = _state.value
                _state.value = if (res.error == null && res.value != null) cur.copy(analysisState = AnalysisStatus.Ready(res.value!!), missingViews = res.value!!.missingViews, canProceedToGeneration = true) else cur.copy(analysisState = AnalysisStatus.Failed(res.error ?: ProviderError.InvalidResponseFormat()))
            } catch (e: Exception) {
                _state.value = _state.value.copy(analysisState = AnalysisStatus.Failed(ProviderError.NetworkTimeout()))
            }
        }
    }
    fun setRecording(recording: Boolean) { _state.value = _state.value.copy(isRecording = recording) }
    fun setRecordingMs(ms: Long) { _state.value = _state.value.copy(recordingMs = ms) }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ProCaptureGuideOverlay(targetMissingView: MissingViewRequest?, recordingMs: Long) {
    val isRecording = recordingMs > 0
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isRecording) {
                Text("REC " + (recordingMs / 1000) + "s / 30s", style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(progress = { (recordingMs / 30000f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                Text("Walkaround checklist", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Move slowly and keep the object centered", style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val angles = listOf("Front view", "Side profile", "Rear view", "Top-down angle")
                angles.forEach { angle ->
                    Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text(angle, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), maxLines = 1)
                    }
                }
            }
            if (targetMissingView != null) Text("Capture: " + targetMissingView.targetAngle + " · " + targetMissingView.plainLanguagePrompt, style = MaterialTheme.typography.bodySmall)
        }
    }
}
@Composable
fun MissingViewsReviewCard(views: List<MissingViewRequest>, onCapture: (MissingViewRequest)->Unit) {
    Column {
        views.forEach { Card { Column { Text(it.targetAngle); Text(it.plainLanguagePrompt); Text(it.priority.name); Text(it.rationale); Button(onClick = { onCapture(it) }) { Text("Capture Missing Angle") } } } }
    }
}
private fun checkCameraPermissionGranted(context: Context): Boolean =
    androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

@Composable
fun SnapScreen(vm: SnapViewModel, jobCoordinator: com.threedphotos.app.feature.jobs.GenerationJobCoordinator? = null, onPreview: (String)->Unit = {}, onGenerate: ()->Unit = {}, onBuildAgent: (List<String>, String, String?, ArtStyleId, CaptureMode) -> Unit = { _, _ , _, _, _ -> }) {
    val snapContext = androidx.compose.ui.platform.LocalContext.current
    var hasPermission by remember { mutableStateOf(checkCameraPermissionGranted(snapContext)) }
    var flashEnabled by remember { mutableStateOf(false) }
    var needsPhoto by remember { mutableStateOf(false) }
    var goalInput by remember { mutableStateOf("") }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (granted && vm.state.value is SnapUiState.PermissionRequired) vm.onCameraReady()
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    val galleryLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try { snapContext.contentResolver.openInputStream(uri)?.use { val bytes = it.readBytes(); if (bytes.size <= MAX_IMPORT_BYTES) vm.onPhotoCapturedOrImported(bytes) } } catch (_: Exception) {}
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (hasPermission) {
            if (vm.state.value is SnapUiState.PermissionRequired) vm.onCameraReady()
        } else {
            launcher.launch(android.Manifest.permission.CAMERA)
        }
    }
    androidx.compose.runtime.LaunchedEffect(flashEnabled, imageCapture) { imageCapture?.flashMode = if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF }
    val snapState by vm.state.collectAsState()
    val currentStyle = when (val s = snapState) { is SnapUiState.CameraReady -> s.selectedStyle; is SnapUiState.ReviewCapturedPhoto -> s.selectedStyle; else -> ArtStyleId.LOW_POLY }
    val snapB64 = vm.currentUploadBase64()
    val isReview = snapState is SnapUiState.ReviewCapturedPhoto
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Snap Photo", style = MaterialTheme.typography.headlineSmall)
            Text("Capture a photo, then build with Ember.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(modifier = Modifier.fillMaxWidth().height(300.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))) {
                if (isReview) {
                    val reviewPhoto = (snapState as SnapUiState.ReviewCapturedPhoto).photo
                    val bitmap = remember(reviewPhoto.uploadPath) {
                        try { BitmapFactory.decodeFile(reviewPhoto.uploadPath) } catch (_: Exception) { null }
                    }
                    if (bitmap != null) {
                        androidx.compose.foundation.Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "Captured photo",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Captured photo preview unavailable", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Surface(
                        onClick = { vm.retakePhoto() },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        color = androidx.compose.ui.graphics.Color(0xB30D1117),
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                    ) {
                        Text("Retake", color = androidx.compose.ui.graphics.Color(0xFFF1F5F9), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                    }
                } else if (hasPermission) {
                    AndroidView(factory = { ctx ->
                        val previewView = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
                        val cameraProvider = ProcessCameraProvider.getInstance(ctx)
                        cameraProvider.addListener({
                            val provider = cameraProvider.get()
                            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                            val ic = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                            imageCapture = ic
                            provider.unbindAll()
                            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, ic)
                        }, ctx.mainExecutor)
                        previewView
                    }, modifier = Modifier.fillMaxSize())
                    Row(modifier = Modifier.align(alignment = Alignment.BottomCenter).fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(onClick = { galleryLauncher.launch("image/*") }) { Text("Gallery") }
                        Button(onClick = {
                            val ic = imageCapture
                            if (ic != null) {
                                val tmpFile = File(snapContext.cacheDir, "capture_" + System.currentTimeMillis() + ".jpg")
                                ic.takePicture(androidx.camera.core.ImageCapture.OutputFileOptions.Builder(tmpFile).build(), snapContext.mainExecutor, object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(output: ImageCapture.OutputFileResults) { try { vm.onPhotoCapturedOrImported(tmpFile.readBytes()) } catch (_: Exception) {} }
                                    override fun onError(exception: ImageCaptureException) {}
                                })
                            }
                        }) { Text("Shutter") }
                        FilledTonalButton(onClick = { flashEnabled = !flashEnabled }) { Text(if (flashEnabled) "Flash On" else "Flash") }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Camera permission needed")
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(onClick = { launcher.launch(android.Manifest.permission.CAMERA) }) { Text("Grant Camera") }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = { galleryLauncher.launch("image/*") }) { Text("Use Gallery") }
                    }
                }
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when (val s = snapState) {
                        is SnapUiState.ReviewCapturedPhoto -> {
                            Text("Photo captured", style = MaterialTheme.typography.titleSmall)
                            when (val a = s.analysisState) {
                                is AnalysisStatus.Analyzing -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(16.dp)); Text("Analyzing…") }
                                is AnalysisStatus.Ready -> Text(a.result.objectLabel + " — " + a.result.summary, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                is AnalysisStatus.Failed -> Text("Analysis failed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                is AnalysisStatus.Idle -> Text("Ready to build", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        is SnapUiState.CameraReady -> Text("Capture or pick a photo to begin.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        is SnapUiState.PermissionRequired -> Text("Camera permission required.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (needsPhoto) Text("Capture or select a photo first.", color = MaterialTheme.colorScheme.error)
                }
            }
            Text("Style", style = MaterialTheme.typography.labelSmall)
            ArtStyleSelector(selected = currentStyle, onSelect = { vm.updateStyle(it) })
            OutlinedTextField(value = goalInput, onValueChange = { goalInput = it }, label = { Text("Optional goal or notes") }, placeholder = { Text("e.g. emphasize gold cuff") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = {
                if (snapB64 == null) { needsPhoto = true; return@Button }
                needsPhoto = false
                onBuildAgent(listOf(snapB64), currentStyle.name, goalInput.takeIf { it.isNotBlank() }, currentStyle, CaptureMode.SNAP_PHOTO)
            }, enabled = snapB64 != null, modifier = Modifier.weight(1f).height(52.dp)) { Text("Build with Ember Agent") }
            if (isReview) {
                OutlinedButton(onClick = { vm.retakePhoto() }, modifier = Modifier.height(52.dp)) { Text("Retake") }
            }
        }
        if (snapB64 == null) Text("Capture a photo first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable
fun ProVideoScreen(vm: ProVideoViewModel, jobCoordinator: com.threedphotos.app.feature.jobs.GenerationJobCoordinator? = null, onPreview: (String)->Unit = {}, onGenerate: ()->Unit = {}, onBuildAgent: (List<String>, String, String?, ArtStyleId, CaptureMode) -> Unit = { _, _ , _, _, _ -> }, initialStyle: ArtStyleId = ArtStyleId.LOW_POLY) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var hasPermission by remember { mutableStateOf(checkCameraPermissionGranted(ctx)) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted -> hasPermission = granted }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var outFile by remember { mutableStateOf<File?>(null) }
    var elapsedMs by remember { mutableStateOf(0L) }
    var goalInput by remember { mutableStateOf("") }
    var selectedStyle by remember { mutableStateOf(initialStyle) }
    val state by vm.state.collectAsState()
    val galleryLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.openInputStream(uri)?.use {
                    val bytes = it.readBytes()
                    if (bytes.size <= MAX_VIDEO_IMPORT_BYTES) {
                        val out = File(ctx.cacheDir, "imported_" + System.currentTimeMillis() + ".mp4")
                        out.outputStream().use { s -> s.write(bytes) }
                        val retr = MediaMetadataRetriever()
                        var actualDurationMs = 0L
                        try { retr.setDataSource(ctx, uri); actualDurationMs = retr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L } finally { try { retr.release() } catch (_: Exception) {} }
                        if (actualDurationMs == 0L) actualDurationMs = 1000L
                        vm.onClipFinalized(out.absolutePath, actualDurationMs); vm.analyzeClips()
                    }
                }
            } catch (_: Exception) {}
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!hasPermission) launcher.launch(android.Manifest.permission.CAMERA)
    }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) recording?.stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    androidx.compose.runtime.LaunchedEffect(elapsedMs, recording != null) { if (recording != null && elapsedMs >= 29_750) recording?.stop() }
    val startTimeRef = remember { mutableStateOf(0L) }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Pro Walkaround", style = MaterialTheme.typography.headlineSmall)
            Text("Record a silent walkaround, then build with Ember.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(modifier = Modifier.fillMaxWidth().height(300.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))) {
                if (!hasPermission) {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Camera permission needed")
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(onClick = { launcher.launch(android.Manifest.permission.CAMERA) }) { Text("Grant Camera") }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(onClick = { galleryLauncher.launch("video/*") }) { Text("Import") }
                    }
                } else {
                    AndroidView(factory = { c ->
                        val previewView = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
                        val cameraProvider = ProcessCameraProvider.getInstance(c)
                        cameraProvider.addListener({
                            val provider = cameraProvider.get()
                            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                            val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD)).build()
                            val vc = VideoCapture.withOutput(recorder)
                            videoCapture = vc
                            provider.unbindAll()
                            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, vc)
                        }, c.mainExecutor)
                        previewView
                    }, modifier = Modifier.fillMaxSize())
                    Row(modifier = Modifier.align(alignment = Alignment.BottomCenter).fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(onClick = { galleryLauncher.launch("video/*") }) { Text("Import") }
                        Button(onClick = {
                            val vc = videoCapture
                            if (recording == null && vc != null) {
                                val out = File(ctx.cacheDir, "clip_" + System.currentTimeMillis() + ".mp4")
                                outFile = out; startTimeRef.value = System.currentTimeMillis(); elapsedMs = 0L; vm.setRecording(true)
                                recording = vc.output.prepareRecording(ctx, FileOutputOptions.Builder(out).build()).start(ctx.mainExecutor) { event ->
                                    if (event is VideoRecordEvent.Status) { val elapsed = System.currentTimeMillis() - startTimeRef.value; elapsedMs = elapsed; vm.setRecordingMs(elapsed) }
                                    else if (event is VideoRecordEvent.Finalize) {
                                        recording = null; vm.setRecording(false)
                                        val f = outFile
                                        if (event.hasError()) return@start
                                        if (f != null) {
                                            val retr = MediaMetadataRetriever()
                                            var actualDurationMs = 0L
                                            try { retr.setDataSource(f.absolutePath); actualDurationMs = retr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L } finally { try { retr.release() } catch (_: Exception) {} }
                                            if (actualDurationMs == 0L) actualDurationMs = elapsedMs
                                            vm.onClipFinalized(f.absolutePath, actualDurationMs); vm.analyzeClips()
                                        }
                                    }
                                }
                            } else if (recording != null) recording?.stop()
                        }) { Text(if (recording == null) "Record" else "Stop") }
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                            color = androidx.compose.ui.graphics.Color(0xB30D1117)
                        ) {
                            Text((elapsedMs / 1000).toString() + "s / 30s", color = androidx.compose.ui.graphics.Color(0xFFF1F5F9), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                    }
                }
            }
            ProCaptureGuideOverlay(targetMissingView = state.targetMissingView, recordingMs = elapsedMs)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when (val a = state.analysisState) {
                        is AnalysisStatus.Analyzing -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(16.dp)); Text("Analyzing…") }
                        is AnalysisStatus.Ready -> Text(a.result.objectLabel + " — " + a.result.summary, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        is AnalysisStatus.Failed -> Text("Analysis failed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        is AnalysisStatus.Idle -> Text(state.clips.size.toString() + " clip(s) ready to build", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            MissingViewsReviewCard(views = state.missingViews, onCapture = { vm.selectTargetMissingView(it) })
            Text("Style", style = MaterialTheme.typography.labelSmall)
            ArtStyleSelector(selected = selectedStyle, onSelect = { selectedStyle = it })
            OutlinedTextField(value = goalInput, onValueChange = { goalInput = it }, label = { Text("Optional goal or notes") }, placeholder = { Text("e.g. emphasize gold cuff") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        val hasVideoFrames = state.clips.isNotEmpty()
        Button(onClick = {
            val frames = vm.currentBudgetedBase64List()
            if (frames.isEmpty()) return@Button
            onBuildAgent(frames, selectedStyle.name, goalInput.takeIf { it.isNotBlank() }, selectedStyle, CaptureMode.PRO_VIDEO)
        }, enabled = hasVideoFrames, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Build with Ember Agent") }
        if (!hasVideoFrames) Text("Capture a clip first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
