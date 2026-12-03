package com.platformrobotics.kiosk

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class Screen { FEED, PIN, SETTINGS }

data class LibraryState(
    /** False until the first folder scan has finished. */
    val scanned: Boolean = false,
    val playlist: Playlist? = null,
    val folder: String = DEFAULT_MEDIA_FOLDER,
    val folderReadable: Boolean = false,
    val hasPermission: Boolean = false,
    /** Video files found in the folder, including ones that failed to play. */
    val videoCount: Int = 0,
    val photoCount: Int = 0,
    val unplayable: Int = 0,
)

data class TouchState(val lastTouch: Long = 0L, val touching: Boolean = false)

class KioskViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = SettingsRepository(app)

    // Settings are needed before the first frame (orientation, volume), so the
    // first read blocks briefly; after that the flow keeps the value current.
    val settings: StateFlow<KioskSettings> = repo.flow.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        runBlocking { repo.flow.first() },
    )

    val screen = MutableStateFlow(Screen.FEED)
    val library = MutableStateFlow(LibraryState())
    val touch = MutableStateFlow(TouchState())

    /** Serialises settings writes and folder scans so a scan always sees the latest settings. */
    private val mutex = Mutex()

    /** Files that failed to play: path to the size and date they had when they failed. */
    private val badFiles = HashMap<String, String>()
    private var generation = 0
    private var currentPath: String? = null

    fun update(transform: (KioskSettings) -> KioskSettings) {
        viewModelScope.launch { mutex.withLock { repo.update(transform) } }
    }

    /**
     * Rescans the media folder. A file that failed to play stays skipped until
     * it changes on disk, unless [retryFailed] is set ("Rescan now").
     */
    fun rescan(retryFailed: Boolean = false) {
        viewModelScope.launch {
            mutex.withLock {
                if (retryFailed) badFiles.clear()
                rebuild()
            }
        }
    }

    fun setMediaFolder(path: String) {
        viewModelScope.launch {
            mutex.withLock {
                repo.update { it.copy(mediaFolder = path) }
                rebuild()
            }
        }
    }

    /** Called by the feed when a file could not be played, even after a retry. */
    fun onBadFile(path: String, reason: String, fallbackPath: String?) {
        Log.w(TAG, "Skipping unplayable file ($reason): $path")
        viewModelScope.launch {
            mutex.withLock {
                badFiles[path] = withContext(Dispatchers.IO) { signature(File(path)) }
                if (currentPath == path) currentPath = fallbackPath
                rebuild()
            }
        }
    }

    fun onCurrentVideo(path: String) {
        currentPath = path
    }

    private suspend fun rebuild() {
        val s = repo.flow.first()
        val hasPermission = StorageAccess.has(getApplication<Application>())
        val result = withContext(Dispatchers.IO) { MediaScanner.scan(s.mediaFolder) }
        val playable = withContext(Dispatchers.IO) {
            result.files.filter { f ->
                val failedAs = badFiles[f.path]
                failedAs == null || failedAs != signature(f)
            }
        }
        val old = library.value.playlist
        val playlist = if (old != null && old.shuffle == s.shuffle && old.samePathsAs(playable)) {
            old
        } else {
            generation++
            Playlist(generation, playable, s.shuffle, System.nanoTime(), currentPath)
        }
        Log.i(TAG, "Scan of ${s.mediaFolder}: ${result.files.size} file(s), ${playable.size} playable, playlist ${playlist.generation}")
        library.value = LibraryState(
            scanned = true,
            playlist = playlist,
            folder = s.mediaFolder,
            folderReadable = result.readable,
            hasPermission = hasPermission,
            videoCount = result.files.count { !MediaScanner.isPhotoPath(it.path) },
            photoCount = result.files.count { MediaScanner.isPhotoPath(it.path) },
            unplayable = result.files.size - playable.size,
        )
    }

    private fun signature(f: File): String = "${f.length()}:${f.lastModified()}"

    // --- Screens -----------------------------------------------------------

    fun openPin() {
        if (screen.value == Screen.FEED) screen.value = Screen.PIN
    }

    fun submitPin(entered: String) {
        screen.value = if (entered == settings.value.pin) Screen.SETTINGS else Screen.FEED
        markTouch()
    }

    fun cancelPin() {
        if (screen.value == Screen.PIN) screen.value = Screen.FEED
        markTouch()
    }

    fun closeSettings() {
        screen.value = Screen.FEED
        markTouch()
        rescan()
    }

    // --- Idle tracking -----------------------------------------------------

    fun onTouchDown() {
        touch.value = TouchState(SystemClock.elapsedRealtime(), true)
    }

    fun onTouchUp() {
        touch.value = TouchState(SystemClock.elapsedRealtime(), false)
    }

    private fun markTouch() {
        touch.value = touch.value.copy(lastTouch = SystemClock.elapsedRealtime())
    }

    companion object {
        private const val TAG = "Kiosk"
    }
}
