package com.pekispace.pekifile

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.PriorityQueue
import java.util.zip.ZipEntry
import java.util.zip.GZIPInputStream
import java.util.zip.ZipOutputStream

object FileOps {
    const val BUF = 256 * 1024

    class Counter(val total: Long) {
        var done = 0L
    }

    fun isLink(f: File): Boolean = try {
        Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        false
    }

    fun validName(n: String) = n.isNotBlank() && !n.contains('/') && n != "." && n != ".."

    /** Volné jméno v cílové složce: „soubor (1).txt“, „složka (2)“… */
    fun uniqueTarget(dir: File, name: String, isDir: Boolean): File {
        var t = File(dir, name)
        if (!t.exists()) return t
        val dot = if (isDir) -1 else name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            t = File(dir, "$base ($i)$ext")
            if (!t.exists()) return t
            i++
        }
    }

    fun measure(files: List<File>, p: Progress): Long {
        var s = 0L
        for (f in files) s += sizeOf(f, p)
        return s
    }

    private fun sizeOf(f: File, p: Progress): Long {
        p.check()
        if (f.isDirectory && !isLink(f)) {
            var s = 0L
            f.listFiles()?.forEach { s += sizeOf(it, p) }
            return s
        }
        return f.length()
    }

    /** [velikost, souborů, složek] */
    fun stats(files: List<File>, p: Progress): LongArray {
        val r = LongArray(3)
        fun walk(f: File) {
            p.check()
            if (f.isDirectory && !isLink(f)) {
                r[2]++
                f.listFiles()?.forEach { walk(it) }
            } else {
                r[0] += f.length()
                r[1]++
            }
        }
        files.forEach { walk(it) }
        return r
    }

    private fun checkNotInside(src: File, destDir: File) {
        if (!src.isDirectory) return
        val s = src.canonicalPath
        val d = destDir.canonicalPath
        if (d == s || d.startsWith("$s/")) throw IOException("Složku „${src.name}“ nejde vložit do sebe sama")
    }

    fun pump(input: InputStream, out: OutputStream, label: String, p: Progress, c: Counter) {
        val buf = ByteArray(BUF)
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            c.done += r
            p.update(label, c.done, c.total)
            p.check()
        }
    }

    fun copyAll(sources: List<File>, destDir: File, p: Progress): Int {
        p.update("Počítám velikost…", 0, 0, true)
        sources.forEach { checkNotInside(it, destDir) }
        val c = Counter(measure(sources, p))
        var n = 0
        for (src in sources) {
            copyRec(src, uniqueTarget(destDir, src.name, src.isDirectory), p, c)
            n++
        }
        return n
    }

    private fun copyRec(src: File, target: File, p: Progress, c: Counter) {
        p.check()
        if (src.isDirectory && !isLink(src)) {
            if (!target.exists() && !target.mkdirs()) throw IOException("Nejde vytvořit ${target.path}")
            src.listFiles()?.forEach { copyRec(it, File(target, it.name), p, c) }
            target.setLastModified(src.lastModified())
        } else {
            try {
                FileInputStream(src).use { input ->
                    FileOutputStream(target).use { out -> pump(input, out, src.name, p, c) }
                }
            } catch (e: Exception) {
                target.delete()
                throw e
            }
            target.setLastModified(src.lastModified())
        }
    }

    fun moveAll(sources: List<File>, destDir: File, p: Progress): Int {
        val destPath = destDir.canonicalPath
        var n = 0
        val slow = ArrayList<Pair<File, File>>()
        for (src in sources) {
            p.check()
            if (src.parentFile?.canonicalPath == destPath) continue
            checkNotInside(src, destDir)
            val t = uniqueTarget(destDir, src.name, src.isDirectory)
            if (src.renameTo(t)) n++ else slow.add(src to t)
        }
        if (slow.isNotEmpty()) {
            // jiný oddíl (třeba SD karta) – kopie a smazání
            val c = Counter(measure(slow.map { it.first }, p))
            for ((s, t) in slow) {
                copyRec(s, t, p, c)
                deleteRec(s, p)
                n++
            }
        }
        return n
    }

    /** Vrací počet položek, které se nepodařilo smazat. */
    fun deleteAll(files: List<File>, p: Progress): Int {
        var failed = 0
        for (f in files) if (!deleteRec(f, p)) failed++
        return failed
    }

    fun deleteRec(f: File, p: Progress?): Boolean {
        p?.check()
        var ok = true
        if (f.isDirectory && !isLink(f)) f.listFiles()?.forEach { if (!deleteRec(it, p)) ok = false }
        p?.update("Mažu: ${f.name}", 0, 0)
        return (f.delete() || !f.exists()) && ok
    }

    fun zip(sources: List<File>, out: File, p: Progress) {
        p.update("Počítám velikost…", 0, 0, true)
        val c = Counter(measure(sources, p))
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(out), BUF)).use { zos ->
                for (s in sources) addToZip(zos, s, s.name, p, c)
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
    }

    private fun addToZip(zos: ZipOutputStream, f: File, name: String, p: Progress, c: Counter) {
        p.check()
        if (f.isDirectory) {
            zos.putNextEntry(ZipEntry("$name/").apply { time = f.lastModified() })
            zos.closeEntry()
            if (!isLink(f)) f.listFiles()?.forEach { addToZip(zos, it, "$name/${it.name}", p, c) }
        } else {
            zos.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
            FileInputStream(f).use { pump(it, zos, f.name, p, c) }
            zos.closeEntry()
        }
    }

    /** Rozbalí celý archiv (ZIP, TAR, TAR.GZ) do nové složky, nebo .gz do souboru. Vrací výsledek. */
    fun extractArchive(f: File, destDir: File, p: Progress): File {
        if (Archive.typeOf(f) == null && f.name.endsWith(".gz", ignoreCase = true)) return gunzip(f, destDir, p)
        val arc = Archive.open(f, p)
        val target = uniqueTarget(destDir, Archive.baseName(f), true)
        if (!target.mkdirs()) throw IOException("Nejde vytvořit ${target.path}")
        try {
            arc.extract(arc.list(""), target, p)
        } catch (e: Exception) {
            if (e is CancelledException) deleteRec(target, null)
            throw e
        }
        return target
    }

    private fun gunzip(f: File, destDir: File, p: Progress): File {
        val out = uniqueTarget(destDir, f.name.dropLast(3).ifEmpty { "rozbaleno" }, false)
        try {
            GZIPInputStream(FileInputStream(f), BUF).use { input ->
                FileOutputStream(out).use { o -> pump(input, o, f.name, p, Counter(0)) }
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return out
    }

    /** Velikost každé položky ve složce (složky rekurzivně), od největší. */
    fun analyze(dir: File, showHidden: Boolean, p: Progress): List<Pair<File, Long>> {
        val kids = dir.listFiles()?.filter { showHidden || !it.name.startsWith(".") }
            ?: throw IOException("Složku nejde přečíst")
        return kids.map {
            p.update("Měřím: ${it.name}", 0, 0)
            it to (if (it.isDirectory && !isLink(it)) sizeOf(it, p) else it.length())
        }.sortedByDescending { it.second }
    }

    fun search(root: File, query: String, showHidden: Boolean, p: Progress, limit: Int = 5000): List<File> {
        val q = query.trim()
        val regex = if (q.contains('*') || q.contains('?')) {
            Regex(q.map {
                when (it) {
                    '*' -> ".*"
                    '?' -> "."
                    else -> Regex.escape(it.toString())
                }
            }.joinToString("", "^", "$"), RegexOption.IGNORE_CASE)
        } else null
        val res = ArrayList<File>()
        val stack = ArrayDeque<File>()
        stack.add(root)
        var scanned = 0
        while (stack.isNotEmpty() && res.size < limit) {
            p.check()
            val dir = stack.removeLast()
            val kids = dir.listFiles() ?: continue
            for (k in kids) {
                if (!showHidden && k.name.startsWith(".")) continue
                scanned++
                val hit = regex?.matches(k.name) ?: k.name.contains(q, ignoreCase = true)
                if (hit) res.add(k)
                if (k.isDirectory && !isLink(k)) stack.add(k)
            }
            p.update("Prohledáno $scanned, nalezeno ${res.size}", 0, 0)
        }
        return res
    }

    fun largest(root: File, p: Progress, count: Int = 200): List<File> {
        val pq = PriorityQueue<Pair<Long, File>>(compareBy<Pair<Long, File>> { it.first })
        var scanned = 0
        fun walk(f: File) {
            p.check()
            f.listFiles()?.forEach { k ->
                if (k.isDirectory) {
                    if (!isLink(k)) walk(k)
                } else {
                    scanned++
                    pq.add(k.length() to k)
                    if (pq.size > count) pq.poll()
                }
            }
            p.update("Prohledáno souborů: $scanned", 0, 0)
        }
        walk(root)
        return pq.sortedByDescending { it.first }.map { it.second }
    }

    fun hash(f: File, algo: String, p: Progress): String {
        val md = MessageDigest.getInstance(algo)
        val buf = ByteArray(BUF)
        FileInputStream(f).use { input ->
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                md.update(buf, 0, r)
                p.check()
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
