package dev.wonderdesk.wayfinder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * File work that runs in the background: copy, move, delete, compress, extract, network transfers and
 * the Safe folder. Jobs run one after another, keep going when you leave the app, show progress in a
 * notification with Cancel, and never block the screen.
 */
object Jobs {
    class Job(val id: Int, val label: String, val work: (Job) -> Unit) {
        var progress by mutableStateOf<Progress?>(null)
        var state by mutableStateOf("waiting")   // waiting | running | done | failed | cancelled
        var error by mutableStateOf<String?>(null)
        var startedAt = 0L
        internal var onFinished: (() -> Unit)? = null
        internal fun finish() {
            val callback = onFinished
            onFinished = null
            callback?.let { runCatching(it) }
        }
        @Volatile var cancelled = false
        fun report(p: Progress) { progress = p; Ops.cancel = cancelled; if (cancelled) throw Cancelled() }
        fun check() { if (cancelled) throw Cancelled() }
        /** Rough time left from the speed so far. */
        val remaining: Long? get() {
            val p = progress ?: return null
            if (p.done <= 0 || startedAt == 0L) return null
            val el = System.currentTimeMillis() - startedAt
            return ((p.total - p.done) * el / p.done).takeIf { el > 1500 }
        }
    }

    val all = mutableStateListOf<Job>()
    val active: List<Job> get() = all.filter { it.state == "waiting" || it.state == "running" }
    /** Called on the main thread when a job ends (for refreshing lists and toasts). */
    val listeners = mutableListOf<(Job) -> Unit>()
    private var nextId = 1
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: kotlinx.coroutines.Job? = null

    fun enqueue(c: Context, label: String, onFinished: () -> Unit = {}, work: (Job) -> Unit): Job {
        val j = Job(nextId++, label, work)
        j.onFinished = onFinished
        all.add(j)
        all.removeAll { it.state in setOf("done", "failed", "cancelled") && all.indexOf(it) < all.size - 20 }
        // A plain start from the visible app; startForegroundService closes the app if the main thread stalls before
        // the notification is up. If Android refuses, the work still runs while Wayfinder is open.
        runCatching { c.startService(Intent(c, JobService::class.java)) }
        if (worker?.isActive != true) worker = scope.launch { run(c.applicationContext) }
        return j
    }

    fun cancel(j: Job) {
        j.cancelled = true
        if (j.state == "waiting") { j.state = "cancelled"; j.finish() }
        else if (j.state == "running") Ops.cancel = true
    }
    /** Android's background-time budget is shared by all data-sync jobs. Don't start the next one after it expires. */
    fun timeout() {
        active.forEach { j ->
            val waiting = j.state == "waiting"
            j.cancelled = true
            j.error = "Android stopped background file work after its time limit. Open Wayfinder to try again."
            j.state = "cancelled"
            if (waiting) j.finish()
        }
        Ops.cancel = true
    }
    fun clearFinished() { all.removeAll { it.state in setOf("done", "failed", "cancelled") } }

    private suspend fun run(c: Context) {
        try {
            while (true) {
                val j = all.firstOrNull { it.state == "waiting" } ?: break
                j.state = "running"; j.startedAt = System.currentTimeMillis(); Ops.cancel = false
                JobService.update(c)
                val r = withContext(Dispatchers.IO) { runCatching { j.check(); j.work(j) } }
                j.state = when { j.cancelled || r.exceptionOrNull() is Cancelled -> "cancelled"; r.isSuccess -> "done"; else -> "failed" }
                if (j.error == null) j.error = r.exceptionOrNull()?.takeIf { it !is Cancelled }?.let { it.message ?: it.javaClass.simpleName }
                j.finish()
                Ops.cancel = false
                MediaScan.flush(c)   // new, moved or removed files show up in Memories and every other gallery right away
                listeners.toList().forEach { listener -> runCatching { listener(j) } }
                JobService.update(c)
            }
        } finally {
            JobService.finish(c)
        }
    }
}

/** Keeps file jobs alive in the background, with a progress notification and Cancel. */
class JobService : Service() {
    companion object {
        private const val CH = "file-jobs"
        private const val ID = 31
        private var instance: JobService? = null

        fun update(c: Context) = instance?.post()
        fun finish(c: Context) { instance?.let { s ->
            if (Jobs.active.isNotEmpty()) return
            val last = Jobs.all.lastOrNull()
            s.stop()
            if (last != null && last.state != "cancelled") {
                val n = Notification.Builder(s, CH).setSmallIcon(if (last.state == "done") android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                    .setContentTitle(if (last.state == "done") "${last.label} finished" else "${last.label} didn't finish").setContentText(last.error ?: "Tap to open Wayfinder")
                    .setContentIntent(PendingIntent.getActivity(s, 1, Intent(s, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).setTimeoutAfter(10_000).build()
                runCatching { s.getSystemService(NotificationManager::class.java).notify(ID + 1, n) }
            }
        } }
    }

    private var wake: PowerManager.WakeLock? = null
    private var lastPost = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            if (instance !== this@JobService) return
            if (Jobs.active.isEmpty()) { finish(this@JobService); return }
            post()
            handler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate(); instance = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH, "File operations", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        if (intent?.action == "cancel") Jobs.all.firstOrNull { it.state == "running" }?.let { Jobs.cancel(it) }
        // A fast job can finish before Android delivers this start. Never promote an empty queue.
        if (Jobs.active.isEmpty()) { stop(); return START_NOT_STICKY }
        val n = build()
        runCatching { if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n) }
            .onFailure { stop(); return START_NOT_STICKY }
        if (wake?.isHeld != true) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wayfinder:jobs").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        // One main-thread ticker, even if several starts arrive for queued jobs.
        handler.removeCallbacks(refresh)
        handler.post(refresh)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Jobs.timeout()
        // Stop immediately; a blocked file/network operation must not hold up Android's deadline.
        stop()
        val n = Notification.Builder(this, CH).setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("File work stopped")
            .setContentText("Android's background time limit was reached. Open Wayfinder to try again.")
            .setContentIntent(PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).build()
        runCatching { getSystemService(NotificationManager::class.java).notify(ID + 1, n) }
    }

    private fun release() {
        handler.removeCallbacks(refresh)
        if (instance === this) instance = null
        runCatching { dev.wonderdesk.shared.WonderAssist.clear(this, "wayfinder", "job") }
        runCatching { if (wake?.isHeld == true) wake?.release() }
        wake = null
    }

    private fun stop() {
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun build(): Notification {
        val j = Jobs.all.firstOrNull { it.state == "running" } ?: Jobs.active.firstOrNull()
        val p = j?.progress
        val waiting = Jobs.active.size - 1
        val cancel = PendingIntent.getService(this, 2, Intent(this, JobService::class.java).setAction("cancel"), PendingIntent.FLAG_IMMUTABLE)
        val pct = p?.let { (it.done * 100 / it.total.coerceAtLeast(1)).toInt().coerceIn(0, 100) }
        val left = j?.remaining?.let { ms -> " · " + if (ms > 90_000) "${ms / 60_000} min left" else "${(ms / 1000).coerceAtLeast(1)} s left" } ?: ""
        return Notification.Builder(this, CH).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle((j?.label ?: "Working") + (pct?.let { " · $it%" } ?: ""))
            .setContentText((p?.let { "${dev.wonderdesk.shared.formatBytes(it.done)} of ${dev.wonderdesk.shared.formatBytes(it.total)} · ${it.current}" } ?: "Starting ${j?.label}") + left + if (waiting > 0) " · $waiting more waiting" else "")
            .setProgress(100, pct ?: 0, pct == null).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build()).build()
    }

    fun post() {
        val now = System.currentTimeMillis(); if (now - lastPost < 400) return; lastPost = now
        if (Jobs.active.isEmpty()) return
        runCatching { getSystemService(NotificationManager::class.java).notify(ID, build()) }
        card()
    }

    /** The same job, with its Cancel button, on the Wonderdesk Launcher's floating button. */
    private fun card() {
        val j = Jobs.all.firstOrNull { it.state == "running" } ?: Jobs.active.firstOrNull() ?: return
        val p = j.progress
        val pct = p?.let { (it.done * 100 / it.total.coerceAtLeast(1)).toInt().coerceIn(0, 100) } ?: -1
        val cancel = PendingIntent.getService(this, 2, Intent(this, JobService::class.java).setAction("cancel"), PendingIntent.FLAG_IMMUTABLE)
        dev.wonderdesk.shared.WonderAssist.post(this, "wayfinder", "job", j.label + (if (pct >= 0) " · $pct%" else ""), p?.let { "${dev.wonderdesk.shared.formatBytes(it.done)} of ${dev.wonderdesk.shared.formatBytes(it.total)}" },
            listOf("Cancel" to cancel), PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE), ongoing = true, progress = pct)
    }

    override fun onDestroy() { release(); super.onDestroy() }
}


/** Tells Android's media library about files that were saved, moved or removed, so photos and videos appear (or go) in Memories and other apps without waiting. */
object MediaScan {
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<String>()
    fun add(f: java.io.File) { if (f.isDirectory) f.walkTopDown().filter { it.isFile }.forEach { pending.add(it.path) } else pending.add(f.path) }
    /** For something that no longer exists (a moved or deleted original): scanning its old path removes it from the library. */
    fun gone(path: String) { pending.add(path) }
    fun flush(c: Context) {
        val paths = generateSequence { pending.poll() }.distinct().toList()
        if (paths.isNotEmpty()) runCatching { android.media.MediaScannerConnection.scanFile(c.applicationContext, paths.toTypedArray(), null, null) }
    }
}
