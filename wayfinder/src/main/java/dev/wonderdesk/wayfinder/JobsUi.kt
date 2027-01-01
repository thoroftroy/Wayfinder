package dev.wonderdesk.wayfinder

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.core.content.FileProvider
import dev.wonderdesk.shared.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs [onEnd] on the main thread whenever a background job finishes, while this screen is shown. */
@Composable
fun JobListener(onEnd: (Jobs.Job) -> Unit) {
    val latest = rememberUpdatedState(onEnd)
    DisposableEffect(Unit) {
        val l: (Jobs.Job) -> Unit = { latest.value(it) }
        Jobs.listeners += l
        onDispose { Jobs.listeners -= l }
    }
}

/** A slim card above the tab bar showing the running job, its speed and time left, with Cancel. Never blocks the screen. */
@Composable
fun JobsStrip(modifier: Modifier = Modifier) {
    val p = wonderPalette()
    val active = Jobs.active
    val running = active.firstOrNull { it.state == "running" } ?: active.firstOrNull()
    var expanded by remember { mutableStateOf(false) }
    AnimatedVisibility(running != null, modifier, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        val j = running ?: return@AnimatedVisibility
        val pr = j.progress
        Column(Modifier.padding(12.dp).fillMaxWidth().shadow(6.dp, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp)).background(p.panel)
            .border(1.dp, p.panelBorder, RoundedCornerShape(14.dp)).clickable { expanded = !expanded }.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(j.label + if (active.size > 1) "  ·  ${active.size - 1} more waiting" else "", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val left = j.remaining?.let { ms -> if (ms > 90_000) " · ${ms / 60_000} min left" else " · ${(ms / 1000).coerceAtLeast(1)} s left" } ?: ""
                    val stage = if (j.state == "waiting") "Waiting to start" else "Starting download from your computer"
                    Text(pr?.let { "${formatBytes(it.done)} of ${formatBytes(it.total)}$left · ${it.current}" } ?: stage, style = MaterialTheme.typography.bodySmall, color = p.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { Jobs.cancel(j) }) { Text("Cancel", color = p.danger) }
            }
            AquaProgress(pr?.let { (it.done.toFloat() / it.total.coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(end = 10.dp, top = 4.dp))
            if (expanded && active.size > 1) active.drop(1).forEach { w ->
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(w.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    TextButton(onClick = { Jobs.cancel(w) }) { Text("Remove") }
                }
            }
        }
    }
}

/** Asks for the Safe folder password (or sets it up the first time), then runs [onOpen]. */
@Composable
fun SafePasswordDialog(onDismiss: () -> Unit, onOpen: () -> Unit) {
    val context = LocalContext.current
    val p = wonderPalette()
    val scope = rememberCoroutineScope()
    val setUp = remember { Safe.isSetUp(context) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var autoGo by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }
    var fails by remember { mutableIntStateOf(0) }
    val hasVault = remember { runCatching { context.packageManager.getPackageInfo("dev.wonderdesk.vault", 0); true }.getOrDefault(false) }
    // Nothing is saved in Vault any more. Earlier versions did, so after a wrong try it can still be looked up there.
    val fromVault = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringExtra("password")?.let { pw = it; if (setUp) autoGo = true }
    }
    fun go() {
        if (!setUp && pw != pw2) { error = "The passwords don't match"; return }
        busy = true; error = null
        scope.launch {
            val r = withContext(Dispatchers.Default) { runCatching { if (setUp) Safe.unlock(context, pw) else { Safe.setUp(context, pw, hint); true } } }
            busy = false
            r.onSuccess { ok ->
                if (!ok) { fails++; error = if (fails >= 3) "That's not the Safe folder password. Forgotten it? You can erase the Safe folder below and start again." else "That's not the Safe folder password" }
                else onOpen()
            }.onFailure { error = it.message }
        }
    }
    // Ready to type in: the keyboard comes up with the window.
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(250); runCatching { focus.requestFocus() } }
    LaunchedEffect(autoGo) { if (autoGo) { autoGo = false; go() } }
    WonderDialog(onDismissRequest = onDismiss, title = { Text(if (setUp) "Unlock Safe folder" else "Set a Safe folder password") }, text = {
        NoAutofill()
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (setUp) "Enter the Safe folder's own password." else "This password protects only the Safe folder. It's separate from your screen lock and fingerprint, and it can't be recovered, so keep it somewhere safe.",
                style = MaterialTheme.typography.bodyMedium)
            Field(pw, { pw = it; error = null }, "Password", Modifier.fillMaxWidth().focusRequester(focus), visual = PasswordVisualTransformation(), keyboard = KeyboardType.Password, onDone = { if (setUp) go() })
            if (!setUp) {
                Field(pw2, { pw2 = it; error = null }, "Confirm password", visual = PasswordVisualTransformation(), keyboard = KeyboardType.Password)
                Field(hint, { hint = it }, "Hint (optional)", supporting = "Shown on the unlock screen")
            } else Safe.hint(context).takeIf { it.isNotBlank() }?.let { Text("Hint: $it", style = MaterialTheme.typography.bodySmall, color = p.secondaryText) }
            if (hasVault && setUp && fails > 0) WButton("Look for it in Vault", { fromVault.launch(android.content.Intent("dev.wonderdesk.vault.PICK").setPackage("dev.wonderdesk.vault").putExtra("title", "Wayfinder Safe folder")) },
                Modifier.fillMaxWidth(), icon = WonderIcons.Key)
            if (setUp && fails >= 3) TextButton(onClick = { forgot = true }) { Text("Forgot the password? Erase everything", color = p.danger) }
            if (busy) LoadingStatus("Setting up your Safe folder", detail = "Encrypting the key with your password", compact = true)
            error?.let { Text(it, color = p.danger, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { TextButton(enabled = !busy && pw.length >= (if (setUp) 1 else 4), onClick = { go() }) { Text(if (setUp) "Unlock" else "Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
    if (forgot) ConfirmDialog("Erase the Safe folder?", "There is no way to recover a forgotten password. This permanently deletes everything inside the Safe folder and removes the password, so you can set a new one.", "Erase everything",
        onConfirm = { Safe.erase(context); forgot = false; onDismiss() }, onDismiss = { forgot = false }, danger = true)
}

private const val ABOUT_SAFE = "The Safe folder has its own password, separate from your screen lock. Files are encrypted with AES-256, taken out of the phone's gallery, and only Wayfinder can read them, only after you unlock. The password isn't kept anywhere. Uninstalling Wayfinder deletes what's inside, so move out what you want to keep first."

/** An item's small picture, decrypted in memory; its kind's icon until then. */
@Composable
private fun SafeThumb(item: Safe.Item, modifier: Modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)), icon: @Composable () -> Unit) {
    val context = LocalContext.current
    val b by produceState<android.graphics.Bitmap?>(null, item.id, item.size) { value = withContext(Dispatchers.IO) { Safe.thumb(context, item) } }
    val img = remember(b) { b?.asImageBitmap() }
    if (img == null) icon() else androidx.compose.foundation.Image(img, null, modifier, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
}

private val SAFE_SORTS = listOf("Newest first", "Oldest first", "Name", "Largest first")
private fun inKind(it: Safe.Item, show: Int) = when (show) { 1 -> kindOf(it.name) == Kind.Image; 2 -> kindOf(it.name) == Kind.Video; 3 -> kindOf(it.name).let { k -> k != Kind.Image && k != Kind.Video }; else -> true }

/** An item as a square picture. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SafeTile(item: Safe.Item, on: Boolean, picking: Boolean, onLong: () -> Unit, onMenu: () -> Unit, menu: @Composable () -> Unit, onClick: () -> Unit) {
    val p = wonderPalette(); val kind = kindOf(item.name); val (icon, tint) = kindIcon(kind)
    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(p.panel).border(if (on) 3.dp else 1.dp, if (on) p.accent else p.panelBorder, RoundedCornerShape(10.dp)).combinedClickable(onLongClick = onLong, onClick = onClick)) {
        SafeThumb(item, Modifier.fillMaxSize()) { Column(Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { IconTile(icon, tint, 40.dp); Text(item.name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis) } }
        if (kind == Kind.Video) Icon(WonderIcons.PlayArrow, null, Modifier.align(Alignment.BottomStart).padding(5.dp).size(22.dp).clip(RoundedCornerShape(11.dp)).background(Color.Black.copy(alpha = .5f)), tint = Color.White)
        if (picking) { if (on) Icon(WonderIcons.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(5.dp), tint = p.accent) }
        else Box(Modifier.align(Alignment.TopEnd)) { Icon(WonderIcons.MoreVert, "Options for ${item.name}", Modifier.clickable(onClick = onMenu).padding(6.dp).size(24.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = .4f)), tint = Color.White); menu() }
    }
}

@Composable
fun SafeScreen(onTab: (String) -> Unit) {
    val context = LocalContext.current
    val p = wonderPalette()
    val scope = rememberCoroutineScope()
    var unlocked by remember { mutableStateOf(Safe.unlocked) }
    var items by remember { mutableStateOf<List<Safe.Item>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var menuFor by remember { mutableStateOf<Safe.Item?>(null) }
    // How the list looks is remembered; what is in it is not.
    val look = remember { context.prefs("wayfinder-safe") }
    var grid by remember { mutableStateOf(look.getBoolean("grid", false)) }; var sort by remember { mutableIntStateOf(look.getInt("sort", 0)) }
    var show by remember { mutableIntStateOf(0) }; var sorting by remember { mutableStateOf(false) }
    // Long-press starts picking several items to move out or delete at once.
    var picked by remember { mutableStateOf(setOf<String>()) }
    var deletingMany by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(picked.isNotEmpty()) { picked = emptySet() }
    var changing by remember { mutableStateOf(false) }
    var erasing by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(!Safe.unlocked) }
    val toastRef = remember { mutableStateOf<(String) -> Unit>({}) }
    val acts = remember { SafeActs(context, scope, { toastRef.value(it) }, { tick++ }) }
    val resumed = rememberIsResumed()
    LaunchedEffect(resumed) { if (!resumed) Safe.wipeTemp(context) else if (!Safe.unlocked) { unlocked = false; items = null; asking = true } }
    // Locked or unlocked from the notification or the floating button: this screen follows at once.
    val changes = SafeWatch.changes
    LaunchedEffect(changes) { val now = Safe.unlocked; if (now != unlocked) { unlocked = now; if (now) asking = false else { items = null; picked = emptySet(); menuFor = null; if (Preview.current?.private == true) Preview.current = null } }; if (now) tick++ }
    Unseen(unlocked)
    LaunchedEffect(unlocked) { if (unlocked) withContext(Dispatchers.IO) { Safe.tidyLibrary(context) } }
    LaunchedEffect(unlocked, tick) { if (unlocked) items = withContext(Dispatchers.IO) { runCatching { Safe.items(context) }.getOrDefault(emptyList()) } }
    JobListener { j -> tick++; if (j.state == "failed") toastRef.value(j.error ?: "Something went wrong") else if (j.state == "done" && j.label.startsWith("Move out")) toastRef.value("Moved out of the Safe folder") }
    fun open(item: Safe.Item) = Jobs.enqueue(context, "Opening ${item.name}") { _ ->
        // Videos and music play straight from the encrypted file.
        val f = Safe.tempFile(context, item).let { if (it.kind() == Kind.Video || it.kind() == Kind.Audio) it else Safe.openTemp(context, item) }
        // The whole Safe folder is there to swipe through, like any other folder; the others are decrypted as you reach them.
        val all = (items ?: listOf(item)).filter { Preview.canShow(Safe.tempFile(context, it)) }
        val files = all.map { Safe.tempFile(context, it) }
        scope.launch {
            if (Preview.canShow(f)) Preview.showPrivate(files, files.indexOf(f).coerceAtLeast(0)) { target -> all.firstOrNull { Safe.tempFile(context, it) == target }?.let { Safe.openTemp(context, it) } }
            else toastRef.value("No preview for this kind of file. Move it out of the Safe folder to open it in another app")
        }
    }
    WonderApp(appName = "Wayfinder", about = ABOUT_SAFE, tabs = TABS, selectedTab = "home", onTab = onTab, title = if (picked.isNotEmpty()) "${picked.size} selected" else "Safe folder", onBack = { if (picked.isNotEmpty()) picked = emptySet() else { Safe.lock(); onTab("home") } },
        actions = {
            if (unlocked && picked.isNotEmpty()) {
                ToolbarButton(WonderIcons.SelectAll, "Select all", { picked = items.orEmpty().filter { inKind(it, show) }.map { it.id }.toSet() })
                ToolbarButton(WonderIcons.LockOpen, "Move out of Safe folder", { val sel = items.orEmpty().filter { it.id in picked }; picked = emptySet(); sel.forEach { item -> Jobs.enqueue(context, "Move out: ${item.name}") { job -> Safe.restore(context, item, job) } } })
                ToolbarButton(WonderIcons.Delete, "Delete forever", { deletingMany = true })
            } else if (unlocked) {
                Box { ToolbarButton(WonderIcons.Sort, "Sort", { sorting = true })
                    DropdownMenu(sorting, { sorting = false }) { MenuBack { sorting = false }; SAFE_SORTS.forEachIndexed { i, n -> DropdownMenuItem({ Text(n) }, { sort = i; look.edit().putInt("sort", i).apply(); sorting = false }, trailingIcon = { if (sort == i) Icon(WonderIcons.Check, null, tint = p.accent) }) } } }
                ToolbarButton(if (grid) WonderIcons.ViewList else WonderIcons.GridView, if (grid) "Show as a list" else "Show as pictures", { grid = !grid; look.edit().putBoolean("grid", grid).apply() })
                ToolbarButton(WonderIcons.Lock, "Lock", { Safe.lock(); Safe.wipeTemp(context); unlocked = false; items = null })
            }
        },
        menu = if (Safe.isSetUp(context)) listOf(WonderMenuItem("Change password", WonderIcons.Key) { changing = true }, WonderMenuItem("Erase Safe folder", WonderIcons.DeleteSweep, danger = true) { erasing = true }) else emptyList()) {
        toastRef.value = LocalToast.current
        Box(Modifier.fillMaxSize()) {
            // Read once: the list can be cleared (when the Safe folder locks) while this screen is drawing.
            val current = items
            when {
                // Asked of the Safe folder itself too: this screen can be a moment behind.
                !unlocked || !Safe.unlocked -> EmptyState(if (Safe.isSetUp(context)) "Safe folder is locked" else "Your private, encrypted folder",
                    if (Safe.isSetUp(context)) "Enter the Safe folder password to see what's inside." else "Files you move here are encrypted with their own password and hidden from every other app. Choose a password to start.",
                    icon = WonderIcons.Lock, action = { WButton(if (Safe.isSetUp(context)) "Unlock" else "Set a password", { asking = true }, icon = WonderIcons.LockOpen, kind = ButtonKind.Primary) })
                current == null -> LoadingPane("Opening your Safe folder", detail = "Reading the list of files inside")
                current.isEmpty() -> EmptyState("Nothing in the Safe folder", "In Browse, select files, open the ⋮ menu and choose “Move to Safe folder”, or use “Move to Safe folder” in Memories. They're encrypted and hidden from every other app.", icon = WonderIcons.Shield)
                else -> {
                    val list = remember(current, sort, show) { current.filter { inKind(it, show) }.let { l -> when (sort) { 1 -> l.sortedBy { it.added }; 2 -> l.sortedBy { it.name.lowercase() }; 3 -> l.sortedByDescending { it.size }; else -> l.sortedByDescending { it.added } } } }
                    fun tap(it: Safe.Item) { if (picked.isNotEmpty()) picked = if (it.id in picked) picked - it.id else picked + it.id else open(it) }
                    val kinds = remember(current) { (1..3).filter { k -> current.any { inKind(it, k) } } }
                    Column(Modifier.fillMaxSize()) {
                        if (kinds.size > 1) Row(Modifier.scrollRow().padding(start = 16.dp, end = 16.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (k in listOf(0) + kinds) Chip(listOf("All", "Photos", "Videos", "Other")[k], show == k, { show = k; picked = emptySet() }) }
                        val head = "${list.size} item${if (list.size == 1) "" else "s"} · ${formatBytes(list.sumOf { it.size })} · encrypted"
                        if (grid) androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(108.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 10.dp, 12.dp, 100.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { Text(head, Modifier.padding(6.dp, 0.dp, 6.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = p.secondaryText) }
                            items(list.size, key = { list[it].id }) { i -> val it = list[i]; SafeTile(it, it.id in picked, picked.isNotEmpty(), onLong = { picked = picked + it.id }, onMenu = { menuFor = it }, menu = { acts.Menu(it, menuFor == it) { menuFor = null } }) { tap(it) } }
                        } else LazyColumn(Modifier.fillMaxSize(), state = rememberTabTopList(), contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, 100.dp)) {
                            item { Text(head, Modifier.padding(6.dp, 0.dp, 6.dp, 10.dp), style = MaterialTheme.typography.bodySmall, color = p.secondaryText) }
                            itemsIndexed(list, key = { _, it -> it.id }) { i, it ->
                                val (icon, tint) = kindIcon(kindOf(it.name))
                                Box {
                                    ListRow(it.name, Modifier.panelItem(i, list.size), subtitle = formatBytes(it.size) + " · added " + relativeTime(it.added).replaceFirstChar { c -> c.lowercase() }, leading = { SafeThumb(it) { IconTile(icon, tint, 40.dp) } },
                                        selected = it.id in picked, onLongClick = { picked = picked + it.id }, onClick = { tap(it) },
                                        trailing = { if (picked.isNotEmpty()) Checkbox(it.id in picked, { on -> picked = if (on) picked + it.id else picked - it.id }) else IconButton(onClick = { menuFor = it }) { Icon(WonderIcons.MoreVert, "Options", tint = p.secondaryText) } })
                                    acts.Menu(it, menuFor == it) { menuFor = null }
                                }
                            }
                        }
                    }
                }
            }
            JobsStrip(Modifier.align(Alignment.BottomCenter))
        }
    }
    if (asking) SafePasswordDialog(onDismiss = { asking = false }) { asking = false; unlocked = true; tick++ }
    if (deletingMany) ConfirmDialog("Delete ${picked.size} item${if (picked.size == 1) "" else "s"} forever?", "Items in the Safe folder don't go to the recycle bin.", "Delete",
        onConfirm = { val sel = items.orEmpty().filter { it.id in picked }; picked = emptySet(); deletingMany = false; scope.launch { withContext(Dispatchers.IO) { sel.forEach { Safe.delete(context, it) } }; tick++ } }, onDismiss = { deletingMany = false }, danger = true)
    acts.Dialogs()
    if (changing) {
        var old by remember { mutableStateOf("") }; var new by remember { mutableStateOf("") }; var err by remember { mutableStateOf<String?>(null) }
        WonderDialog(onDismissRequest = { changing = false }, title = { Text("Change password") }, text = {
            NoAutofill()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(old, { old = it }, "Current password", visual = PasswordVisualTransformation(), keyboard = KeyboardType.Password)
                Field(new, { new = it }, "New password", visual = PasswordVisualTransformation(), keyboard = KeyboardType.Password)
                err?.let { Text(it, color = p.danger) }
            }
        }, confirmButton = { TextButton(enabled = new.length >= 4, onClick = { scope.launch { val ok = withContext(Dispatchers.Default) { Safe.changePassword(context, old, new) }; if (ok) { changing = false; toastRef.value("Password changed") } else err = "The current password is wrong" } }) { Text("Change") } },
            dismissButton = { TextButton(onClick = { changing = false }) { Text("Cancel") } })
    }
    if (erasing) ConfirmDialog("Erase the Safe folder?", "Everything in it is deleted permanently and the password is removed. Use this only if you've forgotten the password.", "Erase",
        onConfirm = { Safe.erase(context); unlocked = false; items = null; tick++ }, onDismiss = { erasing = false }, danger = true)
}
