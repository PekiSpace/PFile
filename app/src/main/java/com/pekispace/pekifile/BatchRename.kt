package com.pekispace.pekifile

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Šablona: {name} název bez přípony, {n} pořadové číslo, {ext} přípona, {date} datum změny.
 * Když šablona {ext} neobsahuje, přípona se přidá sama. Najít/nahradit jde na výsledný název.
 */
object BatchRename {
    fun plan(files: List<File>, template: String, find: String, replace: String, start: Int): List<Pair<File, String>> {
        val tpl = template.ifEmpty { "{name}" }
        val digits = (start + files.size - 1).toString().length
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val hasExt = tpl.contains("{ext}")
        return files.mapIndexed { i, f ->
            val dot = if (f.isDirectory) -1 else f.name.lastIndexOf('.')
            val base = if (dot > 0) f.name.substring(0, dot) else f.name
            val ext = if (dot > 0) f.name.substring(dot + 1) else ""
            var n = tpl
                .replace("{name}", base)
                .replace("{n}", (start + i).toString().padStart(digits, '0'))
                .replace("{date}", df.format(Date(f.lastModified())))
                .replace("{ext}", ext)
            if (!hasExt && ext.isNotEmpty()) n = "$n.$ext"
            if (find.isNotEmpty()) n = n.replace(find, replace)
            f to n.trim()
        }
    }

    /** Dvoufázově přes dočasná jména, takže zvládne i prohození názvů. Vrací počet přejmenovaných. */
    fun apply(plan: List<Pair<File, String>>, p: Progress): Int {
        val todo = plan.filter { (f, n) -> f.name != n }
        if (todo.isEmpty()) return 0
        val moving = todo.map { it.first.path }.toSet()
        val seen = HashSet<String>()
        for ((f, n) in todo) {
            if (!FileOps.validName(n)) throw IOException("Neplatný název: „$n“")
            if (!seen.add("${f.parent}/$n".lowercase(Locale.ROOT))) throw IOException("Dvakrát stejný název: „$n“")
            val t = File(f.parentFile, n)
            if (t.exists() && t.path !in moving && !t.path.equals(f.path, ignoreCase = true)) {
                throw IOException("Už existuje: „$n“")
            }
        }
        val temps = ArrayList<Pair<File, File>>()
        try {
            todo.forEachIndexed { i, (f, _) ->
                p.check()
                val tmp = File(f.parentFile, ".pekiren_${i}_${System.nanoTime()}")
                if (!f.renameTo(tmp)) throw IOException("Nejde přejmenovat „${f.name}“")
                temps.add(tmp to f)
            }
        } catch (e: Exception) {
            temps.forEach { (tmp, orig) -> tmp.renameTo(orig) }
            throw e
        }
        var done = 0
        todo.forEachIndexed { i, (_, name) ->
            val (tmp, orig) = temps[i]
            p.update(name, 0, 0)
            if (tmp.renameTo(File(orig.parentFile, name))) done++ else tmp.renameTo(orig)
        }
        return done
    }
}
