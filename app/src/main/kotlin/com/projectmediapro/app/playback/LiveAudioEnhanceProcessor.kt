package com.projectmediapro.app.playback


import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.projectmediapro.app.playback.dsp.AudioDspChain
import com.projectmediapro.app.playback.dsp.AudioDspConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs


/**
 * Lock-free live DSP for one player: an immutable [AudioDspConfig] snapshot is published from
 * the main thread via @Volatile and consumed on ExoPlayer's audio render thread. The chain is
 * rebuilt ONLY on structural changes (rate/channels/EQ/gate/sweep window); gain-like edits
 * (volume, boost, fades, duck) refresh in place with zero pipeline teardown.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class LiveAudioEnhanceProcessor(
    private val clipTimelineStartMs: Long = 0L,
    private val duckGainAtTimelineMs: ((Long) -> Float)? = null,
) : BaseAudioProcessor() {


    @Volatile
    private var targetConfig: AudioDspConfig = AudioDspConfig()


    @Volatile
    private var anchorClipPositionMs: Long = 0L


    private val anchorVersion = AtomicLong(0L)


    @Volatile
    private var playbackSpeed: Float = 1f


    private var chain: AudioDspChain? = null
    private var framesProcessed: Long = 0L
    private var lastSyncedAnchorMs: Long = Long.MIN_VALUE
    private var lastSyncedAnchorVersion: Long = 0L


    fun update(config: AudioDspConfig) {
        targetConfig = config
    }


    fun updatePositionMs(clipPositionMs: Long) {
        anchorClipPositionMs = clipPositionMs.coerceAtLeast(0L)
        anchorVersion.incrementAndGet()
    }


    fun updateSpeed(speed: Float) {
        playbackSpeed = if (speed.isFinite() && speed > 0.05f) speed.coerceIn(0.1f, 8f) else 1f
    }


    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        chain?.release()
        chain = null
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT ||
            inputAudioFormat.sampleRate <= 0 ||
            inputAudioFormat.channelCount <= 0
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        framesProcessed = 0L
        lastSyncedAnchorMs = Long.MIN_VALUE
        lastSyncedAnchorVersion = 0L
        return inputAudioFormat
    }


    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return
        inputBuffer.order(ByteOrder.nativeOrder())
        val baseConfig = targetConfig
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        val bytesPerFrame = channels * 2
        val frameCount = remaining / bytesPerFrame
        val speed = playbackSpeed.toDouble().coerceIn(0.1, 8.0)
        val currentVersion = anchorVersion.get()
        if (currentVersion != lastSyncedAnchorVersion) {
            val anchorMs = anchorClipPositionMs
            val estimatedMs = ((framesProcessed * 1_000.0) / (rate.toDouble() * speed)).toLong()
            val anchorJumped = lastSyncedAnchorMs == Long.MIN_VALUE ||
                anchorMs < lastSyncedAnchorMs - SEEK_BACKWARD_TOLERANCE_MS ||
                abs(anchorMs - estimatedMs) > SEEK_RESYNC_THRESHOLD_MS
            if (anchorJumped) {
                framesProcessed = ((anchorMs.toDouble() * rate.toDouble() * speed) / 1_000.0).toLong().coerceAtLeast(0L)
                lastSyncedAnchorMs = anchorMs
            } else if (anchorMs > lastSyncedAnchorMs) {
                lastSyncedAnchorMs = anchorMs
            }
            lastSyncedAnchorVersion = currentVersion
        }
        val framesPerTimelineMs = (rate.toDouble() * speed) / 1_000.0
        val config = if (duckGainAtTimelineMs != null && baseConfig.autoDuckEnabled) {
            val bufStartMs = (framesProcessed.toDouble() / framesPerTimelineMs).toLong()
            val duck = duckGainAtTimelineMs.invoke(clipTimelineStartMs + bufStartMs).coerceIn(0f, 1f)
            baseConfig.copy(duckTargetGain = duck)
        } else {
            baseConfig
        }
        if (config.isPassthrough) {
            chain?.release()
            chain = null
            if (frameCount > 0) framesProcessed += frameCount
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }
        if (frameCount <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val existing = chain
        val activeChain = if (existing != null && existing.matches(rate, channels, config)) {
            existing.also { it.updateGains(config) }
        } else {
            existing?.release()
            AudioDspChain(rate, channels, config).also { chain = it }
        }
        val out = replaceOutputBuffer(frameCount * bytesPerFrame).order(ByteOrder.nativeOrder())
        activeChain.processBuffer(inputBuffer, out, frameCount, framesProcessed, framesPerTimelineMs)
        framesProcessed += frameCount
        if (inputBuffer.hasRemaining()) inputBuffer.position(inputBuffer.limit())
        out.flip()
    }


    override fun onFlush() {
        chain?.reset()
        framesProcessed = 0L
        lastSyncedAnchorMs = Long.MIN_VALUE
        lastSyncedAnchorVersion = 0L
    }


    override fun onReset() {
        chain?.release()
        chain = null
        framesProcessed = 0L
        lastSyncedAnchorMs = Long.MIN_VALUE
        lastSyncedAnchorVersion = 0L
    }


    private companion object {
        const val SEEK_RESYNC_THRESHOLD_MS: Long = 500L
        const val SEEK_BACKWARD_TOLERANCE_MS: Long = 80L
    }
}


/**
 * Media3 1.4.1 [DefaultRenderersFactory.buildAudioSink] takes exactly 3 parameters
 * (no enableOffload). This shared factory injects the given processors into DefaultAudioSink.
 */
@androidx.annotation.OptIn(UnstableApi::class)
fun buildLiveAudioRenderersFactory(
    context: Context,
    vararg processors: AudioProcessor,
): DefaultRenderersFactory = object : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(processors)
        .build()
}
