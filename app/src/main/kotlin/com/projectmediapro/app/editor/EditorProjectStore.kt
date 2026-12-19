package com.projectmediapro.app.editor


import com.projectmediapro.core.model.Project
import com.projectmediapro.core.model.UndoRedoManager
import com.projectmediapro.core.model.audioClips
import com.projectmediapro.core.model.overlayClips
import com.projectmediapro.core.model.textClips
import com.projectmediapro.core.model.videoClips
import com.projectmediapro.feature.captions.CaptionDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext


/** Result of a shared project transition so callers can distinguish no-op from failure. */
enum class EditorEditOutcome { APPLIED, NO_CHANGE, FAILED }


/** Paired project + caption snapshot tracked on the unified undo/redo stack. */
private data class EditorHistorySnapshot(
    val project: Project,
    val captionDocument: CaptionDocument?,
)


/**
 * Single source of truth for structural editor state. Every persisted mutation runs under
 * [changeMutex] and re-reads the latest state inside the lock, so no edit is ever applied
 * against a snapshot captured before a suspension point. All disk work (persistence save,
 * media health indexing, caption load/save) runs on [ioDispatcher] — never on Main.
 *
 * Undo/redo history is confined to the mutex and tracks both [Project] and [CaptionDocument].
 * Export preferences are intentionally not undoable: [stepHistory] re-applies the current
 * preferences onto any restored state.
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
    private var history = UndoRedoManager(
        EditorHistorySnapshot(
            project = Project(id = "", title = ""),
            captionDocument = null,
        ),
    )


    val loadedOrNull: EditorUiState.Loaded?
        get() = _uiState.value as? EditorUiState.Loaded


    /** Serializes multi-step flows (import, export pre-flight) against persisted edits. */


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
            val savedCaptions = try {
                withContext(ioDispatcher) { captions.load(projectId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ignored: Exception) {
                null
            }
            history = UndoRedoManager(
                EditorHistorySnapshot(
                    project = project,
                    captionDocument = savedCaptions,
                ),
            )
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
            val rollbackIndex = try {
                withContext(ioDispatcher) { media.index(previousProject) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                EditorMediaIndex(
                    clipFilePaths = latest.clipFilePaths,
                    overlayFilePaths = latest.overlayFilePaths,
                    missingClipIds = List(latest.missingMediaCount) { "" },
                )
            }
            _uiState.update { state -> (state as? EditorUiState.Loaded ?: latest).rolledBack(previousProject, rollbackIndex) }
            return@withLock EditorEditOutcome.FAILED
        }
        withContext(NonCancellable) {
            val remappedCaptions = latest.captionDocument?.let { doc ->
                remapCaptionDocumentForTimelineChange(previousProject, targetProject, doc)
            }
            val finalCaptions = remappedCaptions ?: latest.captionDocument
            when {
                resetHistoryOnSave -> history.reset(EditorHistorySnapshot(targetProject, finalCaptions))
                undoable -> history.pushState(EditorHistorySnapshot(targetProject, finalCaptions))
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
                    resolvedCaptions = finalCaptions,
                )
            }
        }
        EditorEditOutcome.APPLIED
    }


    /**
     * Persists a caption document change (generation, import, edit, or clear) under
     * [changeMutex] and records it on the unified undo/redo stack so caption edits undo
     * and redo seamlessly alongside timeline edits.
     */
    suspend fun commitCaptions(
        targetCaptions: CaptionDocument?,
        undoable: Boolean = true,
        allowBusy: Boolean = false,
        shouldCommit: () -> Boolean = { true },
        extraUpdate: (EditorUiState.Loaded) -> EditorUiState.Loaded = { it },
    ): EditorEditOutcome = transformCaptions(
        undoable = undoable,
        allowBusy = allowBusy,
        shouldCommit = shouldCommit,
        extraUpdate = extraUpdate,
        prepareTarget = { _, _ -> targetCaptions },
    )


    /**
     * Evaluates [prepareTarget] against the latest [Project] and [CaptionDocument] inside
     * [changeMutex], preventing stale-snapshot overwrites between concurrent caption jobs
     * (e.g. transcription finishing while a style edit is queued).
     */
    suspend fun transformCaptions(
        undoable: Boolean = true,
        allowBusy: Boolean = false,
        shouldCommit: () -> Boolean = { true },
        extraUpdate: (EditorUiState.Loaded) -> EditorUiState.Loaded = { it },
        prepareTarget: (Project, CaptionDocument?) -> CaptionDocument?,
    ): EditorEditOutcome = changeMutex.withLock {
        val latest = loadedOrNull ?: return@withLock EditorEditOutcome.FAILED
        if (!shouldCommit()) return@withLock EditorEditOutcome.NO_CHANGE
        if (!allowBusy && latest.isBusy) return@withLock EditorEditOutcome.FAILED
        val targetCaptions = prepareTarget(latest.project, latest.captionDocument)
        if (targetCaptions == latest.captionDocument) {
            _uiState.update { state -> (state as? EditorUiState.Loaded)?.let(extraUpdate) ?: state }
            return@withLock EditorEditOutcome.NO_CHANGE
        }
        try {
            withContext(ioDispatcher) {
                if (targetCaptions != null) {
                    captions.save(targetCaptions)
                } else {
                    captions.delete(latest.project.id)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ignored: Exception) {
            _uiState.update { state ->
                (state as? EditorUiState.Loaded)?.copy(error = EditorError.CAPTIONS_FAILED) ?: state
            }
            return@withLock EditorEditOutcome.FAILED
        }
        withContext(NonCancellable) {
            if (undoable) {
                history.pushState(EditorHistorySnapshot(latest.project, targetCaptions))
            }
            _uiState.update { state ->
                val base = state as? EditorUiState.Loaded ?: latest
                extraUpdate(base).copy(
                    captionDocument = targetCaptions,
                    canUndo = history.canUndo,
                    canRedo = history.canRedo,
                    error = null,
                )
            }
        }
        EditorEditOutcome.APPLIED
    }


    /**
     * Undo ([forward] = false) or redo ([forward] = true) across both timeline and caption
     * history. Export preferences are carried over onto the restored project, and any save
     * failure rolls back the history stack (and project disk state if needed) so memory
     * never diverges from disk.
     */
    suspend fun stepHistory(forward: Boolean): EditorEditOutcome = changeMutex.withLock {
        val latest = loadedOrNull ?: return@withLock EditorEditOutcome.FAILED
        if (latest.isBusy) return@withLock EditorEditOutcome.FAILED
        val previousProject = latest.project
        val previousCaptions = latest.captionDocument
        val stepped = (if (forward) history.redo() else history.undo())
            ?: return@withLock EditorEditOutcome.NO_CHANGE
        val targetProject = stepped.project.copy(
            exportQuality = previousProject.exportQuality,
            exportFrameRate = previousProject.exportFrameRate,
            exportBitrate = previousProject.exportBitrate,
            exportCodec = previousProject.exportCodec,
        )
        val targetCaptions = stepped.captionDocument
        val projectChanged = targetProject != previousProject
        val captionsChanged = targetCaptions != previousCaptions

        var projectSaved = false
        var captionsSaved = false
        try {
            if (projectChanged) {
                withContext(ioDispatcher) {
                    persistence.save(targetProject)
                    projectSaved = true
                }
            }
            if (captionsChanged) {
                withContext(ioDispatcher) {
                    if (targetCaptions != null) {
                        captions.save(targetCaptions)
                    } else {
                        captions.delete(previousProject.id)
                    }
                    captionsSaved = true
                }
            }
        } catch (cancelled: CancellationException) {
            if (forward) history.undo() else history.redo()
            if (projectSaved || captionsSaved) {
                withContext(NonCancellable) {
                    if (projectSaved) {
                        runCatching { withContext(ioDispatcher) { persistence.save(previousProject) } }
                    }
                    if (captionsSaved) {
                        runCatching {
                            withContext(ioDispatcher) {
                                if (previousCaptions != null) {
                                    captions.save(previousCaptions)
                                } else {
                                    captions.delete(previousProject.id)
                                }
                            }
                        }
                    }
                }
            }
            throw cancelled
        } catch (ignored: Exception) {
            if (forward) history.undo() else history.redo()
            if (projectSaved) {
                withContext(NonCancellable) {
                    runCatching { withContext(ioDispatcher) { persistence.save(previousProject) } }
                }
            }
            val fallbackIndex = EditorMediaIndex(
                clipFilePaths = latest.clipFilePaths,
                overlayFilePaths = latest.overlayFilePaths,
                missingClipIds = List(latest.missingMediaCount) { "" },
            )
            val rollbackIndex = if (projectChanged) {
                try {
                    withContext(ioDispatcher) { media.index(previousProject) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    fallbackIndex
                }
            } else {
                fallbackIndex
            }
            _uiState.update { state ->
                (state as? EditorUiState.Loaded ?: latest).rolledBack(previousProject, rollbackIndex)
            }
            return@withLock EditorEditOutcome.FAILED
        }

        withContext(NonCancellable) {
            val index = if (projectChanged) {
                runCatching { withContext(ioDispatcher) { media.index(targetProject) } }
                    .getOrElse {
                        EditorMediaIndex(
                            clipFilePaths = latest.clipFilePaths,
                            overlayFilePaths = latest.overlayFilePaths,
                            missingClipIds = List(latest.missingMediaCount) { "" },
                        )
                    }
            } else {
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
                    preferredSelectedId = base.selectedClipId,
                    keepActiveDialog = false,
                    index = index,
                    resolvedCaptions = targetCaptions,
                )
            }
        }
        EditorEditOutcome.APPLIED
    }


    /** Recomputes the health-checked media index off the main thread (missing-media cleanup). */
    suspend fun mediaIndexFor(project: Project): EditorMediaIndex =
        withContext(ioDispatcher) { media.index(project) }


    private fun EditorUiState.Loaded.synced(
        previousProject: Project,
        targetProject: Project,
        preferredSelectedId: String?,
        keepActiveDialog: Boolean,
        index: EditorMediaIndex,
        resolvedCaptions: CaptionDocument?,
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
        importProgressPercent = null,
        captionDocument = resolvedCaptions,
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
        importProgressPercent = null,
        error = EditorError.SAVE_FAILED,
    )
}
