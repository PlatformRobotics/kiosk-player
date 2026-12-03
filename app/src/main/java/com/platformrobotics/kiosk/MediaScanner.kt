package com.platformrobotics.kiosk

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.util.Log
import java.io.File
import java.util.Locale

/** "2.mp4" sorts before "10.mp4"; letters compare case-insensitively. */
object NaturalOrder : Comparator<String> {
    private fun isDigit(c: Char) = c in '0'..'9'

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (isDigit(ca) && isDigit(cb)) {
                val si = i
                while (i < a.length && isDigit(a[i])) i++
                val sj = j
                while (j < b.length && isDigit(b[j])) j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }
}

data class ScanResult(
    val folder: String,
    val readable: Boolean,
    val files: List<File>,
)

data class StorageRoot(val label: String, val dir: File)

object MediaScanner {
    private const val TAG = "KioskScan"
    private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "webm", "mkv")
    private val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif")

    private fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun isVideo(f: File): Boolean =
        !f.name.startsWith(".") && extensionOf(f.name) in VIDEO_EXTENSIONS && f.isFile

    fun isPhoto(f: File): Boolean =
        !f.name.startsWith(".") && extensionOf(f.name) in PHOTO_EXTENSIONS && f.isFile

    fun isMedia(f: File): Boolean = isVideo(f) || isPhoto(f)

    /** For a file already accepted by [scan]: is it shown as a still photo? */
    fun isPhotoPath(path: String): Boolean = extensionOf(path.substringAfterLast('/')) in PHOTO_EXTENSIONS

    /** Lists the video and photo files directly inside [folder], in natural filename order. */
    fun scan(folder: String): ScanResult {
        val dir = File(folder)
        try {
            if (folder == DEFAULT_MEDIA_FOLDER && !dir.exists()) {
                if (!dir.mkdirs()) Log.w(TAG, "Could not create $folder")
            }
            val listed = dir.listFiles()
            if (listed == null) {
                Log.w(TAG, "Folder missing or unreadable: $folder")
                return ScanResult(folder, false, emptyList())
            }
            val files = listed.filter { isMedia(it) }
                .sortedWith { x, y -> NaturalOrder.compare(x.name, y.name) }
            return ScanResult(folder, true, files)
        } catch (e: Exception) {
            Log.w(TAG, "Scan failed for $folder", e)
            return ScanResult(folder, false, emptyList())
        }
    }

    fun countMedia(dir: File): Int = try {
        dir.listFiles()?.count { isMedia(it) } ?: 0
    } catch (e: Exception) {
        0
    }

    /** Sub-folders only, hidden ones skipped. */
    fun subfolders(dir: File): List<File> = try {
        (dir.listFiles() ?: emptyArray())
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedWith { x, y -> NaturalOrder.compare(x.name, y.name) }
    } catch (e: Exception) {
        emptyList()
    }

    /** Shared internal storage plus any mounted SD card or USB drive. */
    fun volumes(context: Context): List<StorageRoot> {
        val out = LinkedHashMap<String, StorageRoot>()

        fun add(dir: File?, label: String?) {
            if (dir == null) return
            val key = try {
                dir.canonicalPath
            } catch (e: Exception) {
                dir.absolutePath
            }
            if (out.containsKey(key)) return
            if (!dir.isDirectory) return
            out[key] = StorageRoot(label ?: "Removable storage (${dir.name})", dir)
        }

        val primary = Environment.getExternalStorageDirectory()
        add(primary, "Internal storage")

        try {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            for (v in sm.storageVolumes) {
                val state = v.state
                if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
                if (Build.VERSION.SDK_INT >= 30) {
                    val label = if (v.isPrimary) "Internal storage" else v.getDescription(context)
                    add(v.directory, label)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "StorageManager query failed", e)
        }

        try {
            for (d in context.getExternalFilesDirs(null)) {
                if (d == null) continue
                val p = d.absolutePath
                val cut = p.indexOf("/Android/data/")
                if (cut > 0) add(File(p.substring(0, cut)), null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getExternalFilesDirs failed", e)
        }

        // Some signage firmware mounts USB drives without reporting them.
        try {
            File("/storage").listFiles()?.forEach { d ->
                if (d.isDirectory && d.name != "emulated" && d.name != "self" && d.canRead()) add(d, null)
            }
        } catch (e: Exception) {
            // ignore
        }

        return out.values.toList()
    }
}

object StorageAccess {
    fun has(context: Context): Boolean {
        val read = context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager() || (Build.VERSION.SDK_INT < 33 && read)
        } else {
            read
        }
    }
}
