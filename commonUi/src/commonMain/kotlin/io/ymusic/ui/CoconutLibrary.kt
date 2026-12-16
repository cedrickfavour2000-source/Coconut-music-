package io.ymusic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ymusic.mediastore.BetterMediaStore
import io.ymusic.mediastore.model.MediaStoreItem
import io.ymusic.mediastore.model.TagFields
import io.ymusic.settings.BoolSetting
import io.ymusic.settings.StringSetSetting
import io.ymusic.settings.StringSetting
import io.ymusic.settings.flow
import io.ymusic.settings.put
import io.ymusic.ui.coconut.MusicBrainzMatch
import io.ymusic.ui.icons.FIcons
import io.ymusic.ui.icons.Photo
import io.ymusic.ui.icons.Star
import io.ymusic.ui.icons.StarFill
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import okio.buffer
import okio.use

/** Coconut's own settings (kept apart from YMusic's AppSettings). */
object CoconutSettings {
    val songFilter = StringSetting("coconut.songFilter", "all")
    val eqLocked = BoolSetting("coconut.eqLocked", false)
    /** Audiobook mode on for these folders (bucket ids). */
    val audiobookFolders = StringSetSetting("coconut.audiobookFolders")
    /** Audiobook mode also on for any single file of 20+ minutes. */
    val audiobookLongFiles = BoolSetting("coconut.audiobookLongFiles", true)
    const val LONG_FILE_MS = 20 * 60_000L
}

// ---- formats + filters -------------------------------------------------------------------------------------------

/** A short format label for a file ("FLAC", "ALAC", "MP3", "Opus"…), from its codec, else its MIME type. */
internal fun formatLabel(item: MediaStoreItem): String {
    val codec = item.audioCodec?.lowercase()
    return when {
        codec == null -> item.mimeType.substringAfter('/').substringAfter("x-").uppercase().take(6)
        codec == "flac" -> "FLAC"
        codec == "alac" -> "ALAC"
        codec == "mp3" || codec == "mp3float" -> "MP3"
        codec == "aac" || codec == "aac_latm" -> "AAC"
        codec == "opus" -> "Opus"
        codec == "vorbis" -> "Vorbis"
        codec == "ape" -> "APE"
        codec == "wavpack" -> "WavPack"
        codec == "tta" -> "TTA"
        codec.startsWith("dsd") -> "DSD"
        codec.startsWith("pcm") -> "PCM"
        codec == "ac3" || codec == "eac3" -> "Dolby"
        else -> codec.uppercase().take(8)
    }
}

internal fun isLossless(item: MediaStoreItem): Boolean = formatLabel(item) in setOf("FLAC", "ALAC", "APE", "WavPack", "TTA", "DSD", "PCM")

/** "FLAC · 24-bit / 96 kHz · 2,304 kbps · Stereo", the parts that are known. */
internal fun audioDetailsLine(item: MediaStoreItem): String = listOfNotNull(
    formatLabel(item),
    run {
        val bits = item.bitDepth?.let { if (it == 1) "1-bit DSD" else "$it-bit" }
        val rate = item.sampleRate?.let { hz ->
            val khz = hz / 1000.0
            if (khz == khz.toLong().toDouble()) "${khz.toLong()} kHz" else "${(khz * 10).toLong() / 10.0} kHz"
        }
        listOfNotNull(bits, rate).joinToString(" / ").ifEmpty { null }
    },
    item.bitrate?.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
    item.channels?.let { if (it == 1) "Mono" else if (it == 2) "Stereo" else "$it ch" },
    if (item.isHiRes) "Hi-Res" else null,
).joinToString(" · ")

/** What the Songs-tab filter needs beyond the items: play history order and ratings. */
internal class SongFilterContext(val recentCodes: List<String>, val ratings: Map<Long, Int>)

@Composable
internal fun rememberSongFilterContext(graph: AppGraph, store: BetterMediaStore): SongFilterContext {
    val ctx by produceState(SongFilterContext(emptyList(), emptyMap()), store, graph.playHistory) {
        val history = graph.playHistory
        merge(store.statsChanges(), history?.changes ?: kotlinx.coroutines.flow.emptyFlow())
            .onStart { emit(Unit) }
            .collect {
                value = SongFilterContext(
                    recentCodes = runCatching { history?.localRecent() }.getOrNull().orEmpty(),
                    ratings = runCatching { store.ratings() }.getOrDefault(emptyMap()),
                )
            }
    }
    return ctx
}

/** Applies a Songs filter. Returns null for "keep the user's sort"; else the filtered list in its own order. */
internal fun applySongFilter(songs: List<MediaStoreItem>, filter: String, ctx: SongFilterContext): Pair<List<MediaStoreItem>, Boolean> = when {
    filter == "recent" -> {
        val rank = ctx.recentCodes.withIndex().associate { it.value to it.index }
        songs.filter { it.playlistCode in rank }.sortedBy { rank[it.playlistCode] } to true
    }
    filter == "unplayed" -> {
        // Play history keeps a bounded recent window, so "unplayed" means "not in recent history".
        val played = ctx.recentCodes.toHashSet()
        songs.filter { it.playlistCode !in played } to false
    }
    filter == "rated" -> songs.filter { (ctx.ratings[it.id] ?: 0) > 0 }.sortedByDescending { ctx.ratings[it.id] } to true
    filter == "hires" -> songs.filter { it.isHiRes } to false
    filter == "lossless" -> songs.filter { isLossless(it) } to false
    filter.startsWith("fmt:") -> filter.removePrefix("fmt:").let { f -> songs.filter { formatLabel(it) == f } } to false
    else -> songs to false
}

/** The Songs tab's filter chips: All · Recently played · Unplayed · Top rated · Hi-Res · Lossless · each format present. */
@Composable
internal fun SongFilterChips(allSongs: List<MediaStoreItem>, filter: String, onChange: (String) -> Unit) {
    val formats = remember(allSongs) { allSongs.groupingBy { formatLabel(it) }.eachCount().entries.sortedByDescending { it.value }.map { it.key } }
    val hasHiRes = remember(allSongs) { allSongs.any { it.isHiRes } }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LibraryChip("All", filter == "all") { onChange("all") }
        LibraryChip("Recently played", filter == "recent") { onChange("recent") }
        LibraryChip("Unplayed", filter == "unplayed") { onChange("unplayed") }
        LibraryChip("Top rated", filter == "rated", icon = FIcons.StarFill) { onChange("rated") }
        if (hasHiRes) LibraryChip("Hi-Res", filter == "hires") { onChange("hires") }
        LibraryChip("Lossless", filter == "lossless") { onChange("lossless") }
        if (formats.size > 1) formats.forEach { f -> LibraryChip(f, filter == "fmt:$f") { onChange("fmt:$f") } }
    }
}

// ---- song actions: info, rating, tag editor, lyrics ---------------------------------------------------------------

internal val LocalCoconutSongActions = compositionLocalOf<CoconutSongActions?> { null }

/** Coconut's per-song dialogs (Song info + rating, Edit tags for one or many, Lyrics), requested from menus. */
@Stable
internal class CoconutSongActions(private val graph: AppGraph) {
    var infoFor by mutableStateOf<MediaStoreItem?>(null)
    var editFor by mutableStateOf<List<MediaStoreItem>?>(null)
    var lyricsFor by mutableStateOf<MediaStoreItem?>(null)
    /** The Now Playing lyrics view (live LRC highlight). */
    var nowPlayingLyrics by mutableStateOf<MediaStoreItem?>(null)
    val canEditTags: Boolean get() = graph.coconut != null

    @Composable
    fun Dialogs() {
        val store = graph.mediaStore ?: return
        infoFor?.let { SongInfoDialog(graph, store, it, onDismiss = { infoFor = null }, onEdit = { infoFor = null; editFor = listOf(it) }, onLyrics = { infoFor = null; lyricsFor = it }) }
        editFor?.let { TagEditorDialog(graph, store, it, onDismiss = { editFor = null }) }
        lyricsFor?.let { LyricsDialog(graph, store, it, positionMs = null, onDismiss = { lyricsFor = null }) }
    }
}

@Composable
internal fun StarRating(rating: Int, onRate: (Int) -> Unit, size: androidx.compose.ui.unit.Dp = 28.dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (i in 1..5) {
            Icon(
                if (i <= rating) FIcons.StarFill else FIcons.Star,
                contentDescription = "$i star${if (i > 1) "s" else ""}",
                tint = if (i <= rating) DesignColors.Accent else DesignColors.InkMuted,
                modifier = Modifier.size(size).clip(RoundedCornerShape(6.dp)).clickable { onRate(if (rating == i) 0 else i) },
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, Modifier.width(110.dp), style = TextStyle(fontSize = 13.sp, color = DesignColors.InkSecondary))
        Text(value, style = TextStyle(fontSize = 13.sp, color = DesignColors.InkStrong))
    }
}

@Composable
private fun SongInfoDialog(
    graph: AppGraph,
    store: BetterMediaStore,
    song: MediaStoreItem,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onLyrics: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var rating by remember(song.id) { mutableStateOf(0) }
    LaunchedEffect(song.id) { rating = store.ratings()[song.id] ?: 0 }
    val scroll = rememberScrollState()
    ElevatedBarDialog(
        title = song.title,
        onDismiss = onDismiss,
        canScrollBackward = scroll.canScrollBackward,
        canScrollForward = scroll.canScrollForward,
        buttons = {
            DialogSecondaryButton("Lyrics", onClick = onLyrics)
            if (graph.coconut != null) DialogSecondaryButton("Edit tags", onClick = onEdit)
            TextButton(onClick = onDismiss) { Text("Done", color = DesignColors.Accent) }
        },
    ) {
        Column(Modifier.verticalScroll(scroll).padding(16.dp)) {
            StarRating(rating, onRate = { r -> rating = r; scope.launch { store.setRating(song.id, r) } })
            Spacer(Modifier.height(12.dp))
            Text(audioDetailsLine(song), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = DesignColors.InkStrong))
            Spacer(Modifier.height(8.dp))
            DetailRow("Artist", song.artist)
            DetailRow("Album", song.album)
            DetailRow("Genre", song.genre)
            DetailRow("Year", song.year?.toString())
            DetailRow("Track", song.trackNumber?.toString())
            DetailRow("Length", song.durationMs?.let { coconutDuration(it) })
            DetailRow("Codec", song.audioCodec)
            DetailRow("Bit depth", song.bitDepth?.let { if (it == 1) "1-bit (DSD)" else "$it-bit" })
            DetailRow("Sample rate", song.sampleRate?.let { "$it Hz" })
            DetailRow("Bitrate", song.bitrate?.let { "${it / 1000} kbps" })
            DetailRow("Channels", song.channels?.toString())
            DetailRow("Type", song.mimeType)
            DetailRow("Size", "${(song.fileSize / 1024.0 / 1024.0 * 10).toLong() / 10.0} MB")
            DetailRow("File", song.uri.toString().substringAfterLast("%2F").substringAfterLast('/'))
            if (song.bitDepth == null && song.sampleRate == null) {
                Text(
                    "Rescan the folder to read bit depth and sample rate for files added before this version.",
                    style = TextStyle(fontSize = 12.sp, color = DesignColors.InkSecondary),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/**
 * Tag editor. One song: title/artist/album/genre/year/track, rating, artwork, embedded lyrics, MusicBrainz lookup.
 * Several songs: only the fields typed in are applied to all (artist/album/genre/year, rating, artwork).
 */
@Composable
private fun TagEditorDialog(graph: AppGraph, store: BetterMediaStore, songs: List<MediaStoreItem>, onDismiss: () -> Unit) {
    val platform = graph.coconut
    val single = songs.singleOrNull()
    val scope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    var title by remember { mutableStateOf(single?.title ?: "") }
    var artist by remember { mutableStateOf(single?.artist ?: "") }
    var album by remember { mutableStateOf(single?.album ?: "") }
    var genre by remember { mutableStateOf(single?.genre ?: "") }
    var year by remember { mutableStateOf(single?.year?.toString() ?: "") }
    var track by remember { mutableStateOf(single?.trackNumber?.toString() ?: "") }
    var rating by remember { mutableStateOf(-1) }
    var artwork by remember { mutableStateOf<ByteArray?>(null) }
    var lyrics by remember { mutableStateOf<String?>(null) }
    var lyricsEdited by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var matches by remember { mutableStateOf<List<MusicBrainzMatch>?>(null) }
    LaunchedEffect(single?.id) {
        if (single != null) {
            rating = store.ratings()[single.id] ?: 0
            lyrics = runCatching { platform?.embeddedLyrics(single) }.getOrNull()
        } else {
            rating = -1
        }
    }
    val scroll = rememberScrollState()
    ElevatedBarDialog(
        title = if (single != null) "Edit tags" else "Edit tags · ${songs.size} songs",
        onDismiss = { if (!busy) onDismiss() },
        canScrollBackward = scroll.canScrollBackward,
        canScrollForward = scroll.canScrollForward,
        dismissOnClickOutside = false,
        buttons = {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            DialogSecondaryButton("Cancel", enabled = !busy, onClick = onDismiss)
            TextButton(
                enabled = !busy && platform != null,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        var failed = 0
                        var lastError: String? = null
                        for (song in songs) {
                            val tags = if (single != null) {
                                TagFields(
                                    title = title.ifBlank { song.title },
                                    artist = artist.ifBlank { null },
                                    album = album.ifBlank { null },
                                    genre = genre.ifBlank { null },
                                    year = year.trim().toIntOrNull(),
                                    trackNumber = track.trim().toIntOrNull(),
                                )
                            } else {
                                TagFields(
                                    title = song.title,
                                    artist = artist.ifBlank { song.artist },
                                    album = album.ifBlank { song.album },
                                    genre = genre.ifBlank { song.genre },
                                    year = year.trim().toIntOrNull() ?: song.year,
                                    trackNumber = song.trackNumber,
                                )
                            }
                            val changedTags = tags != TagFields(song.title, song.artist, song.album, song.genre, song.year, song.trackNumber)
                            val writeLyrics = if (single != null && lyricsEdited) lyrics.orEmpty() else null
                            if (changedTags || artwork != null || writeLyrics != null) {
                                val err = platform!!.writeTags(song, tags, artwork, writeLyrics)
                                if (err != null) {
                                    failed++
                                    lastError = err
                                    continue
                                }
                                store.updateTags(song.id, tags)
                            }
                            if (rating >= 0) store.setRating(song.id, rating)
                        }
                        busy = false
                        if (failed == 0) {
                            snackbar(if (songs.size == 1) "Tags saved" else "Tags saved for ${songs.size} songs")
                            onDismiss()
                        } else {
                            error = "Couldn't save $failed of ${songs.size}: $lastError"
                        }
                    }
                },
            ) { Text("Save", color = DesignColors.Accent) }
        },
    ) {
        Column(Modifier.verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (single == null) {
                Text("Leave a field empty to keep each song's own value.", style = TextStyle(fontSize = 12.sp, color = DesignColors.InkSecondary))
            }
            if (single != null) Field("Title", title) { title = it }
            Field("Artist", artist) { artist = it }
            Field("Album", album) { album = it }
            Field("Genre", genre) { genre = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Field("Year", year, number = true) { year = it } }
                if (single != null) Box(Modifier.weight(1f)) { Field("Track", track, number = true) { track = it } }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Rating", Modifier.width(72.dp), style = TextStyle(fontSize = 13.sp, color = DesignColors.InkSecondary))
                StarRating(rating.coerceAtLeast(0), onRate = { rating = it })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val open = graph.openDocument
                if (open != null) {
                    LibraryChip(if (artwork == null) "Choose artwork" else "Artwork chosen ✓", artwork != null, icon = FIcons.Photo) {
                        scope.launch {
                            artwork = open(listOf("image/jpeg", "image/png"))?.buffer()?.use { it.readByteArray() }
                        }
                    }
                }
                if (platform != null && single != null) {
                    LibraryChip("Look up on MusicBrainz", false) {
                        scope.launch {
                            busy = true
                            matches = runCatching { platform.musicBrainzSearch(title, artist.ifBlank { null }) }
                                .onFailure { error = "MusicBrainz: ${it.message}" }.getOrNull()
                            busy = false
                        }
                    }
                }
            }
            matches?.let { list ->
                if (list.isEmpty()) Text("No MusicBrainz matches.", style = TextStyle(fontSize = 13.sp, color = DesignColors.InkSecondary))
                list.take(6).forEach { m ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(DesignColors.SettingsCard)
                            .clickable {
                                title = m.title
                                m.artist?.let { artist = it }
                                m.album?.let { album = it }
                                m.year?.let { year = it.toString() }
                                m.trackNumber?.let { track = it.toString() }
                                m.genre?.let { genre = it }
                                matches = null
                                val release = m.releaseId
                                if (release != null && platform != null) {
                                    scope.launch {
                                        busy = true
                                        platform.coverArt(release)?.let { artwork = it }
                                        busy = false
                                    }
                                }
                            }
                            .padding(10.dp),
                    ) {
                        Text("${m.title} · ${m.artist.orEmpty()}", style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = DesignColors.InkStrong))
                        Text(listOfNotNull(m.album, m.year?.toString(), "match ${m.score}%").joinToString(" · "), style = TextStyle(fontSize = 12.sp, color = DesignColors.InkSecondary))
                    }
                }
            }
            if (single != null) {
                OutlinedTextField(
                    value = lyrics.orEmpty(),
                    onValueChange = { lyrics = it; lyricsEdited = true },
                    label = { Text("Embedded lyrics (plain or LRC)") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                )
            }
            error?.let { Text(it, style = TextStyle(fontSize = 13.sp, color = DesignColors.Accent)) }
            Text(
                "Tags are written into the file itself (no re-encode). Ratings stay in Coconut's library.",
                style = TextStyle(fontSize = 11.sp, color = DesignColors.InkSecondary),
            )
        }
    }
}

@Composable
private fun Field(label: String, value: String, number: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = Modifier.fillMaxWidth(),
    )
}

// ---- lyrics ------------------------------------------------------------------------------------------------------

internal class LrcLine(val timeMs: Long, val text: String)

private val LRC_TIME = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

/** Parses LRC ("[mm:ss.xx] line", several stamps per line allowed). Null when the text has no timestamps. */
internal fun parseLrc(text: String): List<LrcLine>? {
    val out = mutableListOf<LrcLine>()
    text.lineSequence().forEach { raw ->
        val stamps = LRC_TIME.findAll(raw).toList()
        if (stamps.isEmpty()) return@forEach
        val lyric = raw.substring(stamps.last().range.last + 1).trim()
        stamps.forEach { m ->
            val min = m.groupValues[1].toLong()
            val sec = m.groupValues[2].toLong()
            val frac = m.groupValues[3]
            val fracMs = when (frac.length) { 0 -> 0L; 1 -> frac.toLong() * 100; 2 -> frac.toLong() * 10; else -> frac.take(3).toLong() }
            out += LrcLine(min * 60_000 + sec * 1000 + fracMs, lyric)
        }
    }
    return out.sortedBy { it.timeMs }.takeIf { it.isNotEmpty() }
}

/** Where a song's lyrics come from, best first: imported .lrc, a sidecar .lrc next to the file, the file's tags. */
internal suspend fun loadLyrics(graph: AppGraph, store: BetterMediaStore, song: MediaStoreItem): Pair<String, String>? {
    store.importedLyrics(song.playlistCode)?.let { return it to "Imported" }
    val platform = graph.coconut ?: return null
    runCatching { platform.sidecarLyrics(song) }.getOrNull()?.let { return it to "From .lrc file" }
    runCatching { platform.embeddedLyrics(song) }.getOrNull()?.let { return it to "Embedded" }
    return null
}

/**
 * Lyrics for a local song: synced (LRC, the current line highlighted and followed) or plain. Import an .lrc,
 * or clear the import. [positionMs] null = not the playing song (no highlight).
 */
@Composable
internal fun LyricsDialog(graph: AppGraph, store: BetterMediaStore, song: MediaStoreItem, positionMs: (() -> Long)?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableStateOf(0) }
    val loaded by produceState<Pair<String, String>?>(null, song.id, reload) { value = loadLyrics(graph, store, song) }
    val lrc = remember(loaded) { loaded?.first?.let { parseLrc(it) } }
    val scroll = rememberScrollState()
    val live = positionMs != null && lrc != null
    var now by remember { mutableStateOf(0L) }
    if (live) {
        LaunchedEffect(song.id) {
            while (true) {
                now = positionMs!!()
                kotlinx.coroutines.delay(200)
            }
        }
    }
    val currentIndex = lrc?.indexOfLast { it.timeMs <= now } ?: -1
    ElevatedBarDialog(
        title = song.title,
        onDismiss = onDismiss,
        canScrollBackward = scroll.canScrollBackward,
        canScrollForward = scroll.canScrollForward,
        buttons = {
            val open = graph.openDocument
            if (open != null) {
                DialogSecondaryButton("Import .lrc") {
                    scope.launch {
                        val text = open(listOf("application/octet-stream", "text/plain", "application/x-subrip", "*/*"))
                            ?.buffer()?.use { it.readUtf8() }
                        if (!text.isNullOrBlank()) {
                            store.setImportedLyrics(song.playlistCode, text)
                            reload++
                        }
                    }
                }
            }
            if (loaded?.second == "Imported") {
                DialogSecondaryButton("Remove import") {
                    scope.launch { store.setImportedLyrics(song.playlistCode, null); reload++ }
                }
            }
            TextButton(onClick = onDismiss) { Text("Done", color = DesignColors.Accent) }
        },
    ) {
        Column(Modifier.verticalScroll(scroll).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val text = loaded
            when {
                text == null -> Text(
                    "No lyrics for this song yet. Import an .lrc file, put one next to the song with the same name, or add lyrics in Edit tags.",
                    style = TextStyle(fontSize = 15.sp, color = DesignColors.InkSecondary),
                )
                lrc != null -> {
                    Text(text.second + " · synced", style = TextStyle(fontSize = 11.sp, color = DesignColors.InkSecondary))
                    lrc.forEachIndexed { i, line ->
                        val active = i == currentIndex
                        Text(
                            line.text.ifEmpty { "♪" },
                            style = TextStyle(
                                fontSize = if (active) 22.sp else 19.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (active || !live) DesignColors.InkStrong else DesignColors.InkMuted,
                            ),
                            modifier = Modifier.clickable(enabled = live) { graph.player.seekTo(line.timeMs) },
                        )
                    }
                    if (live && currentIndex > 2) {
                        LaunchedEffect(currentIndex) {
                            val frac = currentIndex.toFloat() / lrc.size
                            scroll.animateScrollTo((scroll.maxValue * frac).toInt())
                        }
                    }
                }
                else -> {
                    Text(text.second, style = TextStyle(fontSize = 11.sp, color = DesignColors.InkSecondary))
                    Text(text.first, style = TextStyle(fontSize = 18.sp, lineHeight = 28.sp, color = DesignColors.InkStrong))
                }
            }
        }
    }
}

// ---- audiobook mode ----------------------------------------------------------------------------------------------

/**
 * Audiobook mode: files in an audiobook folder (or any file of 20+ minutes, when that's on) remember where you
 * stopped and resume there. Runs app-wide; saves every 5 s while playing, clears near the end.
 */
@Composable
internal fun AudiobookResumeEffect(graph: AppGraph) {
    val store = graph.mediaStore ?: return
    val player = graph.player
    LaunchedEffect(store, player) {
        val folders = graph.settings.flow(CoconutSettings.audiobookFolders)
        val longFiles = graph.settings.flow(CoconutSettings.audiobookLongFiles)
        var currentId: Long? = null
        var currentIsBook = false
        var resumed = false
        while (true) {
            kotlinx.coroutines.delay(1000)
            val item = player.queue.value.currentItem as? io.ymusic.player.PlayableItem.LocalMedia
            val id = item?.mediaId
            if (id != currentId) {
                currentId = id
                resumed = false
                currentIsBook = if (id == null) {
                    false
                } else {
                    val song = runCatching { store.findItem(id) }.getOrNull()
                    song != null && (
                        song.bucketId?.toString() in folders.value ||
                            (longFiles.value && (song.durationMs ?: 0) >= CoconutSettings.LONG_FILE_MS)
                        )
                }
            }
            if (!currentIsBook || id == null) continue
            val progress = player.progress.value
            if (!resumed) {
                resumed = true
                val saved = runCatching { store.resumePosition(id) }.getOrNull()
                if (saved != null && saved > 5_000 && progress.positionMs < 3_000) player.seekTo(saved)
                continue
            }
            val duration = progress.durationMs
            val pos = progress.positionMs
            if (duration > 0 && pos > duration - 15_000) {
                store.setResumePosition(id, null)
            } else if (pos > 5_000 && (pos / 1000) % 5 == 0L) {
                store.setResumePosition(id, pos)
            }
        }
    }
}

/** A folder's "Audiobook mode" toggle label + action, for the folder menu. */
@Composable
internal fun rememberAudiobookFolderToggle(graph: AppGraph): Pair<(Long) -> Boolean, (Long) -> Unit> {
    val scope = rememberCoroutineScope()
    val folders by graph.settings.flow(CoconutSettings.audiobookFolders).collectAsState()
    return { id: Long -> id.toString() in folders } to { id: Long ->
        scope.launch {
            val key = id.toString()
            graph.settings.put(CoconutSettings.audiobookFolders, if (key in folders) folders - key else folders + key)
        }
    }
}

@Composable
internal fun CoconutSwitchRow(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = TextStyle(fontSize = 15.sp, color = DesignColors.InkStrong))
            hint?.let { Text(it, style = TextStyle(fontSize = 12.sp, color = DesignColors.InkSecondary)) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

internal fun coconutDuration(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = (s % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
}

internal val LocalAudiobookFolders = compositionLocalOf<Pair<(Long) -> Boolean, (Long) -> Unit>?> { null }
internal val LocalOpenNetworkSources = compositionLocalOf<(() -> Unit)?> { null }

/** Lyrics for library item [itemId] (imported → sidecar .lrc → embedded), for the lyrics widget. */
suspend fun coconutLyricsFor(graph: AppGraph, itemId: Long): String? {
    val store = graph.mediaStore ?: return null
    val song = store.findItem(itemId) ?: return null
    return loadLyrics(graph, store, song)?.first
}

/** The LRC line at [positionMs] and the next one, or null when [lyrics] isn't synced. */
fun coconutLrcLines(lyrics: String, positionMs: Long): Pair<String, String?>? {
    val lines = parseLrc(lyrics) ?: return null
    val i = lines.indexOfLast { it.timeMs <= positionMs }
    val now = if (i >= 0) lines[i].text.ifEmpty { "♪" } else "♪"
    return now to lines.getOrNull(i + 1)?.text
}
