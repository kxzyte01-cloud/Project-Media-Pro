package com.projectmediapro.core.model

import java.util.Locale

fun Project.videoClips(): List<Clip> = tracks.firstOrNull { it.type == TrackType.VIDEO }?.clips.orEmpty()
fun Project.audioClips(): List<Clip> = tracks.filter { it.type == TrackType.AUDIO }.flatMap { it.clips }.sortedBy { it.startTimeMs }
fun Project.overlayClips(): List<Clip> = tracks.filter { it.type == TrackType.OVERLAY }.flatMap { it.clips }.sortedBy { it.startTimeMs }
fun Project.textClips(): List<Clip> = tracks.filter { it.type == TrackType.TEXT }.flatMap { it.clips }.sortedBy { it.startTimeMs }
fun Project.tracksOf(type: TrackType): List<Track> = tracks.filter { it.type == type }
fun Project.totalClipCount(): Int = tracks.sumOf { it.clips.size }
fun Project.timelineDurationMs(): Long = TimelineSanitizer.latestClipEndMs(tracks)

fun Project.isMediaReferenced(mediaUri: String): Boolean {
    if (mediaUri.isBlank()) return false
    return tracks.any { track -> track.clips.any { it.mediaUri == mediaUri } }
}

fun Project.hasVideoContent(): Boolean = tracks.any { it.type == TrackType.VIDEO && it.clips.isNotEmpty() }

object TimeFormat {
    fun precise(ms: Long): String {
        if (ms <= 0L) return "0:00.0"
        val tenths = (ms % 1_000L) / 100L
        val totalSeconds = ms / 1_000L
        val seconds = totalSeconds % 60L
        val minutes = (totalSeconds / 60L) % 60L
        val hours = totalSeconds / 3_600L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d.%d", hours, minutes, seconds, tenths)
        } else {
            String.format(Locale.US, "%d:%02d.%d", minutes, seconds, tenths)
        }
    }

    fun standard(ms: Long): String {
        if (ms <= 0L) return "0:00"
        val totalSeconds = ms / 1_000L
        val seconds = totalSeconds % 60L
        val minutes = (totalSeconds / 60L) % 60L
        val hours = totalSeconds / 3_600L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}
