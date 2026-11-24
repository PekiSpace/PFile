package com.pekispace.pekifile

import android.content.Context
import android.provider.MediaStore
import java.io.File

/** Rychlé kategorie napříč úložištěm přes systémový index médií (MediaStore). */
object Categories {
    enum class Cat(val title: String) {
        IMAGES("Obrázky"),
        VIDEOS("Videa"),
        AUDIO("Hudba"),
        DOCS("Dokumenty"),
        APKS("APK"),
        ARCHIVES("Archivy"),
        RECENT("Nedávné")
    }

    private val DOC_EXT = listOf(
        "pdf", "doc", "docx", "odt", "ods", "odp", "xls", "xlsx", "ppt", "pptx",
        "txt", "md", "rtf", "epub", "csv"
    )
    private val ARC_EXT = listOf("zip", "rar", "7z", "tar", "gz", "tgz")
    private const val RECENT_LIMIT = 300

    @Suppress("DEPRECATION")
    fun query(ctx: Context, cat: Cat, showHidden: Boolean, p: Progress): List<File> {
        val col = MediaStore.Files.FileColumns.DATA
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        fun byExt(exts: List<String>) =
            exts.joinToString(" OR ", "(", ")") { "$col LIKE ?" } to exts.map { "%.$it" }.toTypedArray()
        val (sel, args) = when (cat) {
            Cat.IMAGES -> "$type = ?" to arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString())
            Cat.VIDEOS -> "$type = ?" to arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
            Cat.AUDIO -> "$type = ?" to arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO.toString())
            Cat.DOCS -> byExt(DOC_EXT)
            Cat.APKS -> byExt(listOf("apk"))
            Cat.ARCHIVES -> byExt(ARC_EXT)
            Cat.RECENT -> {
                val since = System.currentTimeMillis() / 1000 - 30L * 24 * 3600
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} > ? AND ${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL" to
                        arrayOf(since.toString())
            }
        }
        val res = ArrayList<File>()
        val uri = MediaStore.Files.getContentUri("external")
        ctx.contentResolver.query(uri, arrayOf(col), sel, args, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")?.use { c ->
            while (c.moveToNext()) {
                p.check()
                val path = c.getString(0) ?: continue
                if (!showHidden && path.contains("/.")) continue
                val f = File(path)
                if (!f.isFile || Trash.isTrashed(f)) continue
                res.add(f)
                if (res.size % 200 == 0) p.update("Nalezeno: ${res.size}", 0, 0)
                if (cat == Cat.RECENT && res.size >= RECENT_LIMIT) break
            }
        }
        return res
    }
}
