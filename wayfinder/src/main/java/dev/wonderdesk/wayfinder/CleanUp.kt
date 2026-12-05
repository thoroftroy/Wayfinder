package dev.wonderdesk.wayfinder

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.wonderdesk.shared.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** What Free up space found. Every list holds real files; duplicates are sets of byte-for-byte identical files, oldest first. */
data class CleanFindings(val large: List<File>, val duplicates: List<List<File>>, val installers: List<File>, val oldDownloads: List<File>)

object CleanScan {
    const val LARGE = 100L * 1024 * 1024
    const val DUPE_MIN = 512L * 1024
    /** Bigger files than this are not hashed in full (it would take too long); they can still be large files. */
    const val DUPE_MAX = 1024L * 1024 * 1024
    const val OLD_DAYS = 90

    /** Every user file the phone's index knows about, skipping app data, hidden folders and Wayfinder's own bin. */
    fun indexed(c: Context): List<File> {
        val out = ArrayList<File>()
        val trash = runCatching { Storage.trashDir().path }.getOrDefault("\u0000")
        runCatching {
            c.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns.DATA),
                "${MediaStore.MediaColumns.SIZE} > 0", null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val path = cur.getString(0) ?: continue
                    if ("/Android/" in path || path.startsWith(trash) || path.split('/').any { it.startsWith(".") }) continue
                    out += File(path)
                }
            }
        }
        return out
    }

    /** Groups files that are byte-for-byte the same: by size, then a sample of the start and end, then the whole file. */
    suspend fun duplicates(files: List<File>, progress: (Float) -> Unit = {}): List<List<File>> {
        val bySize = files.filter { it.length() in DUPE_MIN..DUPE_MAX }.groupBy { it.length() }.values.filter { it.size > 1 }
        val total = bySize.sumOf { it.size }.coerceAtLeast(1); var done = 0
        val out = ArrayList<List<File>>()
        for (group in bySize) {
            coroutineContext.ensureActive()
            val bySample = group.groupBy { sample(it) }.filter { it.key != null && it.value.size > 1 }.values
            for (g in bySample) out += g.groupBy { full(it) }.filter { it.key != null && it.value.size > 1 }.values.map { set -> set.sortedBy { it.lastModified() } }
            done += group.size; progress(done.toFloat() / total)
        }
        return out.sortedByDescending { it.first().length() * (it.size - 1) }
    }

    private fun sample(f: File): String? = runCatching {
        RandomAccessFile(f, "r").use { r ->
            val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(64 * 1024)
            var n = r.read(buf); if (n > 0) md.update(buf, 0, n)
            if (r.length() > buf.size * 2) { r.seek(r.length() - buf.size); n = r.read(buf); if (n > 0) md.update(buf, 0, n) }
            md.digest().joinToString("") { "%02x".format(it) }
        }
    }.getOrNull()

    private fun full(f: File): String? = runCatching {
        f.inputStream().use { i -> val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(256 * 1024)
            while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            md.digest().joinToString("") { "%02x".format(it) } }
    }.getOrNull()

    suspend fun scan(c: Context, now: Long = System.currentTimeMillis(), progress: (String, Float?) -> Unit): CleanFindings {
        progress("Looking through your files", null)
        val files = indexed(c).filter { it.isFile }
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path + "/"
        val large = files.filter { it.length() >= LARGE }.sortedByDescending { it.length() }.take(60)
        val installers = files.filter { it.name.endsWith(".apk", true) || it.name.endsWith(".apks", true) || it.name.endsWith(".xapk", true) }.sortedByDescending { it.length() }
        val old = files.filter { it.path.startsWith(downloads) && now - it.lastModified() > OLD_DAYS * 86_400_000L && it !in installers }.sortedByDescending { it.length() }
        progress("Comparing files for duplicates", 0f)
        val dupes = duplicates(files) { f -> progress("Comparing files for duplicates", f) }
        return CleanFindings(large, dupes, installers, old)
    }
}

@Composable
fun FreeUpSpace(about: String, onOpen: (File) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val p = wonderPalette()
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf("Looking through your files") }
    var frac by remember { mutableStateOf<Float?>(null) }
    var found by remember { mutableStateOf<CleanFindings?>(null) }
    var round by remember { mutableIntStateOf(0) }
    val chosen = remember { mutableStateListOf<File>() }
    var confirm by remember { mutableStateOf(false) }
    val startedAt = remember(round) { System.currentTimeMillis() }
    LaunchedEffect(round) {
        found = null; chosen.clear()
        found = withContext(Dispatchers.IO) { CleanScan.scan(context) { s, f -> step = s; frac = f } }
    }
    val chosenBytes = chosen.sumOf { it.length() }
    WonderApp(appName = "Wayfinder", about = about, title = "Free up space", onBack = onClose,
        actions = { ToolbarButton(WonderIcons.Refresh, "Look again", { round++ }) }) {
        val f = found
        if (f == null) { LoadingPane(step, progress = frac, startedAt = startedAt); return@WonderApp }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("Move ${chosen.size} file${if (chosen.size == 1) "" else "s"} to Trash?") },
            text = { Text("That frees ${formatBytes(chosenBytes)} once Trash is emptied. Until then you can put them back from Trash, and Trash empties itself after 30 days.") },
            confirmButton = { TextButton(onClick = {
                confirm = false; val list = chosen.toList()
                scope.launch { withContext(Dispatchers.IO) { Ops.trash(list) }; round++ }
            }) { Text("Move to Trash") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                Page {
                    val nothing = f.large.isEmpty() && f.duplicates.isEmpty() && f.installers.isEmpty() && f.oldDownloads.isEmpty()
                    if (nothing) EmptyState("Nothing to clear", "No big files, duplicates, leftover installers or old downloads were found.", icon = WonderIcons.CheckCircle)
                    @Composable fun FileRow(file: File, note: String? = null) {
                        val on = file in chosen
                        val (icon, tint) = kindIcon(file.kind())
                        ListRow(file.name, subtitle = listOfNotNull(formatBytes(file.length()), note ?: file.parentFile?.name, relativeTime(file.lastModified())).joinToString(" · "),
                            leading = { Checkbox(on, { if (it) chosen.add(file) else chosen.remove(file) }) }, trailing = { IconTile(icon, tint, 28.dp) },
                            selected = on, onClick = { onOpen(file) })
                    }
                    @Composable fun Section(title: String, footer: String, files: List<File>) {
                        if (files.isEmpty()) return
                        Panel(title = "$title · ${formatBytes(files.sumOf { it.length() })}", footer = footer, trailing = {
                            val all = files.all { it in chosen }
                            TextButton(onClick = { if (all) chosen.removeAll(files) else files.forEach { if (it !in chosen) chosen.add(it) } }) { Text(if (all) "Select none" else "Select all") }
                        }) { files.forEachIndexed { i, file -> if (i > 0) PanelDivider(); FileRow(file) } }
                    }
                    if (f.duplicates.isNotEmpty()) {
                        val extras = f.duplicates.flatMap { it.drop(1) }
                        Panel(title = "Duplicates · ${formatBytes(extras.sumOf { it.length() })} in extra copies", footer = "Each group is the same file, byte for byte. The oldest copy is listed first; Select extra copies keeps it and picks the rest.", trailing = {
                            TextButton(onClick = { extras.forEach { if (it !in chosen) chosen.add(it) } }) { Text("Select extra copies") }
                        }) {
                            f.duplicates.take(40).forEachIndexed { gi, set ->
                                if (gi > 0) PanelDivider(8.dp)
                                set.forEachIndexed { i, file -> FileRow(file, if (i == 0) "oldest · " + (file.parentFile?.name ?: "") else file.parentFile?.name) }
                            }
                        }
                    }
                    Section("Large files", "Files of 100 MB or more, biggest first. Tap one to look at it.", f.large)
                    Section("App installers", "Installer files (APK) left after installing an app. The apps stay installed if you remove these.", f.installers)
                    Section("Old downloads", "In Downloads and not changed for ${CleanScan.OLD_DAYS} days.", f.oldDownloads)
                }
            }
            if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().background(p.window).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${chosen.size} chosen · ${formatBytes(chosenBytes)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                WButton("Move to Trash", { confirm = true }, icon = WonderIcons.Delete, kind = ButtonKind.Primary)
            }
        }
    }
}
