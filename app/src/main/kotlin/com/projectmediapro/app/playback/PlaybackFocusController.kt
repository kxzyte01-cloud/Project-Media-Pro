package com.projectmediapro.app.playback


import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper


/**
 * Single coordinated AudioFocus owner for the whole engine (main video, all lanes, audition,
 * PiPs run with handleAudioFocus=false so players never fight each other for focus).
 */
class PlaybackFocusController(context: Context) {


    fun interface Callback {
        fun onFocusChange(change: FocusChange)
    }


    enum class FocusChange { GAIN, LOSS, LOSS_TRANSIENT, DUCK, UNDUCK }


    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var callback: Callback? = null
    private var request: AudioFocusRequest? = null
    private var held = false


    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        val mapped = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                held = true
                FocusChange.GAIN
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                held = false
                FocusChange.LOSS
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                held = false
                FocusChange.LOSS_TRANSIENT
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> FocusChange.DUCK
            else -> return@OnAudioFocusChangeListener
        }
        callback?.onFocusChange(mapped)
    }


    fun setCallback(callback: Callback?) {
        this.callback = callback
    }


    fun request(): Boolean {
        if (held) return true
        request?.let { audioManager.abandonAudioFocusRequest(it) }
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener(listener, handler)
            .setWillPauseWhenDucked(false)
            .build()
        request = req
        val result = audioManager.requestAudioFocus(req)
        held = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return held
    }


    fun abandon() {
        val req = request ?: return
        audioManager.abandonAudioFocusRequest(req)
        request = null
        held = false
    }
}
