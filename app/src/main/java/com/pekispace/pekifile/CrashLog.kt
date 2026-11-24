package com.pekispace.pekifile

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Záznamy pádů a chyb – jen do souborů v aplikaci, nic se neodesílá. */
object CrashLog {
    private const val KEEP = 30

    private fun dir(ctx: Context) = File(ctx.filesDir, "crash").apply { mkdirs() }

    fun install(app: Application) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write(app, e, "Pád ve vlákně ${t.name}", crash = true) }
            prev?.uncaughtException(t, e)
        }
    }

    fun log(ctx: Context, e: Throwable, context: String) {
        runCatching { write(ctx, e, context, crash = false) }
    }

    private fun write(ctx: Context, e: Throwable, context: String, crash: Boolean) {
        val ts = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date())
        val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val text = buildString {
            append("PekiFile ").append(ver).append('\n')
            append("Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append("), ")
            append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append(ts).append('\n').append(context).append("\n\n").append(sw)
        }
        val d = dir(ctx)
        File(d, "${if (crash) "pad" else "chyba"}_$ts.txt").writeText(text)
        d.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
        if (crash) ctx.getSharedPreferences("pekifile", Context.MODE_PRIVATE).edit().putBoolean("crashed", true).commit()
    }

    fun files(ctx: Context): List<File> = dir(ctx).listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()

    /** true, pokud aplikace minule spadla (a příznak shodí). */
    fun consumeCrashFlag(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences("pekifile", Context.MODE_PRIVATE)
        val v = sp.getBoolean("crashed", false)
        if (v) sp.edit().putBoolean("crashed", false).apply()
        return v
    }

    fun clear(ctx: Context) {
        dir(ctx).listFiles()?.forEach { it.delete() }
    }
}
