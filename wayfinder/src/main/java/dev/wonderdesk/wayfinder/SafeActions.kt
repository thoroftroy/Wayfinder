package dev.wonderdesk.wayfinder

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.wonderdesk.shared.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Everything you can do with something in the Safe folder, the same in the list and while you look at it. Editing happens in Memories,
 * which reads the item through Wayfinder and gives the result back to the Safe folder (see [SafeProvider.call]): no readable copy is left.
 */
class SafeActs(private val c: Context, private val scope: CoroutineScope, private val say: (String) -> Unit, private val changed: () -> Unit, private val gone: () -> Unit = {}) {
    var renaming by mutableStateOf<Safe.Item?>(null); var deleting by mutableStateOf<Safe.Item?>(null); var details by mutableStateOf<Safe.Item?>(null)

    /** Memories from 0.14 on knows the Safe folder. An older one would put the edited copy in the open gallery. */
    private fun memoriesReady(): Boolean {
        val v = runCatching { c.packageManager.getPackageInfo("dev.wonderdesk.memories", 0).versionName }.getOrNull()
        if (v == null) { say("Editing uses Memories, which isn't installed"); return false }
        val n = v.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        if (n.getOrElse(0) { 0 } == 0 && n.getOrElse(1) { 0 } < 14) { say("Update Memories first: this version can't save back into the Safe folder"); return false }
        return true
    }
    private fun lend(item: Safe.Item, cls: String, action: String, write: Boolean, studio: Boolean = false) {
        if (!memoriesReady()) return
        val uri = SafeProvider.uri(c, item); val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        val i = Intent(action).setClassName("dev.wonderdesk.memories", cls).setDataAndType(uri, File(item.name).mime()).putExtra("studio", studio).addFlags(flags); i.clipData = ClipData.newRawUri("", uri)
        runCatching { c.startActivity(i) }.onSuccess { SafeWatch.gave(c, uri, item.name, "dev.wonderdesk.memories") }.onFailure { say("Memories couldn't be opened") }
    }
    fun edit(item: Safe.Item) = if (kindOf(item.name) == Kind.Video) lend(item, "dev.wonderdesk.cinema.MainActivity", "dev.wonderdesk.memories.EDIT", true) else lend(item, "dev.wonderdesk.memories.MainActivity", Intent.ACTION_EDIT, true)
    fun studio(item: Safe.Item) = lend(item, "dev.wonderdesk.memories.MainActivity", Intent.ACTION_EDIT, true, studio = true)
    fun play(item: Safe.Item) = lend(item, "dev.wonderdesk.cinema.MainActivity", Intent.ACTION_VIEW, false)
    fun moveOut(item: Safe.Item) { Jobs.enqueue(c, "Move out: ${item.name}") { job -> Safe.restore(c, item, job) }; gone() }
    fun copyOut(item: Safe.Item) { Jobs.enqueue(c, "Copy out: ${item.name}") { job -> Safe.copyTo(c, item, job) }; say("A readable copy is going to ${File(item.from).name.ifEmpty { "your files" }}") }

    @Composable fun Menu(item: Safe.Item, open: Boolean, close: () -> Unit) {
        val p = wonderPalette(); val kind = kindOf(item.name)
        @Composable fun row(text: String, icon: ImageVector, danger: Boolean = false, go: () -> Unit) = DropdownMenuItem({ Text(text, color = if (danger) p.danger else p.text) }, { close(); go() }, leadingIcon = { Icon(icon, null, tint = if (danger) p.danger else p.secondaryText) })
        DropdownMenu(open, close) { MenuBack(close);
            if (kind == Kind.Image || kind == Kind.Video) row("Edit", if (kind == Kind.Video) WonderIcons.ContentCut else WonderIcons.Edit) { edit(item) }
            if (kind == Kind.Image) row("Studio: layers and cut-outs", WonderIcons.Layers) { studio(item) }
            if (kind == Kind.Video) row("Play in Memories", WonderIcons.PlayArrow) { play(item) }
            row("Share until it locks", WonderIcons.Share) { SafeWatch.share(c, item) }
            row("Rename", WonderIcons.DriveFileRenameOutline) { renaming = item }
            row("Details", WonderIcons.Info) { details = item }
            row("Copy out, keep it here too", WonderIcons.ContentCopy) { copyOut(item) }
            row("Move out of Safe folder", WonderIcons.LockOpen) { moveOut(item) }
            row("Delete forever", WonderIcons.Delete, danger = true) { deleting = item }
        }
    }

    @Composable fun Dialogs() {
        val p = wonderPalette()
        renaming?.let { it -> InputDialog("Rename", "Name", initial = it.name, onDismiss = { renaming = null }) { n -> renaming = null; if (n.isNotBlank()) scope.launch { withContext(Dispatchers.IO) { runCatching { Safe.rename(c, it, n.trim()) } }.onFailure { e -> say(e.message ?: "Couldn't rename it") }; changed(); gone() } } }
        deleting?.let { it -> ConfirmDialog("Delete “${it.name}” forever?", "Items in the Safe folder don't go to the recycle bin.", "Delete", onConfirm = { deleting = null; scope.launch { withContext(Dispatchers.IO) { runCatching { Safe.delete(c, it) } }; changed(); gone() } }, onDismiss = { deleting = null }, danger = true) }
        details?.let { it ->
            val more by produceState<List<Pair<String, String>>?>(null, it.id) { value = withContext(Dispatchers.IO) { Safe.facts(c, it) } }
            WonderDialog(onDismissRequest = { details = null }, title = { Text("Details") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((k, v) in listOf("Name" to it.name, "Size" to formatBytes(it.size), "Added" to java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it.added)), "Came from" to it.from.replace(Storage.primary.path, "Phone")) + more.orEmpty())
                    if (v.isNotBlank()) Row { Text(k, Modifier.width(92.dp), color = p.secondaryText, style = MaterialTheme.typography.bodyMedium); Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium) }
            } }, confirmButton = { TextButton(onClick = { details = null }) { Text("Done") } })
        }
    }
}
