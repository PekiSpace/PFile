package com.pekispace.pekifile

import android.os.Handler
import android.os.SystemClock

class CancelledException : RuntimeException("Zrušeno")

/** Hlášení průběhu z pracovního vlákna do UI, se zrušením. */
class Progress(private val handler: Handler, private val sink: (String, Long, Long) -> Unit) {
    @Volatile
    var cancelled = false
    private var last = 0L

    fun update(text: String, done: Long, total: Long, force: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - last < 120) return
        last = now
        handler.post { sink(text, done, total) }
    }

    fun check() {
        if (cancelled) throw CancelledException()
    }
}
