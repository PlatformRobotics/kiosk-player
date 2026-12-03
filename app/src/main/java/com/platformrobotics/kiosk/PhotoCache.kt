package com.platformrobotics.kiosk

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Decoded photos for the pages on or next to the screen. Photos are decoded
 * off the main thread, scaled down to roughly the window size, and only a
 * handful are kept, so a folder of large camera files stays cheap.
 *
 * [images] is read by the UI; everything else is main-thread only.
 */
class PhotoCache {

    val images = mutableStateMapOf<String, ImageBitmap>()
    private val order = ArrayDeque<String>()
    private val mutex = Mutex()

    /** Makes sure [path] is decoded. Returns false if the file cannot be shown. */
    suspend fun load(path: String, windowW: Int, windowH: Int): Boolean = mutex.withLock {
        if (images.containsKey(path)) {
            order.remove(path)
            order.addLast(path)
            return@withLock true
        }
        val bitmap = withContext(Dispatchers.IO) { decode(path, windowW, windowH) }
            ?: return@withLock false
        images[path] = bitmap.asImageBitmap()
        order.addLast(path)
        while (order.size > MAX_PHOTOS) images.remove(order.removeFirst())
        true
    }

    fun clear() {
        images.clear()
        order.clear()
    }

    private fun decode(path: String, windowW: Int, windowH: Int): Bitmap? {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            // Coarse reduction while decoding, comparing long side with long
            // side so a sideways camera photo is treated the same.
            val wantLong = max(windowW, windowH)
            val wantShort = min(windowW, windowH)
            val haveLong = max(bounds.outWidth, bounds.outHeight)
            val haveShort = min(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (haveLong / (sample * 2) >= wantLong && haveShort / (sample * 2) >= wantShort) sample *= 2

            val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null

            val degrees = rotationOf(path)
            // Fine reduction: never keep much more than a screenful of pixels.
            val maxPixels = 1.5f * windowW * windowH
            val pixels = decoded.width.toFloat() * decoded.height.toFloat()
            val scale = min(1f, sqrt(maxPixels / pixels))
            if (degrees == 0 && scale > 0.95f) return decoded

            val matrix = Matrix()
            if (scale <= 0.95f) matrix.postScale(scale, scale)
            if (degrees != 0) matrix.postRotate(degrees.toFloat())
            val result = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (result !== decoded) decoded.recycle()
            return result
        } catch (t: Throwable) {
            // Includes OutOfMemoryError: one oversized photo must not take the kiosk down.
            Log.w(TAG, "Could not decode $path", t)
            return null
        }
    }

    /** Camera photos are often stored sideways with a rotation note in their metadata. */
    private fun rotationOf(path: String): Int = try {
        when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        }
    } catch (e: Exception) {
        0
    }

    companion object {
        private const val TAG = "KioskPhotos"
        private const val MAX_PHOTOS = 5
    }
}
