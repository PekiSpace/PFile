package com.pekispace.pekifile

import java.io.File
import kotlin.math.abs

/** Porovnání dvou složek (rekurzivně, podle velikosti a času) a jednosměrná synchronizace. */
object FolderSync {
    /** FAT ukládá čas po 2 s. */
    private const val TOLERANCE = 2000L

    class Diff(
        val a: File,
        val b: File,
        val onlyA: List<String>,
        val onlyB: List<String>,
        val newerA: List<String>,
        val newerB: List<String>,
        val same: Int
    )

    private fun scan(root: File, p: Progress): Map<String, File> {
        val res = HashMap<String, File>()
        val base = root.path.trimEnd('/').length + 1
        fun walk(d: File) {
            p.check()
            p.update("Procházím: ${d.name}", 0, 0)
            d.listFiles()?.forEach { f ->
                if (f.name == Trash.DIR) return@forEach
                if (f.isDirectory) {
                    if (!FileOps.isLink(f)) walk(f)
                } else {
                    res[f.path.substring(base)] = f
                }
            }
        }
        walk(root)
        return res
    }

    fun compare(a: File, b: File, p: Progress): Diff {
        val ma = scan(a, p)
        val mb = scan(b, p)
        val onlyA = ArrayList<String>()
        val onlyB = ArrayList<String>()
        val newerA = ArrayList<String>()
        val newerB = ArrayList<String>()
        var same = 0
        for ((k, fa) in ma) {
            val fb = mb[k]
            if (fb == null) {
                onlyA.add(k)
                continue
            }
            val ta = fa.lastModified()
            val tb = fb.lastModified()
            when {
                fa.length() == fb.length() && abs(ta - tb) <= TOLERANCE -> same++
                ta >= tb -> newerA.add(k)
                else -> newerB.add(k)
            }
        }
        for (k in mb.keys) if (k !in ma) onlyB.add(k)
        return Diff(a, b, onlyA.sorted(), onlyB.sorted(), newerA.sorted(), newerB.sorted(), same)
    }

    /**
     * Zkopíruje ze zdroje do cíle, co v cíli chybí nebo je starší.
     * deleteExtra: co je jen v cíli, jde do koše. Vrací [zkopírováno, odstraněno].
     */
    fun sync(d: Diff, fromA: Boolean, deleteExtra: Boolean, roots: List<File>, p: Progress): IntArray {
        val src = if (fromA) d.a else d.b
        val dst = if (fromA) d.b else d.a
        val copy = if (fromA) d.onlyA + d.newerA else d.onlyB + d.newerB
        val extra = if (fromA) d.onlyB else d.onlyA
        val c = FileOps.Counter(copy.sumOf { File(src, it).length() })
        var copied = 0
        for (rel in copy) {
            p.check()
            val t = File(dst, rel)
            t.parentFile?.mkdirs()
            FileOps.copyFile(File(src, rel), t, p, c)
            copied++
        }
        var removed = 0
        if (deleteExtra && extra.isNotEmpty()) {
            val files = extra.map { File(dst, it) }
            removed = files.size - Trash.move(files, roots, p)
        }
        return intArrayOf(copied, removed)
    }
}
