package com.platformrobotics.kiosk

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One audio focus request for the whole app. Playback pauses while another
 * app holds focus and resumes when focus comes back. If focus is lost and
 * never handed back, the kiosk asks for it again after a short wait so the
 * feed cannot stay frozen all day.
 */
class AudioFocusController(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** False only while another app has taken focus away. */
    var hasFocus by mutableStateOf(true)
        private set

    private var wanted = false
    private var lostAt = 0L
    private var lossIsTransient = false

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> hasFocus = true
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                lossIsTransient = false
                lostAt = SystemClock.elapsedRealtime()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                lossIsTransient = true
                lostAt = SystemClock.elapsedRealtime()
            }
            // Ducking is left to the system.
        }
    }

    private val request: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
        )
        .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper()))
        .build()

    fun request() {
        wanted = true
        try {
            val result = audioManager.requestAudioFocus(request)
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) Log.w(TAG, "Audio focus not granted ($result)")
        } catch (e: Exception) {
            Log.w(TAG, "Audio focus request failed", e)
        }
        // Play regardless of the result; only an explicit loss pauses the feed.
        hasFocus = true
    }

    fun abandon() {
        wanted = false
        try {
            audioManager.abandonAudioFocusRequest(request)
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Called every few seconds while the app is in the foreground. */
    fun retryIfDue() {
        if (!wanted || hasFocus) return
        val waited = SystemClock.elapsedRealtime() - lostAt
        if (waited > (if (lossIsTransient) 30_000L else 8_000L)) request()
    }

    companion object {
        private const val TAG = "KioskAudio"
    }
}
