package com.projectmediapro.app.playback

import android.app.ActivityManager
import android.content.Context

/**
 * Adaptive playback memory budget derived from device RAM and Android's low-RAM flag.
 * On 4 GB phones (e.g. realme C53, which reports ~3.6–4.0 GB usable RAM), tightens
 * Media3 video buffer ceilings and caps concurrent PiP decoders to prevent OOM kills.
 */
data class DeviceMemoryBudget(
    val isConstrainedRam: Boolean,
    val maxPipPlayers: Int,
    val videoBufferMinMs: Int,
    val videoBufferMaxMs: Int,
) {
    companion object {
        // Android reports 4 GB physical RAM devices around 3.6–4.0 GB totalMem.
        const val CONSTRAINED_RAM_THRESHOLD_BYTES: Long = 4_500_000_000L

        const val CONSTRAINED_MAX_PIP_PLAYERS: Int = 1
        const val STANDARD_MAX_PIP_PLAYERS: Int = 2

        const val CONSTRAINED_VIDEO_BUFFER_MIN_MS: Int = 1_500
        const val CONSTRAINED_VIDEO_BUFFER_MAX_MS: Int = 8_000

        const val STANDARD_VIDEO_BUFFER_MIN_MS: Int = 2_500
        const val STANDARD_VIDEO_BUFFER_MAX_MS: Int = 15_000

        fun from(isLowRamDevice: Boolean, totalRamBytes: Long): DeviceMemoryBudget {
            val constrained = isLowRamDevice ||
                (totalRamBytes in 1L..CONSTRAINED_RAM_THRESHOLD_BYTES)
            return if (constrained) {
                DeviceMemoryBudget(
                    isConstrainedRam = true,
                    maxPipPlayers = CONSTRAINED_MAX_PIP_PLAYERS,
                    videoBufferMinMs = CONSTRAINED_VIDEO_BUFFER_MIN_MS,
                    videoBufferMaxMs = CONSTRAINED_VIDEO_BUFFER_MAX_MS,
                )
            } else {
                DeviceMemoryBudget(
                    isConstrainedRam = false,
                    maxPipPlayers = STANDARD_MAX_PIP_PLAYERS,
                    videoBufferMinMs = STANDARD_VIDEO_BUFFER_MIN_MS,
                    videoBufferMaxMs = STANDARD_VIDEO_BUFFER_MAX_MS,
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
