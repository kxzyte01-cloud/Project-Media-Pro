package com.projectmediapro.core.model

/** A main-track clip's extent on the sequential (back-to-back) timeline. */
data class MainTrackWindow(
    val clip: Clip,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = endMs - startMs
}

/**
 * Timing rule for preview layers that must line up with the playback engine's master clock:
 * main-track clips play back to back in list order (`startTimeMs` is not consulted), and the
 * last clip stays active from its end onwards because its final frame stays on screen.
 */
object MainTrackTimeline {
    fun windows(clips: List<Clip>): List<MainTrackWindow> {
        var cursorMs = 0L
        return clips.mapNotNull { clip ->
            val startMs = cursorMs
            cursorMs = TimelineSanitizer.saturatingAdd(startMs, TimelineSanitizer.effectiveDurationMs(clip))
            if (cursorMs > startMs) MainTrackWindow(clip, startMs, cursorMs) else null
        }
    }

    fun activeAt(windows: List<MainTrackWindow>, playheadMs: Long): MainTrackWindow? =
        windows.firstOrNull { playheadMs < it.endMs } ?: windows.lastOrNull()
}
