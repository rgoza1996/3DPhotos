package com.threedphotos.app.core.model
import kotlinx.serialization.Serializable

enum class CaptureMode { SNAP_PHOTO, PRO_VIDEO }

sealed interface ReferenceMedia {
    data class Image(val localPath: String, val uploadPath: String, val width: Int = 0, val height: Int = 0) : ReferenceMedia
    data class Video(val localPath: String, val durationMs: Long = 0, val width: Int = 0, val height: Int = 0) : ReferenceMedia
}

enum class ArtStyleId { LOW_POLY, PIXELATED, VOXEL, IMPRESSIONISTIC }
enum class GeometryComplexity { MINIMAL, BALANCED, DETAILED }
enum class ReferenceFidelity { LOOSE_STYLIZED, BALANCED, CLOSE_MATCH }
enum class TextureResolution { NONE_VERTEX_ONLY, PX_32, PX_64, PX_256 }
enum class PaletteMode { MATCH_REFERENCE, WARM_EARTH, PASTEL, HIGH_CONTRAST, MONOCHROME, CUSTOM }

@Serializable
data class GenerationSettings(
    val geometryComplexity: GeometryComplexity = GeometryComplexity.BALANCED,
    val referenceFidelity: ReferenceFidelity = ReferenceFidelity.BALANCED,
    val textureResolution: TextureResolution = TextureResolution.NONE_VERTEX_ONLY,
    val paletteMode: PaletteMode = PaletteMode.MATCH_REFERENCE,
    val customPaletteHex: List<String> = emptyList(),
    val customInstructions: String = ""
)

@Serializable
data class StylePreset(
    val id: String = "",
    val name: String = "",
    val baseStyleId: ArtStyleId = ArtStyleId.LOW_POLY,
    val settings: GenerationSettings = GenerationSettings(),
    val isBuiltIn: Boolean = false,
    val updatedAtEpochMs: Long = 0
)

@Serializable
data class TokenUsage(val promptTokens: Int = 0, val completionTokens: Int = 0) {
    val totalTokens: Int get() = promptTokens + completionTokens
}

@Serializable
data class ProviderProvenance(val providerId: String, val modelId: String, val displayName: String)

enum class OutputStatus { QUEUED, IN_PROGRESS, COMPLETED, FAILED, CANCELED }

@Serializable
data class GeneratedAsset(
    val id: String,
    val projectId: String,
    val styleId: ArtStyleId,
    val title: String,
    val summary: String,
    val approximations: List<String>,
    val codeJs: String,
    val createdAtEpochMs: Long = 0
)

@Serializable
data class GenerationOutput(
    val id: String,
    val jobId: String,
    val variationIndex: Int = 1,
    val variationTotal: Int = 1,
    val styleId: ArtStyleId = ArtStyleId.LOW_POLY,
    val status: OutputStatus = OutputStatus.QUEUED,
    val asset: GeneratedAsset? = null,
    val error: String? = null,
    val attempts: Int = 0
)

@Serializable
data class GenerationJob(
    val id: String,
    val projectId: String,
    val outputs: List<GenerationOutput> = emptyList(),
    val createdAtEpochMs: Long = 0,
    val status: OutputStatus = OutputStatus.QUEUED
)

@Serializable
data class CaptureProject(
    val projectId: String = "",
    val captureMode: CaptureMode = CaptureMode.SNAP_PHOTO,
    val media: List<ReferenceMedia> = emptyList(),
    val createdAtEpochMs: Long = 0,
    val updatedAtEpochMs: Long = 0,
    val objectLabel: String? = null,
    val analysisSummary: String? = null,
    val projectJsonPath: String = ""
)

@Serializable
data class PreviewMetadata(
    val meshCount: Int = 0,
    val triangleCount: Int = 0,
    val boundingSize: List<Float> = emptyList(),
    val executionMs: Long = 0
)

@Serializable
data class SavedAssetRecord(
    val assetId: String = "",
    val projectId: String = "",
    val title: String = "",
    val summary: String = "",
    val styleId: ArtStyleId = ArtStyleId.LOW_POLY,
    val captureMode: CaptureMode = CaptureMode.SNAP_PHOTO,
    val settings: GenerationSettings = GenerationSettings(),
    val approximations: List<String> = emptyList(),
    val providerId: String = "",
    val modelId: String = "",
    val generatedAtEpochMs: Long = 0,
    val mediaDispatchNote: String? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val totalTokens: Int? = null,
    val meshCount: Int = 0,
    val triangleCount: Int = 0,
    val boundingSize: List<Float>? = null,
    val previewImagePath: String? = null,
    val glbPath: String? = null,
    val assetCodePath: String = "",
    val createdAtEpochMs: Long = 0,
    val updatedAtEpochMs: Long = 0
)
