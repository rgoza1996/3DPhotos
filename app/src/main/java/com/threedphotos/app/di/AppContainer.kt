package com.threedphotos.app.di
import android.content.Context
import com.threedphotos.app.core.provider.ProviderRegistry
import com.threedphotos.app.core.security.EncryptedSecretStore
import com.threedphotos.app.core.security.KeystoreAeadProvider
import com.threedphotos.app.core.storage.MediaFileStore
import com.threedphotos.app.core.storage.PresetRepository
import com.threedphotos.app.core.storage.ProjectDatabaseHelper
import com.threedphotos.app.core.storage.ProjectRepository
import com.threedphotos.app.core.storage.SqliteProjectIndex
import com.threedphotos.app.core.storage.FileBackedProjectIndex
import com.threedphotos.app.provider.ember.DataStoreUsageStore
import com.threedphotos.app.provider.ember.MetaEmberProvider
import com.threedphotos.app.provider.ember.MetaUsageTracker
import com.threedphotos.app.feature.settings.SettingsViewModel
import com.threedphotos.app.feature.presets.PresetsViewModel
import com.threedphotos.app.feature.assets.AssetLibraryViewModel
import com.threedphotos.app.feature.capture.SnapViewModel
import com.threedphotos.app.feature.capture.ProVideoViewModel
import com.threedphotos.app.feature.capture.ImagePrepHelper
import com.threedphotos.app.feature.capture.VideoFrameExtractor
import com.threedphotos.app.feature.renderer.PreviewComparisonViewModel
import com.threedphotos.app.feature.renderer.GlbExportController
import com.threedphotos.app.feature.renderer.WebViewSandboxBridge
import com.threedphotos.app.feature.agent.AgentSessionController
import com.threedphotos.app.feature.agent.AgentViewModel
import com.threedphotos.app.core.provider.AiProvider
import com.threedphotos.app.feature.jobs.GenerationJobCoordinator
import com.threedphotos.app.core.model.GenerationOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import java.io.File

data class AgentLaunchData(
    val images: List<String>,
    val styleLabel: String,
    val userGoal: String? = null,
    val styleId: com.threedphotos.app.core.model.ArtStyleId = com.threedphotos.app.core.model.ArtStyleId.LOW_POLY,
    val captureMode: com.threedphotos.app.core.model.CaptureMode = com.threedphotos.app.core.model.CaptureMode.SNAP_PHOTO,
    val initialCode: String? = null,
    val initialTitle: String = "",
    val initialSummary: String = "",
    val initialApproximations: List<String> = emptyList()
)

interface AppContainer {
    val appScope: CoroutineScope
    val json: Json
    val providerRegistry: ProviderRegistry
    val isEmberConfigured: StateFlow<Boolean>
    val usageTracker: MetaUsageTracker
    val presetRepository: PresetRepository
    val mediaFileStore: MediaFileStore
    val projectRepository: ProjectRepository
    val glbExportController: GlbExportController
    val generationJobCoordinator: GenerationJobCoordinator
    val agentBridge: WebViewSandboxBridge
    var pendingAgentRefs: Map<String, AgentLaunchData>
    fun stashAgentLaunch(sessionId: String, images: List<String>, styleLabel: String, userGoal: String? = null, styleId: com.threedphotos.app.core.model.ArtStyleId = com.threedphotos.app.core.model.ArtStyleId.LOW_POLY, captureMode: com.threedphotos.app.core.model.CaptureMode = com.threedphotos.app.core.model.CaptureMode.SNAP_PHOTO, initialCode: String? = null, initialTitle: String = "", initialSummary: String = "", initialApproximations: List<String> = emptyList())
    /** Non-destructive read; survives configuration changes while the Studio nav entry is live. */
    fun peekAgentLaunch(sessionId: String): AgentLaunchData?
    fun consumeAgentLaunch(sessionId: String): AgentLaunchData?
    fun createSettingsViewModel(): SettingsViewModel
    fun createPreviewComparisonViewModel(initialOutputs: List<GenerationOutput> = emptyList()): PreviewComparisonViewModel
    fun createPresetsViewModel(): PresetsViewModel
    fun createAssetLibraryViewModel(): AssetLibraryViewModel
    fun createSnapViewModel(): SnapViewModel
    fun createProVideoViewModel(): ProVideoViewModel
    fun createAgentViewModel(sessionId: String, referenceImagesBase64: List<String>, styleLabel: String = ""): AgentViewModel
    // Retained (configuration-change-safe) factories: return the same VM instance
    // until explicitly released (Agent Studio) so fold/rotate never wipes state.
    fun getOrCreateSettingsViewModel(): SettingsViewModel
    fun getOrCreatePresetsViewModel(): PresetsViewModel
    fun getOrCreateAssetLibraryViewModel(): AssetLibraryViewModel
    fun getOrCreateSnapViewModel(): SnapViewModel
    fun getOrCreateProVideoViewModel(): ProVideoViewModel
    fun getOrCreateAgentViewModel(sessionId: String, referenceImagesBase64: List<String>, styleLabel: String = ""): AgentViewModel
    fun releaseAgentViewModel(sessionId: String)
}
class DefaultAppContainer(private val context: Context) : AppContainer {
    override val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val aead by lazy { KeystoreAeadProvider(context.applicationContext) }
    private val secretStore by lazy { EncryptedSecretStore(context.applicationContext, aead) }
    override val usageTracker = MetaUsageTracker(DataStoreUsageStore(context.applicationContext))
    private val emberProvider by lazy { MetaEmberProvider(secretStore, usageTracker = usageTracker) }
    override val providerRegistry = ProviderRegistry(mapOf("muse-ember" to emberProvider))
    override val isEmberConfigured: StateFlow<Boolean> = secretStore.hasSecretFlow(com.threedphotos.app.provider.ember.MetaEmberConstants.SLOT).stateIn(appScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    override val mediaFileStore = MediaFileStore(context.applicationContext.filesDir)
    override val presetRepository = PresetRepository(context.applicationContext.filesDir)
    private val dbHelper = ProjectDatabaseHelper(context.applicationContext)
    private val sqliteIndex = SqliteProjectIndex(dbHelper)
    override val projectRepository = ProjectRepository(sqliteIndex, mediaFileStore)
    override val glbExportController = GlbExportController()
    override val generationJobCoordinator = GenerationJobCoordinator(emberProvider, mediaFileStore, projectRepository, appScope)
    override val agentBridge = WebViewSandboxBridge()
    override var pendingAgentRefs: Map<String, AgentLaunchData> = emptyMap()

    // Retained VM instances surviving configuration changes (fold/unfold, rotate).
    private val retainedSettings by lazy { createSettingsViewModel() }
    private val retainedPresets by lazy { createPresetsViewModel() }
    private val retainedAssets by lazy { createAssetLibraryViewModel() }
    private val retainedSnap by lazy { createSnapViewModel() }
    private val retainedPro by lazy { createProVideoViewModel() }
    private val retainedAgents: MutableMap<String, AgentViewModel> = mutableMapOf()

    override fun stashAgentLaunch(sessionId: String, images: List<String>, styleLabel: String, userGoal: String?, styleId: com.threedphotos.app.core.model.ArtStyleId, captureMode: com.threedphotos.app.core.model.CaptureMode, initialCode: String?, initialTitle: String, initialSummary: String, initialApproximations: List<String>) {
        pendingAgentRefs = pendingAgentRefs.toMutableMap().apply { put(sessionId, AgentLaunchData(images, styleLabel, userGoal, styleId, captureMode, initialCode, initialTitle, initialSummary, initialApproximations)) }
    }
    override fun peekAgentLaunch(sessionId: String): AgentLaunchData? = pendingAgentRefs[sessionId]
    override fun consumeAgentLaunch(sessionId: String): AgentLaunchData? {
        val data = pendingAgentRefs[sessionId] ?: return null
        pendingAgentRefs = pendingAgentRefs.toMutableMap().apply { remove(sessionId) }
        return data
    }
    override fun createSettingsViewModel() = SettingsViewModel(secretStore, providerRegistry, usageTracker)
    override fun createPreviewComparisonViewModel(initialOutputs: List<GenerationOutput>) = PreviewComparisonViewModel().apply { setOutputs(initialOutputs) }
    override fun createPresetsViewModel() = PresetsViewModel(presetRepository)
    override fun createAssetLibraryViewModel() = AssetLibraryViewModel(projectRepository)
    override fun createSnapViewModel() = SnapViewModel(emberProvider, context.applicationContext, ImagePrepHelper(context.applicationContext.filesDir), initialStyle = try { presetRepository.active().baseStyleId } catch (_: Exception) { com.threedphotos.app.core.model.ArtStyleId.LOW_POLY })
    override fun createProVideoViewModel() = ProVideoViewModel(emberProvider, context.applicationContext, VideoFrameExtractor())
    override fun createAgentViewModel(sessionId: String, referenceImagesBase64: List<String>, styleLabel: String): AgentViewModel {
        val freshBridge = WebViewSandboxBridge()
        val controller = AgentSessionController(
            provider = providerRegistry.providerFor("muse-ember") as AiProvider,
            bridge = freshBridge,
            projectRepository = projectRepository,
            mediaFileStore = mediaFileStore,
            usageTracker = usageTracker,
            scope = appScope
        )
        return AgentViewModel(controller, freshBridge)
    }
    override fun getOrCreateSettingsViewModel(): SettingsViewModel = retainedSettings
    override fun getOrCreatePresetsViewModel(): PresetsViewModel = retainedPresets
    override fun getOrCreateAssetLibraryViewModel(): AssetLibraryViewModel = retainedAssets
    override fun getOrCreateSnapViewModel(): SnapViewModel = retainedSnap
    override fun getOrCreateProVideoViewModel(): ProVideoViewModel = retainedPro
    override fun getOrCreateAgentViewModel(sessionId: String, referenceImagesBase64: List<String>, styleLabel: String): AgentViewModel {
        return retainedAgents.getOrPut(sessionId) { createAgentViewModel(sessionId, referenceImagesBase64, styleLabel) }
    }
    override fun releaseAgentViewModel(sessionId: String) {
        retainedAgents.remove(sessionId)
    }
}
