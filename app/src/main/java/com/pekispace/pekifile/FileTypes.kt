package com.pekispace.pekifile

import android.webkit.MimeTypeMap
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Kind { DIR, IMAGE, VIDEO, AUDIO, ARCHIVE, APK, TEXT, PDF, ENCRYPTED, OTHER }

/** Položka seznamu: skutečný soubor, nebo položka uvnitř archivu. */
class Entry(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val file: File?,
    val arc: ArchiveEntry? = null,
    /** Vlastní druhý řádek (analýza, koš). */
    val note: String? = null
) {
    val hidden: Boolean = name.startsWith(".")
    val kind: Kind = FileTypes.kind(name, isDir)
    val key: String = file?.path ?: ("arc:" + (arc?.path ?: name))

    companion object {
        fun of(f: File, note: String? = null, size: Long? = null): Entry {
            val dir = f.isDirectory
            return Entry(f.name, dir, size ?: if (dir) 0L else f.length(), f.lastModified(), f, null, note)
        }

        fun of(a: ArchiveEntry) = Entry(a.name, a.isDir, a.size, a.time, null, a)
    }
}

object FileTypes {
    private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "ico")
    private val VIDEO = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "ts", "wmv", "flv")
    private val AUDIO = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "amr", "mid", "midi", "wma")
    private val ARCHIVE = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "jar", "aar")
    val TEXT = setOf(
        "txt", "md", "log", "json", "xml", "html", "htm", "css", "js", "kt", "kts", "java",
        "gradle", "py", "sh", "c", "h", "cpp", "hpp", "ini", "conf", "cfg", "properties",
        "yml", "yaml", "toml", "csv", "srt", "sql", "gitignore", "pro", "bat", "nfo", "rc"
    )

    fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun kind(name: String, isDir: Boolean): Kind {
        if (isDir) return Kind.DIR
        if (name.endsWith(Crypto.EXT)) return Kind.ENCRYPTED
        return when (val e = ext(name)) {
            in IMAGE -> Kind.IMAGE
            in VIDEO -> Kind.VIDEO
            in AUDIO -> Kind.AUDIO
            in ARCHIVE -> Kind.ARCHIVE
            in TEXT -> Kind.TEXT
            "apk" -> Kind.APK
            "pdf" -> Kind.PDF
            else -> if (e.isEmpty() && name.startsWith(".")) Kind.TEXT else Kind.OTHER
        }
    }

    fun mime(name: String): String {
        val e = ext(name)
        if (e == "apk") return "application/vnd.android.package-archive"
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(e)?.let { return it }
        return if (e in TEXT) "text/plain" else "*/*"
    }
}

object Fmt {
    private val df = SimpleDateFormat("d. M. yyyy H:mm", Locale.getDefault())

    fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val units = arrayOf("kB", "MB", "GB", "TB")
        var v = b / 1024.0
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        val pattern = when {
            v < 10 -> "%.2f %s"
            v < 100 -> "%.1f %s"
            else -> "%.0f %s"
        }
        return String.format(Locale.getDefault(), pattern, v, units[i])
    }

    /** Jen z hlavního vlákna. */
    fun date(t: Long): String = df.format(Date(t))

    fun items(n: Int): String = when {
        n == 1 -> "1 položka"
        n in 2..4 -> "$n položky"
        else -> "$n položek"
    }
}
