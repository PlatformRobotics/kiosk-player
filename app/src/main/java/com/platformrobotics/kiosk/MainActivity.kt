package com.platformrobotics.kiosk

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private val vm: KioskViewModel by viewModels()
    private lateinit var players: FeedPlayers
    private val photos = PhotoCache()
    private lateinit var audioFocus: AudioFocusController

    private var foreground by mutableStateOf(false)

    /** Player gain. Stays at 1 unless the device has a fixed system volume. */
    private var playerGain by mutableFloatStateOf(1f)

    private val handler = Handler(Looper.getMainLooper())
    private var cornerArmed = false
    private val cornerRunnable = Runnable {
        cornerArmed = false
        vm.openPin()
    }

    private var appliedOrientation: OrientationMode? = null
    private var appliedVolume = -1

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val granted = result[Manifest.permission.READ_EXTERNAL_STORAGE] == true
            if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                // The system will not show the dialog (again): send staff to the app's settings page.
                openAppDetails()
            }
            vm.rescan()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        volumeControlStream = AudioManager.STREAM_MUSIC

        players = FeedPlayers(this)
        audioFocus = AudioFocusController(this)

        val initial = vm.settings.value
        applyOrientation(initial.orientation)
        applyVolume(initial.volume)
        hideSystemBars()

        // First launch: send staff straight to the storage grant screen, once.
        if (!StorageAccess.has(this) && !initial.storagePrompted) {
            vm.update { it.copy(storagePrompted = true) }
            requestStorageAccess()
        }

        lifecycleScope.launch {
            vm.settings.collect { s ->
                applyOrientation(s.orientation)
                applyVolume(s.volume)
            }
        }

        // Housekeeping while visible: keep the system bars hidden and win back audio focus.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    hideSystemBars()
                    audioFocus.retryIfDue()
                    delay(3_000)
                }
            }
        }

        setContent {
            KioskApp(
                vm = vm,
                players = players,
                photos = photos,
                foreground = foreground,
                hasAudioFocus = audioFocus.hasFocus,
                playerGain = playerGain,
                actions = KioskActions(
                    requestStorageAccess = ::requestStorageAccess,
                    openAndroidSettings = ::openAndroidSettings,
                    exitApp = ::exitApp,
                ),
            )
        }
    }

    override fun onStart() {
        super.onStart()
        Log.i(TAG, "Foreground")
        foreground = true
        appliedVolume = -1
        applyVolume(vm.settings.value.volume)
        audioFocus.request()
        vm.rescan()
    }

    override fun onStop() {
        Log.i(TAG, "Background")
        foreground = false
        disarmCorner()
        players.release()
        photos.clear()
        audioFocus.abandon()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        players.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // --- Input -------------------------------------------------------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                vm.onTouchDown()
                disarmCorner()
                if (vm.screen.value == Screen.FEED && inCorner(ev.x, ev.y)) {
                    cornerArmed = true
                    handler.postDelayed(cornerRunnable, CORNER_HOLD_MS)
                }
            }
            MotionEvent.ACTION_MOVE -> if (cornerArmed && !inCorner(ev.x, ev.y)) disarmCorner()
            MotionEvent.ACTION_POINTER_DOWN -> disarmCorner()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vm.onTouchUp()
                disarmCorner()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** The hidden staff hot spot: a 150 dp square in the top-right of the window as currently rotated. */
    private fun inCorner(x: Float, y: Float): Boolean {
        val size = CORNER_DP * resources.displayMetrics.density
        val width = window.decorView.width
        return width > 0 && x >= width - size && y <= size
    }

    private fun disarmCorner() {
        if (cornerArmed) {
            cornerArmed = false
            handler.removeCallbacks(cornerRunnable)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        return when (event.keyCode) {
            // Volume comes only from the setting.
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE -> true
            else -> super.dispatchKeyEvent(event)
        }
    }

    // --- Kiosk window ------------------------------------------------------

    private fun hideSystemBars() {
        try {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } catch (e: Exception) {
            Log.w(TAG, "Could not hide system bars", e)
        }
    }

    private fun applyOrientation(mode: OrientationMode) {
        if (appliedOrientation == mode) return
        appliedOrientation = mode
        requestedOrientation = when (mode) {
            OrientationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            OrientationMode.REVERSE_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            OrientationMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            OrientationMode.SYSTEM -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun applyVolume(percent: Int) {
        if (appliedVolume == percent) return
        appliedVolume = percent
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var streamWorks = false
        try {
            if (!am.isVolumeFixed) {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                var index = (max * percent / 100f).roundToInt()
                if (percent > 0 && index == 0) index = 1
                am.setStreamVolume(AudioManager.STREAM_MUSIC, index.coerceIn(0, max), 0)
                streamWorks = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not set stream volume", e)
        }
        // Fixed-volume devices: scale the player's own output instead.
        playerGain = if (streamWorks) 1f else percent / 100f
    }

    // --- Staff actions -----------------------------------------------------

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            val candidates = listOf(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            )
            for (intent in candidates) {
                try {
                    startActivity(intent)
                    return
                } catch (e: Exception) {
                    Log.w(TAG, "Grant screen not available: ${intent.action}")
                }
            }
            // Stripped firmware without the All Files Access screen: on
            // Android 11 and 12 the plain read permission is enough to see
            // video files in shared storage.
            if (Build.VERSION.SDK_INT < 33) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
            } else {
                openAppDetails()
            }
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                )
            )
        }
    }

    private fun openAppDetails() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            Log.w(TAG, "App details screen not available", e)
        }
    }

    private fun openAndroidSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "Android settings not available", e)
        }
    }

    private fun exitApp() {
        players.release()
        finishAndRemoveTask()
    }

    companion object {
        private const val TAG = "Kiosk"
        private const val CORNER_DP = 150f
        private const val CORNER_HOLD_MS = 5_000L
    }
}
