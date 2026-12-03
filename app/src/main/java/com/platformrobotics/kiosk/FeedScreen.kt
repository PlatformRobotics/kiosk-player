package com.platformrobotics.kiosk

import android.util.Log
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.math.abs

/** Feed state that must outlive a playlist rebuild (the feed itself is recreated on each one). */
@Stable
class FeedSession {
    /** Nobody has touched the screen for the idle timeout: the feed advances by itself. */
    var attract by mutableStateOf(false)

    /** A guest tapped to pause. */
    var userPaused by mutableStateOf(false)
}

private fun pageId(playlist: Playlist, page: Int): Long =
    (playlist.generation.toLong() shl 32) or page.toLong()

/** The player target for a page, or null if the page is a photo. */
private fun videoTarget(playlist: Playlist, page: Int): Target? {
    val path = playlist.fileAt(page).path
    return if (MediaScanner.isPhotoPath(path)) null else Target(pageId(playlist, page), path)
}

private suspend fun advance(pagerState: PagerState, playlist: Playlist) {
    val next = pagerState.currentPage + 1
    if (next < playlist.pageCount) {
        Log.i(TAG, "Attract: advancing to page $next")
        pagerState.animateScrollToPage(next, animationSpec = tween(durationMillis = 450))
    }
}

/**
 * The swipeable feed for one playlist. The caller wraps this in
 * key(playlist.generation), so a rebuilt playlist gets a completely fresh
 * feed; [session] carries pause and attract state across.
 */
@Composable
fun FeedScreen(
    playlist: Playlist,
    settings: KioskSettings,
    players: FeedPlayers,
    photos: PhotoCache,
    session: FeedSession,
    /** In the foreground with no PIN pad or settings on top. */
    active: Boolean,
    foreground: Boolean,
    hasAudioFocus: Boolean,
    playerGain: Float,
    onCurrentVideo: (String) -> Unit,
    onBadFile: (path: String, reason: String, fallbackPath: String?) -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = playlist.startPage) { playlist.pageCount }
    val scope = rememberCoroutineScope()

    var flashCount by remember { mutableIntStateOf(0) }
    var flashShowsPause by remember { mutableStateOf(true) }

    val attract = session.attract
    val currentPage = pagerState.currentPage
    // True while the page above (the previous video) is partly on screen.
    val towardPrev by remember { derivedStateOf { pagerState.currentPageOffsetFraction < -0.02f } }

    DisposableEffect(Unit) {
        Log.i(TAG, "Feed shown for playlist ${playlist.generation} (${playlist.size} videos)")
        onDispose { Log.i(TAG, "Feed removed for playlist ${playlist.generation}") }
    }

    // Keep one player on the current page and the other on whichever
    // neighbour is (or is about to be) on screen.
    LaunchedEffect(currentPage, towardPrev, foreground) {
        if (!foreground) return@LaunchedEffect
        val sparePage = (if (towardPrev) currentPage - 1 else currentPage + 1)
            .coerceIn(0, playlist.pageCount - 1)
        val curPath = playlist.fileAt(currentPage).path
        val spare = if (sparePage == currentPage) null else videoTarget(playlist, sparePage)
        Log.i(TAG, "Now on page $currentPage of playlist ${playlist.generation}: $curPath")
        players.assign(videoTarget(playlist, currentPage), spare)
        onCurrentVideo(curPath)
    }

    // Swiping to another video always starts it playing.
    var lastPage by remember { mutableIntStateOf(currentPage) }
    LaunchedEffect(currentPage) {
        if (currentPage != lastPage) {
            lastPage = currentPage
            session.userPaused = false
        }
    }

    val wantPlay = active && !session.userPaused && hasAudioFocus
    LaunchedEffect(wantPlay, attract, playerGain) {
        players.setPlayState(wantPlay = wantPlay, loop = !attract, volume = playerGain)
    }

    // Attract mode: cut long videos short when "Max seconds per video" is set.
    // A photo moves on after "Seconds per photo".
    LaunchedEffect(attract, pagerState.settledPage, settings.maxSeconds, settings.photoSeconds, active) {
        if (attract && active) {
            val isPhoto = MediaScanner.isPhotoPath(playlist.fileAt(pagerState.settledPage).path)
            val seconds = if (isPhoto) settings.photoSeconds else settings.maxSeconds
            if (seconds > 0) {
                delay(seconds * 1000L)
                scope.launch { advance(pagerState, playlist) }
            }
        }
    }

    val onBadFileNow by rememberUpdatedState(onBadFile)
    val reportBadFile: (String, String) -> Unit = { path, reason ->
        val page = pagerState.currentPage
        val currentPath = playlist.fileAt(page).path
        var fallback: String? = null
        if (currentPath == path) {
            // Continue with the next playable neighbour.
            val next = playlist.fileAt(page + 1).path
            if (next != path) fallback = next
        }
        onBadFileNow(path, reason, fallback)
    }
    DisposableEffect(players) {
        players.onEnded = { id ->
            val isCurrent = id == pageId(playlist, pagerState.currentPage)
            Log.i(TAG, "Video ended (current=$isCurrent, attract=${session.attract}, scrolling=${pagerState.isScrollInProgress})")
            if (isCurrent) {
                if (session.attract) {
                    if (!pagerState.isScrollInProgress) scope.launch { advance(pagerState, playlist) }
                } else {
                    players.restartCurrent()
                }
            }
        }
        players.onBadFile = reportBadFile
        onDispose { }
    }

    // The pager has a finite (very large) number of pages. If a marathon
    // session ever drifts far from the middle, jump back to the middle.
    LaunchedEffect(pagerState.settledPage) {
        if (abs(pagerState.settledPage - playlist.startPage) > playlist.pageCount / 4) {
            pagerState.scrollToPage(playlist.startPage)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            userScrollEnabled = active,
            key = { it },
        ) { page ->
            val path = playlist.fileAt(page).path
            if (MediaScanner.isPhotoPath(path)) {
                PhotoPage(
                    path = path,
                    photos = photos,
                    fill = settings.fill,
                    onFailed = { reportBadFile(path, "could not decode photo") },
                )
            } else {
                VideoPage(
                    pageId = pageId(playlist, page),
                    path = path,
                    players = players,
                    fill = settings.fill,
                    onTap = {
                        if (active && page == pagerState.currentPage) {
                            val nowPaused = !session.userPaused
                            session.userPaused = nowPaused
                            flashShowsPause = nowPaused
                            flashCount++
                        }
                    },
                )
            }
        }
        PlayPauseFlash(trigger = flashCount, showPause = flashShowsPause)
    }
}

private const val TAG = "KioskFeed"

@Composable
private fun VideoPage(
    pageId: Long,
    path: String,
    players: FeedPlayers,
    fill: Boolean,
    onTap: () -> Unit,
) {
    val onTapNow by rememberUpdatedState(onTap)
    val slot = players.slotFor(pageId)
    val poster = players.posters[path]

    // Sized from the real window bounds, whatever the rotation.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(Unit) { detectTapGestures(onTap = { onTapNow() }) },
        contentAlignment = Alignment.Center,
    ) {
        val boxW = maxWidth
        val boxH = maxHeight
        val player = slot?.player
        if (slot != null && player != null) {
            val vs = slot.videoSize
            var w: Dp = boxW
            var h: Dp = boxH
            if (vs.width > 0 && vs.height > 0 && boxW > 0.dp && boxH > 0.dp) {
                val videoAspect = vs.width.toFloat() / vs.height.toFloat()
                val boxAspect = boxW.value / boxH.value
                val matchHeight = if (fill) videoAspect > boxAspect else videoAspect < boxAspect
                if (matchHeight) {
                    h = boxH
                    w = boxH * videoAspect
                } else {
                    w = boxW
                    h = boxW / videoAspect
                }
            }
            key(slot.index, player) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { view ->
                            slot.texture = WeakReference(view)
                            player.setVideoTextureView(view)
                        }
                    },
                    modifier = Modifier.requiredSize(w, h),
                    onRelease = { view ->
                        player.clearVideoTextureView(view)
                    },
                )
            }
        }
        // Until the real first frame is on screen, cover the page with the
        // remembered first frame of this video (if it has been shown before).
        if (poster != null && (slot == null || !slot.firstFrame)) {
            Image(
                bitmap = poster,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
            )
        }
    }
}

/** A still photo, scaled like a video. It is decoded when its page comes near the screen. */
@Composable
private fun PhotoPage(
    path: String,
    photos: PhotoCache,
    fill: Boolean,
    onFailed: () -> Unit,
) {
    val onFailedNow by rememberUpdatedState(onFailed)
    val bitmap = photos.images[path]
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(Color.Black).clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        val windowW = constraints.maxWidth
        val windowH = constraints.maxHeight
        val missing = bitmap == null
        LaunchedEffect(path, missing) {
            if (missing && windowW > 0 && windowH > 0) {
                if (!photos.load(path, windowW, windowH)) onFailedNow()
            }
        }
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
            )
        }
    }
}

/** A pause (or play) symbol that appears on tap and fades out. */
@Composable
private fun PlayPauseFlash(trigger: Int, showPause: Boolean) {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        if (trigger > 0) {
            alpha.snapTo(1f)
            delay(500)
            alpha.animateTo(0f, tween(durationMillis = 350))
        }
    }
    if (alpha.value > 0f) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(160.dp).alpha(alpha.value)) {
                val s = size.minDimension
                drawCircle(Color(0x99000000), radius = s / 2f)
                if (showPause) {
                    val barW = s * 0.12f
                    val barH = s * 0.40f
                    val gap = s * 0.10f
                    val top = (s - barH) / 2f
                    drawRect(Color.White, topLeft = Offset(s / 2f - gap / 2f - barW, top), size = Size(barW, barH))
                    drawRect(Color.White, topLeft = Offset(s / 2f + gap / 2f, top), size = Size(barW, barH))
                } else {
                    val path = Path().apply {
                        moveTo(s * 0.40f, s * 0.30f)
                        lineTo(s * 0.72f, s * 0.50f)
                        lineTo(s * 0.40f, s * 0.70f)
                        close()
                    }
                    drawPath(path, Color.White)
                }
            }
        }
    }
}
