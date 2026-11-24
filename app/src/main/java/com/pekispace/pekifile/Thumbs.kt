package com.pekispace.pekifile

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.widget.ImageView
import androidx.core.graphics.drawable.toBitmap
import java.util.concurrent.Executors

/** Ikony podle typu a náhledy obrázků, videí a APK (v paměti, nic se neukládá). */
object Thumbs {
    private const val SIZE = 128
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val exec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    private fun iconFor(k: Kind): Pair<Int, Int> = when (k) {
        Kind.DIR -> R.drawable.ic_folder to 0xFFF2A600.toInt()
        Kind.IMAGE -> R.drawable.ic_image to 0xFF43A047.toInt()
        Kind.VIDEO -> R.drawable.ic_video to 0xFFE53935.toInt()
        Kind.AUDIO -> R.drawable.ic_audio to 0xFF8E24AA.toInt()
        Kind.ARCHIVE -> R.drawable.ic_archive to 0xFF8D6E63.toInt()
        Kind.APK -> R.drawable.ic_apk to 0xFF7CB342.toInt()
        Kind.TEXT -> R.drawable.ic_text to 0xFF1E88E5.toInt()
        Kind.PDF -> R.drawable.ic_text to 0xFFD32F2F.toInt()
        Kind.ENCRYPTED -> R.drawable.ic_lock to 0xFF607D8B.toInt()
        Kind.OTHER -> R.drawable.ic_file to Color.GRAY
    }

    private fun setIcon(iv: ImageView, res: Int, color: Int) {
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = (iv.resources.displayMetrics.density * 4).toInt()
        iv.setPadding(pad, pad, pad, pad)
        iv.setImageResource(res)
        iv.imageTintList = ColorStateList.valueOf(color)
    }

    private fun setBitmap(iv: ImageView, b: Bitmap) {
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.setPadding(0, 0, 0, 0)
        iv.imageTintList = null
        iv.setImageBitmap(b)
    }

    fun showCheck(iv: ImageView, color: Int) {
        iv.tag = null
        setIcon(iv, R.drawable.ic_check, color)
    }

    fun bind(iv: ImageView, e: Entry) {
        val path = e.file.path
        iv.tag = path
        val (res, color) = iconFor(e.kind)
        setIcon(iv, res, color)
        if (e.kind != Kind.IMAGE && e.kind != Kind.VIDEO && e.kind != Kind.APK) return
        val key = "$path:${e.modified}"
        cache.get(key)?.let { setBitmap(iv, it); return }
        val ctx = iv.context.applicationContext
        exec.execute {
            if (iv.tag != path) return@execute
            val b = runCatching { make(ctx, e) }.getOrNull() ?: return@execute
            cache.put(key, b)
            main.post { if (iv.tag == path) setBitmap(iv, b) }
        }
    }

    @Suppress("DEPRECATION")
    private fun make(ctx: Context, e: Entry): Bitmap? {
        val path = e.file.path
        return when (e.kind) {
            Kind.IMAGE -> {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, o)
                if (o.outWidth <= 0 || o.outHeight <= 0) return null
                var s = 1
                while (o.outWidth / (s * 2) >= SIZE && o.outHeight / (s * 2) >= SIZE) s *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
            }
            Kind.VIDEO -> ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND)
            Kind.APK -> {
                val pm = ctx.packageManager
                val ai = pm.getPackageArchiveInfo(path, 0)?.applicationInfo ?: return null
                ai.sourceDir = path
                ai.publicSourceDir = path
                ai.loadIcon(pm).toBitmap(96, 96)
            }
            else -> null
        }
    }
}
