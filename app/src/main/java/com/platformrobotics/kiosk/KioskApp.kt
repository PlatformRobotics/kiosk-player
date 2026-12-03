package com.platformrobotics.kiosk

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

class KioskActions(
    val requestStorageAccess: () -> Unit,
    val openAndroidSettings: () -> Unit,
    val exitApp: () -> Unit,
)

@Composable
fun KioskApp(
    vm: KioskViewModel,
    players: FeedPlayers,
    photos: PhotoCache,
    foreground: Boolean,
    hasAudioFocus: Boolean,
    playerGain: Float,
    actions: KioskActions,
) {
    val settings by vm.settings.collectAsState()
    val screen by vm.screen.collectAsState()
    val library by vm.library.collectAsState()
    val touch by vm.touch.collectAsState()

    // Pause and attract state live here so they survive the feed being
    // recreated when the playlist is rebuilt.
    val session = remember { FeedSession() }
    val feedActive = foreground && screen == Screen.FEED

    // Attract mode starts after the idle timeout; any touch restarts the clock.
    LaunchedEffect(touch.lastTouch, touch.touching, settings.idleTimeout, feedActive) {
        if (session.attract) Log.i("KioskFeed", "Attract mode off")
        session.attract = false
        if (feedActive && !touch.touching && settings.idleTimeout > 0) {
            delay(settings.idleTimeout * 1000L)
            Log.i("KioskFeed", "Attract mode on after ${settings.idleTimeout} s idle")
            // A video a guest paused and walked away from resumes.
            session.userPaused = false
            session.attract = true
        }
    }

    // The feed always resumes playing when staff come back from the PIN pad or settings.
    LaunchedEffect(feedActive) {
        if (feedActive) session.userPaused = false
    }

    // Photos are decoded again after staff have been in settings, in case
    // files were replaced.
    LaunchedEffect(screen) {
        if (screen == Screen.SETTINGS) photos.clear()
    }

    // Back does nothing in the feed; on the PIN pad it returns to the feed.
    // The settings screen installs its own handler on top of this one.
    BackHandler(enabled = true) {
        if (screen == Screen.PIN) vm.cancelPin()
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val playlist = library.playlist
            if (playlist != null && playlist.size > 0) {
                // A rebuilt playlist gets a completely fresh feed. Nothing may
                // follow the key block inside this branch.
                key(playlist.generation) {
                    FeedScreen(
                        playlist = playlist,
                        settings = settings,
                        players = players,
                        photos = photos,
                        session = session,
                        active = feedActive,
                        foreground = foreground,
                        hasAudioFocus = hasAudioFocus,
                        playerGain = playerGain,
                        onCurrentVideo = vm::onCurrentVideo,
                        onBadFile = vm::onBadFile,
                    )
                }
            } else if (library.scanned) {
                LaunchedEffect(Unit) { players.release() }
            }

            // Staff screens are laid out as if the short side of the window were
            // 720 dp, so text and buttons are the same comfortable physical size
            // whatever pixel density the panel's firmware reports.
            val shortSidePx = minOf(constraints.maxWidth, constraints.maxHeight)
            val staffDensity = Density(density = (shortSidePx / 720f).coerceIn(0.5f, 6f), fontScale = 1f)
            CompositionLocalProvider(LocalDensity provides staffDensity) {
                if (library.scanned && (playlist == null || playlist.size == 0)) {
                    EmptyState(library = library, onGrant = actions.requestStorageAccess)
                }
                when (screen) {
                    Screen.PIN -> PinPad(
                        title = "Enter staff PIN",
                        timeoutSeconds = 15,
                        onSubmit = vm::submitPin,
                        onCancel = vm::cancelPin,
                    )
                    Screen.SETTINGS -> SettingsScreen(
                        vm = vm,
                        settings = settings,
                        library = library,
                        actions = actions,
                    )
                    Screen.FEED -> Unit
                }
            }
        }
    }
}

@Composable
fun EmptyState(library: LibraryState, onGrant: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color.Black).padding(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 760.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                "No videos or photos found",
                color = Color.White,
                fontSize = 40.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                library.folder,
                color = Color(0xFFB8BDC7),
                fontSize = 22.sp,
                textAlign = TextAlign.Center,
            )
            val detail = when {
                !library.hasPermission -> "The app does not have storage access yet."
                !library.folderReadable -> "This folder is missing or cannot be read."
                library.unplayable > 0 -> "${library.unplayable} file(s) in this folder could not be played."
                else -> null
            }
            if (detail != null) {
                Text(detail, color = Color(0xFFB8BDC7), fontSize = 20.sp, textAlign = TextAlign.Center)
            }
            if (!library.hasPermission) {
                Button(onClick = onGrant, modifier = Modifier.height(72.dp)) {
                    Text("Grant storage access", fontSize = 22.sp)
                }
            }
            Text(
                "Staff: press and hold the top-right corner of the screen for 5 seconds to open settings.",
                color = Color(0xFF8A909C),
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
