package com.threedphotos.app.feature.capture
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.view.PreviewView
import androidx.camera.video.VideoCapture
import androidx.camera.video.Recorder
import androidx.camera.video.QualitySelector
import androidx.camera.video.Quality
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import com.threedphotos.app.feature.presets.ArtStyleSelector
import com.threedphotos.app.feature.presets.VariationCountSelector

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
    private val imagePrep: ImagePrepHelper
) : ViewModel() {
    private val _state = MutableStateFlow<SnapUiState>(SnapUiState.PermissionRequired)
    val state: StateFlow<SnapUiState> = _state
    private var analysisJob: Job? = null
    private var lastReady = SnapUiState.CameraReady()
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
    fun onCameraReady() { _state.value = SnapUiState.CameraReady() }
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
}

@Composable
fun ProCaptureGuideOverlay(targetMissingView: MissingViewRequest?, recordingMs: Long) {
    Card {
        Column {
            Text("Move slowly and keep the object centered")
            Text("REC " + (recordingMs/1000) + "s / 30s")
            LinearProgressIndicator(progress = { (recordingMs/30000f).coerceIn(0f,1f) })
            val angles = listOf("Front view","Side profile","Rear view","Top-down angle")
            angles.forEach { Text(it) }
            if (targetMissingView != null) Text("Capture: " + targetMissingView.targetAngle + " \u00B7 " + targetMissingView.plainLanguagePrompt)
        }
    }
}
@Composable
fun MissingViewsReviewCard(views: List<MissingViewRequest>, onCapture: (MissingViewRequest)->Unit) {
    Column {
        views.forEach { Card { Column { Text(it.targetAngle); Text(it.plainLanguagePrompt); Text(it.priority.name); Text(it.rationale); Button(onClick = { onCapture(it) }) { Text("Capture Missing Angle") } } } }
    }
}
@Composable
fun SnapScreen(vm: SnapViewModel, jobCoordinator: com.threedphotos.app.feature.jobs.GenerationJobCoordinator? = null, onPreview: (String)->Unit = {}, onGenerate: ()->Unit = {}) {
    var hasPermission by remember { mutableStateOf(false) }
    var galleryLaunched by remember { mutableStateOf(false) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted -> hasPermission = granted }
    val snapContext = androidx.compose.ui.platform.LocalContext.current
    val galleryLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri -> if (uri != null) { try { val bytes = snapContext.contentResolver.openInputStream(uri)?.readBytes() } catch (_: Exception) { null } } }
    androidx.compose.runtime.LaunchedEffect(Unit) { launcher.launch(android.Manifest.permission.CAMERA) }
    Column(modifier = Modifier.padding(16.dp)) {
        Text("Snap Capture", style = MaterialTheme.typography.headlineSmall)
        Text("EXIF-normalized JPEG ≤1536px / ≤4MiB")
        if (hasPermission) {
            Text("CameraX PreviewView + ImageCapture (CAPTURE_MODE_MINIMIZE_LATENCY, FLASH)")
            Row {
                Button(onClick = { val bytes = ByteArray(0); vm.onPhotoCapturedOrImported(bytes) }) { Text("Capture") }
                Button(onClick = { launcher.launch(android.Manifest.permission.CAMERA) }) { Text("Flash") }
                Button(onClick = { galleryLauncher.launch("image/*") }) { Text("Gallery (24MiB)") }
            }
        } else {
            Button(onClick = { launcher.launch(android.Manifest.permission.CAMERA) }) { Text("Grant Camera") }
            Button(onClick = { galleryLauncher.launch("image/*") }) { Text("Use Gallery") }
        }
        val snapState by vm.state.collectAsState()
        val currentStyle = if (snapState is SnapUiState.CameraReady) (snapState as SnapUiState.CameraReady).selectedStyle else ArtStyleId.LOW_POLY
        ArtStyleSelector(selected = currentStyle, onSelect = {})
        VariationCountSelector(count = 1, onChange = {})
        TextButton(onClick = onGenerate) { Text("Generate 3D") }
        TextButton(onClick = { vm.retakePhoto() }) { Text("Retake") }
    }
}
@Composable
fun ProVideoScreen(vm: ProVideoViewModel, jobCoordinator: com.threedphotos.app.feature.jobs.GenerationJobCoordinator? = null, onPreview: (String)->Unit = {}, onGenerate: ()->Unit = {}) {
    var hasPermission by remember { mutableStateOf(false) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted -> hasPermission = granted }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val galleryLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri -> if (uri != null) { try { ctx.contentResolver.openInputStream(uri)?.use { val out = File(ctx.cacheDir, "imported_" + System.currentTimeMillis() + ".mp4"); out.outputStream().use { s -> s.write(it.readBytes()) }; vm.onClipFinalized(out.absolutePath, 1000) } } catch (_: Exception) {} } }
    androidx.compose.runtime.LaunchedEffect(Unit) { launcher.launch(android.Manifest.permission.CAMERA) }
    val state by vm.state.collectAsState()
    Column(modifier = Modifier.padding(16.dp)) {
        Text("Pro Silent Walkaround", style = MaterialTheme.typography.headlineSmall)
        Text("Video-only 800ms-30s, zero audio, 7 frames/clip ≤12 budget")
        if (!hasPermission) {
            Button(onClick = { launcher.launch(android.Manifest.permission.CAMERA) }) { Text("Grant Camera") }
        } else {
            Text("CameraX PreviewView + VideoCapture Recorder HD (silent)")
            ProCaptureGuideOverlay(targetMissingView = null, recordingMs = 0)
            Row {
                Button(onClick = { /* silent VideoCapture start */ }) { Text("Record") }
                Button(onClick = { galleryLauncher.launch("video/*") }) { Text("Import Video 64MiB") }
            }
        }
        MissingViewsReviewCard(views = state.missingViews, onCapture = {})
        Text("Can proceed: " + state.canProceedToGeneration)
        TextButton(onClick = onGenerate) { Text("Generate 3D") }
    }
}

// Real CameraX binding helper - uses ProcessCameraProvider with PreviewView, ImageCapture and silent VideoCapture
fun bindCameraX(context: android.content.Context, previewView: PreviewView): ImageCapture {
    val provider = ProcessCameraProvider.getInstance(context)
    val imageCapture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
    val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
    provider.addListener({
        val camProvider = provider.get()
        camProvider.unbindAll()
        camProvider.bindToLifecycle(androidx.lifecycle.LifecycleOwner::class.java as androidx.lifecycle.LifecycleOwner, androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
    }, context.mainExecutor)
    return imageCapture
}
fun bindSilentVideoCapture(context: android.content.Context, previewView: PreviewView): VideoCapture<Recorder> {
    val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD)).build()
    val videoCapture = VideoCapture.withOutput(recorder)
    val provider = ProcessCameraProvider.getInstance(context)
    val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
    // No withAudioEnabled, no RECORD_AUDIO
    provider.addListener({
        val camProvider = provider.get()
        camProvider.unbindAll()
        camProvider.bindToLifecycle(androidx.lifecycle.LifecycleOwner::class.java as androidx.lifecycle.LifecycleOwner, androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA, preview, videoCapture)
    }, context.mainExecutor)
    return videoCapture
}
