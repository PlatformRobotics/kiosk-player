package com.platformrobotics.kiosk

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.roundToInt

/** One of the two players. The UI observes which page it is bound to. */
class PlayerSlot(val index: Int) {
    var player by mutableStateOf<ExoPlayer?>(null)
    var pageId by mutableStateOf<Long?>(null)
    var videoSize by mutableStateOf(IntSize.Zero)
    var firstFrame by mutableStateOf(false)

    var path: String? = null
    var retries = 0
    var troubleSince = 0L
    var texture: WeakReference<TextureView>? = null
}

/** A pager page and the file it shows. The id is unique per playlist generation and page. */
data class Target(val id: Long, val path: String)

/**
 * Owns the two ExoPlayer instances: one for the page being watched and one
 * prepared, paused on its first frame, for the page the guest is most likely
 * to reach next. Players are never kept for any other page.
 *
 * Main thread only.
 */
class FeedPlayers(context: Context) {

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())

    val slots = listOf(PlayerSlot(0), PlayerSlot(1))

    /** Small, low-resolution first frames of recently shown videos, by file path. */
    val posters = mutableStateMapOf<String, ImageBitmap>()
    private val posterOrder = ArrayDeque<String>()

    var onEnded: (Long) -> Unit = {}
    var onBadFile: (path: String, reason: String) -> Unit = { _, _ -> }

    private var currentId: Long? = null
    private var wantPlay = false
    private var loop = true
    private var volume = 1f

    private var resumePath: String? = null
    private var resumePos = 0L

    private var watchdogRunning = false
    private var endedSince = 0L

    fun slotFor(pageId: Long): PlayerSlot? = slots.firstOrNull { it.pageId == pageId }

    /**
     * Binds the players to the current page and the spare (neighbour) page.
     * A player already bound to a wanted page is left alone. [cur] is null
     * when the current page is a photo: nothing plays, and only the spare
     * video (if any) is kept ready.
     */
    fun assign(cur: Target?, spare: Target?) {
        startWatchdog()
        if (cur == null) {
            val keep = if (spare == null) {
                null
            } else {
                slots.firstOrNull { it.pageId == spare.id }
                    ?: (slots.firstOrNull { it.pageId == null } ?: slots[0]).also { load(it, spare, isCurrent = false) }
            }
            for (s in slots) if (s !== keep) unload(s)
            currentId = null
            apply()
            return
        }
        val prevId = currentId

        var curSlot = slots.firstOrNull { it.pageId == cur.id }
        if (curSlot == null && prevId != null && (prevId ushr 32) != (cur.id ushr 32)) {
            // The playlist was rebuilt but the same file is still current:
            // keep its player running and just re-label it.
            val keep = slots.firstOrNull { it.pageId == prevId && it.path == cur.path && it.player != null }
            if (keep != null) {
                keep.pageId = cur.id
                curSlot = keep
            }
        }
        if (curSlot == null) {
            val free = slots.firstOrNull { spare == null || it.pageId != spare.id } ?: slots[0]
            load(free, cur, isCurrent = true)
            curSlot = free
        }

        val other = slots[1 - curSlot.index]
        if (spare == null) {
            unload(other)
        } else if (other.pageId != spare.id) {
            load(other, spare, isCurrent = false)
        }

        currentId = cur.id
        apply()
    }

    fun setPlayState(wantPlay: Boolean, loop: Boolean, volume: Float) {
        this.wantPlay = wantPlay
        this.loop = loop
        this.volume = volume.coerceIn(0f, 1f)
        apply()
    }

    fun restartCurrent() {
        val p = currentSlot()?.player ?: return
        p.seekTo(0)
        if (wantPlay) p.play()
    }

    /** Releases both players. Remembers where the current video was so it can pick up again. */
    fun release() {
        handler.removeCallbacks(watchdog)
        watchdogRunning = false
        currentSlot()?.let { s ->
            val p = s.player
            if (p != null && s.path != null) {
                resumePath = s.path
                resumePos = try {
                    p.currentPosition
                } catch (e: Exception) {
                    0L
                }
            }
        }
        for (s in slots) unload(s)
        currentId = null
    }

    // ----------------------------------------------------------------------

    private fun currentSlot(): PlayerSlot? {
        val id = currentId ?: return null
        return slots.firstOrNull { it.pageId == id }
    }

    private fun apply() {
        for (s in slots) {
            val p = s.player ?: continue
            if (s.pageId != null && s.pageId == currentId) {
                p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                p.volume = volume
                if (wantPlay) {
                    if (loop && p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                    p.play()
                } else {
                    p.pause()
                }
            } else {
                p.pause()
                p.repeatMode = Player.REPEAT_MODE_OFF
            }
        }
    }

    private fun createPlayer(slot: PlayerSlot): ExoPlayer {
        val renderers = DefaultRenderersFactory(appContext)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)
        // Local files need very little buffering; small buffers keep two
        // players comfortable on a 2 GB device.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_500, 10_000, 500, 1_000)
            .build()
        val p = ExoPlayer.Builder(appContext, renderers)
            .setLoadControl(loadControl)
            .build()
        // Audio focus is handled once for the whole app, not per player.
        p.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            false,
        )
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (slot.player !== p) return
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val w = (videoSize.width * videoSize.pixelWidthHeightRatio).roundToInt()
                    slot.videoSize = IntSize(max(1, w), videoSize.height)
                }
            }

            override fun onRenderedFirstFrame() {
                if (slot.player !== p) return
                slot.firstFrame = true
                capturePoster(slot)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (slot.player !== p) return
                val id = slot.pageId
                if (playbackState == Player.STATE_ENDED && id != null && id == currentId) onEnded(id)
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (slot.player !== p) return
                if (!tracks.isEmpty && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                    fail(slot, p, "no playable video track")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                fail(slot, p, error.errorCodeName)
            }
        })
        slot.player = p
        return p
    }

    private fun destroyPlayer(slot: PlayerSlot) {
        val p = slot.player ?: return
        slot.player = null
        slot.texture = null
        try {
            p.release()
        } catch (e: Exception) {
            Log.w(TAG, "Player release failed", e)
        }
    }

    private fun unload(slot: PlayerSlot) {
        destroyPlayer(slot)
        slot.pageId = null
        slot.path = null
        slot.firstFrame = false
        slot.videoSize = IntSize.Zero
        slot.retries = 0
        slot.troubleSince = 0L
    }

    private fun load(slot: PlayerSlot, target: Target, isCurrent: Boolean, isRetry: Boolean = false) {
        slot.pageId = target.id
        slot.path = target.path
        slot.firstFrame = false
        slot.videoSize = IntSize.Zero
        slot.troubleSince = 0L
        if (!isRetry) slot.retries = 0
        try {
            val p = slot.player ?: createPlayer(slot)
            p.stop()
            p.clearVideoSurface()
            p.playWhenReady = false
            p.repeatMode = Player.REPEAT_MODE_OFF
            p.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(target.path))))
            if (isCurrent && resumePath == target.path && resumePos > 0L) {
                p.seekTo(resumePos)
            }
            if (isCurrent) {
                resumePath = null
                resumePos = 0L
            }
            p.prepare()
        } catch (e: Exception) {
            Log.w(TAG, "Could not start ${target.path}", e)
            fail(slot, slot.player, "setup failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Any playback problem: throw the player away and build a fresh one. One
     * retry per file; after that the file is reported as unplayable.
     */
    private fun fail(slot: PlayerSlot, player: ExoPlayer?, reason: String) {
        handler.post {
            if (slot.player !== player) return@post
            val path = slot.path ?: return@post
            val id = slot.pageId ?: return@post
            val wasCurrent = id == currentId
            Log.w(TAG, "Playback problem ($reason) on $path, retries so far: ${slot.retries}")
            destroyPlayer(slot)
            if (slot.retries < 1) {
                slot.retries++
                load(slot, Target(id, path), isCurrent = wasCurrent, isRetry = true)
                apply()
            } else {
                unload(slot)
                onBadFile(path, reason)
            }
        }
    }

    private fun capturePoster(slot: PlayerSlot) {
        val path = slot.path ?: return
        if (posters.containsKey(path)) return
        handler.postDelayed({
            if (slot.path != path || posters.containsKey(path)) return@postDelayed
            val tv = slot.texture?.get() ?: return@postDelayed
            if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return@postDelayed
            try {
                val scale = 640f / max(tv.width, tv.height)
                val w = max(1, (tv.width * scale).roundToInt())
                val h = max(1, (tv.height * scale).roundToInt())
                val bmp = tv.getBitmap(w, h) ?: return@postDelayed
                posters[path] = bmp.asImageBitmap()
                posterOrder.addLast(path)
                while (posterOrder.size > MAX_POSTERS) posters.remove(posterOrder.removeFirst())
            } catch (t: Throwable) {
                Log.w(TAG, "Poster capture failed", t)
            }
        }, 150)
    }

    // --- Watchdog: catches stalls that never raise an error -----------------

    private fun startWatchdog() {
        if (watchdogRunning) return
        watchdogRunning = true
        handler.postDelayed(watchdog, WATCHDOG_PERIOD_MS)
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!watchdogRunning) return
            val now = SystemClock.elapsedRealtime()
            for (s in slots) {
                val p = s.player
                if (p == null || s.pageId == null) {
                    s.troubleSince = 0L
                    continue
                }
                val isCurrent = s.pageId == currentId
                val state = p.playbackState
                val healthy = if (isCurrent && wantPlay) {
                    p.isPlaying || state == Player.STATE_ENDED
                } else {
                    state == Player.STATE_READY || state == Player.STATE_ENDED
                }
                if (healthy) {
                    s.troubleSince = 0L
                } else if (s.troubleSince == 0L) {
                    s.troubleSince = now
                } else if (now - s.troubleSince > STALL_MS) {
                    s.troubleSince = 0L
                    fail(s, p, "stalled")
                }
            }

            // Attract mode: a finished video that was never advanced gets another nudge.
            val cur = currentSlot()
            val cp = cur?.player
            val id = cur?.pageId
            if (cp != null && id != null && wantPlay && !loop && cp.playbackState == Player.STATE_ENDED) {
                if (endedSince == 0L) {
                    endedSince = now
                } else if (now - endedSince > 4_000) {
                    endedSince = 0L
                    onEnded(id)
                }
            } else {
                endedSince = 0L
            }

            handler.postDelayed(this, WATCHDOG_PERIOD_MS)
        }
    }

    companion object {
        private const val TAG = "KioskPlayers"
        private const val MAX_POSTERS = 8
        private const val WATCHDOG_PERIOD_MS = 2_000L
        private const val STALL_MS = 10_000L
    }
}
