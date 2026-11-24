package com.pekispace.pekifile

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import net.lingala.zip4j.exception.ZipException as Zip4jException
import com.github.junrar.Archive as RarArchive
import com.github.junrar.exception.RarException
import com.github.junrar.exception.UnsupportedRarV5Exception
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile

/** Archiv chce heslo (nebo bylo špatné). */
class PasswordNeededException(msg: String = "Archiv je zaheslovaný") : IOException(msg)

class ArchiveEntry(val path: String, val isDir: Boolean, val size: Long, val time: Long) {
    val name: String get() = path.substringAfterLast('/')
}

/** Čtení ZIP / TAR / TAR.GZ / 7z / RAR bez rozbalení a rozbalení vybraných položek. */
class Archive private constructor(
    val file: File,
    private val type: Type,
    private val charset: Charset,
    entries: List<ArchiveEntry>,
    private val password: CharArray? = null
) {
    enum class Type { ZIP, TAR, TGZ, SEVENZ, RAR }

    private val all: List<ArchiveEntry>
    private val children: Map<String, List<ArchiveEntry>>
    val count: Int

    init {
        // doplnit složky, které v archivu nejsou jako samostatná položka
        val map = LinkedHashMap<String, ArchiveEntry>()
        for (e in entries) {
            var parent = e.path.substringBeforeLast('/', "")
            while (parent.isNotEmpty() && parent !in map) {
                map[parent] = ArchiveEntry(parent, true, 0, 0)
                parent = parent.substringBeforeLast('/', "")
            }
            map[e.path] = e
        }
        all = map.values.toList()
        children = all.groupBy { it.path.substringBeforeLast('/', "") }
        count = all.count { !it.isDir }
    }

    fun list(dir: String): List<ArchiveEntry> = children[dir] ?: emptyList()

    /** Stejný archiv, jen s heslem pro čtení dat. */
    fun withPassword(pw: CharArray) = Archive(file, type, charset, all, pw)

    /** Rozbalí vybrané položky (složky i s obsahem) do [dest]. Vrací počet souborů. */
    fun extract(
        selected: List<ArchiveEntry>,
        dest: File,
        p: Progress,
        r: ConflictResolver = FileOps.KEEP_BOTH_ALWAYS
    ): Int {
        if (!dest.isDirectory && !dest.mkdirs()) throw IOException("Nejde vytvořit ${dest.path}")
        val tops = LinkedHashMap<String, File>()
        for (s in selected) {
            var t = File(dest, s.name)
            if (t.exists()) {
                when (r.resolve(t, s.isDir)) {
                    Resolution.SKIP -> continue
                    Resolution.KEEP_BOTH -> t = FileOps.uniqueTarget(dest, s.name, s.isDir)
                    Resolution.OVERWRITE -> if (s.isDir != t.isDirectory) FileOps.deleteRec(t, p)
                }
            }
            tops[s.path] = t
        }
        if (tops.isEmpty()) return 0
        fun topOf(path: String) = tops.keys.firstOrNull { path == it || path.startsWith("$it/") }
        val c = FileOps.Counter(all.filter { !it.isDir && topOf(it.path) != null }.sumOf { it.size })
        selected.filter { it.isDir }.forEach { tops.getValue(it.path).mkdirs() }
        val destRoot = dest.canonicalPath
        var n = 0
        scan(file, type, charset, password, p) { path, isDir, _, time, open ->
            val top = topOf(path) ?: return@scan
            val out = File(tops.getValue(top).path + path.removePrefix(top)).canonicalFile
            if (!out.path.startsWith("$destRoot/")) throw IOException("Nebezpečná cesta v archivu: $path")
            if (isDir) {
                out.mkdirs()
                return@scan
            }
            out.parentFile?.mkdirs()
            open().use { input ->
                FileOutputStream(out).use { o -> FileOps.pump(input, o, out.name, p, c) }
            }
            if (time > 0) out.setLastModified(time)
            n++
        }
        return n
    }

    /** Vytáhne jeden soubor do dočasné složky (pro otevření). */
    fun extractOne(e: ArchiveEntry, cacheRoot: File, p: Progress): File {
        val dir = File(cacheRoot, "arc/${System.nanoTime()}")
        extract(listOf(e), dir, p)
        return File(dir, e.name)
    }

    companion object {
        private val ZIPS = setOf("zip", "jar", "apk", "aar")

        fun typeOf(f: File): Type? {
            val n = f.name.lowercase(Locale.ROOT)
            return when {
                n.endsWith(".tar.gz") || n.endsWith(".tgz") -> Type.TGZ
                n.endsWith(".tar") -> Type.TAR
                n.endsWith(".7z") -> Type.SEVENZ
                n.endsWith(".rar") -> Type.RAR
                FileTypes.ext(n) in ZIPS -> Type.ZIP
                else -> null
            }
        }

        fun baseName(f: File): String {
            val n = f.name
            val l = n.lowercase(Locale.ROOT)
            val b = when {
                l.endsWith(".tar.gz") -> n.dropLast(7)
                l.endsWith(".tgz") -> n.dropLast(4)
                else -> n.substringBeforeLast('.')
            }
            return b.ifEmpty { n + "_" }
        }

        fun open(f: File, p: Progress, password: CharArray? = null): Archive {
            val type = typeOf(f) ?: throw IOException("Tenhle typ archivu zatím neumím")
            val cs = if (type == Type.ZIP) pickCharset(f) else Charsets.UTF_8
            val list = ArrayList<ArchiveEntry>()
            scan(f, type, cs, password, p) { path, isDir, size, time, _ ->
                list.add(ArchiveEntry(path, isDir, size, time))
                p.update("Načteno položek: ${list.size}", 0, 0)
            }
            return Archive(f, type, cs, list, password)
        }

        /** Staré ZIPy z Windows mívají názvy v CP852, ne v UTF-8. */
        fun pickCharset(zip: File): Charset = try {
            ZipFile(zip, Charsets.UTF_8).use { zf -> zf.entries().toList() }
            Charsets.UTF_8
        } catch (e: IllegalArgumentException) {
            runCatching { Charset.forName("IBM852") }.getOrDefault(Charsets.ISO_8859_1)
        } catch (e: Exception) {
            Charsets.UTF_8
        }

        private fun scan(
            f: File,
            type: Type,
            cs: Charset,
            password: CharArray?,
            p: Progress,
            action: (String, Boolean, Long, Long, () -> InputStream) -> Unit
        ) {
            when (type) {
                Type.SEVENZ -> {
                    scan7z(f, password, p, action)
                    return
                }
                Type.RAR -> {
                    scanRar(f, p, action)
                    return
                }
                else -> Unit
            }
            if (type == Type.ZIP) {
                scanZip(f, cs, password, p, action)
                return
            }
            val raw = BufferedInputStream(FileInputStream(f), FileOps.BUF)
            val input: InputStream = if (type == Type.TGZ) GZIPInputStream(raw, FileOps.BUF) else raw
            input.use { s ->
                val tr = TarReader(s)
                while (true) {
                    p.check()
                    val h = tr.next() ?: break
                    if (!h.isDir && !h.regular) continue
                    val path = normalizePath(h.name) ?: continue
                    action(path, h.isDir, h.size, h.time) { tr.data() }
                }
            }
        }
    }
}

private fun scanZip(
    f: File,
    cs: Charset,
    password: CharArray?,
    p: Progress,
    action: (String, Boolean, Long, Long, () -> InputStream) -> Unit
) {
    try {
        net.lingala.zip4j.ZipFile(f).use { z ->
            z.charset = cs
            if (z.isEncrypted) {
                if (password == null) throw PasswordNeededException()
                z.setPassword(password)
            }
            for (fh in z.fileHeaders) {
                p.check()
                val path = normalizePath(fh.fileName) ?: continue
                action(path, fh.isDirectory, maxOf(fh.uncompressedSize, 0L), fh.lastModifiedTimeEpoch) {
                    z.getInputStream(fh)
                }
            }
        }
    } catch (e: Zip4jException) {
        if (e.type == Zip4jException.Type.WRONG_PASSWORD) throw PasswordNeededException("Špatné heslo")
        throw IOException(e.message ?: "ZIP nejde přečíst", e)
    }
}

private fun scan7z(
    f: File,
    password: CharArray?,
    p: Progress,
    action: (String, Boolean, Long, Long, () -> InputStream) -> Unit
) {
    try {
        val builder = SevenZFile.builder().setFile(f)
        if (password != null) builder.setPassword(password)
        builder.get().use { sz ->
            val stream = object : InputStream() {
                override fun read(): Int = sz.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = sz.read(b, off, len)
                override fun close() {}
            }
            while (true) {
                p.check()
                val e = sz.nextEntry ?: break
                val path = normalizePath(e.name ?: Archive.baseName(f)) ?: continue
                val time = if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0L
                action(path, e.isDirectory, e.size, time) { stream }
            }
        }
    } catch (e: PasswordRequiredException) {
        throw PasswordNeededException()
    } catch (e: IOException) {
        if (password != null && e !is PasswordNeededException) throw PasswordNeededException("Špatné heslo nebo poškozený archiv")
        throw e
    }
}

private fun scanRar(f: File, p: Progress, action: (String, Boolean, Long, Long, () -> InputStream) -> Unit) {
    val ra = try {
        RarArchive(f)
    } catch (e: UnsupportedRarV5Exception) {
        throw IOException("RAR5 zatím neumím, jen starší RAR4")
    } catch (e: RarException) {
        throw IOException("RAR nejde přečíst: ${e.message}")
    }
    ra.use { a ->
        if (a.isEncrypted) throw IOException("Archiv je zaheslovaný – to zatím neumím")
        for (fh in a.fileHeaders) {
            p.check()
            if (fh.isEncrypted) throw IOException("Archiv je zaheslovaný – to zatím neumím")
            val path = normalizePath(fh.fileName) ?: continue
            action(path, fh.isDirectory, fh.fullUnpackSize, fh.mTime?.time ?: 0L) { a.getInputStream(fh) }
        }
    }
}

internal fun normalizePath(raw: String): String? {
    var s = raw.replace('\\', '/')
    while (s.startsWith("./")) s = s.substring(2)
    s = s.trim('/')
    return if (s.isEmpty() || s == ".") null else s
}

/** Minimální čtečka TARu: ustar, GNU dlouhá jména, PAX hlavičky. */
class TarReader(private val input: InputStream) {
    class Header(val name: String, val size: Long, val isDir: Boolean, val regular: Boolean, val time: Long)

    private val block = ByteArray(512)
    private var remaining = 0L
    private var padding = 0L

    fun next(): Header? {
        skip(remaining + padding)
        remaining = 0
        padding = 0
        var longName: String? = null
        val pax = HashMap<String, String>()
        while (true) {
            if (!readBlock()) return null
            if (block.all { it == 0.toByte() }) return null
            val type = block[156].toInt().toChar()
            var size = num(124, 12)
            val pad = (512 - size % 512) % 512
            when (type) {
                'L' -> {
                    longName = String(readBytes(size), Charsets.UTF_8).trimEnd('\u0000')
                    skip(pad)
                    continue
                }
                'x' -> {
                    parsePax(readBytes(size), pax)
                    skip(pad)
                    continue
                }
                'g', 'K' -> {
                    skip(size + pad)
                    continue
                }
            }
            val ustar = String(block, 257, 5, Charsets.US_ASCII) == "ustar"
            val base = str(0, 100)
            val prefix = if (ustar) str(345, 155) else ""
            val name = pax["path"] ?: longName ?: if (prefix.isNotEmpty()) "$prefix/$base" else base
            pax["size"]?.toLongOrNull()?.let { size = it }
            val time = (pax["mtime"]?.substringBefore('.')?.toLongOrNull() ?: num(136, 12)) * 1000
            val isDir = type == '5' || (type == '0' && name.endsWith("/"))
            val regular = type == '0' || type == '\u0000' || type == '7'
            remaining = size
            padding = (512 - size % 512) % 512
            return Header(name, size, isDir, regular, time)
        }
    }

    /** Data aktuální položky; close() nic nezavírá. */
    fun data(): InputStream = object : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val r = input.read()
            if (r >= 0) remaining--
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n > 0) remaining -= n
            return n
        }

        override fun close() {}
    }

    private fun readBlock(): Boolean {
        var off = 0
        while (off < 512) {
            val r = input.read(block, off, 512 - off)
            if (r < 0) {
                if (off == 0) return false
                throw EOFException("Useknutý TAR")
            }
            off += r
        }
        return true
    }

    private fun readBytes(n: Long): ByteArray {
        if (n < 0 || n > (1 shl 20)) throw IOException("Poškozený TAR")
        val b = ByteArray(n.toInt())
        var off = 0
        while (off < b.size) {
            val r = input.read(b, off, b.size - off)
            if (r < 0) throw EOFException("Useknutý TAR")
            off += r
        }
        return b
    }

    private fun skip(n: Long) {
        var left = n
        while (left > 0) {
            val s = input.skip(left)
            if (s > 0) {
                left -= s
                continue
            }
            if (input.read() < 0) throw EOFException("Useknutý TAR")
            left--
        }
    }

    private fun str(off: Int, len: Int): String {
        var end = off
        while (end < off + len && block[end] != 0.toByte()) end++
        return String(block, off, end - off, Charsets.UTF_8)
    }

    private fun num(off: Int, len: Int): Long {
        if ((block[off].toInt() and 0x80) != 0) {
            // base-256 pro velké soubory
            var v = (block[off].toInt() and 0x7F).toLong()
            for (i in off + 1 until off + len) v = (v shl 8) or (block[i].toLong() and 0xFF)
            return v
        }
        val s = str(off, len).trim().trimEnd(' ')
        return if (s.isEmpty()) 0L else s.toLongOrNull(8) ?: 0L
    }

    private fun parsePax(b: ByteArray, into: MutableMap<String, String>) {
        var i = 0
        while (i < b.size) {
            var sp = i
            while (sp < b.size && b[sp] != ' '.code.toByte()) sp++
            if (sp >= b.size) break
            val len = String(b, i, sp - i, Charsets.US_ASCII).toIntOrNull() ?: break
            if (len <= 0 || i + len > b.size) break
            val rec = String(b, sp + 1, i + len - sp - 2, Charsets.UTF_8)
            val eq = rec.indexOf('=')
            if (eq > 0) into[rec.substring(0, eq)] = rec.substring(eq + 1)
            i += len
        }
    }
}
