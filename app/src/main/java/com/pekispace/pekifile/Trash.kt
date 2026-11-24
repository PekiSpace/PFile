package com.pekispace.pekifile

import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Koš: na každém úložišti složka .pekitrash, v ní pro každou smazanou položku
 * vlastní složka <čas>_<n> s položkou a souborem .origin (původní cesta).
 * Přesun je jen přejmenování v rámci stejného oddílu, takže je okamžitý.
 */
object Trash {
    const val DIR = ".pekitrash"
    private const val ORIGIN = ".origin"
    private val seq = AtomicInteger()

    class Item(val file: File, val slot: File, val origin: String, val time: Long)

    private fun rootFor(f: File, roots: List<File>): File? =
        roots.filter { f.path == it.path || f.path.startsWith(it.path + "/") }.maxByOrNull { it.path.length }

    fun isTrashed(f: File) = f.path.contains("/$DIR/")

    /** Vrací počet položek, které se do koše přesunout nepodařilo. */
    fun move(files: List<File>, roots: List<File>, p: Progress): Int {
        var failed = 0
        for (f in files) {
            p.check()
            val root = rootFor(f, roots)
            if (isTrashed(f)) {
                purge(listOf(f), p)
                continue
            }
            if (root == null) {
                failed++
                continue
            }
            val tdir = File(root, DIR)
            if (!tdir.exists()) {
                tdir.mkdirs()
                runCatching { File(tdir, ".nomedia").createNewFile() }
            }
            val slot = File(tdir, "${System.currentTimeMillis()}_${seq.incrementAndGet()}")
            if (!slot.mkdirs()) {
                failed++
                continue
            }
            runCatching { File(slot, ORIGIN).writeText(f.path) }
            p.update("Do koše: ${f.name}", 0, 0)
            if (!f.renameTo(File(slot, f.name))) {
                FileOps.deleteRec(slot, null)
                failed++
            }
        }
        return failed
    }

    fun itemOf(f: File): Item? {
        val slot = f.parentFile ?: return null
        if (slot.parentFile?.name != DIR) return null
        val origin = runCatching { File(slot, ORIGIN).readText().trim() }.getOrDefault("")
        val time = slot.name.substringBefore('_').toLongOrNull() ?: slot.lastModified()
        return Item(f, slot, origin, time)
    }

    fun list(roots: List<File>): List<Item> {
        val res = ArrayList<Item>()
        for (r in roots) {
            val slots = File(r, DIR).listFiles() ?: continue
            for (slot in slots) {
                if (!slot.isDirectory) continue
                val content = slot.listFiles()?.firstOrNull { it.name != ORIGIN }
                if (content == null) {
                    FileOps.deleteRec(slot, null)
                    continue
                }
                itemOf(content)?.let { res.add(it) }
            }
        }
        return res.sortedByDescending { it.time }
    }

    fun restore(files: List<File>, p: Progress): Int {
        var failed = 0
        for (f in files) {
            p.check()
            val item = itemOf(f)
            if (item == null || item.origin.isEmpty()) {
                failed++
                continue
            }
            val orig = File(item.origin)
            val parent = orig.parentFile
            if (parent == null) {
                failed++
                continue
            }
            parent.mkdirs()
            val target = if (orig.exists()) FileOps.uniqueTarget(parent, orig.name, f.isDirectory) else orig
            if (f.renameTo(target)) FileOps.deleteRec(item.slot, null) else failed++
        }
        return failed
    }

    fun purge(files: List<File>, p: Progress): Int {
        var failed = 0
        for (f in files) {
            val target = itemOf(f)?.slot ?: f
            if (!FileOps.deleteRec(target, p)) failed++
        }
        return failed
    }

    fun empty(roots: List<File>, p: Progress): Int {
        val items = list(roots)
        items.forEach { FileOps.deleteRec(it.slot, p) }
        return items.size
    }

    fun purgeOlderThan(roots: List<File>, ageMs: Long) {
        val limit = System.currentTimeMillis() - ageMs
        list(roots).filter { it.time < limit }.forEach { FileOps.deleteRec(it.slot, null) }
    }
}
