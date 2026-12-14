package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.UndoRedoManager
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.core.model.videoClips
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext


/** Result of a shared project transition so callers can distinguish no-op from failure. */
enum class EditorEditOutcome { APPLIED, NO_CHANGE, FAILED }


/**
 * Single source of truth for structural editor state. Every persisted mutation runs under
 * [changeMutex] and re-reads the latest state inside the lock, so no edit is ever applied
 * against a snapshot captured before a suspension point. All disk work (persistence save,
 * media health indexing, caption load/save) runs on [ioDispatcher] — never on Main.
 *
 * Undo/redo history is confined to the mutex. Export preferences are intentionally not
 * undoable: [stepHistory] re-applies the current preferences onto any restored state.
 */
class EditorProjectStore(
    private val persistence: EditorProjectPersistence,
    private val media: EditorMediaIndexPort,
    private val captions: EditorCaptionStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _uiState = MutableStateFlow<EditorUiState>(EditorUiState.Loading)
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()


    private val changeMutex = Mutex()
    private var history = UndoRedoManager(Project(id = "", title = ""))


    val loadedOrNull: EditorUiState.Loaded?
        get() = _uiState.value as? EditorUiState.Loaded


    /** Serializes multi-step flows (import, export pre-flight) against persisted edits. */
    suspend fun <T> withProjectLock(block: suspend () -> T): T = changeMutex.withLock { block() }


    /** Non-persisted structural update (selection, dialog open, scan state, banners). */
    fun updateLoaded(transform: (EditorUiState.Loaded) -> EditorUiState.Loaded) {
        _uiState.update { state ->
            if (state is EditorUiState.Loaded) transform(state) else state
        }
    }


    /** Initial project load. Captions are best-effort; a failed caption read never blocks editing. */
    suspend fun load(projectId: String) {
        changeMutex.withLock {
            _uiState.value = EditorUiState.Loading
            val loadResult: Result<Project?> = try {
                Result.success(withContext(ioDispatcher) { persistence.load(projectId) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            if (loadResult.isFailure) {
                _uiState.value = EditorUiState.Error
                return@withLock
            }
            val project = loadResult.getOrNull()
            if (project == null) {
                _uiState.value = EditorUiState.NotFound
                return@withLock
            }
            history = UndoRedoManager(project)
            val savedCaptions = try {
                withContext(ioDispatcher) { captions.load(projectId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                null
            }
            val index = withContext(ioDispatcher) { media.index(project) }
            _uiState.value = EditorUiState.Loaded(
                project = project,
                overlayFilePaths = index.overlayFilePaths,
                clipFilePaths = index.clipFilePaths,
                selectedClipId = project.videoClips().firstOrNull()?.id
                    ?: project.audioClips().firstOrNull()?.id
                    ?: project.overlayClips().firstOrNull()?.id
                    ?: project.textClips().firstOrNull()?.id,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                captionDocument = savedCaptions,
                missingMediaCount = index.missingClipIds.size,
            )
        }
    }


    /**
     * Shared awaitable project transition.
     * - [undoable] pushes the committed state onto the undo stack (normal edits).
     * - [resetHistoryOnSave] clears history (structural media imports/removals/replaces).
     * - Neither flag is set for preference-only commits (export settings).
     * Caption timings are remapped atomically with the project commit; a failed remap
     * persistence is non-fatal and retried on the next caption edit.
     */
    suspend fun transition(
        preferredSelectedClipId: String? = null,
        keepActiveDialog: Boolean = false,
        undoable: Boolean = false,
        resetHistoryOnSave: Boolean = false,
        allowBusy: Boolean = false,
        onSaveFailure: () -> Unit = {},
        prepareTarget: (Project) -> Project?,
    ): EditorEditOutcome = changeMutex.withLock {
        val latest = loadedOrNull ?: return@withLock EditorEditOutcome.FAILED
        if (!allowBusy && latest.isBusy) return@withLock EditorEditOutcome.FAILED
        val previousProject = latest.project
        val targetProject = prepareTarget(previousProject)
        if (targetProject == null) {
            if (!keepActiveDialog && latest.activeDialog != null) {
                _uiState.update { state -> (state as? EditorUiState.Loaded)?.copy(activeDialog = null) ?: state }
            }
            return@withLock EditorEditOutcome.NO_CHANGE
        }
        try {
            withContext(ioDispatcher) { persistence.save(targetProject) }
        } catch (cancelled: CancellationException) {
            onSaveFailure()
            throw cancelled
        } catch (ignored: Exception) {
            onSaveFailure()
            val rollbackIndex = withContext(ioDispatcher) { media.index(previousProject) }
            _uiState.update { state -> (state as? EditorUiState.Loaded ?: latest).rolledBack(previousProject, rollbackIndex) }
            return@withLock EditorEditOutcome.FAILED
        }
        withContext(NonCancellable) {
            when {
                resetHistoryOnSave -> history.reset(targetProject)
                undoable -> history.pushState(targetProject)
            }
            val remappedCaptions = latest.captionDocument?.let { doc ->
                remapCaptionDocumentForTimelineChange(previousProject, targetProject, doc)
            }
            if (remappedCaptions != null) {
                runCatching { withContext(ioDispatcher) { captions.save(remappedCaptions) } }
            }
            val index = runCatching { withContext(ioDispatcher) { media.index(targetProject) } }
                .getOrElse {
                    EditorMediaIndex(
                        clipFilePaths = latest.clipFilePaths,
                        overlayFilePaths = latest.overlayFilePaths,
                        missingClipIds = List(latest.missingMediaCount) { "" },
                    )
                }
            _uiState.update { state ->
                val base = state as? EditorUiState.Loaded ?: latest
                base.synced(
                    previousProject = previousProject,
                    targetProject = targetProject,
                    preferredSelectedId = preferredSelectedClipId ?: base.selectedClipId,
                    keepActiveDialog = keepActiveDialog,
                    index = index,
                    remappedCaptions = remappedCaptions,
                )
            }
        }
        EditorEditOutcome.APPLIED
    }


    /**
     * Undo ([forward] = false) or redo ([forward] = true). Export preferences are carried
     * over onto the restored state, and a failed save rolls the history stack back so the
     * in-memory history never diverges from disk.
     */
    suspend fun stepHistory(forward: Boolean): EditorEditOutcome = transition(
        preferredSelectedClipId = null,
        onSaveFailure = {
            if (forward) history.undo() else history.redo()
        },
        prepareTarget = { previous ->
            val stepped = if (forward) history.redo() else history.undo()
            stepped?.copy(
                exportQuality = previous.exportQuality,
                exportFrameRate = previous.exportFrameRate,
                exportBitrate = previous.exportBitrate,
                opticalFlowEnabled = previous.opticalFlowEnabled,
            )
        },
    )


    /** Recomputes the health-checked media index off the main thread (missing-media cleanup). */
    suspend fun mediaIndexFor(project: Project): EditorMediaIndex =
        withContext(ioDispatcher) { media.index(project) }


    private fun EditorUiState.Loaded.synced(
        previousProject: Project,
        targetProject: Project,
        preferredSelectedId: String?,
        keepActiveDialog: Boolean,
        index: EditorMediaIndex,
        remappedCaptions: com.projectmediapro.feature.captions.CaptionDocument?,
    ): EditorUiState.Loaded = copy(
        project = targetProject,
        overlayFilePaths = index.overlayFilePaths,
        clipFilePaths = index.clipFilePaths,
        selectedClipId = resolveClipSelection(
            previousProject = previousProject,
            previousSelectedId = preferredSelectedId,
            updatedProject = targetProject,
        ),
        canUndo = history.canUndo,
        canRedo = history.canRedo,
        missingMediaCount = index.missingClipIds.size,
        activeDialog = if (keepActiveDialog) activeDialog else null,
        importingTrack = null,
        captionDocument = remappedCaptions ?: captionDocument,
        detectedBeatBpm = if (targetProject.beatMarkers != previousProject.beatMarkers) null else detectedBeatBpm,
        error = null,
    )


    private fun EditorUiState.Loaded.rolledBack(
        previousProject: Project,
        index: EditorMediaIndex,
    ): EditorUiState.Loaded = copy(
        project = previousProject,
        overlayFilePaths = index.overlayFilePaths,
        clipFilePaths = index.clipFilePaths,
        canUndo = history.canUndo,
        canRedo = history.canRedo,
        missingMediaCount = index.missingClipIds.size,
        activeDialog = null,
        importingTrack = null,
        error = EditorError.SAVE_FAILED,
    )
}
