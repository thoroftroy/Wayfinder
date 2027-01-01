@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.wonderdesk.wayfinder

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.compose.ui.graphics.asImageBitmap
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.wonderdesk.shared.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** Remote items waiting to be downloaded into a phone folder (set from the network browser). */
data class NetClip(val server: NetServer, val entries: List<NetEntry>)
var netClip by mutableStateOf<NetClip?>(null)

/** A paired Ripple computer Wayfinder may browse. Access comes from a persisted system
 *  folder grant (picked once in the system picker), never from querying Ripple's provider
 *  directly. Android forbids apps from reading another app's DocumentsProvider that way. */
data class RippleComputer(val fp: String, val name: String, val summary: String, val docId: String, val tree: String, val home: String = "", val shared: String = "") {
    companion object {
        val Saver = androidx.compose.runtime.saveable.listSaver<RippleComputer?, String>(
            save = { r -> if (r == null) emptyList() else listOf(r.fp, r.name, r.summary, r.docId, r.tree, r.home, r.shared) },
            restore = { l -> if (l.size == 7) RippleComputer(l[0], l[1], l[2], l[3], l[4], l[5], l[6]) else null })
    }
}

object RippleShare {
    const val AUTHORITY = "dev.wonderdesk.ripple.files"
    const val PKG = "dev.wonderdesk.ripple"

    fun isInstalled(c: Context): Boolean = runCatching {
        c.packageManager.getPackageInfo(PKG, 0); true
    }.getOrDefault(false) || runCatching {
        c.packageManager.resolveContentProvider(AUTHORITY, 0) != null
    }.getOrDefault(false)

    private fun prefs(c: Context) = c.getSharedPreferences("wayfinder", Context.MODE_PRIVATE)

    /** Computers the user connected (persisted folder grants). */
    fun computers(c: Context): List<RippleComputer> = runCatching {
        org.json.JSONArray(prefs(c).getString("ripple_roots", "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            RippleComputer(o.getString("fp"), o.optString("name", "Computer"), o.optString("summary", "Ripple"), o.getString("doc"), o.getString("tree"))
        } }
    }.getOrDefault(emptyList())

    private fun save(c: Context, list: List<RippleComputer>) = prefs(c).edit().putString("ripple_roots", org.json.JSONArray(list.map {
        org.json.JSONObject().put("fp", it.fp).put("name", it.name).put("summary", it.summary).put("doc", it.docId).put("tree", it.tree)
    }).toString()).apply()

    /** Remembers a computer picked in the system folder picker, keeping its access grant. */
    fun connect(c: Context, treeUri: android.net.Uri): RippleComputer? = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        c.contentResolver.takePersistableUriPermission(treeUri, flags)
        val docId = DocumentsContract.getDocumentId(treeUri)
        val fp = docId.substringBefore('|')
        val name = runCatching {
            c.contentResolver.query(DocumentsContract.buildDocumentUri(AUTHORITY, docId),
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull().orEmpty().ifBlank { docId.substringAfterLast('/').ifBlank { "Computer" } }
        val rc = RippleComputer(fp, name, "Ripple · stays on your computer", docId, treeUri.toString())
        save(c, (computers(c).filter { it.tree != rc.tree } + rc))
        rc
    }.getOrNull()

    fun forget(c: Context, rc: RippleComputer) {
        runCatching { c.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(rc.tree),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        save(c, computers(c).filter { it.tree != rc.tree })
    }

    /** Opens the computer in Ripple's file browser. */
    fun open(c: Context, fp: String) {
        val explicit = Intent(Intent.ACTION_MAIN)
            .setClassName(PKG, "$PKG.MainActivity")
            .putExtra("computer", fp)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (c.packageManager.resolveActivity(explicit, 0) != null) {
            runCatching { c.startActivity(explicit) }.onSuccess { return }
        }
        runCatching {
            c.startActivity(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Streams a remote file straight to a viewer. No manual download. The file stays on the PC. */
    fun view(c: Context, tree: android.net.Uri, docId: String, mime: String, name: String, edit: Boolean = false): Boolean = runCatching {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        val type = mime.ifBlank { "*/*" }
        val intent = (if (edit) Intent(Intent.ACTION_EDIT) else Intent(Intent.ACTION_VIEW)).setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or if (edit) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        if (!edit && (type.startsWith("video/") || type.startsWith("audio/"))) {
            val direct = Intent(intent).setPackage(if (type.startsWith("video/")) "dev.wonderdesk.memories" else "com.blissplayer.music.debug")
            if (c.packageManager.queryIntentActivities(direct, 0).isNotEmpty()) { c.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return@runCatching true }
        }
        c.startActivity(Intent.createChooser(intent, (if (edit) "Edit " else "Open ") + name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

/** How Wayfinder reaches one computer: the automatic same-key link, or a one-time
 *  system-picker grant (different signer, or Ripple too old for the link provider). */
sealed interface RipplePeer {
    data class Link(val fp: String) : RipplePeer
    data class Grant(val tree: android.net.Uri) : RipplePeer
}
fun RippleComputer.peer(): RipplePeer = if (tree.isBlank()) RipplePeer.Link(fp) else RipplePeer.Grant(android.net.Uri.parse(tree))

/** Direct machine link to Ripple: no picker, no grants. Same signing key only.
 *  Anything else throws SecurityException and callers fall back to the picker flow. */
object RippleLink {
    private const val AUTH = "dev.wonderdesk.ripple.link"

    fun available(c: Context) = c.packageManager.resolveContentProvider(AUTH, 0) != null

    /** Phone side paths stay absolute so the PC never sees a relative path it reads as missing. */
    private fun absPath(p: String): String = when {
        p.isEmpty() || p == "/" -> p.ifEmpty { "/" }
        p.startsWith("/") || p.startsWith("~") -> p
        else -> "/$p"
    }

    private fun compsUri() = android.net.Uri.parse("content://$AUTH/computers")
    private fun lsUri(fp: String, path: String) = android.net.Uri.parse("content://$AUTH").buildUpon()
        .appendPath("computers").appendPath(fp).appendPath("ls").appendQueryParameter("path", path).build()
    /** A link a viewer can read on demand (big files are seekable, so a video starts at once). */
    fun viewUri(fp: String, path: String, name: String, version: String = "") = fileUri(fp, absPath(path), name).buildUpon().apply { if (version.isNotBlank()) appendQueryParameter("v", version) }.build()
    private fun fileUri(fp: String, path: String, name: String = "") = android.net.Uri.parse("content://$AUTH").buildUpon()
        .appendPath("file").appendPath(fp).appendQueryParameter("path", path).appendQueryParameter("name", name).build()

    fun computers(c: Context): List<RippleComputer> {
        val out = mutableListOf<RippleComputer>()
        c.contentResolver.query(compsUri(), null, null, null, null)?.use { cur ->
            val iFp = cur.getColumnIndex("fp"); val iName = cur.getColumnIndex("name")
            val iSum = cur.getColumnIndex("summary"); val iHome = cur.getColumnIndex("home"); val iShared = cur.getColumnIndex("shared")
            while (cur.moveToNext()) {
                val fp = if (iFp >= 0) cur.getString(iFp) else continue
                if (fp.isNullOrBlank()) continue
                // Open straight into the Ripple folder: the daemon creates it, so it always exists.
                val home = (if (iHome >= 0) cur.getString(iHome) else null).orEmpty()
                val shared = (if (iShared >= 0) cur.getString(iShared) else null).orEmpty()
                out += RippleComputer(fp, (if (iName >= 0) cur.getString(iName) else null).orEmpty().ifBlank { "Computer" },
                    (if (iSum >= 0) cur.getString(iSum) else null).orEmpty(), shared.ifBlank { home }.ifBlank { "/" }, "", home, shared)
            }
        } ?: throw java.io.FileNotFoundException("Ripple isn't reachable")
        return out
    }

    fun ls(c: Context, fp: String, path: String, hidden: Boolean = false): List<RippleDoc> {
        val q = absPath(path.ifEmpty { "/" })
        val out = mutableListOf<RippleDoc>()
        c.contentResolver.query(lsUri(fp, q), null, null, null, null)?.use { cur ->
            val iName = cur.getColumnIndex("name"); val iDir = cur.getColumnIndex("dir")
            val iSize = cur.getColumnIndex("size"); val iMod = cur.getColumnIndex("mtime")
            val iHid = cur.getColumnIndex("hidden"); val iPath = cur.getColumnIndex("path")
            while (cur.moveToNext()) {
                val name = if (iName >= 0) cur.getString(iName).orEmpty() else continue
                if (name.isEmpty() || (!hidden && iHid >= 0 && cur.getInt(iHid) != 0)) continue
                val dir = (if (iDir >= 0) cur.getInt(iDir) else 0) != 0
                val p = absPath((if (iPath >= 0) cur.getString(iPath) else null).orEmpty().ifBlank { q.trimEnd('/') + "/" + name })
                val mime = if (dir) android.provider.DocumentsContract.Document.MIME_TYPE_DIR
                    else android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()).orEmpty()
                out += RippleDoc("$fp|$p", name, dir,
                    if (iSize >= 0) cur.getLong(iSize) else 0L, if (iMod >= 0) cur.getLong(iMod) else 0L, mime)
            }
        } ?: throw java.io.FileNotFoundException("Couldn't reach the computer. Open Ripple to reconnect, then try again.")
        return out.sortedWith(compareByDescending<RippleDoc> { it.isDir }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** Everything under [path] with the words in its name. Null: this computer's Ripple is too old to search. */
    fun find(c: Context, fp: String, path: String, query: String): Pair<List<RippleDoc>, Boolean>? {
        val b = c.contentResolver.call(android.net.Uri.parse("content://$AUTH"), "find", null, android.os.Bundle().apply { putString("fp", fp); putString("path", absPath(path)); putString("query", query) }) ?: return null
        b.getString("error")?.let { if (it.startsWith("unknown request")) return null else throw java.io.IOException(it) }
        val a = org.json.JSONArray(b.getString("entries") ?: "[]")
        return (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            val dir = o.optBoolean("dir"); val name = o.getString("name")
            RippleDoc("$fp|" + o.getString("path"), name, dir, o.optLong("size"), o.optLong("mtime"), if (dir) DocumentsContract.Document.MIME_TYPE_DIR else android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()).orEmpty())
        } } to b.getBoolean("more")
    }

    private fun call(c: Context, method: String, fp: String, path: String, to: String? = null): android.os.Bundle? {
        val b = android.os.Bundle().apply { putString("fp", fp); putString("path", path); if (to != null) putString("to", to) }
        return c.contentResolver.call(android.net.Uri.parse("content://$AUTH"), method, null, b)
            ?: throw java.io.FileNotFoundException("Ripple didn't answer")
    }

    fun mkdir(c: Context, fp: String, parent: String, name: String) { call(c, "mkdir", fp, absPath(parent.trimEnd('/') + "/" + name)) }
    fun rename(c: Context, fp: String, docId: String, name: String) { call(c, "mv", fp, absPath(docId.substringAfter('|')), absPath(docId.substringAfterLast('/').let { docId.substringBeforeLast('/') + "/" + name })) }
    fun delete(c: Context, fp: String, doc: RippleDoc) { call(c, "rm", fp, absPath(doc.id.substringAfter('|'))) }

    /** Copies ("cp"), moves ("mv"), deletes ("rm"), zips or unzips many things, whole folders too. The computer does it; this waits and reports. */
    fun job(c: Context, fp: String, kind: String, paths: List<String>, to: String?, report: (Progress) -> Unit) {
        fun ask(method: String, b: android.os.Bundle): org.json.JSONObject {
            b.putString("fp", fp)
            val a = c.contentResolver.call(android.net.Uri.parse("content://$AUTH"), method, null, b) ?: throw java.io.IOException("Update Ripple on this phone to do this")
            return org.json.JSONObject(a.getString("reply") ?: "{}")
        }
        val o = ask("file_job", android.os.Bundle().apply { putString("kind", kind); putStringArrayList("paths", ArrayList(paths.map { absPath(it) })); if (to != null) putString("to", absPath(to)) })
        o.optString("error").takeIf { it.isNotEmpty() }?.let { throw java.io.IOException(if (it.startsWith("unknown request")) "The computer's Ripple is too old for this. It updates itself within hours" else it) }
        val id = o.getInt("job"); var missed = 0
        while (true) {
            val s = ask("file_job_state", android.os.Bundle().apply { putInt("job", id); putBoolean("stop", Ops.cancel) })
            val e = s.optString("error")
            // The connection may be away for a moment; the computer carries on meanwhile.
            if (e.isNotEmpty()) { if (e.startsWith("The computer doesn't know") || ++missed > 40) throw java.io.IOException(e); Thread.sleep(1500); continue }
            missed = 0
            report(Progress(s.optLong("done"), s.optLong("total").coerceAtLeast(1), s.optString("now")))
            if (s.optBoolean("finished")) { if (s.optBoolean("stopped")) throw Cancelled(); if (s.has("failed")) throw java.io.IOException(s.optString("failed")); return }
            Thread.sleep(350)
        }
    }

    fun openRead(c: Context, fp: String, path: String): java.io.InputStream? =
        c.contentResolver.openInputStream(fileUri(fp, absPath(path)))

    fun openWrite(c: Context, fp: String, path: String): java.io.OutputStream? =
        c.contentResolver.openOutputStream(fileUri(fp, absPath(path)), "w")
}

/** One file or folder on a Ripple computer, read live through Ripple's provider. */
data class RippleDoc(val id: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long, val mime: String)

object RippleDocs {
    private fun grant(tree: String) = android.net.Uri.parse(tree)

    fun children(c: Context, peer: RipplePeer, docId: String, hidden: Boolean = false): List<RippleDoc> {
        if (peer is RipplePeer.Link) return RippleLink.ls(c, peer.fp, docId.substringAfter('|'), hidden)
        val tree = grant((peer as RipplePeer.Grant).tree.toString())
        val out = mutableListOf<RippleDoc>()
        // Null projection: some provider versions crash when asked for a subset of columns.
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            val iId = cur.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val iName = cur.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val iMime = cur.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val iSize = cur.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val iMod = cur.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (cur.moveToNext()) {
                val id = if (iId >= 0) cur.getString(iId) else continue
                if (id.isNullOrBlank()) continue
                val mime = if (iMime >= 0) cur.getString(iMime).orEmpty() else ""
                out += RippleDoc(
                    id = id,
                    name = (if (iName >= 0) cur.getString(iName) else null).orEmpty().ifBlank { id.substringAfterLast('/') },
                    isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                    size = if (iSize >= 0) cur.getLong(iSize) else 0L,
                    modified = if (iMod >= 0) cur.getLong(iMod) else 0L,
                    mime = mime,
                )
            }
        } ?: throw java.io.FileNotFoundException("Couldn't reach the computer. Open Ripple to reconnect, then try again.")
        return out.sortedWith(compareByDescending<RippleDoc> { it.isDir }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /**
     * Searches [docId] and every folder in it, calling [found] as results come in; returns whether there may be more. The computer does it
     * when it can; one with an older Ripple is searched folder by folder from here, for up to half a minute.
     */
    suspend fun search(c: Context, peer: RipplePeer, docId: String, query: String, found: (List<RippleDoc>) -> Unit): Boolean {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return false
        if (peer is RipplePeer.Link) RippleLink.find(c, peer.fp, docId.substringAfter('|'), query)?.let { found(it.first); return it.second }
        val end = System.currentTimeMillis() + 30_000; var level = listOf(docId); var count = 0; var first = true
        while (level.isNotEmpty()) {
            val next = mutableListOf<String>()
            for (d in level) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() > end || count >= 300) return true
                // The first folder has to answer; one deeper down that can't be read is only left out.
                val kids = if (first) children(c, peer, d) else runCatching { children(c, peer, d) }.getOrDefault(emptyList())
                first = false
                val hits = kids.filter { k -> !k.name.startsWith(".") && words.all { it in k.name.lowercase() } }
                if (hits.isNotEmpty()) { count += hits.size; found(hits) }
                next += kids.filter { it.isDir && !it.name.startsWith(".") && it.name != "node_modules" }.map { it.id }
            }
            level = next
        }
        return false
    }

    fun mkdir(c: Context, peer: RipplePeer, parentId: String, name: String): String {
        if (peer is RipplePeer.Link) {
            val raw = parentId.substringAfter('|').trimEnd('/') + "/" + name
            val p = if (raw.startsWith("/")) raw else "/${raw.trim('/')}"
            RippleLink.mkdir(c, peer.fp, parentId.substringAfter('|'), name)
            return "${peer.fp}|$p"
        }
        val tree = grant((peer as RipplePeer.Grant).tree.toString())
        return DocumentsContract.createDocument(c.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, parentId),
            DocumentsContract.Document.MIME_TYPE_DIR, name)?.let { DocumentsContract.getDocumentId(it) }
            ?: throw java.io.FileNotFoundException("Couldn't create the folder")
    }

    fun rename(c: Context, peer: RipplePeer, docId: String, name: String): String {
        if (peer is RipplePeer.Link) {
            val raw = docId.substringBeforeLast('/') + "/" + name
            val np = if (raw.startsWith("/")) raw else "/${raw.trim('/')}"
            RippleLink.rename(c, peer.fp, docId, name)
            return np
        }
        val tree = grant((peer as RipplePeer.Grant).tree.toString())
        return DocumentsContract.renameDocument(c.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, docId), name)
            ?.let { DocumentsContract.getDocumentId(it) }
            ?: throw java.io.FileNotFoundException("Couldn't rename")
    }

    fun delete(c: Context, peer: RipplePeer, doc: RippleDoc) {
        if (peer is RipplePeer.Link) { RippleLink.delete(c, peer.fp, doc); return }
        val tree = grant((peer as RipplePeer.Grant).tree.toString())
        if (!DocumentsContract.deleteDocument(c.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, doc.id)))
            throw java.io.FileNotFoundException("Couldn't delete ${doc.name}")
    }

    /** Files and folders from this phone, with everything in them. A name that is taken there gets a number, so nothing is written over. */
    fun uploadAll(c: Context, peer: RipplePeer, parentId: String, files: List<File>, report: (Progress) -> Unit) {
        val total = files.sumOf { Ops.totalSize(it) }.coerceAtLeast(1); var done = 0L
        fun put(f: File, into: String, name: String) {
            if (Ops.cancel) throw Cancelled()
            if (f.isDirectory) { val id = mkdir(c, peer, into, name); f.listFiles()?.forEach { put(it, id, it.name) } }
            else upload(c, peer, into, name, f.mime(), android.net.Uri.fromFile(f)) { n -> done += n; report(Progress(done, total, f.name)) }
        }
        val taken = children(c, peer, parentId, hidden = true).map { it.name }.toMutableSet()
        for (f in files) put(f, parentId, freeName(f.name, f.isDirectory, taken).also { taken += it })
    }

    fun freeName(name: String, dir: Boolean, taken: Set<String>): String {
        if (name !in taken) return name
        val dot = if (dir) -1 else name.lastIndexOf('.'); val stem = if (dot > 0) name.substring(0, dot) else name; val ext = if (dot > 0) name.substring(dot) else ""
        return generateSequence(2) { it + 1 }.map { "$stem ($it)$ext" }.first { it !in taken }
    }

    /** Files and folders to this phone, with everything in them. */
    fun downloadAll(c: Context, peer: RipplePeer, docs: List<RippleDoc>, dest: File, report: (Progress) -> Unit) {
        var total = docs.sumOf { it.size }; var done = 0L
        fun get(d: RippleDoc, into: File) {
            if (Ops.cancel) throw Cancelled()
            if (!d.isDir) { download(c, peer, d, into) { n -> done += n; report(Progress(done, total.coerceAtLeast(done).coerceAtLeast(1), d.name)) }; return }
            val kids = children(c, peer, d.id, hidden = true); total += kids.sumOf { it.size }
            val made = Ops.uniqueName(into, d.name); if (!made.mkdirs()) throw java.io.IOException("Couldn't make the folder ${d.name}")
            kids.forEach { get(it, made) }
        }
        docs.forEach { get(it, dest) }
    }

    /** Copies a phone file into the remote folder. Streams both ways; nothing is kept locally. */
    fun upload(c: Context, peer: RipplePeer, parentId: String, name: String, mime: String, src: android.net.Uri, onBytes: (Long) -> Unit) {
        if (peer is RipplePeer.Link) {
            c.contentResolver.openInputStream(src)?.use { i ->
                RippleLink.openWrite(c, peer.fp, parentId.substringAfter('|').trimEnd('/') + "/" + name)?.use { o ->
                    val b = ByteArray(256 * 1024)
                    while (true) { if (Ops.cancel) throw Cancelled(); val n = i.read(b); if (n < 0) break; o.write(b, 0, n); onBytes(n.toLong()) }
                } ?: throw java.io.FileNotFoundException("Couldn't write $name")
            } ?: throw java.io.FileNotFoundException("Couldn't read the file to send")
            return
        }
        val tree = grant((peer as RipplePeer.Grant).tree.toString())
        val created = DocumentsContract.createDocument(c.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, parentId), mime, name)
            ?: throw java.io.FileNotFoundException("Couldn't upload $name")
        c.contentResolver.openInputStream(src)?.use { i ->
            c.contentResolver.openOutputStream(created, "w")?.use { o ->
                val b = ByteArray(256 * 1024)
                while (true) { if (Ops.cancel) throw Cancelled(); val n = i.read(b); if (n < 0) break; o.write(b, 0, n); onBytes(n.toLong()) }
            } ?: throw java.io.FileNotFoundException("Couldn't write $name")
        } ?: throw java.io.FileNotFoundException("Couldn't read the file to send")
    }

    /** Optional offline copy: streams the remote file into a phone folder. */
    fun download(c: Context, peer: RipplePeer, doc: RippleDoc, dest: File, onBytes: (Long) -> Unit) {
        val stream: java.io.InputStream? = if (peer is RipplePeer.Link)
            RippleLink.openRead(c, peer.fp, doc.id.substringAfter('|'))
        else c.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(grant((peer as RipplePeer.Grant).tree.toString()), doc.id))
        val t = Ops.uniqueName(dest, doc.name)
        var got = 0L
        stream?.use { i ->
            // Tapping Cancel must stop even a stalled read right away: a watcher
            // closes the stream the moment cancel trips, which unblocks read.
            var finished = false
            val closer = Thread {
                while (!finished && !Ops.cancel) { try { Thread.sleep(100) } catch (_: InterruptedException) { break } }
                if (!finished) runCatching { i.close() }
            }.apply { isDaemon = true; start() }
            try {
                t.outputStream().use { o ->
                    val b = ByteArray(256 * 1024)
                    while (true) {
                        if (Ops.cancel) throw Cancelled()
                        val n = try { i.read(b) } catch (e: java.io.IOException) { if (Ops.cancel) throw Cancelled() else throw e }
                        if (n < 0) break
                        o.write(b, 0, n); got += n; onBytes(n.toLong())
                    }
                }
            } finally {
                finished = true; closer.interrupt()
            }
        } ?: throw java.io.FileNotFoundException("Couldn't open ${doc.name}")
        if (Ops.cancel) throw Cancelled()
        if (doc.size > 0 && got + 1024 < doc.size) {
            runCatching { t.delete() }
            throw java.io.IOException("Download of ${doc.name} stopped at ${dev.wonderdesk.shared.formatBytes(got)} of ${dev.wonderdesk.shared.formatBytes(doc.size)}. Check the connection and try again.")
        }
        if (doc.modified > 0) t.setLastModified(doc.modified)
        MediaScan.add(t)
    }
}

fun downloadFromNet(c: NetClip, dest: File, rep: (Progress) -> Unit) {
    val total = c.entries.sumOf { if (it.isDir) 0L else it.size }.coerceAtLeast(1)
    var done = 0L
    Ops.cancel = false
    val started = System.currentTimeMillis() - 2000
    SmbSession.open(c.server).use { s -> c.entries.forEach { e -> s.download(e, dest) { n -> done += n; rep(Progress(done, maxOf(total, done), e.name)) } } }
    dest.walkTopDown().filter { it.isFile && it.lastModified() >= started - 86_400_000L * 365 && it.length() > 0 }.take(2000).forEach { MediaScan.add(it) }
}

private const val NET_ABOUT = "Browse Windows, Mac, Linux and NAS shares (SMB), and share this phone's files over Wi-Fi with FTP and a web page."

@Composable
fun NetworkScreen(onTab: (String) -> Unit, onShowLocal: (File) -> Unit) {
    val context = LocalContext.current
    val p = wonderPalette()
    var servers by remember { mutableStateOf(NetServers.all(context)) }
    var editing by remember { mutableStateOf<NetServer?>(null) }
    var open by remember { mutableStateOf<NetServer?>(null) }
    var shareSettings by remember { mutableStateOf(false) }
    var cfg by remember { mutableStateOf(ShareConfig.load(context)) }
    val notifPerm = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    var ripple by remember { mutableStateOf(RippleShare.computers(context)) }
    var linkComputers by remember { mutableStateOf<List<RippleComputer>>(emptyList()) }
    var linkDenied by remember { mutableStateOf(false) }
    var rippleInstalled by remember { mutableStateOf(false) }
    // Kept through a rotation or Android closing Wayfinder in the background (a landscape video in Memories, say), so Back from a viewer lands in the same computer folder.
    var openRipple by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = RippleComputer.Saver) { mutableStateOf<RippleComputer?>(null) }
    var forgetRipple by remember { mutableStateOf<RippleComputer?>(null) }
    val toastRef0 = remember { mutableStateOf<(String) -> Unit>({}) }
    val connectRipple = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (uri.authority != RippleShare.AUTHORITY) { toastRef0.value("Pick one of your Ripple computers"); return@rememberLauncherForActivityResult }
        val rc = RippleShare.connect(context, uri)
        if (rc != null) { ripple = RippleShare.computers(context); openRipple = rc }
        else toastRef0.value("Couldn't keep access to that folder")
    }
    LaunchedEffect(Unit) {
        rippleInstalled = withContext(Dispatchers.IO) { RippleShare.isInstalled(context) }
        val link = withContext(Dispatchers.IO) { runCatching { RippleLink.computers(context) } }
        linkComputers = link.getOrDefault(emptyList())
        linkDenied = link.exceptionOrNull() is SecurityException
    }
    open?.let { s -> NetBrowser(s, onClose = { open = null }); return }
    openRipple?.let { r -> RippleBrowser(r, onClose = { openRipple = null }) ; return }
    WonderApp(appName = "Wayfinder", about = NET_ABOUT, tabs = TABS, selectedTab = "network", onTab = onTab, title = "Network",
        actions = { ToolbarButton(WonderIcons.Add, "Add a share", { editing = NetServer(NetServers.newId(), "", "", "", "", "", "") }) }) {
        val toast = LocalToast.current
        toastRef0.value = toast
        LaunchedEffect(ShareService.lastError) { ShareService.lastError?.let { toast(it) } }
        Page {
            Panel(title = "Share this phone", footer = "Anyone on the same Wi-Fi can open the address in a browser or an FTP app. It stops by itself after ${cfg.idleMinutes} minutes with no one connected.") {
                val ip = remember(ShareService.running) { ShareService.localAddress(context) }
                SwitchRow("Share over Wi-Fi", ShareService.running, { on ->
                    if (on) { if (android.os.Build.VERSION.SDK_INT >= 33) notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS); ShareService.start(context) } else ShareService.stop(context)
                }, subtitle = if (ShareService.running) "${ShareService.clients} connected" else "Shares “${folderLabel(cfg.root)}”${if (cfg.readOnly) ", read-only" else ""}",
                    icon = WonderIcons.Wifi, tint = Color(0xFF16A085), help = "Gives a link that anyone on the same Wi-Fi can use to download the files you pick.")
                if (ShareService.running) {
                    PanelDivider(0.dp)
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val addr = ShareService.address ?: ip
                        if (addr == null) Text("Connect to Wi-Fi to get an address.", color = p.warning)
                        else SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (cfg.http) AddressLine("Browser", "http://$addr:${cfg.httpPort}")
                                if (cfg.ftp) AddressLine("FTP", "ftp://$addr:${cfg.ftpPort}")
                            }
                        }
                        if (cfg.password.isNotEmpty()) Text("User: wayfinder · Password: ${cfg.password}", style = MaterialTheme.typography.bodySmall, color = p.secondaryText)
                    }
                }
                PanelDivider()
                ListRow("Sharing options", subtitle = "Folder, password, read-only, ports", icon = WonderIcons.Tune, tint = Color(0xFF7A7F87), chevron = true, onClick = { shareSettings = true })
            }
            Panel(title = "Network shares", footer = if (servers.isEmpty()) "Add a Windows, Mac, Linux (Samba) or NAS share. You'll need its address (like 192.168.1.20) and share name." else null) {
                if (servers.isEmpty()) ListRow("Add a share", icon = WonderIcons.Add, tint = p.accent, onClick = { editing = NetServer(NetServers.newId(), "", "", "", "", "", "") })
                servers.forEachIndexed { i, s ->
                    if (i > 0) PanelDivider()
                    ListRow(s.label, subtitle = "smb://${s.host}/${s.share}" + if (s.guest) " · guest" else " · ${s.user}", icon = WonderIcons.Storage, tint = Color(0xFF1E7FE8), chevron = true,
                        onClick = { open = s }, onLongClick = { editing = s })
                }
            }
            // Paired computers appear on their own through the same-key link (no tapping through
            // a picker). The one-time picker grant below is only a fallback for a Ripple that
            // doesn't have the link provider, or isn't signed with our key.
            val auto = linkComputers.filter { lc -> ripple.none { it.fp == lc.fp } }
            if (rippleInstalled || auto.isNotEmpty() || ripple.isNotEmpty()) Panel(title = "Ripple computers",
                footer = "Paired computers show up here by themselves and browse right inside Wayfinder. Files stay on the computer. Nothing downloads unless you tap “Save to phone”.") {
                var first = true
                (auto + ripple).forEach { r ->
                    if (!first) PanelDivider() else first = false
                    ListRow(r.name, subtitle = r.summary.ifBlank { "Ripple" }, icon = WonderIcons.DeveloperBoard, tint = Color(0xFF16A085), chevron = true,
                        onClick = { openRipple = r }, onLongClick = { forgetRipple = r })
                }
                if (auto.isEmpty() && ripple.isEmpty()) {
                    if (!linkDenied) ListRow("No paired computers yet", subtitle = "Pair a computer in Ripple. It appears here by itself", icon = WonderIcons.DeveloperBoard, tint = Color(0xFF16A085),
                        onClick = { RippleShare.open(context, "") })
                    else ListRow("Connect a Ripple computer",
                        subtitle = "Pick the computer once. Wayfinder remembers it",
                        icon = WonderIcons.Add, tint = p.accent, chevron = true,
                        onClick = { connectRipple.launch(null) })
                } else if (linkDenied && ripple.isEmpty()) {
                    PanelDivider()
                    ListRow("Connect another computer",
                        subtitle = "Pick another paired computer",
                        icon = WonderIcons.Add, tint = p.accent, chevron = true,
                        onClick = { connectRipple.launch(null) })
                }
            }
        }
    }
    editing?.let { s -> ServerDialog(s, onDismiss = { editing = null }, onDelete = { NetServers.remove(context, s.id); servers = NetServers.all(context); editing = null }) { saved ->
        NetServers.upsert(context, saved); servers = NetServers.all(context); editing = null
    } }
    forgetRipple?.let { r -> WonderDialog(onDismissRequest = { forgetRipple = null }, title = { Text(r.name) }, text = {
        Column {
            Panel {
                ListRow("Open in Ripple's app", icon = WonderIcons.DeveloperBoard, tint = Color(0xFF16A085), onClick = { forgetRipple = null; RippleShare.open(context, r.fp) })
                if (r.tree.isNotBlank()) { PanelDivider()
                    ListRow("Forget this computer", subtitle = "Removes it from Wayfinder. Files stay on the computer", icon = WonderIcons.Delete, danger = true, onClick = {
                        forgetRipple = null; RippleShare.forget(context, r); ripple = RippleShare.computers(context); if (openRipple?.tree == r.tree) openRipple = null
                    })
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { forgetRipple = null }) { Text("Close") } }) }
    if (shareSettings) ShareSettingsDialog(cfg, onDismiss = { shareSettings = false }) { n -> cfg = n; n.save(context); shareSettings = false; if (ShareService.running) { ShareService.stop(context) } }
}

@Composable
private fun AddressLine(label: String, url: String) {
    val p = wonderPalette()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(72.dp), color = p.secondaryText, style = MaterialTheme.typography.labelLarge)
        Text(url, style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold), color = p.accent)
    }
}

@Composable
private fun ServerDialog(s: NetServer, onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (NetServer) -> Unit) {
    var name by remember { mutableStateOf(s.name) }
    var host by remember { mutableStateOf(s.host) }
    var share by remember { mutableStateOf(s.share) }
    var user by remember { mutableStateOf(s.user) }
    var pass by remember { mutableStateOf(runCatching { NetServers.open(s.secret) }.getOrDefault("")) }
    var domain by remember { mutableStateOf(s.domain) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun build(): NetServer {
        // Accept "\\host\share" or "smb://host/share" pasted into the address box.
        val h = host.trim().removePrefix("smb://").removePrefix("\\\\").replace('\\', '/')
        val (hh, sh) = if ('/' in h) h.substringBefore('/') to h.substringAfter('/').trim('/') else h to share.trim()
        return s.copy(name = name.trim(), host = hh.substringBefore(':'), port = hh.substringAfter(':', "445").toIntOrNull() ?: 445, share = sh.ifBlank { share.trim() }, user = user.trim(), domain = domain.trim(), secret = NetServers.seal(pass))
    }
    WonderDialog(onDismissRequest = onDismiss, title = { Text(if (s.host.isEmpty()) "Add a network share" else "Edit share") }, text = {
        Column(Modifier.verticalScrollSafe(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(host, { host = it }, "Address", supporting = "e.g. 192.168.1.20 or nas.local", keyboard = KeyboardType.Uri)
            Field(share, { share = it }, "Share name", supporting = "The shared folder, e.g. Public or Media")
            Field(user, { user = it }, "User name", supporting = "Leave empty to connect as a guest")
            Field(pass, { pass = it }, "Password", visual = PasswordVisualTransformation(), keyboard = KeyboardType.Password)
            Field(domain, { domain = it }, "Domain or workgroup (optional)")
            Field(name, { name = it }, "Name (optional)")
            if (testing) LoadingStatus("Testing the connection", detail = "Signing in to the server", compact = true)
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WButton("Test", {
                    testing = true; result = null
                    val b = build()
                    scope.launch {
                        result = withContext(Dispatchers.IO) { runCatching { SmbSession.open(b).use { "Connected. ${it.list("").size} items at the top." } }.getOrElse { it.message ?: "Couldn't connect" } }
                        testing = false
                    }
                }, icon = WonderIcons.Sync)
                if (s.host.isNotEmpty()) WButton("Remove", onDelete, kind = ButtonKind.Danger)
            }
        }
    }, confirmButton = { TextButton(enabled = host.isNotBlank(), onClick = { onSave(build()) }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun Modifier.verticalScrollSafe(): Modifier = this.heightIn(max = 520.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())

@Composable
private fun ShareSettingsDialog(cfg: ShareConfig, onDismiss: () -> Unit, onSave: (ShareConfig) -> Unit) {
    var c by remember { mutableStateOf(cfg) }
    var folders by remember { mutableStateOf<List<Volume>>(emptyList()) }
    val context = LocalContext.current
    LaunchedEffect(Unit) { folders = withContext(Dispatchers.IO) { Storage.volumes(context) } }
    WonderDialog(onDismissRequest = onDismiss, title = { Text("Sharing options") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Folder to share", style = MaterialTheme.typography.titleSmall)
            val options = folders.map { it.name to it.root.path } + listOf("Downloads" to android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS).path,
                "Camera" to android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DCIM).path)
            Column { options.forEach { (n, path) -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(c.root == path, { c = c.copy(root = path) }); Text(n) } } }
            Panel {
                SwitchRow("Web page (any browser)", c.http, { c = c.copy(http = it) })
                PanelDivider()
                SwitchRow("FTP (file managers, PCs)", c.ftp, { c = c.copy(ftp = it) }, help = "Lets a computer or another file manager on your Wi-Fi reach this phone's files. Turn it off when you finish.")
                PanelDivider()
                SwitchRow("Read-only", c.readOnly, { c = c.copy(readOnly = it) }, subtitle = "Visitors can download but not change anything", help = "People who connect can look at and download the files but can't change or delete them.")
            }
            Field(c.password, { c = c.copy(password = it) }, "Password (optional)", supporting = "User name is “wayfinder”. Empty means no password.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(c.httpPort.toString(), { v -> v.toIntOrNull()?.let { c = c.copy(httpPort = it.coerceIn(1024, 65535)) } }, "Web port", Modifier.weight(1f), keyboard = KeyboardType.Number)
                Field(c.ftpPort.toString(), { v -> v.toIntOrNull()?.let { c = c.copy(ftpPort = it.coerceIn(1024, 65535)) } }, "FTP port", Modifier.weight(1f), keyboard = KeyboardType.Number)
            }
            Text("Stop after no visitors for", style = MaterialTheme.typography.titleSmall)
            Segmented(listOf("10 min", "30 min", "2 h", "Never"), listOf(10, 30, 120, 0).indexOf(c.idleMinutes).coerceAtLeast(0)) { c = c.copy(idleMinutes = listOf(10, 30, 120, 0)[it]) }
        }
    }, confirmButton = { TextButton(onClick = { onSave(c) }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/* ---------------------------------------------------- SMB browser ---------------------------------------------- */

@Composable
private fun NetBrowser(server: NetServer, onClose: () -> Unit) {
    val context = LocalContext.current
    val p = wonderPalette()
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<NetEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var selected by remember(path) { mutableStateOf(setOf<String>()) }
    var progress by remember { mutableStateOf<Pair<String, Progress?>?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }
    val toastRef = remember { mutableStateOf<(String) -> Unit>({}) }
    LaunchedEffect(path, tick) {
        error = null; if (tick == 0) items = null
        withContext(Dispatchers.IO) { runCatching { SmbSession.open(server).use { s -> s.list(path) } } }
            .onSuccess { list -> items = list.sortedWith(compareByDescending<NetEntry> { it.isDir }.thenBy(Listing.NaturalOrder) { it.name }) }
            .onFailure { error = it.message ?: "Couldn't open the share" }
    }
    fun runOp(label: String, work: ((Progress) -> Unit) -> Unit) { Jobs.enqueue(context, label) { job -> work { pr -> job.report(pr) } }; selected = emptySet() }
    JobListener { j ->
        tick++
        // Failures always speak up: the old code stayed silent on "Opening" jobs.
        if (j.state == "failed") toastRef.value(j.error ?: "${j.label} didn't finish")
        else if (!j.label.startsWith("Opening")) toastRef.value(when (j.state) { "done" -> "${j.label} done"; "cancelled" -> "${j.label} cancelled"; else -> j.error ?: "${j.label} didn't finish" })
    }
    val selection = items.orEmpty().filter { it.path in selected }
    BackHandler { when { selected.isNotEmpty() -> selected = emptySet(); path.isNotEmpty() -> path = path.substringBeforeLast('/', ""); else -> onClose() } }
    WonderApp(appName = "Wayfinder", about = NET_ABOUT, title = if (selected.isNotEmpty()) "${selected.size} selected" else path.substringAfterLast('/').ifEmpty { server.label },
        subtitle = "smb://${server.host}/${server.share}/$path".trimEnd('/'), onBack = { if (selected.isNotEmpty()) selected = emptySet() else if (path.isNotEmpty()) path = path.substringBeforeLast('/', "") else onClose() },
        actions = {
            if (selected.isNotEmpty()) {
                ToolbarButton(WonderIcons.Download, "Download", { netClip = NetClip(server, selection); selected = emptySet(); toastRef.value("Open a folder in Browse and tap Download here") })
                ToolbarButton(WonderIcons.Delete, "Delete", { dialog = "delete" })
            } else {
                ToolbarButton(WonderIcons.CreateNewFolder, "New folder", { dialog = "mkdir" })
                ToolbarButton(WonderIcons.Refresh, "Refresh", { tick++ })
            }
        },
        menu = if (selected.size == 1) listOf(WonderMenuItem("Rename", WonderIcons.DriveFileRenameOutline) { dialog = "rename" }) else emptyList()) {
        toastRef.value = LocalToast.current
        Box(Modifier.fillMaxSize()) {
            val current = items; val err = error
            when {
                err != null -> EmptyState("Couldn't open this share", err, icon = WonderIcons.Error, action = { WButton("Try again", { tick++ }, icon = WonderIcons.Refresh) })
                current == null -> LoadingPane("Opening this share", detail = "Asking the server for the folder list")
                current.isEmpty() -> EmptyState("This folder is empty", "Copy files in Browse, then come here and tap Upload here.", icon = WonderIcons.FolderOpen)
                else -> LazyColumn(Modifier.fillMaxSize(), state = rememberTabTopList(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
                    item(key = "on-server") { OnComputerBadge(Modifier.padding(bottom = 8.dp), "On ${server.label}, not on this phone") }
                    val list = current
                    itemsIndexed(list, key = { _, e -> e.path }) { i, e ->
                        val sel = e.path in selected
                        val (icon, tint) = kindIcon(e.kind)
                        ListRow(e.name, Modifier.panelItem(i, list.size), subtitle = (if (e.isDir) "Folder" else formatBytes(e.size)) + " · " + dev.wonderdesk.shared.relativeTime(e.modified),
                            leading = { IconTile(icon, tint, 40.dp) }, selected = sel,
                            trailing = if (selected.isNotEmpty()) ({ Checkbox(sel, { on -> selected = if (on) selected + e.path else selected - e.path }) }) else null,
                            onLongClick = { selected = selected + e.path },
                            onClick = {
                                if (selected.isNotEmpty()) selected = if (sel) selected - e.path else selected + e.path
                                else if (e.isDir) path = e.path
                                else runOp("Opening ${e.name}") { rep ->
                                    val d = File(context.cacheDir, "net").apply { deleteRecursively(); mkdirs() }
                                    var done = 0L
                                    rep(Progress(0, e.size.coerceAtLeast(1), e.name))
                                    SmbSession.open(server).use { s -> s.download(e, d) { n -> done += n; rep(Progress(done, e.size.coerceAtLeast(done), e.name)) } }
                                    val f = File(d, e.name)
                                    scope.launch { openFile(context, f) { toastRef.value(it) } }
                                }
                            })
                    }
                }
            }
            JobsStrip(Modifier.align(Alignment.BottomCenter).padding(bottom = if (clip != null) 76.dp else 0.dp))
            clip?.let { c ->
                if (selected.isEmpty()) Row(Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.panel)
                    .border(1.dp, p.panelBorder, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${c.files.size} item${if (c.files.size == 1) "" else "s"} from your phone", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    WButton("Cancel", { clip = null }, kind = ButtonKind.Plain)
                    WButton("Upload here", {
                        val cc = c; clip = null
                        runOp("Upload") { rep ->
                            val total = cc.files.sumOf { Ops.totalSize(it) }.coerceAtLeast(1); var done = 0L; Ops.cancel = false
                            SmbSession.open(server).use { s -> cc.files.forEach { f -> s.upload(f, path) { n -> done += n; rep(Progress(done, total, f.name)) } } }
                            if (cc.move) cc.files.forEach { it.deleteRecursively() }
                        }
                    }, kind = ButtonKind.Primary)
                }
            }
        }
    }
    when (dialog) {
        "mkdir" -> InputDialog("New folder", "Folder name", confirm = "Create", onDismiss = { dialog = null }) { n -> runOp("New folder") { SmbSession.open(server).use { s -> s.mkdir((path + "/" + n).trim('/')) } } }
        "rename" -> selection.firstOrNull()?.let { e -> InputDialog("Rename", "New name", initial = e.name, confirm = "Rename", onDismiss = { dialog = null }) { n -> runOp("Rename") { SmbSession.open(server).use { s -> s.rename(e, n) } } } }
        "delete" -> ConfirmDialog("Delete ${selection.size} item${if (selection.size == 1) "" else "s"} from ${server.label}?", "Network shares have no recycle bin, so this can't be undone.", "Delete",
            onConfirm = { val src = selection; runOp("Delete") { SmbSession.open(server).use { s -> src.forEach { s.delete(it) } } } }, onDismiss = { dialog = null }, danger = true)
    }
}

/* -------------------------------------------------- Ripple browser --------------------------------------------- */
/* Live view of a paired computer: files stay on the PC and stream straight into viewers.
   Nothing is downloaded unless you explicitly choose "Save to phone". */

/** The computer's main places, and the path you are in: every part of it is one tap away. */
@Composable
private fun ComputerPlaces(path: String, home: String, shared: String, onGo: (String) -> Unit) {
    val p = wonderPalette()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (home.isNotBlank()) Chip("Home", path == home, { onGo(home) }, WonderIcons.Home)
        if (shared.isNotBlank()) Chip("Ripple folder", path == shared, { onGo(shared) }, WonderIcons.FolderOpen)
        Chip("Disk", path == "/", { onGo("/") }, WonderIcons.Storage)
    }
    val parts = remember(path, home) { computerPath(path, home) }
    val scroll = rememberScrollState()
    LaunchedEffect(path) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        parts.forEachIndexed { i, (label, full) ->
            if (i > 0) Icon(WonderIcons.ChevronRight, null, tint = p.secondaryText, modifier = Modifier.size(18.dp))
            val last = i == parts.lastIndex
            Text(label, Modifier.clip(RoundedCornerShape(8.dp)).background(if (last) p.accent.copy(alpha = .14f) else Color.Transparent).clickable(enabled = !last) { onGo(full) }.padding(horizontal = 10.dp, vertical = 6.dp),
                color = if (last) p.accent else p.text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal), maxLines = 1)
        }
    }
}

/** The parts of a path on the computer as label and full path; your own folder there is "Home". */
internal fun computerPath(path: String, home: String): List<Pair<String, String>> {
    val base = home.trimEnd('/')
    val inHome = base.isNotEmpty() && (path == base || path.startsWith("$base/"))
    val out = mutableListOf(if (inHome) "Home" to base else "/" to "/")
    (if (inHome) path.removePrefix(base) else path).split('/').filter { it.isNotEmpty() }.fold(if (inHome) base else "") { at, n -> "$at/$n".also { out += n to it } }
    return out
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun RippleBrowser(computer: RippleComputer, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.prefs("wayfinder") }
    // The same choices as for folders on this phone.
    var sort by remember { mutableStateOf(runCatching { SortBy.valueOf(prefs.getString("sort", "Date")!!) }.getOrDefault(SortBy.Date)) }
    var desc by remember { mutableStateOf(prefs.getBoolean("desc", true)) }
    var grid by remember { mutableStateOf(prefs.getBoolean("grid", false)) }
    var hidden by remember { mutableStateOf(prefs.getBoolean("hidden", false)) }
    var props by remember { mutableStateOf<List<RippleDoc>?>(null) }
    val p = wonderPalette()
    var stack by androidx.compose.runtime.saveable.rememberSaveable(computer.docId) { mutableStateOf(listOf(computer.docId)) }
    val cur = stack.last()
    var docs by remember { mutableStateOf<List<RippleDoc>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var selected by remember(cur) { mutableStateOf(setOf<String>()) }
    // Search: this folder and everything in it. Leaving a found folder with Back returns to the results.
    var searching by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var searchedIn by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }   // how deep the search began
    var hits by remember { mutableStateOf<List<RippleDoc>>(emptyList()) }
    var looking by remember { mutableStateOf(false) }
    var moreHits by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    val inResults = searching && query.isNotBlank() && stack.size == searchedIn
    var dialog by remember { mutableStateOf<String?>(null) }
    var menuDoc by remember { mutableStateOf<RippleDoc?>(null) }
    var shownFor by remember { mutableStateOf<String?>(null) }
    var openError by remember { mutableStateOf<String?>(null) }
    val toastRef = remember { mutableStateOf<(String) -> Unit>({}) }
    val scope = rememberCoroutineScope()
    val peer = remember(computer) { computer.peer() }
    LaunchedEffect(cur, tick, hidden) {
        error = null
        if (cur != shownFor) docs = null
        withContext(Dispatchers.IO) { runCatching { RippleDocs.children(context, peer, cur, hidden) } }
            .onSuccess { docs = it; shownFor = cur }
            .onFailure {
                if (docs == null || cur != shownFor) {
                    docs = null
                    error = it.message ?: "Couldn't reach ${computer.name}. Open Ripple to reconnect, then try again."
                } else toastRef.value(it.message ?: "Couldn't refresh")
            }
    }
    LaunchedEffect(searching, query, inResults, if (inResults) tick else 0) {
        if (!inResults) return@LaunchedEffect
        kotlinx.coroutines.delay(350)
        hits = emptyList(); looking = true; moreHits = false; searchError = null
        runCatching { withContext(Dispatchers.IO) { RippleDocs.search(context, peer, cur, query.trim()) { l -> scope.launch { hits = (hits + l).distinctBy { it.id } } } } }
            .onSuccess { moreHits = it }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; searchError = it.message ?: "Couldn't reach ${computer.name}" }
        looking = false
    }
    fun runOp(label: String, work: ((Progress) -> Unit) -> Unit) { Jobs.enqueue(context, label) { job -> work { pr -> job.report(pr) } }; selected = emptySet() }
    fun docMime(d: RippleDoc) = d.mime.ifBlank { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(d.name.substringAfterLast('.', "").lowercase()) ?: "" }
    fun isMedia(d: RippleDoc) = !d.isDir && docMime(d).let { it.startsWith("image/") || it.startsWith("video/") }
    val listed = remember(docs, sort, desc) { docs?.let { arrange(it, sort, desc, prefs.getBoolean("foldersFirst", true)) } }
    /** Opens a photo or video with the rest of this computer folder to swipe through in Memories; Back returns to this folder. */
    fun openFolder(e: RippleDoc): Boolean = runCatching {
        val sibs = (if (inResults) hits else listed ?: return false).filter { isMedia(it) }
        val at = sibs.indexOfFirst { it.id == e.id }
        if (sibs.size < 2 || at < 0) return false
        val uris = sibs.map { d -> when (val pr = peer) {
            is RipplePeer.Link -> RippleLink.viewUri(pr.fp, d.id.substringAfter('|'), d.name, "${d.size}-${d.modified}")
            is RipplePeer.Grant -> DocumentsContract.buildDocumentUriUsingTree(pr.tree, d.id)
        } }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uris[at], docMime(e)).setClassName("dev.wonderdesk.memories", "dev.wonderdesk.memories.MainActivity")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (context.packageManager.queryIntentActivities(intent, 0).isEmpty()) return false
        val clip = android.content.ClipData.newRawUri("folder", uris[0]); uris.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
        intent.clipData = clip; intent.putExtra("dev.wonderdesk.FOLDER_INDEX", at)
        context.startActivity(intent); true
    }.getOrDefault(false)
    /** Hands the viewer a live link to a big file instead of copying it first. */
    fun viewLive(e: RippleDoc): Boolean = runCatching {
        val link = (peer as RipplePeer.Link)
        val uri = RippleLink.viewUri(link.fp, e.id.substringAfter('|'), e.name, "${e.size}-${e.modified}")
        val type = e.mime.ifBlank { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e.name.substringAfterLast('.', "").lowercase()) ?: "*/*" }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = android.content.ClipData.newRawUri(e.name, uri)
        // Videos open in Memories and music in Bliss Player straight away, without asking.
        val player = when { type.startsWith("video/") -> "dev.wonderdesk.memories"; type.startsWith("audio/") -> "com.blissplayer.music.debug"; else -> null }
        val direct = player?.let { Intent(intent).setPackage(it) }
        if (direct != null && context.packageManager.queryIntentActivities(direct, 0).isNotEmpty()) context.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else context.startActivity(Intent.createChooser(intent, "Open " + e.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
    /** A text file opens in Scribble where it is, on the computer: saving writes back to it and no copy is left on this phone. */
    fun openText(e: RippleDoc): Boolean = runCatching {
        if (e.isDir || e.size > 4L * 1024 * 1024 || e.name.substringAfterLast('.', "").lowercase() !in setOf("md", "markdown", "txt", "text", "org", "csv", "log", "json", "xml", "yaml", "yml", "ini", "conf", "srt", "tex", "rst", "adoc")) return false
        val uri = when (val pr = peer) {
            is RipplePeer.Link -> RippleLink.viewUri(pr.fp, e.id.substringAfter('|'), e.name, "${e.size}-${e.modified}")
            is RipplePeer.Grant -> DocumentsContract.buildDocumentUriUsingTree(pr.tree, e.id)
        }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/plain").setPackage("dev.wonderdesk.scribble")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.clipData = android.content.ClipData.newRawUri(e.name, uri)
        context.startActivity(intent); true
    }.getOrDefault(false)
    /** Opens a copy through a normal viewer. Used for link mode (no grant to hand out) and as a fallback. */
    fun openCopy(e: RippleDoc) {
        if (e.isDir) return
        runOp("Opening ${e.name}") { rep ->
            val d = File(context.cacheDir, "ripple").apply { deleteRecursively(); mkdirs() }
            var done = 0L; Ops.cancel = false
            rep(Progress(0, e.size.coerceAtLeast(1), e.name))
            RippleDocs.download(context, peer, e, d) { n -> done += n; rep(Progress(done, e.size.coerceAtLeast(done), e.name)) }
            val f = File(d, e.name)
            scope.launch { openFile(context, f) { toastRef.value(it) } }
        }
    }
    fun tap(e: RippleDoc) {
        if (selected.isNotEmpty()) selected = if (e.id in selected) selected - e.id else selected + e.id
        else if (e.isDir) { stack = stack + e.id; selected = emptySet() }
        else if (isMedia(e) && openFolder(e)) Unit
        else if (openText(e)) Unit
        else if (peer is RipplePeer.Grant && RippleShare.view(context, peer.tree, e.id, e.mime.ifBlank { "*/*" }, e.name)) Unit
        // Big files go straight to the viewer and are read as it plays; only small ones are copied first.
        else if (peer is RipplePeer.Link && e.size > 6L * 1024 * 1024 && viewLive(e)) Unit
        else openCopy(e)
    }
    JobListener { j ->
        tick++
        // Failures always speak up with the real reason: the old code stayed silent on "Opening…" jobs.
        if (j.state == "failed" && j.label.startsWith("Opening")) openError = j.error ?: "${j.label} didn't finish"
        else if (j.state == "failed") toastRef.value(j.error ?: "${j.label} didn't finish")
        else if (!j.label.startsWith("Opening")) toastRef.value(when (j.state) { "done" -> "${j.label} done"; "cancelled" -> "${j.label} cancelled"; else -> j.error ?: "${j.label} didn't finish" })
    }
    val selection = (if (inResults) hits else listed.orEmpty()).filter { it.id in selected }
    val link = peer as? RipplePeer.Link
    fun pathOf(d: RippleDoc) = d.id.substringAfter('|')
    val here = cur.substringAfter('|')
    fun onComputer(label: String, kind: String, what: List<RippleDoc>, to: String?) { Ops.cancel = false; runOp(label) { rep -> RippleLink.job(context, link!!.fp, kind, what.map { pathOf(it) }, to, rep) } }
    fun saveToPhone(what: List<RippleDoc>) = runOp("Save") { rep -> Ops.cancel = false; RippleDocs.downloadAll(context, peer, what, android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), rep) }
    fun shareThem(what: List<RippleDoc>) {
        if (what.any { it.isDir }) { toastRef.value("Pick files to share, not folders"); return }
        runOp("Getting ${if (what.size == 1) what[0].name else "${what.size} files"} to share") { rep ->
            Ops.cancel = false
            val d = File(context.cacheDir, "ripple-share").apply { deleteRecursively(); mkdirs() }
            RippleDocs.downloadAll(context, peer, what, d, rep)
            scope.launch { shareFiles(context, d.listFiles()!!.sortedBy { it.name }) { toastRef.value(it) } }
        }
    }
    val upload = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        runOp("Upload") { rep ->
            var done = 0L; Ops.cancel = false
            val total = uris.sumOf { u ->
                runCatching {
                    context.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use {
                        if (it.moveToFirst()) it.getLong(0).coerceAtLeast(0L) else 0L
                    } ?: 0L
                }.getOrDefault(0L)
            }.coerceAtLeast(1L)
            uris.forEach { u ->
                val name = runCatching {
                    context.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull() ?: "Upload"
                val mime = context.contentResolver.getType(u) ?: "*/*"
                RippleDocs.upload(context, peer, cur, name, mime, u) { n -> done += n; rep(Progress(done, total, name)) }
            }
        }
    }
    BackHandler { when { selected.isNotEmpty() -> selected = emptySet(); searching && stack.size <= searchedIn -> { searching = false; query = "" }; stack.size > 1 -> stack = stack.dropLast(1); else -> onClose() } }
    WonderApp(appName = "Wayfinder", about = NET_ABOUT, title = if (selected.isNotEmpty()) "${selected.size} selected" else docs?.let { cur.substringAfterLast('/') }?.takeIf { it.isNotBlank() } ?: computer.name,
        subtitle = "${computer.name} · stays on your computer", onBack = { if (selected.isNotEmpty()) selected = emptySet() else if (searching && stack.size <= searchedIn) { searching = false; query = "" } else if (stack.size > 1) stack = stack.dropLast(1) else onClose() },
        actions = {
            if (selected.isNotEmpty()) {
                if (link != null) {
                    ToolbarButton(WonderIcons.ContentCopy, "Copy", { carry(RippleClip(computer, link, selection, false)); selected = emptySet(); toastRef.value("Go to a folder here or on this phone and tap Paste") })
                    ToolbarButton(WonderIcons.ContentCut, "Move", { carry(RippleClip(computer, link, selection, true)); selected = emptySet(); toastRef.value("Go to a folder here or on this phone and tap Paste") })
                } else ToolbarButton(WonderIcons.Download, "Save to phone", { saveToPhone(selection) })
                ToolbarButton(WonderIcons.Delete, "Delete", { dialog = "delete" })
                ToolbarButton(WonderIcons.Share, "Share", { shareThem(selection) })
            } else {
                ToolbarButton(WonderIcons.Search, "Search this folder", { if (searching) { searching = false; query = "" } else { searching = true; searchedIn = stack.size } })
                ToolbarButton(WonderIcons.UploadFile, "Send files here", { upload.launch(arrayOf("*/*")) })
                ToolbarButton(WonderIcons.CreateNewFolder, "New folder", { dialog = "mkdir" })
                ToolbarButton(WonderIcons.Close, "Close ${computer.name}", onClose)
            }
        },
        menu = if (selected.isNotEmpty()) listOfNotNull(
            if (selection.size == 1) WonderMenuItem("Rename", WonderIcons.DriveFileRenameOutline) { dialog = "rename" } else null,
            WonderMenuItem("Save to phone", WonderIcons.Download) { saveToPhone(selection) },
            WonderMenuItem(if (selection.size == 1) "Copy path" else "Copy paths", WonderIcons.ContentCopy) { context.copyText("Path", selection.joinToString("\n") { pathOf(it) }); selected = emptySet(); toastRef.value("Copied") },
            if (link != null) WonderMenuItem("Compress to ZIP", WonderIcons.FolderZip) { dialog = "zip" } else null,
            if (link != null && selection.isNotEmpty() && selection.all { !it.isDir && kindOf(it.name) == Kind.Archive }) WonderMenuItem("Extract here", WonderIcons.Unarchive) { onComputer("Extract", "unzip", selection, here) } else null,
            WonderMenuItem("Select all", WonderIcons.SelectAll) { selected = (if (inResults) hits else listed.orEmpty()).map { it.id }.toSet() },
            if (selection.size == 1 && !selection[0].isDir) WonderMenuItem("Open or edit", WonderIcons.Edit) { menuDoc = selection[0] } else null,
            WonderMenuItem("Properties", WonderIcons.Info) { props = selection },
        ) else listOf(
            WonderMenuItem(if (grid) "List view" else "Grid view", if (grid) WonderIcons.ViewList else WonderIcons.GridView) { grid = !grid; prefs.edit().putBoolean("grid", grid).apply() },
            WonderMenuItem("Sort by…", WonderIcons.Sort) { dialog = "sort" },
            WonderMenuItem("Select all", WonderIcons.SelectAll) { selected = (if (inResults) hits else listed.orEmpty()).map { it.id }.toSet() },
            WonderMenuItem(if (hidden) "Hide hidden files" else "Show hidden files", WonderIcons.Visibility) { hidden = !hidden; prefs.edit().putBoolean("hidden", hidden).apply() },
            WonderMenuItem("Refresh", WonderIcons.Refresh) { tick++; docs = null },
            WonderMenuItem("Open in Ripple app", WonderIcons.DeveloperBoard) { RippleShare.open(context, computer.fp) },
        )) {
        toastRef.value = LocalToast.current
        Column(Modifier.fillMaxSize()) {
        if (searching && stack.size == searchedIn) {
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(Unit) { if (query.isEmpty()) runCatching { focus.requestFocus() } }
            SearchField(query, { query = it }, "Search ${cur.substringAfterLast('/').ifBlank { computer.name }} and its folders", Modifier.padding(16.dp, 8.dp).focusRequester(focus))
        } else if (link != null) ComputerPlaces(here, computer.home, computer.shared) { if (it != here) { stack = stack + it; selected = emptySet() } }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val current = if (inResults) hits else listed; val err = if (inResults) searchError else error
            when {
                inResults && hits.isEmpty() && err == null -> if (looking) LoadingPane("Searching ${computer.name}", detail = "Looking for “${query.trim()}” in this folder and everything in it") else EmptyState("Nothing found", "No file or folder in here has “${query.trim()}” in its name. Hidden files aren't searched.", icon = WonderIcons.Search)
                err != null && current.isNullOrEmpty() -> EmptyState("Couldn't reach ${computer.name}", err, icon = WonderIcons.Error, action = { WButton("Try again", { tick++; docs = null }, icon = WonderIcons.Refresh) })
                current == null -> LoadingPane("Reaching your computer", detail = "Asking it for this folder over Ripple")
                current.isEmpty() -> EmptyState("This folder is empty", "Send files here with the upload button. They land on ${computer.name}.", icon = WonderIcons.FolderOpen)
                grid && !inResults -> androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(prefs.getInt("tileSize", 104).dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 96.dp)) {
                    items(current.size, key = { current[it].id }) { i -> val e = current[i]; val sel = e.id in selected
                        Column(Modifier.padding(4.dp).clip(RoundedCornerShape(10.dp)).background(if (sel) p.selection.copy(alpha = .2f) else Color.Transparent)
                            .combinedClickable(onClick = { tap(e) }, onLongClick = { selected = selected + e.id }).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            RippleIcon(e, peer, 72.dp)
                            Text(e.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize(), state = rememberTabTopList(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
                    item(key = "on-computer") { OnComputerBadge(Modifier.padding(bottom = 8.dp), "On ${computer.name}, not on this phone") }
                    if (inResults) item(key = "found") { Text("${current.size} found" + (if (looking) ", still looking" else if (moreHits) ". There may be more: add another word" else ""), Modifier.padding(6.dp, 0.dp, 6.dp, 8.dp), style = MaterialTheme.typography.bodySmall, color = p.secondaryText) }
                    itemsIndexed(current, key = { _, e -> e.id }) { i, e ->
                        val sel = e.id in selected
                        ListRow(e.name, Modifier.panelItem(i, current.size), subtitle = (if (inResults) e.id.substringAfter('|').substringBeforeLast('/').removePrefix(cur.substringAfter('|')).trim('/').ifBlank { "This folder" } + " · " else "") + (if (e.isDir) "Folder" else formatBytes(e.size)) + " · " + dev.wonderdesk.shared.relativeTime(e.modified),
                            leading = { RippleIcon(e, peer, 40.dp) }, selected = sel,
                            trailing = if (selected.isNotEmpty()) ({ Checkbox(sel, { on -> selected = if (on) selected + e.id else selected - e.id }) }) else null,
                            onLongClick = { selected = selected + e.id },
                            onClick = { tap(e) })
                    }
                }
            }
            val fromPhone = clip; val carried = rippleClip?.takeIf { it.computer.fp == computer.fp }
            val waiting = selected.isEmpty() && !inResults && link != null && (fromPhone != null || carried != null)
            JobsStrip(Modifier.align(Alignment.BottomCenter).padding(bottom = if (waiting) 76.dp else 0.dp))
            if (waiting) PasteBar(Modifier.align(Alignment.BottomCenter), fromPhone?.files?.size ?: carried!!.docs.size, fromPhone?.move ?: carried!!.move, if (fromPhone != null) "from this phone" else "", { clip = null; rippleClip = null }) {
                clip = null; rippleClip = null
                if (fromPhone != null) runOp(if (fromPhone.move) "Move" else "Copy") { rep ->
                    Ops.cancel = false
                    RippleDocs.uploadAll(context, peer, cur, fromPhone.files, rep)
                    // To the recycle bin, not gone: it can still be fetched back if something is wrong with the copy.
                    if (fromPhone.move) Ops.trash(fromPhone.files)
                } else onComputer(if (carried!!.move) "Move" else "Copy", if (carried.move) "mv" else "cp", carried.docs, here)
            }
        }
        }
    }
    when (dialog) {
        "mkdir" -> InputDialog("New folder", "Folder name", initial = "New folder", confirm = "Create", onDismiss = { dialog = null }) { n ->
            dialog = null
            val base = n.ifBlank { "New folder" }
            val taken = docs.orEmpty().map { it.name.lowercase() }.toSet()
            var nm = base; var k = 2; while (nm.lowercase() in taken) { nm = "$base $k"; k++ }
            scope.launch {
                val id = withContext(Dispatchers.IO) { runCatching { RippleDocs.mkdir(context, peer, cur, nm) }.getOrNull() }
                if (id != null) { stack = stack + id; toastRef.value("Created $nm") }
                tick++
            }
        }
        "rename" -> selection.firstOrNull()?.let { e -> InputDialog("Rename", "New name", initial = e.name, confirm = "Rename", onDismiss = { dialog = null }) { n ->
            runOp("Rename") { RippleDocs.rename(context, peer, e.id, n) }; tick++
        } }
        "delete" -> ConfirmDialog("Delete ${selection.size} item${if (selection.size == 1) "" else "s"} from ${computer.name}?", (if (selection.any { it.isDir }) "Folders go with everything in them. " else "") + "There is no recycle bin for this on the computer, so it can't be undone.", "Delete",
            onConfirm = { val src = selection; runOp("Delete") { src.forEach { RippleDocs.delete(context, peer, it) } } }, onDismiss = { dialog = null }, danger = true)
    }
    if (dialog == "zip" && selection.isNotEmpty()) InputDialog("Compress to ZIP", "Archive name", initial = (if (selection.size == 1) selection[0].name.let { n -> if (selection[0].isDir) n else n.substringBeforeLast('.').ifEmpty { n } } else here.trimEnd('/').substringAfterLast('/').ifBlank { "Archive" }) + ".zip", confirm = "Compress", onDismiss = { dialog = null }) { n ->
        dialog = null
        val name = n.replace('/', '-').let { if (it.endsWith(".zip", true)) it else "$it.zip" }
        onComputer("Compress", "zip", selection, here.trimEnd('/') + "/" + name)
    }
    if (dialog == "sort") WonderDialog(onDismissRequest = { dialog = null }, title = { Text("Sort by") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Segmented(SortBy.entries.map { it.label }, sort.ordinal) { sort = SortBy.entries[it]; prefs.edit().putString("sort", sort.name).apply() }
            Segmented(listOf("Ascending", "Descending"), if (desc) 1 else 0) { desc = it == 1; prefs.edit().putBoolean("desc", desc).apply() }
        }
    }, confirmButton = { TextButton(onClick = { dialog = null }) { Text("Done") } })
    props?.let { list -> WonderDialog(onDismissRequest = { props = null }, title = { Text(if (list.size == 1) list[0].name else "${list.size} items") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val line: @Composable (String, String) -> Unit = { k, v -> Row { Text(k, Modifier.width(96.dp), color = p.secondaryText); Text(v) } }
            val folders = list.count { it.isDir }
            if (folders < list.size) line("Size", formatBytes(list.sumOf { if (it.isDir) 0L else it.size }) + if (folders > 0) " in files" else "")
            if (folders > 0 && list.size > 1) line("Contains", "$folders folder${if (folders == 1) "" else "s"} and ${list.size - folders} file${if (list.size - folders == 1) "" else "s"}")
            line("Location", pathOf(list[0]).substringBeforeLast('/').ifBlank { "/" }); line("On", computer.name)
            if (list.size == 1) { line("Type", if (list[0].isDir) "Folder" else docMime(list[0]).ifBlank { "File" }); line("Modified", android.text.format.DateUtils.formatDateTime(context, list[0].modified, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_YEAR)) }
        }
    }, confirmButton = { TextButton(onClick = { props = null }) { Text("Done") } }) }
    openError?.let { msg -> WonderDialog(onDismissRequest = { openError = null }, title = { Text("Couldn't open that file") }, text = {
        Column {
            Text(msg, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Text("Copy the message if you report it. The path in it is what matters.", style = MaterialTheme.typography.bodySmall, color = p.secondaryText)
        }
    }, confirmButton = { TextButton(onClick = { context.copyText("Wayfinder error", msg); toastRef.value("Copied"); openError = null }) { Text("Copy") } },
        dismissButton = { TextButton(onClick = { openError = null }) { Text("Close") } }) }
    menuDoc?.let { e ->
        val grant = peer as? RipplePeer.Grant
        WonderDialog(onDismissRequest = { menuDoc = null }, title = { Text(e.name) }, text = {
            Column {
                Panel {
                    ListRow("Open", icon = WonderIcons.OpenInNew, onClick = {
                        menuDoc = null
                        if (!openText(e) && (grant == null || !RippleShare.view(context, grant.tree, e.id, e.mime.ifBlank { "*/*" }, e.name))) openCopy(e)
                    }); PanelDivider()
                    if (!e.isDir) {
                        if (grant != null) {
                            ListRow("Edit", subtitle = "Saves back to ${computer.name}", icon = WonderIcons.Edit, onClick = { menuDoc = null; if (!RippleShare.view(context, grant.tree, e.id, e.mime.ifBlank { "*/*" }, e.name, edit = true)) toastRef.value("No app here can edit ${e.name}") }); PanelDivider()
                        }
                        ListRow("Save to phone", subtitle = "Keeps a copy in Downloads", icon = WonderIcons.Download, onClick = {
                            menuDoc = null; runOp("Save") { rep ->
                                Ops.cancel = false
                                RippleDocs.download(context, peer, e, android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)) { n -> rep(Progress(n, e.size.coerceAtLeast(n), e.name)) } }
                        }); PanelDivider()
                    }
                    ListRow("Copy link", subtitle = "The path on ${computer.name}", icon = WonderIcons.ContentCopy, onClick = { menuDoc = null; context.copyText("Path", e.id.substringAfter('|')); toastRef.value("Path copied") })
                }
            }
        }, confirmButton = { TextButton(onClick = { menuDoc = null }) { Text("Close") } })
    }
}

/** What was chosen on a computer to copy or move, until it is pasted there or on this phone. */
class RippleClip(val computer: RippleComputer, val peer: RipplePeer.Link, val docs: List<RippleDoc>, val move: Boolean)
var rippleClip by mutableStateOf<RippleClip?>(null)
private fun carry(c: RippleClip) { clip = null; rippleClip = c }

/** Brings what was chosen on a computer into a folder on this phone. When moving, the computer's copy goes only after all of it has arrived. */
fun pasteFromComputer(c: Context, clip: RippleClip, dest: File, report: (Progress) -> Unit) {
    Ops.cancel = false
    RippleDocs.downloadAll(c, clip.peer, clip.docs, dest, report)
    if (clip.move) RippleLink.job(c, clip.peer.fp, "rm", clip.docs.map { it.id.substringAfter('|') }, null) {}
}

@Composable
fun PasteBar(modifier: Modifier, count: Int, move: Boolean, from: String, onCancel: () -> Unit, onPaste: () -> Unit) {
    val p = wonderPalette()
    Row(modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.panel).border(1.dp, p.panelBorder, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$count item${if (count == 1) "" else "s"} to ${if (move) "move" else "copy"}" + if (from.isNotEmpty()) " $from" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
        WButton("Cancel", onCancel, kind = ButtonKind.Plain)
        WButton("Paste here", onPaste, kind = ButtonKind.Primary)
    }
}

fun arrange(list: List<RippleDoc>, by: SortBy, desc: Boolean, foldersFirst: Boolean): List<RippleDoc> {
    val names = compareBy(String.CASE_INSENSITIVE_ORDER) { d: RippleDoc -> d.name }
    val order: Comparator<RippleDoc> = when (by) {
        SortBy.Name -> names
        SortBy.Date -> compareBy { it.modified }
        SortBy.Size -> compareBy { it.size }
        SortBy.Type -> compareBy { it.name.substringAfterLast('.', "").lowercase() }
    }
    val way = (if (desc) order.reversed() else order).then(names)
    return list.sortedWith(if (foldersFirst) compareByDescending<RippleDoc> { it.isDir }.then(way) else way)
}

@Composable
private fun RippleIcon(e: RippleDoc, peer: RipplePeer, size: androidx.compose.ui.unit.Dp) {
    val (icon, tint) = kindIcon(if (e.isDir) Kind.Folder else kindOf(e.name))
    val mime = e.mime.ifBlank { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e.name.substringAfterLast('.', "").lowercase()) ?: "" }
    val video = mime.startsWith("video/")
    if (peer is RipplePeer.Link && !e.isDir && (video || mime.startsWith("image/")) && e.size < 60L * 1024 * 1024) RemoteThumb(RippleLink.viewUri(peer.fp, e.id.substringAfter('|'), e.name, "${e.size}-${e.modified}"), video, e.size, size) { IconTile(icon, tint, size) }
    else IconTile(icon, tint, size)
}

fun folderLabel(path: String): String = when {
    path == Storage.primary.path -> "Internal storage"
    path.startsWith("/storage/") && path.count { it == '/' } == 2 -> "SD card or USB drive"
    else -> File(path).name.ifBlank { "Storage" }
}


private val remoteThumbs = object : android.util.LruCache<String, android.graphics.Bitmap>(24 * 1024 * 1024) { override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount }
private val thumbPool = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(4)

/** One preview pass from the computer (longest side [px]); kept on the phone so it never has to be fetched twice. Null if the computer can't make one. */
private fun remotePreview(c: android.content.Context, uri: android.net.Uri, px: Int): android.graphics.Bitmap? {
    val dir = java.io.File(c.cacheDir, "remote-previews").apply { mkdirs() }
    val file = java.io.File(dir, "${uri.toString().hashCode().toUInt()}-${uri.getQueryParameter("v").orEmpty().hashCode().toUInt()}-$px.jpg")
    val bytes = if (file.isFile) file.readBytes() else {
        val got = c.contentResolver.openInputStream(uri.buildUpon().appendQueryParameter("thumb", px.toString()).build())?.use { it.readBytes() } ?: return null
        if (got.isEmpty()) return null
        runCatching { file.writeBytes(got) }
        got
    }
    return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}

/** A small preview of a photo or video that lives on a computer, read through the link as the list scrolls (cached; the fallback icon shows meanwhile). */
@Composable
fun RemoteThumb(uri: android.net.Uri, video: Boolean, size: Long, box: androidx.compose.ui.unit.Dp, fallback: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val key = uri.toString()
    var bmp by remember(key) { mutableStateOf(remoteThumbs.get(key)?.asImageBitmap()) }
    LaunchedEffect(key) {
        if (bmp != null) return@LaunchedEffect
        kotlinx.coroutines.withContext(thumbPool) {
            // Previews come in passes: a tiny one almost at once, then a sharper one. The computer makes them (a few kilobytes each) and the phone keeps them.
            var got = false
            for (px in intArrayOf(48, 192)) {
                // Scrolled past while waiting its turn: leave the link free for the previews now on screen.
                if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) return@withContext
                val b = runCatching { remotePreview(context, uri, px) }.getOrNull()
                if (b != null) { got = true; bmp = b.asImageBitmap(); if (px == 192) remoteThumbs.put(key, b) } else if (px == 48) break
            }
            if (!got) {
                // A computer that can't make previews yet: the old way, only for pictures small enough to be worth fetching whole.
                bmp = runCatching {
                    val b: android.graphics.Bitmap? = if (video) {
                        val r = android.media.MediaMetadataRetriever()
                        try { r.setDataSource(context, uri); r.getFrameAtTime(0) } finally { runCatching { r.release() } }
                    } else if (size in 1..(8L * 1024 * 1024)) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        bytes?.let { by ->
                            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            android.graphics.BitmapFactory.decodeByteArray(by, 0, by.size, o)
                            var sample = 1; while (o.outWidth / (sample * 2) >= 192 && o.outHeight / (sample * 2) >= 192) sample *= 2
                            android.graphics.BitmapFactory.decodeByteArray(by, 0, by.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                        }
                    } else null
                    b?.let { android.graphics.Bitmap.createScaledBitmap(it, 160, (160f * it.height / it.width.coerceAtLeast(1)).toInt().coerceAtLeast(1), true) }?.also { remoteThumbs.put(key, it) }
                }.getOrNull()?.asImageBitmap()
            }
        }
    }
    val b = bmp
    if (b != null) androidx.compose.foundation.Image(b, null, Modifier.size(box).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop) else fallback()
}
