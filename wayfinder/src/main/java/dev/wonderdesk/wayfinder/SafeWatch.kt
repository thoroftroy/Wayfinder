package dev.wonderdesk.wayfinder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.*
import dev.wonderdesk.shared.*

/**
 * As long as the Safe folder is unlocked there is a notification that says so, and who can open what. Its Lock button, or swiping it
 * away, locks the Safe folder at once: the key is forgotten, every app that was given a file loses it, and open files stop reading.
 * When the Safe folder locks by itself (five minutes without use) the notification goes too, so it is there exactly while it is open.
 */
class SafeWatch : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { if (Safe.unlocked) main.postDelayed(this, 3000) else Safe.lock() } }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == LOCK) Safe.lock()
        if (!Safe.unlocked) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        val n = notice(this)
        runCatching { if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n) }
            .onFailure { runCatching { getSystemService(NotificationManager::class.java).notify(ID, n) } }
        main.removeCallbacks(tick); main.postDelayed(tick, 3000)
        return START_NOT_STICKY
    }

    override fun onDestroy() { main.removeCallbacks(tick); super.onDestroy() }

    companion object {
        private const val CH = "safe_open"; private const val ID = 7301
        const val LOCK = "dev.wonderdesk.wayfinder.SAFE_LOCK"
        const val ASK = "dev.wonderdesk.wayfinder.SAFE_ASK"
        const val STATE = "dev.wonderdesk.wayfinder.SAFE_STATE"

        /** Goes up whenever the Safe folder is locked, unlocked or shared from; screens follow it. */
        var changes by mutableIntStateOf(0); private set
        /** What other apps can open right now: the link, the file's name and the app. */
        class Shared(val uri: Uri, val name: String, val app: String)
        private val shared = ArrayList<Shared>()
        fun given() = synchronized(shared) { shared.toList() }

        fun opened(c: Context) { update(c) }

        /** Called by [Safe.lock]: takes back every file and removes the notification. */
        fun locked(c: Context) {
            synchronized(shared) { shared.forEach { s -> runCatching { c.revokeUriPermission(s.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }; shared.clear() }
            runCatching { c.stopService(Intent(c, SafeWatch::class.java)) }
            runCatching { c.getSystemService(NotificationManager::class.java).cancel(ID) }
            told(c)
        }

        /** Something in the Safe folder is new or different. */
        fun stored(c: Context) = told(c)

        private fun update(c: Context) { runCatching { c.startService(Intent(c, SafeWatch::class.java)) }.onFailure { runCatching { c.getSystemService(NotificationManager::class.java).notify(ID, notice(c)) } }; told(c) }

        private fun told(c: Context) { Handler(Looper.getMainLooper()).post { changes++ }; tell(c) }

        /** Tells the Launcher's floating button. Only whether it is open and to which apps, never file names. */
        fun tell(c: Context) {
            val apps = given().map { it.app }.distinct()
            runCatching { c.sendBroadcast(Intent(STATE).setPackage("dev.wonderdesk.launcher").putExtra("setUp", Safe.isSetUp(c)).putExtra("unlocked", Safe.unlocked).putExtra("files", given().size).putExtra("apps", apps.toTypedArray())) }
        }

        /** Hands an item to an app of your choice. It reads the encrypted file through Wayfinder, so it only works while unlocked. */
        fun share(c: Context, item: Safe.Item) {
            val uri = SafeProvider.uri(c, item)
            val send = Intent(Intent.ACTION_SEND).setType(java.io.File(item.name).mime()).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri("", uri)
            val chosen = PendingIntent.getBroadcast(c, item.id.hashCode(), Intent(c, SafeShareReceiver::class.java).setData(uri).putExtra("name", item.name),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            c.launchSafely(Intent.createChooser(send, "Share until the Safe folder locks", chosen.intentSender)) {}
        }

        fun gave(c: Context, uri: Uri, name: String, pkg: String) {
            if (!Safe.unlocked) return
            val label = runCatching { c.packageManager.getApplicationInfo(pkg, 0).loadLabel(c.packageManager).toString() }.getOrDefault(pkg)
            synchronized(shared) { shared.removeAll { it.uri == uri && it.app == label }; shared.add(Shared(uri, name, label)) }
            Safe.touch(); update(c)
        }

        private fun notice(c: Context): Notification {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Safe folder is unlocked", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Stays while the Safe folder is unlocked. Swipe it away or tap Lock to lock it"; setSound(null, null); enableVibration(false); setShowBadge(false) })
            val g = given(); val apps = g.map { it.app }.distinct()
            val text = if (g.isEmpty()) "Only Wayfinder can open the files in it. Swipe away or tap Lock to lock it."
                else "${apps.joinToString(" and ")} can open ${if (g.map { it.uri }.distinct().size == 1) "“${g[0].name}”" else "${g.map { it.uri }.distinct().size} files"}. Swipe away or tap Lock to stop that."
            val lock = PendingIntent.getService(c, 1, Intent(c, SafeWatch::class.java).setAction(LOCK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java).putExtra("tab", "safe").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            fun base() = Notification.Builder(c, CH).setSmallIcon(android.R.drawable.ic_lock_idle_lock).setContentTitle(if (g.isEmpty()) "Safe folder is unlocked" else "Safe folder is unlocked and shared")
                .setColor(0xFFE5483C.toInt()).setShowWhen(false).setOnlyAlertOnce(true)
            // Not "ongoing": Android then lets you swipe it away, and that locks.
            return base().setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setDeleteIntent(lock)
                .addAction(Notification.Action.Builder(null, "Lock", lock).build()).setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(base().build())
                .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }.build()
        }
    }
}

/** Android says which app was picked for a file from the Safe folder. */
class SafeShareReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        @Suppress("DEPRECATION") val to = i.getParcelableExtra<ComponentName>(Intent.EXTRA_CHOSEN_COMPONENT) ?: return
        SafeWatch.gave(c, i.data ?: return, i.getStringExtra("name").orEmpty(), to.packageName)
    }
}

/** The Launcher's floating button asks how the Safe folder is, or locks it. Unlocking always goes through the password window. */
class SafeControlReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { if (i.action == SafeWatch.LOCK) Safe.lock(c) else SafeWatch.tell(c) }
}

/** Only the password window, over whatever you were doing. */
class SafeUnlockActivity : WonderActivity() {
    @Composable override fun Content() {
        // Close the keyboard and drop the screenshot protection first, then the window: closed in one go, Android left the hidden keyboard
        // marked as protected, and screenshots and recordings of other apps stayed black for a while.
        var closing by remember { mutableStateOf(Safe.unlocked) }
        Unseen(!closing)
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        LaunchedEffect(closing) { if (closing) { keyboard?.hide(); kotlinx.coroutines.delay(350); finish() } }
        if (!closing) SafePasswordDialog(onDismiss = { closing = true }) {
            android.widget.Toast.makeText(this, "Safe folder unlocked", android.widget.Toast.LENGTH_SHORT).show(); closing = true
        }
    }
}
