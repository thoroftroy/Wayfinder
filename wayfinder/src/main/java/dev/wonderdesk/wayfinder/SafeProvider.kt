package dev.wonderdesk.wayfinder

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import dev.wonderdesk.shared.*
import java.io.File

/**
 * Lets Wayfinder's own player read a video or song in the Safe folder a piece at a time, decrypted in memory as it plays. No readable
 * copy is ever written, and a long video starts at once. Not exported: another app can open only what you shared with it, and only until
 * the Safe folder locks (see [SafeWatch]).
 */
class SafeProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val c = context!!
        val r = try { Safe.reader(c, uri.lastPathSegment!!) } catch (e: Exception) { throw java.io.FileNotFoundException(e.message) }
        val lock = Safe.locks
        val cb = object : ProxyFileDescriptorCallback() {
            override fun onGetSize() = r.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try { check(Safe.unlocked && Safe.locks == lock); Safe.touch(); r.read(offset, size, data) } catch (e: Exception) { throw ErrnoException("read", OsConstants.EIO) }
            override fun onRelease() = r.close()
        }
        return c.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, cb, handler)
    }
    private fun item(u: Uri) = if (Safe.unlocked) runCatching { Safe.items(context!!).firstOrNull { it.id == u.lastPathSegment } }.getOrNull() else null
    override fun getType(uri: Uri): String? = item(uri)?.let { File(it.name).mime() }
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): android.database.Cursor? {
        val i = item(u) ?: return null
        val cols = p ?: arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)
        return android.database.MatrixCursor(cols).apply { addRow(cols.map { when (it) { android.provider.OpenableColumns.DISPLAY_NAME -> i.name; android.provider.OpenableColumns.SIZE -> i.size; "mime_type" -> File(i.name).mime(); else -> null } }) }
    }

    /** What an app that edits an item may still do for it. Given only to an app that holds write access to that item at that moment. */
    private class Pass(val id: String, val uid: Int, val locks: Int)
    private val passes = java.util.concurrent.ConcurrentHashMap<String, Pass>()

    /**
     * How Memories puts an edited photo or video back. "edit" gives a pass for the item, if the caller was lent it for editing; "stay" keeps
     * the Safe folder unlocked while it is being edited; "save" encrypts a finished file into the Safe folder. Nothing here reads anything out.
     */
    override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
        val c = context!!; val uid = android.os.Binder.getCallingUid(); val u = Uri.parse(arg ?: return null); val id = u.lastPathSegment ?: return null
        fun answer(error: String?) = android.os.Bundle().apply { putBoolean("ok", error == null); putString("error", error) }
        if (method == "edit") {
            if (u.authority != "${c.packageName}.safe" || c.checkCallingUriPermission(u, android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) throw SecurityException("Not lent for editing")
            val key = java.util.UUID.randomUUID().toString(); passes[key] = Pass(id, uid, Safe.locks); if (Safe.unlocked) Safe.touch()
            return android.os.Bundle().apply { putString("pass", key) }
        }
        val pass = extras?.getString("pass")?.let { passes[it] }
        if (pass == null || pass.uid != uid || pass.id != id) throw SecurityException("Not lent for editing")
        return when (method) {
            // Once you locked it, a file that is still open elsewhere doesn't hold it open the next time.
            "stay" -> { if (Safe.unlocked && pass.locks == Safe.locks) Safe.touch(); answer(null).apply { putBoolean("locked", !Safe.unlocked) } }
            "save" -> {
                if (!Safe.unlocked) return answer("The Safe folder is locked. Unlock it in Wayfinder and save again")
                extras.classLoader = ParcelFileDescriptor::class.java.classLoader
                @Suppress("DEPRECATION") val fd = extras.getParcelable<ParcelFileDescriptor>("file") ?: return answer("There was nothing to save")
                // The work is Wayfinder's own from here on, not the caller's.
                val me = android.os.Binder.clearCallingIdentity()
                try { fd.use { Safe.put(c, id, extras.getString("name").orEmpty(), java.io.FileInputStream(it.fileDescriptor), it.statSize, extras.getBoolean("replace")) }; answer(null) }
                catch (e: Exception) { answer(e.message ?: "Couldn't save it") } finally { android.os.Binder.restoreCallingIdentity(me) }
            }
            else -> null
        }
    }
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        private val handler by lazy { Handler(HandlerThread("safe-read").apply { start() }.looper) }
        fun uri(c: Context, item: Safe.Item) = uri(c, item.id)
        fun uri(c: Context, id: String): Uri = Uri.parse("content://${c.packageName}.safe/$id")
    }
}

/** Keeps a password field away from every autofill service (Vault's too), so nothing offers to save or fill the Safe folder's password. */
@Composable
fun NoAutofill() {
    val v = LocalView.current
    SideEffect { v.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS; v.rootView.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS }
}

/** No screenshots, and a blank card in Recents, while something from the Safe folder is on screen. */
@Composable
fun Unseen(on: Boolean) {
    val w = (LocalContext.current as? Activity)?.window ?: return
    DisposableEffect(on) {
        if (on) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (on) w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/**
 * "Move to Safe folder" from another Wonderdesk app (Memories): the photos and videos come as links. It always asks first, so another app
 * can't make files disappear by itself, and it returns OK only when every one is encrypted and gone from the gallery.
 */
class SafeAddActivity : WonderActivity() {
    @Composable override fun Content() {
        val context = LocalContext.current
        val uris = remember { buildList { intent.clipData?.let { d -> for (i in 0 until d.itemCount) d.getItemAt(i).uri?.let { add(it) } }; if (isEmpty()) intent.data?.let { add(it) } }.distinct() }
        val files = remember { uris.mapNotNull { fileOf(context, it) } }
        var stage by remember { mutableStateOf(when { !android.os.Environment.isExternalStorageManager() -> "access"; files.isEmpty() -> "none"; else -> "ask" }) }
        var job by remember { mutableStateOf<Jobs.Job?>(null) }
        fun close(ok: Boolean) { setResult(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED); finish() }
        fun start() { stage = "work"; job = Jobs.enqueue(context, "Move to Safe folder") { j -> Safe.add(context, files, j); MediaScan.flush(context) } }
        val n = files.size; val what = if (n == 1) "“${files[0].name}”" else "$n items"
        LaunchedEffect(job?.state) { if (job?.state == "done") { android.widget.Toast.makeText(context, "Moved $what to the Safe folder", android.widget.Toast.LENGTH_SHORT).show(); close(true) } }
        Unseen(true)
        when (stage) {
            // Not ConfirmDialog: that one dismisses before it confirms, which closed this window and reported "cancelled".
            "ask" -> WonderDialog(onDismissRequest = { close(false) }, title = { Text("Move $what to the Safe folder?") }, text = { Text("Encrypted with the Safe folder's password and removed from Memories and every other app. You find ${if (n == 1) "it" else "them"} in Wayfinder, under Safe folder.") },
                confirmButton = { TextButton(onClick = { if (Safe.unlocked) start() else stage = "password" }) { Text("Move") } },
                dismissButton = { TextButton(onClick = { close(false) }) { Text("Cancel") } })
            "password" -> SafePasswordDialog(onDismiss = { if (stage == "password") close(false) }) { start() }
            "access" -> ConfirmDialog("Wayfinder needs access to your files", "Allow “All files access” for Wayfinder once, then try again.", "Open settings", onConfirm = {
                runCatching { startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }; close(false) }, onDismiss = { close(false) })
            "none" -> ConfirmDialog("Nothing to move", "Only photos and videos on this phone can go to the Safe folder.", "OK", onConfirm = { close(false) }, onDismiss = { close(false) })
            else -> WonderDialog(onDismissRequest = { }, title = { Text(if (job?.state == "failed") "Couldn't move everything" else "Moving to the Safe folder") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val pr = job?.progress
                    if (job?.state == "failed") Text(job?.error ?: "Something went wrong")
                    else { Text(pr?.current ?: "Encrypting"); LinearProgressIndicator(progress = { if (pr == null || pr.total <= 0) 0f else (pr.done.toFloat() / pr.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) }
                }
            }, confirmButton = { TextButton(onClick = { if (job?.state == "running" || job?.state == "waiting") { job?.let { Jobs.cancel(it) }; close(false) } else close(false) }) { Text(if (job?.state == "failed" || job?.state == "cancelled") "Close" else "Cancel") } })
        }
    }

    companion object {
        /** The file behind a gallery link. Only real files in shared storage: nothing inside an app's own folder. */
        fun fileOf(c: Context, u: Uri): File? {
            if (u.scheme != "content" || u.authority != MediaStore.AUTHORITY) return null
            val path = runCatching { c.contentResolver.query(MediaStore.Files.getContentUri("external", ContentUris.parseId(u)), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: return null
            return File(path).takeIf { it.isFile && it.path.startsWith("/storage/") }
        }
    }
}
