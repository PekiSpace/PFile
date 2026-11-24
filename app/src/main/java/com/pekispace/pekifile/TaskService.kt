package com.pekispace.pekifile

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Drží proces naživu, dokud běží operace se soubory (kopírování, rozbalování…),
 * a ukazuje průběh v oznámení. Spouští se až po chvíli, krátké operace ho nepotřebují.
 */
class TaskService : Service() {

    companion object {
        private const val CHANNEL = "tasks"
        private const val ID = 4242
        private const val ACTION_CANCEL = "com.pekispace.pekifile.CANCEL_TASKS"
        private const val START_DELAY = 1500L

        private class Job(val title: String, val p: Progress) {
            @Volatile var text = ""
            @Volatile var done = 0L
            @Volatile var total = 0L
        }

        private val jobs = CopyOnWriteArrayList<Job>()
        private val main = Handler(Looper.getMainLooper())
        private var started = false
        private var wake: PowerManager.WakeLock? = null
        @Volatile private var lastNotify = 0L

        fun begin(ctx: Context, title: String, p: Progress) {
            val app = ctx.applicationContext
            jobs.add(Job(title, p))
            if (wake == null) {
                wake = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PekiFile:task")
                    .apply {
                        setReferenceCounted(false)
                        acquire(6 * 3600 * 1000L)
                    }
            }
            main.postDelayed({
                if (jobs.isNotEmpty() && !started) {
                    started = runCatching {
                        ContextCompat.startForegroundService(app, Intent(app, TaskService::class.java))
                    }.isSuccess
                }
            }, START_DELAY)
        }

        fun progress(ctx: Context, p: Progress, text: String, done: Long, total: Long) {
            val job = jobs.firstOrNull { it.p === p } ?: return
            job.text = text
            job.done = done
            job.total = total
            val now = SystemClock.uptimeMillis()
            if (!started || now - lastNotify < 1000) return
            lastNotify = now
            notifyNow(ctx.applicationContext)
        }

        fun end(ctx: Context, p: Progress) {
            val app = ctx.applicationContext
            jobs.removeAll { it.p === p }
            if (jobs.isNotEmpty()) return
            wake?.let { if (it.isHeld) it.release() }
            wake = null
            // zastavit až po chvíli – nesmí se to potkat se startem služby
            main.postDelayed({
                if (jobs.isEmpty() && started) {
                    app.stopService(Intent(app, TaskService::class.java))
                    started = false
                    NotificationManagerCompat.from(app).cancel(ID)
                }
            }, 2500)
        }

        private fun ensureChannel(ctx: Context) {
            NotificationManagerCompat.from(ctx).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName("Operace se soubory")
                    .build()
            )
        }

        private fun build(ctx: Context): Notification {
            ensureChannel(ctx)
            val job = jobs.firstOrNull()
            val title = (job?.title ?: "PekiFile") + if (jobs.size > 1) " (+${jobs.size - 1})" else ""
            val cancel = PendingIntent.getService(
                ctx, 0,
                Intent(ctx, TaskService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            val open = launch?.let {
                PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val total = job?.total ?: 0L
            val pct = if (total > 0) ((job?.done ?: 0L) * 1000 / total).toInt().coerceIn(0, 1000) else 0
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(job?.text ?: "")
                .setProgress(1000, pct, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(open)
                .addAction(0, "Zrušit", cancel)
                .build()
        }

        private fun notifyNow(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            runCatching { NotificationManagerCompat.from(ctx).notify(ID, build(ctx)) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            jobs.forEach { it.p.cancelled = true }
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, ID, build(this),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )
        if (jobs.isEmpty()) {
            started = false
            stopSelf()
        }
        return START_NOT_STICKY
    }
}
