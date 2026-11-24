package com.pekispace.pekifile

import android.content.Context
import android.os.Environment
import java.io.File

object Storage {
    val internal: File get() = Environment.getExternalStorageDirectory()

    /** Interní úložiště + SD karty / USB disky. */
    fun roots(ctx: Context): List<File> {
        val list = ArrayList<File>()
        list.add(internal)
        ctx.getExternalFilesDirs(null).filterNotNull().forEach {
            val f = File(it.path.substringBefore("/Android/data"))
            if (list.none { x -> x.path == f.path }) list.add(f)
        }
        return list
    }
}
