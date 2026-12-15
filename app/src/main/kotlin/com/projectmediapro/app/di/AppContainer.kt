package com.projectmediapro.app.di


import android.content.ComponentCallbacks2
import android.content.Context
import com.projectmediapro.app.BuildConfig
import com.projectmediapro.app.data.export.AndroidExportSaver
import com.projectmediapro.app.data.export.AndroidFrameSnapshotSaver
import com.projectmediapro.app.data.export.ExportSaver
import com.projectmediapro.app.data.export.FrameSnapshotSaver
import com.projectmediapro.app.data.export.Media3VideoExporter
import com.projectmediapro.app.data.export.VideoExporter
import com.projectmediapro.app.data.export.usableBytesNear
import com.projectmediapro.app.data.media.AndroidAudioImporter
import com.projectmediapro.app.data.media.AndroidFreezeFrameExtractor
import com.projectmediapro.app.data.media.AndroidOverlayImporter
import com.projectmediapro.app.data.media.AndroidVideoAudioExtractor
import com.projectmediapro.app.data.media.AndroidVideoImporter
import com.projectmediapro.app.data.media.AudioImporter
import com.projectmediapro.app.data.media.CustomFontStorage
import com.projectmediapro.app.data.media.FreezeFrameExtractor
import com.projectmediapro.app.data.media.OverlayImporter
import com.projectmediapro.app.data.media.ProjectMediaStorage
import com.projectmediapro.app.data.media.VideoAudioExtractor
import com.projectmediapro.app.data.media.VideoImporter
import com.projectmediapro.app.data.media.VoiceoverRecorder
import com.projectmediapro.app.data.project.ProjectCaptionBridge
import com.projectmediapro.app.data.project.FileProjectRepository
import com.projectmediapro.app.data.project.PortableProjectBackupCodec
import com.projectmediapro.app.data.project.ProjectRepository
import com.projectmediapro.app.data.template.FileTemplateRepository
import com.projectmediapro.app.data.template.ProjectTemplateSaver
import com.projectmediapro.app.data.template.TemplateProjectCreator
import com.projectmediapro.app.data.template.TemplateRepository
import com.projectmediapro.app.export.AndroidExportForegroundController
import com.projectmediapro.app.export.ExportForegroundController
import com.projectmediapro.app.settings.AppStorageInspector
import com.projectmediapro.app.settings.DataStoreThemePreferencesStore
import com.projectmediapro.app.settings.PrivacyPolicyDataSource
import com.projectmediapro.app.settings.RawResourcePrivacyPolicyDataSource
import com.projectmediapro.app.settings.ThemePreferencesStore
import com.projectmediapro.feature.captions.CaptionDocument
import com.projectmediapro.feature.captions.CaptionRepository
import com.projectmediapro.feature.captions.FileCaptionRepository
import com.projectmediapro.feature.captions.MediaCodecPcmAudioExtractor
import com.projectmediapro.feature.captions.MediaCodecStereoPcmAudioExtractor
import com.projectmediapro.feature.captions.OfflineHeuristicTranscriptionEngine
import com.projectmediapro.feature.captions.PcmAudioExtractor
import com.projectmediapro.feature.captions.TranscriptionEngine
import com.projectmediapro.feature.captions.LyricsIsolationAndAlignEngine
import com.projectmediapro.feature.captions.OnnxModelManager
import com.projectmediapro.feature.captions.WhisperModelManager
import com.projectmediapro.feature.captions.WhisperTranscriptionEngine
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.Json


/**
 * Manual dependency wiring for the whole app. The constructor performs ZERO disk I/O
 * (only [File] handle creation); all filesystem work happens lazily inside repositories
 * and engines on their own IO dispatchers, so app startup never janks the main thread.
 */
class AppContainer(appContext: Context) {


    private val context: Context = appContext.applicationContext


    val themePreferencesStore: ThemePreferencesStore = DataStoreThemePreferencesStore(context)
    val privacyPolicyDataSource: PrivacyPolicyDataSource = RawResourcePrivacyPolicyDataSource(context)


    val mediaStorage: ProjectMediaStorage = ProjectMediaStorage(
        rootDirectory = File(context.filesDir, "media"),
    )
    val fontsDirectory: File = File(context.filesDir, "fonts")
    val customFontStorage: CustomFontStorage by lazy { CustomFontStorage(fontsDirectory = fontsDirectory) }


    val videoImporter: VideoImporter = AndroidVideoImporter(context = context, storage = mediaStorage)
    val audioImporter: AudioImporter = AndroidAudioImporter(context = context, storage = mediaStorage)
    val overlayImporter: OverlayImporter = AndroidOverlayImporter(context = context, storage = mediaStorage)


    val captionRepository: CaptionRepository = FileCaptionRepository(
        directory = File(context.filesDir, "captions"),
    )


    private val captionBackupJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }


    /**
     * Binds the Part 2B [ProjectCaptionBridge] contract to the rebuilt caption repository
     * so `.pmp.zip` backup/restore carries caption JSON without the data layer owning
     * caption rendering logic.
     */
    val captionBackupBridge: ProjectCaptionBridge = object : ProjectCaptionBridge {
        override suspend fun loadCaptionJson(projectId: String): String? =
            captionRepository.loadCaptions(projectId)?.let { document ->
                captionBackupJson.encodeToString(CaptionDocument.serializer(), document)
            }


        override suspend fun saveCaptionJson(projectId: String, json: String) {
            val decoded = captionBackupJson.decodeFromString(CaptionDocument.serializer(), json)
            captionRepository.saveCaptions(decoded.copy(projectId = projectId))
        }


        override suspend fun deleteCaptions(projectId: String) {
            captionRepository.deleteCaptions(projectId)
        }

        override suspend fun copyCaptions(sourceProjectId: String, targetProjectId: String) {
            captionRepository.loadCaptions(sourceProjectId)?.let { document ->
                captionRepository.saveCaptions(document.copy(projectId = targetProjectId))
            }
        }
    }


    val projectRepository: ProjectRepository = FileProjectRepository(
        directory = File(context.filesDir, "projects"),
        mediaStorage = mediaStorage,
        onProjectDeleted = { projectId -> captionRepository.deleteCaptions(projectId) },
        onProjectDuplicated = { sourceProjectId, targetProjectId ->
            captionBackupBridge.copyCaptions(sourceProjectId, targetProjectId)
        },
    )


    val portableProjectBackupCodec: PortableProjectBackupCodec by lazy {
        PortableProjectBackupCodec(
            projectRepository = projectRepository,
            mediaStorage = mediaStorage,
            fontsDirectory = fontsDirectory,
            captionBridge = captionBackupBridge,
        )
    }


    val templateMediaStorage: ProjectMediaStorage = ProjectMediaStorage(
        rootDirectory = File(context.filesDir, "template_media"),
    )
    val templateVideoImporter: VideoImporter = AndroidVideoImporter(context = context, storage = templateMediaStorage)
    val templateAudioImporter: AudioImporter = AndroidAudioImporter(context = context, storage = templateMediaStorage)
    val templateOverlayImporter: OverlayImporter = AndroidOverlayImporter(context = context, storage = templateMediaStorage)


    val templateRepository: TemplateRepository = FileTemplateRepository(
        directory = File(context.filesDir, "templates"),
        mediaStorage = templateMediaStorage,
    )


    val templateProjectCreator: TemplateProjectCreator = TemplateProjectCreator(
        projectRepository = projectRepository,
        projectMediaStorage = mediaStorage,
        templateMediaStorage = templateMediaStorage,
        videoImporter = videoImporter,
        audioImporter = audioImporter,
        overlayImporter = overlayImporter,
        captionRepository = captionRepository,
    )


    val projectTemplateSaver: ProjectTemplateSaver = ProjectTemplateSaver(
        templateRepository = templateRepository,
        projectMediaStorage = mediaStorage,
        templateMediaStorage = templateMediaStorage,
    )


    val videoExporter: VideoExporter = Media3VideoExporter(context = context)
    val freezeFrameExtractor: FreezeFrameExtractor = AndroidFreezeFrameExtractor()
    val videoAudioExtractor: VideoAudioExtractor = AndroidVideoAudioExtractor()
    val exportSaver: ExportSaver = AndroidExportSaver(context = context)
    val exportForegroundController: ExportForegroundController = AndroidExportForegroundController(context = context)
    val frameSnapshotSaver: FrameSnapshotSaver = AndroidFrameSnapshotSaver(context = context)
    val exportTempDirectory: File = File(context.cacheDir, "exports")
    val cacheSpaceProvider: () -> Long = { usableBytesNear(exportTempDirectory) }


    val pcmSpoolDirectory: File = File(context.cacheDir, "pcm_spool")
    val pcmAudioExtractor: PcmAudioExtractor = MediaCodecPcmAudioExtractor(spoolDirectory = pcmSpoolDirectory)
    val modelsDirectory: File = File(context.filesDir, "whisper_models")
    val whisperModelManager: WhisperModelManager = WhisperModelManager(modelsDirectory = modelsDirectory)
    val onnxModelsDirectory: File = File(context.filesDir, "onnx_models")
    val onnxModelManager: OnnxModelManager = OnnxModelManager(modelsDirectory = onnxModelsDirectory)
    val lyricsIsolationAndAlignEngine: LyricsIsolationAndAlignEngine = LyricsIsolationAndAlignEngine(
        stereoExtractor = MediaCodecStereoPcmAudioExtractor(spoolDirectory = pcmSpoolDirectory),
        monoExtractor = pcmAudioExtractor,
    )
    val transcriptionEngine: TranscriptionEngine = WhisperTranscriptionEngine(
        modelManager = whisperModelManager,
        fallbackEngine = OfflineHeuristicTranscriptionEngine(),
    )


    val storageInspector: AppStorageInspector = AppStorageInspector(
        projectsMediaDirs = listOf(
            File(context.filesDir, "projects"),
            File(context.filesDir, "media"),
            File(context.filesDir, "captions"),
            File(context.filesDir, "templates"),
            File(context.filesDir, "template_media"),
            fontsDirectory,
        ),
        whisperModelsDir = modelsDirectory,
        exportCacheDir = exportTempDirectory,
        extraModelDirs = listOf(onnxModelsDirectory),
    )


    val appVersionName: String = BuildConfig.VERSION_NAME


    fun newVoiceoverRecorder(projectId: String): VoiceoverRecorder =
        VoiceoverRecorder(context = context, storage = mediaStorage, projectId = projectId)


    private val cacheTrimmers = CopyOnWriteArrayList<() -> Unit>()


    /**
     * Playback/thumbnail/overlay caches rebuilt in Chunks 3-4 register here so
     * [onTrimMemory] can release them under memory pressure without the app entry
     * point depending on editor internals.
     */
    fun registerCacheTrimmer(trimmer: () -> Unit): () -> Unit {
        cacheTrimmers.add(trimmer)
        return { cacheTrimmers.remove(trimmer) }
    }


    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            cacheTrimmers.forEach { trimmer -> runCatching { trimmer() } }
        }
    }
}
