package com.pekispace.pekifile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface

object Bitmaps {
    /**
     * cover = true: kratší strana aspoň [target] (náhledy),
     * cover = false: delší strana nejvýš kolem [target] (prohlížeč).
     * Otočí podle EXIF.
     */
    fun decode(path: String, target: Int, cover: Boolean): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        val w = o.outWidth
        val h = o.outHeight
        if (w <= 0 || h <= 0) return null
        var s = 1
        if (cover) {
            while (w / (s * 2) >= target && h / (s * 2) >= target) s *= 2
        } else {
            while (w / s > target || h / s > target) s *= 2
        }
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        return rotate(b, exifRotation(path))
    }

    private fun exifRotation(path: String): Int = runCatching {
        when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    private fun rotate(b: Bitmap, deg: Int): Bitmap {
        if (deg == 0) return b
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
        if (r !== b) b.recycle()
        return r
    }
}
