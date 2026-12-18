package com.projectmediapro.app.playback

import android.app.ActivityManager
import android.content.Context

/** Coarse physical-RAM tier used to scale threads, caches, and working dimensions automatically. */
enum class DeviceRamTier {
    /** 4 GB and below (or Android low-RAM flag): conservative safety floor to prevent OOM kills. */
    LOW,
    /** 6–8 GB devices: balanced throughput and multi-decoder headroom. */
    MID,
    /** 12 GB+ flagships: full multi-threaded AI, higher preview/export buffers, and max working res. */
    HIGH,
}

/**
 * Adaptive memory and compute budget derived from device RAM and Android's low-RAM flag.
 * Keeps 4 GB phones crash-free as the safe floor while automatically scaling up for 6–8 GB
 * and 12+ GB devices instead of hard-capping everyone to 4 GB limits.
 */
data class DeviceMemoryBudget(
    val isConstrainedRam: Boolean,
    val maxPipPlayers: Int,
    val videoBufferMinMs: Int,
    val videoBufferMaxMs: Int,
    val ramTier: DeviceRamTier = if (isConstrainedRam) DeviceRamTier.LOW else DeviceRamTier.MID,
    val aiIntraOpThreads: Int = when (ramTier) {
        DeviceRamTier.LOW -> LOW_AI_THREADS
        DeviceRamTier.MID -> MID_AI_THREADS
        DeviceRamTier.HIGH -> HIGH_AI_THREADS
    },
    val maxWorkingDimension: Int = when (ramTier) {
        DeviceRamTier.LOW -> LOW_MAX_WORKING_DIMENSION
        DeviceRamTier.MID -> MID_MAX_WORKING_DIMENSION
        DeviceRamTier.HIGH -> HIGH_MAX_WORKING_DIMENSION
    },
    val compositorMaxLongEdge: Int = when (ramTier) {
        DeviceRamTier.LOW -> LOW_COMPOSITOR_MAX_LONG_EDGE
        DeviceRamTier.MID -> MID_COMPOSITOR_MAX_LONG_EDGE
        DeviceRamTier.HIGH -> HIGH_COMPOSITOR_MAX_LONG_EDGE
    },
) {
    companion object {
        // Android reports 4 GB physical RAM devices around 3.6–4.0 GB totalMem.
        const val CONSTRAINED_RAM_THRESHOLD_BYTES: Long = 4_500_000_000L
        // Android reports 12 GB physical RAM devices around 10.5–12.0 GB totalMem.
        const val HIGH_RAM_THRESHOLD_BYTES: Long = 9_500_000_000L

        const val CONSTRAINED_MAX_PIP_PLAYERS: Int = 1
        const val STANDARD_MAX_PIP_PLAYERS: Int = 2
        const val HIGH_MAX_PIP_PLAYERS: Int = 4

        const val CONSTRAINED_VIDEO_BUFFER_MIN_MS: Int = 1_500
        const val CONSTRAINED_VIDEO_BUFFER_MAX_MS: Int = 8_000

        const val STANDARD_VIDEO_BUFFER_MIN_MS: Int = 2_500
        const val STANDARD_VIDEO_BUFFER_MAX_MS: Int = 15_000

        const val HIGH_VIDEO_BUFFER_MIN_MS: Int = 3_000
        const val HIGH_VIDEO_BUFFER_MAX_MS: Int = 22_000

        const val LOW_AI_THREADS: Int = 1
        const val MID_AI_THREADS: Int = 2
        const val HIGH_AI_THREADS: Int = 4

        const val LOW_MAX_WORKING_DIMENSION: Int = 1280
        const val MID_MAX_WORKING_DIMENSION: Int = 1920
        const val HIGH_MAX_WORKING_DIMENSION: Int = 2560

        const val LOW_COMPOSITOR_MAX_LONG_EDGE: Int = 1440
        const val MID_COMPOSITOR_MAX_LONG_EDGE: Int = 1920
        const val HIGH_COMPOSITOR_MAX_LONG_EDGE: Int = 2160

        fun from(isLowRamDevice: Boolean, totalRamBytes: Long): DeviceMemoryBudget {
            val constrained = isLowRamDevice ||
                (totalRamBytes in 1L..CONSTRAINED_RAM_THRESHOLD_BYTES)
            if (constrained) {
                return DeviceMemoryBudget(
                    isConstrainedRam = true,
                    maxPipPlayers = CONSTRAINED_MAX_PIP_PLAYERS,
                    videoBufferMinMs = CONSTRAINED_VIDEO_BUFFER_MIN_MS,
                    videoBufferMaxMs = CONSTRAINED_VIDEO_BUFFER_MAX_MS,
                    ramTier = DeviceRamTier.LOW,
                )
            }
            val isHigh = totalRamBytes > HIGH_RAM_THRESHOLD_BYTES
            return if (isHigh) {
                DeviceMemoryBudget(
                    isConstrainedRam = false,
                    maxPipPlayers = HIGH_MAX_PIP_PLAYERS,
                    videoBufferMinMs = HIGH_VIDEO_BUFFER_MIN_MS,
                    videoBufferMaxMs = HIGH_VIDEO_BUFFER_MAX_MS,
                    ramTier = DeviceRamTier.HIGH,
                )
            } else {
                DeviceMemoryBudget(
                    isConstrainedRam = false,
                    maxPipPlayers = STANDARD_MAX_PIP_PLAYERS,
                    videoBufferMinMs = STANDARD_VIDEO_BUFFER_MIN_MS,
                    videoBufferMaxMs = STANDARD_VIDEO_BUFFER_MAX_MS,
                    ramTier = DeviceRamTier.MID,
                )
            }
        }

        fun resolve(context: Context): DeviceMemoryBudget {
            return runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am == null) {
                    from(isLowRamDevice = true, totalRamBytes = 0L)
                } else {
                    val info = ActivityManager.MemoryInfo()
                    am.getMemoryInfo(info)
                    from(isLowRamDevice = am.isLowRamDevice, totalRamBytes = info.totalMem)
                }
            }.getOrElse {
                from(isLowRamDevice = true, totalRamBytes = 0L)
            }
        }
    }
}
