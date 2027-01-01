package dev.wonderdesk.wayfinder

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Wayfinder's Safe folder, locked with its own password (not the screen lock or fingerprint).
 *
 * The password (PBKDF2-HMAC-SHA256, 310,000 rounds, random salt) unlocks a random 256-bit file key.
 * Files are encrypted with AES-256-GCM in 1 MB chunks, each with its own nonce and authentication tag,
 * so huge files stream with real progress, cancel straight away, and any tampering is detected.
 * Everything lives in Wayfinder's private storage, where no other app can see it. An original is deleted only after its encrypted
 * copy has been read back whole, and it is taken out of Android's media library too: the library kept the entry, so other apps went on
 * listing a hidden video, with a black picture. Videos and music play straight from the encrypted file (see [SafeProvider]).
 */
object Safe {
    private const val ITER = 310_000
    private const val CHUNK = 1 shl 20
    private val MAGIC = byteArrayOf('W'.code.toByte(), 'D'.code.toByte(), 'S'.code.toByte(), '2'.code.toByte())
    data class Item(val id: String, val name: String, val size: Long, val added: Long, val from: String)

    @Volatile private var key: SecretKeySpec? = null
    @Volatile var lastUse = 0L
    val unlocked get() = key != null && System.currentTimeMillis() - lastUse < 5 * 60_000
    /** Counts locks: a file opened before the last one can't be read any further. */
    @Volatile var locks = 0; private set
    @Volatile private var app: Context? = null
    /** Forgets the key, takes back what other apps were given and removes readable copies. */
    fun lock(c: Context? = app) {
        key = null; locks++
        // What was being looked at goes at once, wherever the lock came from: its list of names stayed up, with black pictures.
        if (Preview.current?.private == true) Preview.current = null
        val a = c?.applicationContext ?: return
        SafeWatch.locked(a); Thread { if (!unlocked) wipeTemp(a) }.start()
    }
    private fun opened(c: Context) { app = c.applicationContext; SafeWatch.opened(c.applicationContext) }
    private fun k(): SecretKeySpec { val kk = key?.takeIf { unlocked } ?: throw IllegalStateException("The Safe folder is locked"); lastUse = System.currentTimeMillis(); return kk }

    fun dir(c: Context) = File(c.filesDir, "safe").apply { mkdirs() }
    private fun keyFile(c: Context) = File(dir(c), "key.json")
    fun isSetUp(c: Context) = keyFile(c).isFile
    fun hint(c: Context) = runCatching { JSONObject(keyFile(c).readText()).optString("hint") }.getOrDefault("")

    private fun derive(password: String, salt: ByteArray, iter: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iter, 256)
        return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
    }

    private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    /** First use: choose the password. Items from the old (screen-lock) Safe folder are re-encrypted. */
    fun setUp(c: Context, password: String, hint: String) {
        require(password.length >= 4) { "Use at least 4 characters" }
        val salt = random(16); val kek = derive(password, salt, ITER)
        val fileKey = random(32); val iv = random(12)
        val wrapped = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, kek, GCMParameterSpec(128, iv)) }.doFinal(fileKey)
        keyFile(c).writeText(JSONObject().put("v", 2).put("salt", b64(salt)).put("iter", ITER).put("iv", b64(iv)).put("key", b64(wrapped)).put("hint", hint.take(80)).toString())
        key = SecretKeySpec(fileKey, "AES"); lastUse = System.currentTimeMillis()
        LegacySafe.migrate(c)
        if (!File(dir(c), "index.v2").isFile) saveIndex(c, emptyList())
        opened(c)
    }

    /** Returns false for a wrong password. Slow on purpose (about half a second). */
    fun unlock(c: Context, password: String): Boolean {
        val o = JSONObject(keyFile(c).readText())
        val kek = derive(password, unb64(o.getString("salt")), o.optInt("iter", ITER))
        val fileKey = try { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(128, unb64(o.getString("iv")))) }.doFinal(unb64(o.getString("key"))) }
            catch (e: AEADBadTagException) { return false }
        key = SecretKeySpec(fileKey, "AES"); lastUse = System.currentTimeMillis()
        opened(c)
        return true
    }

    fun changePassword(c: Context, old: String, new: String): Boolean {
        if (!unlock(c, old)) return false
        val fileKey = k().encoded
        val salt = random(16); val kek = derive(new, salt, ITER); val iv = random(12)
        val wrapped = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, kek, GCMParameterSpec(128, iv)) }.doFinal(fileKey)
        val o = JSONObject(keyFile(c).readText()).put("salt", b64(salt)).put("iter", ITER).put("iv", b64(iv)).put("key", b64(wrapped))
        keyFile(c).writeText(o.toString())
        return true
    }

    /** Forgotten password: there's no back door, so this deletes everything in the Safe folder. */
    fun erase(c: Context) { lock(c); dir(c).deleteRecursively() }

    /* ---------------------------------------------- chunked streams ---------------------------------------------- */

    private fun nonce(prefix: ByteArray, counter: Int) = ByteBuffer.allocate(12).put(prefix).putInt(counter).array()
    private fun aad(counter: Int, last: Boolean) = ByteBuffer.allocate(5).putInt(counter).put(if (last) 1 else 0).array()

    /** Encrypts [input] to [out]; [onBytes] gets plain bytes done. Cancels between chunks. */
    private fun encrypt(input: InputStream, out: OutputStream, onBytes: (Long) -> Unit = {}, check: () -> Unit = {}) {
        val kk = k(); val prefix = random(8)
        out.write(MAGIC); out.write(ByteBuffer.allocate(4).putInt(CHUNK).array()); out.write(prefix)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val buf = ByteArray(CHUNK); var counter = 0
        var have = readFully(input, buf)
        while (true) {
            check()
            val next = ByteArray(1); val more = input.read(next)
            val last = more < 0
            cipher.init(Cipher.ENCRYPT_MODE, kk, GCMParameterSpec(128, nonce(prefix, counter)))
            cipher.updateAAD(aad(counter, last))
            out.write(cipher.doFinal(buf, 0, have))
            onBytes(have.toLong())
            if (last) break
            counter++
            buf[0] = next[0]
            have = 1 + readFully(input, buf, 1)
        }
    }

    private fun readFully(i: InputStream, b: ByteArray, off: Int = 0): Int {
        var n = off
        while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) break; n += r }
        return n - off
    }

    /** A stream that decrypts and checks each chunk as it's read. */
    private class DecryptStream(private val input: InputStream, private val key: SecretKeySpec) : InputStream() {
        private var pendingByte = -1
        private val prefix = ByteArray(8); private var chunk = CHUNK
        private var counter = 0; private var buf = ByteArray(0); private var pos = 0; private var done = false
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        init {
            val m = ByteArray(4); if (input.readNBytesCompat(m) != 4 || !m.contentEquals(MAGIC)) throw java.io.IOException("Not a Safe folder file")
            val cs = ByteArray(4); input.readNBytesCompat(cs); chunk = ByteBuffer.wrap(cs).int
            input.readNBytesCompat(prefix)
        }
        private fun fill(): Boolean {
            if (done) return false
            val enc = ByteArray(chunk + 16)
            val n = input.readNBytesCompat(enc)
            if (n <= 0) throw EOFException("The file was cut short")
            val peek = input.read()
            val last = peek < 0
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ByteBuffer.allocate(12).put(prefix).putInt(counter).array()))
            cipher.updateAAD(ByteBuffer.allocate(5).putInt(counter).put(if (last) 1 else 0).array())
            buf = cipher.doFinal(enc, 0, n); pos = 0; counter++
            if (last) done = true else pendingByte = peek
            return true
        }
        private fun InputStream.readNBytesCompat(b: ByteArray): Int {
            var n = 0
            if (pendingByte >= 0 && b.isNotEmpty()) { b[0] = pendingByte.toByte(); pendingByte = -1; n = 1 }
            while (n < b.size) { val r = read(b, n, b.size - n); if (r < 0) break; n += r }
            return n
        }
        override fun read(): Int { if (pos >= buf.size && !fill()) return -1; return buf[pos++].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= buf.size && !fill()) return -1
            val n = minOf(len, buf.size - pos); System.arraycopy(buf, pos, b, off, n); pos += n; return n
        }
        override fun close() = input.close()
    }

    private fun decryptStream(f: File): InputStream = DecryptStream(f.inputStream().buffered(CHUNK + 64), k())

    /* --------------------------------------------------- index ---------------------------------------------------- */

    fun items(c: Context): List<Item> {
        val f = File(dir(c), "index.v2"); if (!f.isFile) return emptyList()
        val o = JSONObject(decryptStream(f).use { it.readBytes().decodeToString() })
        return o.keys().asSequence().map { id -> o.getJSONObject(id).let { Item(id, it.getString("n"), it.optLong("s"), it.optLong("a"), it.optString("f")) } }.toList().sortedByDescending { it.added }
    }

    @Synchronized private fun saveIndex(c: Context, list: List<Item>) {
        val o = JSONObject(); list.forEach { o.put(it.id, JSONObject().put("n", it.name).put("s", it.size).put("a", it.added).put("f", it.from)) }
        val tmp = File(dir(c), "index.tmp")
        tmp.outputStream().use { out -> encrypt(o.toString().byteInputStream(), out) }
        tmp.renameTo(File(dir(c), "index.v2"))
    }

    /** Every change to the list goes through here, on the list as it is now: two jobs at once can't undo each other's. */
    @Synchronized private fun change(c: Context, f: (List<Item>) -> List<Item>) = saveIndex(c, f(items(c)))

    private fun newId(): String = random(12).joinToString("") { "%02x".format(it) }

    /** Adding files grants access only for this operation, not a browsing session afterwards. */
    fun enqueueAdd(c: Context, files: List<File>): Jobs.Job {
        val generation = locks
        return Jobs.enqueue(c, "Move to Safe folder", onFinished = {
            // A queued operation can be cancelled before its work/finally ever runs.
            // Don't close a newer session opened after this one was already locked.
            if (locks == generation) lock(c)
        }) { job -> addAndLock(c, files, job) }
    }

    fun addAndLock(c: Context, files: List<File>, job: Jobs.Job) {
        try { add(c, files, job) } finally { lock(c) }
    }

    /** Encrypts [files] (and folders) into the safe, then deletes the originals. Reports byte progress. */
    fun add(c: Context, files: List<File>, job: Jobs.Job) {
        val all = files.flatMap { if (it.isDirectory) it.walkTopDown().filter { f -> f.isFile }.toList() else listOf(it) }
        val total = all.sumOf { it.length() }.coerceAtLeast(1); var done = 0L
        var stuck = 0
        for (f in all) {
            job.check()
            val id = newId(); val out = File(dir(c), "$id.bin")
            try {
                f.inputStream().buffered(CHUNK).use { i -> out.outputStream().buffered(CHUNK + 64).use { o ->
                    encrypt(i, o, onBytes = { n -> done += n; touch(); job.report(Progress(done, total, f.name)) }, check = { job.check() })
                } }
                // Read the copy back before the only other one goes: every block has to decrypt and the length has to match.
                val back = decryptStream(out).use { s -> val b = ByteArray(CHUNK); var n = 0L; while (true) { job.check(); val r = s.read(b); if (r < 0) break; n += r }; n }
                if (back != f.length()) throw java.io.IOException("${f.name} changed while it was being encrypted. Nothing was removed, try again")
            } catch (e: Throwable) { out.delete(); throw e }
            runCatching { picture(f)?.let { b -> saveThumb(c, id, b) } }
            val new = Item(id, f.name, f.length(), System.currentTimeMillis(), f.parent ?: "")
            change(c) { it + new }
            f.delete()
            if (f.exists()) stuck++ else forget(c, f.path)
        }
        files.filter { it.isDirectory && it.walkTopDown().none { f -> f.isFile } }.forEach { it.deleteRecursively() }
        if (stuck > 0) throw java.io.IOException("$stuck file${if (stuck == 1) " is" else "s are"} in the Safe folder, but Android didn't let Wayfinder delete the original. Delete ${if (stuck == 1) "it" else "them"} yourself")
    }

    /** Takes a file that no longer exists out of Android's media library, with its thumbnail. */
    private fun forget(c: Context, path: String) {
        if (File(path).exists()) return
        runCatching { c.contentResolver.delete(android.provider.MediaStore.Files.getContentUri("external"), android.provider.MediaStore.MediaColumns.DATA + "=?", arrayOf(path)) }
        MediaScan.gone(path)
    }

    /** Removes what earlier versions left behind: library entries of files that have long been in here. */
    fun tidyLibrary(c: Context) { runCatching { items(c).filter { it.from.isNotEmpty() }.forEach { forget(c, it.from + "/" + it.name) }; MediaScan.flush(c) } }

    /* ------------------------------------------------- thumbnails ------------------------------------------------ */

    private fun thumbFile(c: Context, id: String) = File(dir(c), "$id.thumb")
    private fun picture(f: File): android.graphics.Bitmap? = when (f.kind()) {
        Kind.Image -> android.media.ThumbnailUtils.createImageThumbnail(f, android.util.Size(256, 256), null)
        Kind.Video -> android.media.ThumbnailUtils.createVideoThumbnail(f, android.util.Size(256, 256), null)
        else -> null
    }
    private fun saveThumb(c: Context, id: String, b: android.graphics.Bitmap) {
        val o = ByteArrayOutputStream(); b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, o)
        thumbFile(c, id).outputStream().use { encrypt(o.toByteArray().inputStream(), it) }
    }
    /** The small picture of an item, decrypted in memory only. Items from before there were any get one when they are first shown. */
    fun thumb(c: Context, item: Item): android.graphics.Bitmap? = runCatching {
        val f = thumbFile(c, item.id); val kind = File(item.name).kind()
        if (f.isFile) return@runCatching decryptStream(f).use { android.graphics.BitmapFactory.decodeStream(it) }
        val b = when (kind) {
            Kind.Image -> { val raw = decryptStream(File(dir(c), "${item.id}.bin")).use { it.readBytes() }; val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
                var s = 1; while (minOf(o.outWidth, o.outHeight) / (s * 2) >= 200) s *= 2
                android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = s }) }
            Kind.Video -> android.media.MediaMetadataRetriever().run { try { setDataSource(c, SafeProvider.uri(c, item)); getScaledFrameAtTime(1_000_000, 2, 256, 256) } finally { release() } }
            else -> null
        } ?: return@runCatching null
        saveThumb(c, item.id, b); b
    }.getOrNull()

    /** Reads any part of an item without decrypting the rest. */
    class Reader(private val f: java.io.RandomAccessFile, private val key: SecretKeySpec, val size: Long) : java.io.Closeable {
        private val head = 16L
        private val chunk: Int; private val prefix = ByteArray(8)
        private var at = -1; private var plain = ByteArray(0)
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        init { val m = ByteArray(4); f.seek(0); f.readFully(m); if (!m.contentEquals(MAGIC)) throw java.io.IOException("Not a Safe folder file"); chunk = f.readInt(); f.readFully(prefix) }
        private fun load(i: Int) {
            if (i == at) return
            val pos = head + i.toLong() * (chunk + 16); val n = minOf((chunk + 16).toLong(), f.length() - pos).toInt()
            val enc = ByteArray(n); f.seek(pos); f.readFully(enc)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(prefix, i))); cipher.updateAAD(aad(i, pos + n >= f.length()))
            plain = cipher.doFinal(enc); at = i
        }
        @Synchronized fun read(offset: Long, size: Int, out: ByteArray): Int {
            var n = 0
            while (n < size && offset + n < this.size) {
                val p = offset + n; load((p / chunk).toInt()); val o = (p % chunk).toInt(); val k = minOf(size - n, plain.size - o); if (k <= 0) break
                System.arraycopy(plain, o, out, n, k); n += k
            }
            return n
        }
        @Synchronized override fun close() { f.close(); plain = ByteArray(0) }
    }
    fun reader(c: Context, id: String): Reader { val item = items(c).first { it.id == id }; return Reader(java.io.RandomAccessFile(File(dir(c), "$id.bin"), "r"), k(), item.size) }
    fun touch() { if (unlocked) lastUse = System.currentTimeMillis() }

    /** Decrypts back to where it came from (or [dest]) and removes it from the safe. */
    fun restore(c: Context, item: Item, job: Jobs.Job? = null, dest: File? = null): File {
        val parent = dest ?: File(item.from).takeIf { it.isDirectory || it.mkdirs() } ?: Storage.primary
        val target = Ops.uniqueName(parent, item.name)
        copyOut(item, target, c, job)
        change(c) { l -> l.filter { it.id != item.id } }
        File(dir(c), "${item.id}.bin").delete(); thumbFile(c, item.id).delete()
        MediaScan.add(target); MediaScan.flush(c)
        return target
    }

    private fun copyOut(item: Item, target: File, c: Context, job: Jobs.Job?) {
        var done = 0L
        try {
            decryptStream(File(dir(c), "${item.id}.bin")).use { i -> target.outputStream().buffered(CHUNK).use { o ->
                val b = ByteArray(256 * 1024)
                while (true) { job?.check(); val n = i.read(b); if (n < 0) break; o.write(b, 0, n); done += n; touch(); job?.report(Progress(done, item.size.coerceAtLeast(done), item.name)) }
            } }
        } catch (e: Throwable) { target.delete(); throw e }
    }

    /** Where the readable copy of an item lives while you look at it (wiped when you leave or lock the Safe folder). */
    fun tempFile(c: Context, item: Item) = File(File(c.cacheDir, "safe-view/${item.id}"), item.name)

    fun openTemp(c: Context, item: Item): File {
        val f = tempFile(c, item)
        if (f.isFile && f.length() == item.size) return f
        f.parentFile?.mkdirs()
        copyOut(item, f, c, null)
        return f
    }

    fun wipeTemp(c: Context) { File(c.cacheDir, "safe-view").deleteRecursively() }

    @Synchronized fun delete(c: Context, item: Item) { File(dir(c), "${item.id}.bin").delete(); thumbFile(c, item.id).delete(); change(c) { l -> l.filter { it.id != item.id } } }

    /** A readable copy where the item came from; the one in here stays. */
    fun copyTo(c: Context, item: Item, job: Jobs.Job? = null): File {
        val parent = File(item.from).takeIf { it.path.startsWith("/storage/") && (it.isDirectory || it.mkdirs()) } ?: Storage.primary
        return Ops.uniqueName(parent, item.name).also { copyOut(item, it, c, job); MediaScan.add(it); MediaScan.flush(c) }
    }

    /**
     * Takes what another app made of [id] and encrypts it into the safe: in the place of that item, or next to it as a new one. The old one
     * is only given up once the new one has been read back whole.
     */
    fun put(c: Context, id: String, called: String, input: InputStream, size: Long, replace: Boolean) {
        val from = requireNotNull(items(c).firstOrNull { it.id == id }) { "It is no longer in the Safe folder" }
        // An editor that asked while this was locked only knows the id.
        val name = if (called.startsWith(id)) from.name.substringBeforeLast('.') + called.removePrefix(id) else called
        require(size > 0) { "There was nothing to save" }
        val nid = if (replace) id else newId(); val tmp = File(dir(c), "$nid.new")
        try {
            tmp.outputStream().buffered(CHUNK + 64).use { o -> encrypt(input, o, onBytes = { touch() }) }
            val back = decryptStream(tmp).use { s -> val b = ByteArray(CHUNK); var n = 0L; while (true) { val r = s.read(b); if (r < 0) break; n += r; touch() }; n }
            if (back != size) throw java.io.IOException("It didn't arrive whole, so nothing was changed. Is the phone full?")
            change(c) { list ->
                val old = list.firstOrNull { it.id == id } ?: throw java.io.IOException("It is no longer in the Safe folder")
                val names = list.filter { it.id != nid }.map { it.name.lowercase() }.toSet(); val given = name.substringAfterLast('/').ifBlank { old.name }; val ext = given.substringAfterLast('.', ""); var free = given; var k = 2
                while (free.lowercase() in names) { free = given.substringBeforeLast('.') + " ($k)" + if (ext.isEmpty()) "" else ".$ext"; k++ }
                if (!tmp.renameTo(File(dir(c), "$nid.bin"))) throw java.io.IOException("Couldn't write to the Safe folder")
                if (replace) { thumbFile(c, id).delete(); list.map { if (it.id == id) old.copy(name = free, size = size) else it } } else list + Item(nid, free, size, System.currentTimeMillis(), old.from)
            }
        } catch (e: Throwable) { tmp.delete(); throw e }
        if (replace) File(c.cacheDir, "safe-view/$id").deleteRecursively()
        SafeWatch.stored(c)
    }

    /** What a photo or video says about itself. */
    fun facts(c: Context, item: Item): List<Pair<String, String>> = runCatching {
        when (File(item.name).kind()) {
            Kind.Video, Kind.Audio -> android.media.MediaMetadataRetriever().run { try { setDataSource(c, SafeProvider.uri(c, item)); val ms = extractMetadata(9)?.toLongOrNull() ?: 0; val w = extractMetadata(18); val h = extractMetadata(19)
                listOfNotNull("Length" to "%d:%02d".format(ms / 60_000, ms / 1000 % 60), if (w != null && h != null) "Picture" to "$w × $h" else null) } finally { release() } }
            Kind.Image -> { val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; decryptStream(File(dir(c), "${item.id}.bin")).use { android.graphics.BitmapFactory.decodeStream(it, null, o) }; if (o.outWidth > 0) listOf("Picture" to "${o.outWidth} × ${o.outHeight}") else emptyList() }
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    @Synchronized fun rename(c: Context, item: Item, name: String) = change(c) { l -> l.map { if (it.id == item.id) it.copy(name = name) else it } }
}

/** Reads items from the first Safe folder version (Keystore key + screen lock) so they can move to the password-based format. */
private object LegacySafe {
    fun migrate(c: Context) {
        val old = File(Safe.dir(c), "index.bin"); if (!old.isFile) return
        runCatching {
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = (ks.getEntry("wayfinder-safe-v1", null) as? java.security.KeyStore.SecretKeyEntry)?.secretKey ?: return
            fun dec(f: File): ByteArray = f.inputStream().use { i ->
                val iv = ByteArray(12); i.read(iv)
                javax.crypto.CipherInputStream(i, Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }).readBytes()
            }
            val o = JSONObject(dec(old).decodeToString())
            val tmpDir = File(c.cacheDir, "safe-migrate").apply { mkdirs() }
            val files = o.keys().asSequence().toList().mapNotNull { id ->
                val meta = o.getJSONObject(id); val bin = File(Safe.dir(c), "$id.bin")
                if (!bin.isFile) return@mapNotNull null
                File(tmpDir, meta.getString("n")).also { it.writeBytes(dec(bin)); bin.delete() }
            }
            old.delete()
            Safe.add(c, files, Jobs.Job(0, "Migrate") {})
            tmpDir.deleteRecursively()
        }
    }
}
