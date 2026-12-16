package io.ymusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ymusic.player.PlayableItem
import io.ymusic.player.QueueOrigin
import io.ymusic.ui.coconut.NetEntry
import io.ymusic.ui.coconut.NetSource
import io.ymusic.ui.coconut.NetSourceKind
import io.ymusic.ui.coconut.NetworkSources
import io.ymusic.ui.icons.ArrowDownCircle
import io.ymusic.ui.icons.ChevronRight
import io.ymusic.ui.icons.FIcons
import io.ymusic.ui.icons.Folder
import io.ymusic.ui.icons.Globe
import io.ymusic.ui.icons.Icloud
import io.ymusic.ui.icons.MusicNote
import io.ymusic.ui.icons.Trash
import io.ymusic.ui.icons.Wifi
import kotlinx.coroutines.launch

/**
 * Network sources: SMB shares, WebDAV servers and Google Drive. Add a source, browse its folders, tap a song to
 * stream it (the folder's songs become the queue), or download it into the Library.
 */
@Composable
internal fun NetworkSourcesDialog(graph: AppGraph, network: NetworkSources, coordinator: PlaybackCoordinator, onDismiss: () -> Unit) {
    val sources by network.sources.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var adding by remember { mutableStateOf<NetSourceKind?>(null) }
    var browsing by remember { mutableStateOf<NetSource?>(null) }
    // Folder stack while browsing: (id, name); empty = the source's root.
    var stack by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var entries by remember { mutableStateOf<List<NetEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val downloads = remember { mutableStateMapOf<String, Float>() }

    val source = browsing
    LaunchedEffect(source?.id, stack) {
        if (source == null) return@LaunchedEffect
        entries = null
        error = null
        entries = runCatching { network.list(source, stack.lastOrNull()?.first) }
            .onFailure { error = it.message ?: it.toString() }.getOrNull()
    }

    val scroll = rememberScrollState()
    val title = when {
        adding != null -> "Add ${adding!!.label}"
        source != null -> (listOf(source.name) + stack.map { it.second }).joinToString(" › ")
        else -> "Network sources"
    }
    if (adding != null) {
        AddSourceDialog(network, adding!!, onDone = { adding = null })
        return
    }
    ElevatedBarDialog(
        title = title,
        onDismiss = onDismiss,
        canScrollBackward = scroll.canScrollBackward,
        canScrollForward = scroll.canScrollForward,
        buttons = {
            if (source != null) {
                DialogSecondaryButton("Back") {
                    if (stack.isNotEmpty()) stack = stack.dropLast(1) else { browsing = null; entries = null }
                }
            }
            TextButton(onClick = onDismiss) { Text("Done", color = DesignColors.Accent) }
        },
    ) {
        Column(Modifier.verticalScroll(scroll).padding(vertical = 8.dp)) {
            if (source == null) {
                if (sources.isEmpty()) {
                    Text(
                        "Play music from a NAS or PC (SMB), a WebDAV server, or Google Drive, without copying it first.",
                        style = TextStyle(fontSize = 14.sp, color = DesignColors.InkSecondary),
                        modifier = Modifier.padding(16.dp),
                    )
                }
                sources.forEach { s ->
                    Row(
                        Modifier.fillMaxWidth().clickable { browsing = s; stack = emptyList() }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(iconFor(s.kind), null, Modifier.size(22.dp), tint = DesignColors.Accent)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(s.name, style = TextStyle(fontSize = 16.sp, color = DesignColors.InkStrong))
                            Text(
                                when (s.kind) {
                                    NetSourceKind.Smb -> "smb://${s.address}/${s.share}"
                                    NetSourceKind.WebDav -> s.address
                                    NetSourceKind.GoogleDrive -> s.account.ifBlank { "Google Drive" }
                                },
                                style = TextStyle(fontSize = 12.sp, color = DesignColors.InkSecondary),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ActionIcon(FIcons.Trash, "Remove", tint = DesignColors.InkSecondary) { scope.launch { network.remove(s.id) } }
                    }
                }
                Text(
                    "Add a source",
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = DesignColors.InkSecondary),
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                )
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LibraryChip("SMB", false, icon = FIcons.Wifi) { adding = NetSourceKind.Smb }
                    LibraryChip("WebDAV", false, icon = FIcons.Globe) { adding = NetSourceKind.WebDav }
                    LibraryChip("Google Drive", false, icon = FIcons.Icloud) {
                        scope.launch {
                            busy = true
                            runCatching { network.signInDrive() }
                                .onSuccess { email ->
                                    network.save(NetSource(id = "", kind = NetSourceKind.GoogleDrive, name = "Google Drive", account = email))
                                }
                                .onFailure { snackbar("Google Drive: ${it.message}") }
                            busy = false
                        }
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                val list = entries
                when {
                    error != null -> Text(error!!, style = TextStyle(fontSize = 14.sp, color = DesignColors.Accent), modifier = Modifier.padding(16.dp))
                    list == null -> CircularProgressIndicator(Modifier.padding(24.dp).size(28.dp), strokeWidth = 2.dp)
                    list.isEmpty() -> Text("No folders or music here.", style = TextStyle(fontSize = 14.sp, color = DesignColors.InkSecondary), modifier = Modifier.padding(16.dp))
                    else -> {
                        val songs = list.filter { !it.isFolder }
                        if (source.kind == NetSourceKind.GoogleDrive && stack.isNotEmpty()) {
                            Text(
                                "Use this folder as the Drive root",
                                style = TextStyle(fontSize = 13.sp, color = DesignColors.Accent),
                                modifier = Modifier.clickable {
                                    scope.launch {
                                        val (id, name) = stack.last()
                                        val updated = source.copy(rootId = id, name = "Drive · $name")
                                        network.save(updated)
                                        browsing = updated
                                        stack = emptyList()
                                    }
                                }.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        if (songs.isNotEmpty()) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LibraryChip("Play all", false, icon = FIcons.MusicNote) { playEntries(graph, network, source, songs, 0) }
                                LibraryChip("Download all", false, icon = FIcons.ArrowDownCircle) {
                                    songs.forEach { e -> startDownload(scope, network, source, e, downloads, snackbar) }
                                }
                            }
                        }
                        list.forEach { e ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    if (e.isFolder) stack = stack + (e.id to e.name)
                                    else playEntries(graph, network, source, songs, songs.indexOf(e))
                                }.padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(if (e.isFolder) FIcons.Folder else FIcons.MusicNote, null, Modifier.size(20.dp), tint = if (e.isFolder) DesignColors.Accent else DesignColors.InkSecondary)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(e.name, style = TextStyle(fontSize = 15.sp, color = DesignColors.InkStrong), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (!e.isFolder && e.size > 0) {
                                        Text("${(e.size / 1024.0 / 1024.0 * 10).toLong() / 10.0} MB", style = TextStyle(fontSize = 11.sp, color = DesignColors.InkSecondary))
                                    }
                                    downloads[e.id]?.let { p ->
                                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                    }
                                }
                                if (e.isFolder) {
                                    Icon(FIcons.ChevronRight, null, Modifier.size(16.dp), tint = DesignColors.InkMuted)
                                } else {
                                    ActionIcon(FIcons.ArrowDownCircle, "Download", tint = DesignColors.InkSecondary) {
                                        startDownload(scope, network, source, e, downloads, snackbar)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun iconFor(kind: NetSourceKind) = when (kind) {
    NetSourceKind.Smb -> FIcons.Wifi
    NetSourceKind.WebDav -> FIcons.Globe
    NetSourceKind.GoogleDrive -> FIcons.Icloud
}

private fun playEntries(graph: AppGraph, network: NetworkSources, source: NetSource, songs: List<NetEntry>, index: Int) {
    if (index < 0 || songs.isEmpty()) return
    val items = songs.map { e ->
        PlayableItem.LocalMedia(
            uri = network.streamUrl(source, e),
            title = e.name.substringBeforeLast('.'),
            album = source.name,
        )
    }
    graph.player.setQueue(items, playIndex = index, origin = QueueOrigin.File)
}

private fun startDownload(
    scope: kotlinx.coroutines.CoroutineScope,
    network: NetworkSources,
    source: NetSource,
    entry: NetEntry,
    progress: MutableMap<String, Float>,
    snackbar: (String) -> Unit,
) {
    if (entry.id in progress) return
    progress[entry.id] = 0f
    scope.launch {
        val err = network.download(source, entry) { p -> progress[entry.id] = p }
        progress.remove(entry.id)
        snackbar(if (err == null) "Downloaded ${entry.name} to your Library" else "${entry.name}: $err")
    }
}

@Composable
private fun AddSourceDialog(network: NetworkSources, kind: NetSourceKind, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(if (kind == NetSourceKind.WebDav) "https://" else "") }
    var share by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    ElevatedBarDialog(
        title = "Add ${kind.label}",
        onDismiss = onDone,
        canScrollBackward = scroll.canScrollBackward,
        canScrollForward = scroll.canScrollForward,
        dismissOnClickOutside = false,
        buttons = {
            if (testing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            DialogSecondaryButton("Cancel", onClick = onDone)
            TextButton(
                enabled = !testing && address.isNotBlank() && (kind != NetSourceKind.Smb || share.isNotBlank()),
                onClick = {
                    val src = NetSource(
                        id = "",
                        kind = kind,
                        name = name.ifBlank { if (kind == NetSourceKind.Smb) "$share on ${address.trim()}" else address.trim().removePrefix("https://").removePrefix("http://") },
                        address = address.trim(),
                        share = share.trim().trim('/', '\\'),
                        user = user.trim(),
                        password = password,
                    )
                    testing = true
                    error = null
                    scope.launch {
                        // Check it connects before saving.
                        runCatching { network.list(src, null) }
                            .onSuccess { network.save(src); onDone() }
                            .onFailure { error = "Couldn't connect: ${it.message ?: it}" }
                        testing = false
                    }
                },
            ) { Text("Connect", color = DesignColors.Accent) }
        },
    ) {
        Column(Modifier.verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (kind == NetSourceKind.Smb) {
                OutlinedTextField(address, { address = it }, label = { Text("Server (e.g. 192.168.1.20)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(share, { share = it }, label = { Text("Share name (e.g. Music)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            } else {
                OutlinedTextField(
                    address, { address = it },
                    label = { Text("Server URL (e.g. https://nas.local/dav/music)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(user, { user = it }, label = { Text(if (kind == NetSourceKind.Smb) "Username (DOMAIN\\user, blank = guest)" else "Username (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                password, { password = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, style = TextStyle(fontSize = 13.sp, color = DesignColors.Accent)) }
        }
    }
}
