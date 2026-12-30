package com.ahmed.dawaya.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream

/**
 * On-device-only storage for optional medication box/strip photos.
 *
 * Privacy & safety guarantees:
 * - Photos are stored compressed (<= 480px JPEG) under filesDir/med_photos/med_<id>.jpg.
 * - Never uploaded to Firebase or included in Family sync.
 * - Zero Room DB schema changes (100% safe install over any previous version).
 */
object MedPhotoStore {
    private const val TAG = "MedPhotoStore"
    private const val DIR_NAME = "med_photos"
    private const val MAX_DIM = 480

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private fun dirOf(ctx: Context): File =
        File(ctx.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    fun fileFor(ctx: Context, medId: Long): File =
        File(dirOf(ctx), "med_$medId.jpg")

    fun hasPhoto(ctx: Context, medId: Long): Boolean =
        medId > 0L && fileFor(ctx, medId).let { it.exists() && it.length() > 0L }

    fun loadBitmap(ctx: Context, medId: Long): Bitmap? {
        if (medId <= 0L) return null
        val f = fileFor(ctx, medId)
        if (!f.exists() || f.length() <= 0L) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
    }

    fun loadBitmapFromFile(file: File?): Bitmap? {
        if (file == null || !file.exists() || file.length() <= 0L) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    /** Create a FileProvider Uri in cacheDir/shared/ for the system camera TakePicture contract. */
    fun createCameraCaptureTarget(ctx: Context): Pair<File, Uri> {
        val shared = File(ctx.applicationContext.cacheDir, "shared").apply { mkdirs() }
        val file = File(shared, "med_cam_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(ctx, "com.ahmed.dawaya.files", file)
        return file to uri
    }

    /** Decode any gallery/camera Uri (auto-applying EXIF rotation), resize <= 480px, save as temp JPEG. */
    fun compressUriToTemp(ctx: Context, uri: Uri): File? {
        return try {
            val source = ImageDecoder.createSource(ctx.contentResolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                if (w > MAX_DIM || h > MAX_DIM) {
                    val scale = MAX_DIM.toFloat() / maxOf(w, h).toFloat()
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val shared = File(ctx.applicationContext.cacheDir, "shared").apply { mkdirs() }
            val out = File(shared, "med_draft_${System.currentTimeMillis()}.jpg")
            FileOutputStream(out).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            }
            bitmap.recycle()
            out
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to compress medication photo", e)
            null
        }
    }

    /** Commit a compressed temp JPEG into permanent on-device storage for [medId]. */
    fun saveFromFile(ctx: Context, medId: Long, tempFile: File): Boolean {
        if (medId <= 0L || !tempFile.exists()) return false
        return try {
            val target = fileFor(ctx, medId)
            val tmp = File(dirOf(ctx), "med_${medId}.jpg.tmp")
            tempFile.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            runCatching { tempFile.delete() }
            _revision.value = _revision.value + 1L
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to save medication photo for med=$medId", e)
            false
        }
    }

    fun delete(ctx: Context, medId: Long) {
        if (medId <= 0L) return
        val f = fileFor(ctx, medId)
        if (f.exists()) {
            runCatching { f.delete() }
            _revision.value = _revision.value + 1L
        }
    }
}
