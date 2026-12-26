package com.example.voicenote.llm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Безопасно декодирует и масштабирует прикреплённые фотографии доски/слайдов
 * перед передачей в Vision-модель (учитывает EXIF-поворот и ограничивает размер,
 * чтобы формулы оставались чёткими без перегрузки CPU и ОЗУ).
 */
object ImagePreprocessor {

    fun prepareJpegForVision(
        imageFile: File,
        maxSidePx: Int = 1280,
        jpegQuality: Int = 88
    ): ByteArray {
        val bitmap = decodeScaledBitmap(imageFile, maxSidePx)
            ?: throw IllegalStateException("Не удалось декодировать изображение ${imageFile.name}")
        try {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    fun decodeThumbnail(imageFile: File, maxSidePx: Int = 240): Bitmap? {
        return runCatching { decodeScaledBitmap(imageFile, maxSidePx) }.getOrNull()
    }

    private fun decodeScaledBitmap(imageFile: File, maxSidePx: Int): Bitmap? {
        if (!imageFile.exists() || !imageFile.isFile) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sampleSize = 1
        while (max(srcW / sampleSize, srcH / sampleSize) > maxSidePx * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(imageFile.absolutePath, decodeOpts) ?: return null
        val rotated = applyExifOrientation(decoded, imageFile)

        val longest = max(rotated.width, rotated.height)
        if (longest <= maxSidePx) {
            return rotated
        }

        val scale = maxSidePx.toFloat() / longest.toFloat()
        val targetW = (rotated.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (rotated.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(rotated, targetW, targetH, true)
        if (scaled !== rotated) {
            rotated.recycle()
        }
        return scaled
    }

    private fun applyExifOrientation(bitmap: Bitmap, imageFile: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(imageFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }

        val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (transformed !== bitmap) {
            bitmap.recycle()
        }
        return transformed
    }
}
