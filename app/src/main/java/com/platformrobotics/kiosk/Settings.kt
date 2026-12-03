package com.platformrobotics.kiosk

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

const val DEFAULT_MEDIA_FOLDER = "/sdcard/KioskVideos"
const val DEFAULT_PIN = "1234"

enum class OrientationMode(val label: String) {
    PORTRAIT("Portrait"),
    REVERSE_PORTRAIT("Reverse portrait"),
    LANDSCAPE("Landscape"),
    SYSTEM("Follow system"),
}

data class KioskSettings(
    val mediaFolder: String = DEFAULT_MEDIA_FOLDER,
    /** Seconds without a touch before attract mode starts. 0 disables attract mode. */
    val idleTimeout: Int = 30,
    /** Attract mode only. 0 means play each video to the end. */
    val maxSeconds: Int = 0,
    /** Attract mode only: how long a photo stays up. */
    val photoSeconds: Int = 8,
    val shuffle: Boolean = false,
    /** 0 to 100. */
    val volume: Int = 70,
    /** true = crop to cover the screen, false = letterbox. */
    val fill: Boolean = true,
    val orientation: OrientationMode = OrientationMode.PORTRAIT,
    val pin: String = DEFAULT_PIN,
    /** Whether staff were already sent to the storage grant screen once. */
    val storagePrompted: Boolean = false,
)

private val Context.kioskDataStore: DataStore<Preferences> by preferencesDataStore(name = "kiosk_settings")

class SettingsRepository(context: Context) {

    private val store = context.applicationContext.kioskDataStore

    private object Keys {
        val FOLDER = stringPreferencesKey("media_folder")
        val IDLE = intPreferencesKey("idle_timeout")
        val MAX_SECONDS = intPreferencesKey("max_seconds")
        val PHOTO_SECONDS = intPreferencesKey("photo_seconds")
        val SHUFFLE = booleanPreferencesKey("shuffle")
        val VOLUME = intPreferencesKey("volume")
        val FILL = booleanPreferencesKey("fill")
        val ORIENTATION = stringPreferencesKey("orientation")
        val PIN = stringPreferencesKey("pin")
        val STORAGE_PROMPTED = booleanPreferencesKey("storage_prompted")
    }

    val flow: Flow<KioskSettings> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { fromPrefs(it) }

    suspend fun update(transform: (KioskSettings) -> KioskSettings) {
        store.edit { prefs ->
            val s = transform(fromPrefs(prefs))
            prefs[Keys.FOLDER] = s.mediaFolder
            prefs[Keys.IDLE] = s.idleTimeout.coerceIn(0, 600)
            prefs[Keys.MAX_SECONDS] = s.maxSeconds.coerceIn(0, 600)
            prefs[Keys.PHOTO_SECONDS] = s.photoSeconds.coerceIn(1, 600)
            prefs[Keys.SHUFFLE] = s.shuffle
            prefs[Keys.VOLUME] = s.volume.coerceIn(0, 100)
            prefs[Keys.FILL] = s.fill
            prefs[Keys.ORIENTATION] = s.orientation.name
            prefs[Keys.PIN] = s.pin
            prefs[Keys.STORAGE_PROMPTED] = s.storagePrompted
        }
    }

    private fun fromPrefs(p: Preferences): KioskSettings {
        val d = KioskSettings()
        val pin = p[Keys.PIN]?.takeIf { it.length in 4..8 && it.all { c -> c in '0'..'9' } } ?: d.pin
        val orientation = p[Keys.ORIENTATION]
            ?.let { name -> OrientationMode.values().firstOrNull { it.name == name } }
            ?: d.orientation
        return KioskSettings(
            mediaFolder = p[Keys.FOLDER]?.takeIf { it.isNotBlank() } ?: d.mediaFolder,
            idleTimeout = (p[Keys.IDLE] ?: d.idleTimeout).coerceIn(0, 600),
            maxSeconds = (p[Keys.MAX_SECONDS] ?: d.maxSeconds).coerceIn(0, 600),
            photoSeconds = (p[Keys.PHOTO_SECONDS] ?: d.photoSeconds).coerceIn(1, 600),
            shuffle = p[Keys.SHUFFLE] ?: d.shuffle,
            volume = (p[Keys.VOLUME] ?: d.volume).coerceIn(0, 100),
            fill = p[Keys.FILL] ?: d.fill,
            orientation = orientation,
            pin = pin,
            storagePrompted = p[Keys.STORAGE_PROMPTED] ?: d.storagePrompted,
        )
    }
}
