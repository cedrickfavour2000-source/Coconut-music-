package io.ymusic.android

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import io.ymusic.mediascanner.MediaScanner
import io.ymusic.mediastore.BetterMediaStore
import io.ymusic.mediastore.model.MediaStoreItem
import io.ymusic.mediastore.model.TagFields
import io.ymusic.settings.SettingsStore
import io.ymusic.ui.coconut.AudioExtensions
import io.ymusic.ui.coconut.CoconutPlatform
import io.ymusic.ui.coconut.MusicBrainzMatch
import io.ymusic.ui.coconut.NetEntry
import io.ymusic.ui.coconut.NetSource
import io.ymusic.ui.coconut.NetSourceKind
import io.ymusic.ui.coconut.NetworkSources
import io.ymusic.ui.downloadLocationFolder
import kmpffmpeg.AndroidFfInputResolver
import kmpffmpeg.FfmpegRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val USER_AGENT = "Coconut/4.0 ( https://github.com/cedrickfavour2000-source/Coconut-music- )"
private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.readonly"

/**
 * Coconut's Android side: tag writing + embedded lyrics through the bundled ffmpeg, MusicBrainz / Cover Art
 * Archive lookups, and the SMB / WebDAV / Google Drive sources (browse, stream through a 127.0.0.1 Range proxy,
 * download into the Library's download folder).
 */
class CoconutAndroid(
    private val context: Context,
    private val ffmpegBin: String?,
    private val mediaStore: BetterMediaStore,
    private val settings: SettingsStore,
    private val scanner: () -> MediaScanner?,
    /** Runs a sign-in resolution intent in the foreground activity and returns its result data. */
    private val intentSenderLauncher: () -> (suspend (IntentSender) -> Intent?)?,
) : CoconutPlatform {

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val runner: FfmpegRunner? = ffmpegBin?.let { FfmpegRunner(it, AndroidFfInputResolver(context.contentResolver)) }

    // ---- tags ----------------------------------------------------------------------------------------------------

    private fun extensionOf(item: MediaStoreItem): String {
        val name = Uri.decode(item.uri.toString()).substringAfterLast('/')
        return name.substringAfterLast('.', "").lowercase()
    }

    private fun muxerFor(ext: String): String? = when (ext) {
        "mp3" -> "mp3"
        "flac" -> "flac"
        "m4a", "m4b", "mp4", "alac", "aac" -> "ipod"
        "ogg", "oga", "opus" -> "ogg"
        "wav", "wave" -> "wav"
        "mka", "webm" -> "matroska"
        else -> null
    }

    override suspend fun writeTags(item: MediaStoreItem, tags: TagFields, artwork: ByteArray?, lyrics: String?): String? {
        val ffmpeg = runner ?: return "ffmpeg isn't available on this device"
        val ext = extensionOf(item)
        val muxer = muxerFor(ext) ?: return "Editing tags in .$ext files isn't supported yet"
        return withContext(Dispatchers.IO) {
            val work = File(context.cacheDir, "coconut-tags").apply { mkdirs() }
            val out = File(work, "out-${System.nanoTime()}.$ext")
            val art = artwork?.let { File(work, "art-${System.nanoTime()}.jpg").apply { writeBytes(it) } }
            try {
                val args = mutableListOf("-i", "{in0}")
                val withArt = art != null && muxer != "ogg" && muxer != "wav"
                if (withArt) args += listOf("-i", art!!.absolutePath)
                // Keep the audio; keep the old cover unless a new one replaces it.
                args += listOf("-map", "0:a")
                if (withArt) args += listOf("-map", "1:0") else args += listOf("-map", "0:v?")
                args += listOf("-c", "copy", "-map_metadata", "0")
                fun meta(key: String, value: String?) { args += listOf("-metadata", "$key=${value.orEmpty()}") }
                meta("title", tags.title)
                meta("artist", tags.artist)
                meta("album", tags.album)
                meta("genre", tags.genre)
                meta("date", tags.year?.toString())
                meta("track", tags.trackNumber?.toString())
                if (lyrics != null) {
                    // mp3 → USLT, mp4 → ©lyr, Vorbis/FLAC → LYRICS.
                    if (muxer == "mp3") meta("lyrics-eng", lyrics) else meta("lyrics", lyrics)
                }
                if (withArt) args += listOf("-disposition:v:0", "attached_pic")
                if (muxer == "mp3") args += listOf("-id3v2_version", "3")
                args += listOf("-f", muxer, out.absolutePath)
                val result = ffmpeg.run(args, listOf(kmpcommon.uri.Uri.parse(item.uri.toString())))
                if (!result.ok || !out.exists() || out.length() == 0L) {
                    return@withContext "ffmpeg: " + result.stderr.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()
                }
                // Write back over the original (SAF "wt" truncates).
                val target = Uri.parse(item.uri.toString())
                val stream: OutputStream = if (target.scheme == "file" || target.scheme == null) {
                    File(target.path!!).outputStream()
                } else {
                    context.contentResolver.openOutputStream(target, "wt") ?: return@withContext "Can't write to this file"
                }
                stream.use { o -> out.inputStream().use { it.copyTo(o) } }
                null
            } catch (e: SecurityException) {
                "No permission to write this folder (re-add it in Library)"
            } catch (e: Exception) {
                e.message ?: e.toString()
            } finally {
                out.delete()
                art?.delete()
            }
        }
    }

    override suspend fun embeddedLyrics(item: MediaStoreItem): String? {
        val ffmpeg = runner ?: return null
        val result = ffmpeg.run(listOf("-i", "{in0}"), listOf(kmpcommon.uri.Uri.parse(item.uri.toString())), timeoutMs = 15_000)
        return parseLyricsTag(result.stderr)
    }

    override suspend fun sidecarLyrics(item: MediaStoreItem): String? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(item.uri.toString())
        val base = Uri.decode(uri.toString()).substringAfterLast('/').substringBeforeLast('.')
        runCatching {
            when (uri.scheme) {
                "file", null -> {
                    val f = File(uri.path!!)
                    listOf("lrc", "LRC", "txt").map { File(f.parentFile, "$base.$it") }.firstOrNull { it.exists() }?.readText()
                }
                "content" -> {
                    // A SAF tree document: list its parent folder for "<name>.lrc".
                    val docId = DocumentsContract.getDocumentId(uri)
                    val parentId = docId.substringBeforeLast('/', "")
                    if (parentId.isEmpty() || !DocumentsContract.isTreeUri(uri) && !uri.pathSegments.contains("tree")) return@runCatching null
                    val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parentId)
                    context.contentResolver.query(
                        children,
                        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                        null, null, null,
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val name = c.getString(1) ?: continue
                            if (name.equals("$base.lrc", true) || name.equals("$base.txt", true)) {
                                val doc = DocumentsContract.buildDocumentUriUsingTree(uri, c.getString(0))
                                return@runCatching context.contentResolver.openInputStream(doc)?.use { it.readBytes().decodeToString() }
                            }
                        }
                    }
                    null
                }
                else -> null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    // ---- MusicBrainz -----------------------------------------------------------------------------------------------

    private var lastMbCall = 0L

    private suspend fun mbGet(url: String): JSONObject = withContext(Dispatchers.IO) {
        // MusicBrainz asks for at most one request per second.
        val wait = 1100 - (System.currentTimeMillis() - lastMbCall)
        if (wait > 0) Thread.sleep(wait)
        lastMbCall = System.currentTimeMillis()
        http.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "application/json").build())
            .execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                JSONObject(r.body!!.string())
            }
    }

    override suspend fun musicBrainzSearch(title: String, artist: String?): List<MusicBrainzMatch> {
        fun esc(s: String) = s.replace(Regex("""([+\-&|!(){}\[\]^"~*?:\\/])"""), "\\\\$1")
        val q = buildString {
            append("recording:\"").append(esc(title)).append('"')
            if (!artist.isNullOrBlank()) append(" AND artist:\"").append(esc(artist)).append('"')
        }
        val json = mbGet("https://musicbrainz.org/ws/2/recording?fmt=json&limit=10&query=" + URLEncoder.encode(q, "UTF-8"))
        val recs = json.optJSONArray("recordings") ?: return emptyList()
        return (0 until recs.length()).map { i ->
            val r = recs.getJSONObject(i)
            val artistName = r.optJSONArray("artist-credit")?.let { ac ->
                (0 until ac.length()).joinToString("") { j ->
                    val c = ac.getJSONObject(j)
                    c.optString("name") + c.optString("joinphrase")
                }
            }
            val release = r.optJSONArray("releases")?.let { rel ->
                // Prefer an official album release.
                (0 until rel.length()).map { rel.getJSONObject(it) }
                    .sortedBy { if (it.optString("status") == "Official") 0 else 1 }
                    .firstOrNull()
            }
            val track = release?.optJSONArray("media")?.optJSONObject(0)?.optJSONArray("track")?.optJSONObject(0)
            val genre = r.optJSONArray("tags")?.let { tags ->
                (0 until tags.length()).map { tags.getJSONObject(it) }.maxByOrNull { it.optInt("count") }?.optString("name")
            }
            MusicBrainzMatch(
                recordingId = r.optString("id"),
                title = r.optString("title"),
                artist = artistName?.ifBlank { null },
                album = release?.optString("title")?.ifBlank { null },
                releaseId = release?.optString("id")?.ifBlank { null },
                year = (release?.optString("date") ?: r.optString("first-release-date")).take(4).toIntOrNull(),
                trackNumber = track?.optString("number")?.toIntOrNull(),
                genre = genre?.replaceFirstChar { it.uppercase() },
                score = r.optInt("score"),
            )
        }
    }

    override suspend fun coverArt(releaseId: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url("https://coverartarchive.org/release/$releaseId/front-500").header("User-Agent", USER_AGENT).build())
                .execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
        }.getOrNull()
    }

    // ---- network sources ---------------------------------------------------------------------------------------------

    override val network: NetworkSources = Network()

    private inner class Network : NetworkSources {
        private val prefs = context.getSharedPreferences("coconut-network", Context.MODE_PRIVATE)
        private val _sources = MutableStateFlow(load())
        override val sources: StateFlow<List<NetSource>> = _sources

        private fun load(): List<NetSource> = runCatching {
            val arr = JSONArray(prefs.getString("sources", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                NetSource(
                    id = o.getString("id"),
                    kind = NetSourceKind.valueOf(o.getString("kind")),
                    name = o.optString("name"),
                    address = o.optString("address"),
                    share = o.optString("share"),
                    user = o.optString("user"),
                    password = o.optString("password"),
                    rootId = o.optString("rootId"),
                    account = o.optString("account"),
                )
            }
        }.getOrDefault(emptyList())

        private fun persist(list: List<NetSource>) {
            val arr = JSONArray()
            list.forEach { s ->
                arr.put(
                    JSONObject().put("id", s.id).put("kind", s.kind.name).put("name", s.name).put("address", s.address)
                        .put("share", s.share).put("user", s.user).put("password", s.password).put("rootId", s.rootId).put("account", s.account),
                )
            }
            prefs.edit().putString("sources", arr.toString()).apply()
            _sources.value = list
        }

        override suspend fun save(source: NetSource) {
            val s = if (source.id.isBlank()) source.copy(id = UUID.randomUUID().toString()) else source
            persist(_sources.value.filterNot { it.id == s.id } + s)
        }

        override suspend fun remove(id: String) = persist(_sources.value.filterNot { it.id == id })

        override suspend fun list(source: NetSource, folderId: String?): List<NetEntry> = withContext(Dispatchers.IO) {
            val entries = when (source.kind) {
                NetSourceKind.Smb -> smbList(source, folderId ?: "")
                NetSourceKind.WebDav -> davList(source, folderId)
                NetSourceKind.GoogleDrive -> driveList(source, folderId ?: source.rootId.ifBlank { "root" })
            }
            entries.filter { it.isFolder || it.name.substringAfterLast('.', "").lowercase() in AudioExtensions }
                .sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
        }

        override fun streamUrl(source: NetSource, entry: NetEntry): String {
            val port = proxy.port
            val ext = entry.name.substringAfterLast('.', "bin")
            return "http://127.0.0.1:$port/${source.id}/${b64(entry.id)}/stream.$ext"
        }

        override suspend fun download(source: NetSource, entry: NetEntry, onProgress: (Float) -> Unit): String? = withContext(Dispatchers.IO) {
            try {
                openRange(source, entry.id, 0).use { opened ->
                    val total = if (entry.size > 0) entry.size else opened.length
                    importStream(entry.name, opened.mime ?: guessMime(entry.name), opened.stream) { done ->
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }

        override val driveConfigured: Boolean get() = true

        override suspend fun signInDrive(): String = driveToken(interactive = true).let { driveAccountEmail() ?: "Google Drive" }
    }

    // ---- import (downloads + share) ---------------------------------------------------------------------------------

    /**
     * Copies [input] into the Library's download folder as [name] and indexes it. Null on success, else a reason.
     * Used by network downloads and by "Share to Coconut" for audio files.
     */
    suspend fun importStream(name: String, mime: String, input: InputStream, onBytes: (Long) -> Unit = {}): String? = withContext(Dispatchers.IO) {
        val folder = settings.downloadLocationFolder()
            ?: return@withContext "Choose a download folder first (Library → a folder's menu → Download location)"
        val tree = Uri.parse(folder)
        val parent = if (DocumentsContract.isDocumentUri(context, tree)) tree
        else DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = if (tree.scheme == "file") {
            Uri.fromFile(File(tree.path!!, freeName(File(tree.path!!), name)))
        } else {
            DocumentsContract.createDocument(context.contentResolver, parent, mime, name) ?: return@withContext "Couldn't create the file"
        }
        val out = context.contentResolver.openOutputStream(doc, "w") ?: return@withContext "Couldn't open the file"
        out.use { o ->
            val buf = ByteArray(256 * 1024)
            var done = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                o.write(buf, 0, n)
                done += n
                onBytes(done)
            }
        }
        val bucket = mediaStore.findBucketByUri(kmpcommon.uri.Uri.parse(folder))
        val s = scanner()
        if (bucket != null && s != null) s.scan(kmpcommon.uri.Uri.parse(doc.toString()), intoBucket = bucket.id).collect()
        null
    }

    private fun freeName(dir: File, name: String): String {
        if (!File(dir, name).exists()) return name
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (File(dir, "${base}_$i.$ext").exists()) i++
        return "${base}_$i.$ext"
    }

    // ---- SMB ---------------------------------------------------------------------------------------------------------

    private val smbClient by lazy { SMBClient() }

    private fun <T> withShare(source: NetSource, block: (DiskShare) -> T): T {
        val host = source.address.substringBefore(':')
        val port = source.address.substringAfter(':', "445").toIntOrNull() ?: 445
        val conn = smbClient.connect(host, port)
        val auth = if (source.user.isBlank()) AuthenticationContext.guest()
        else {
            val domain = source.user.substringBefore('\\', "")
            val user = source.user.substringAfter('\\')
            AuthenticationContext(user, source.password.toCharArray(), domain.ifBlank { null })
        }
        val session = conn.authenticate(auth)
        val share = session.connectShare(source.share) as? DiskShare ?: run { session.close(); error("\"${source.share}\" isn't a disk share") }
        return try {
            block(share)
        } finally {
            runCatching { share.close() }
            runCatching { session.close() }
        }
    }

    private fun smbList(source: NetSource, path: String): List<NetEntry> = withShare(source) { share ->
        share.list(path).filter { it.fileName != "." && it.fileName != ".." && !it.fileName.startsWith(".") }.map { info ->
            val folder = info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
            NetEntry(
                id = if (path.isEmpty()) info.fileName else "$path\\${info.fileName}",
                name = info.fileName,
                isFolder = folder,
                size = info.endOfFile,
            )
        }
    }

    // ---- WebDAV ------------------------------------------------------------------------------------------------------

    private fun davAuth(b: Request.Builder, source: NetSource): Request.Builder {
        if (source.user.isNotBlank()) b.header("Authorization", okhttp3.Credentials.basic(source.user, source.password))
        return b.header("User-Agent", USER_AGENT)
    }

    private fun davUrl(source: NetSource, path: String?): String {
        val base = source.address.trimEnd('/')
        return if (path.isNullOrEmpty()) "$base/" else if (path.startsWith("http")) path else {
            val origin = Regex("^(https?://[^/]+)").find(base)?.value ?: base
            origin + path
        }
    }

    private fun davList(source: NetSource, path: String?): List<NetEntry> {
        val url = davUrl(source, path)
        val body = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:displayname/><d:resourcetype/><d:getcontentlength/><d:getcontenttype/></d:prop></d:propfind>"""
        val req = davAuth(Request.Builder().url(url).header("Depth", "1").method("PROPFIND", body.toRequestBody("application/xml".toMediaType())), source).build()
        val xml = http.newCall(req).execute().use { r ->
            if (r.code == 401) error("Wrong username or password")
            if (!r.isSuccessful) error("Server said ${r.code}")
            r.body!!.string()
        }
        val selfPath = Uri.parse(url).encodedPath ?: "/"
        val out = mutableListOf<NetEntry>()
        val parser = android.util.Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(xml.reader())
        }
        var href: String? = null
        var name: String? = null
        var folder = false
        var size = -1L
        var mime: String? = null
        var text = StringBuilder()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    text = StringBuilder()
                    when (parser.name) {
                        "response" -> { href = null; name = null; folder = false; size = -1; mime = null }
                        "collection" -> folder = true
                    }
                }
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "href" -> href = text.toString().trim()
                    "displayname" -> name = text.toString().trim().ifEmpty { null }
                    "getcontentlength" -> size = text.toString().trim().toLongOrNull() ?: -1
                    "getcontenttype" -> mime = text.toString().trim().ifEmpty { null }
                    "response" -> {
                        val h = href
                        if (h != null) {
                            val hPath = if (h.startsWith("http")) Uri.parse(h).encodedPath ?: h else h
                            if (hPath.trimEnd('/') != selfPath.trimEnd('/')) {
                                val display = name ?: URLDecoder.decode(hPath.trimEnd('/').substringAfterLast('/'), "UTF-8")
                                out += NetEntry(hPath, display, folder, size, mime)
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    // ---- Google Drive -------------------------------------------------------------------------------------------------

    @Volatile private var driveAccessToken: String? = null

    private suspend fun <T> com.google.android.gms.tasks.Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
        addOnCanceledListener { cont.cancel() }
    }

    /** An access token for drive.readonly; asks the user (account pick + consent) only when [interactive]. */
    private suspend fun driveToken(interactive: Boolean): String {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_SCOPE))).build()
        val client = Identity.getAuthorizationClient(context)
        val result: AuthorizationResult = client.authorize(request).await()
        val token = if (result.hasResolution()) {
            if (!interactive) error("Sign in to Google Drive again (Network sources → Google Drive)")
            val launch = intentSenderLauncher() ?: error("Open Coconut to sign in")
            val data = launch(result.pendingIntent!!.intentSender) ?: error("Sign-in was cancelled")
            client.getAuthorizationResultFromIntent(data).accessToken
        } else {
            result.accessToken
        }
        return (token ?: error("Google didn't return a Drive token. Check the OAuth setup in COCONUT.md")).also { driveAccessToken = it }
    }

    private suspend fun driveCall(build: (String) -> Request): okhttp3.Response {
        var token = driveAccessToken ?: driveToken(interactive = false)
        var resp = http.newCall(build(token)).execute()
        if (resp.code == 401) {
            resp.close()
            driveAccessToken = null
            token = driveToken(interactive = false)
            resp = http.newCall(build(token)).execute()
        }
        return resp
    }

    private suspend fun driveAccountEmail(): String? = runCatching {
        driveCall { t -> Request.Builder().url("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)").header("Authorization", "Bearer $t").build() }
            .use { r -> JSONObject(r.body!!.string()).optJSONObject("user")?.optString("emailAddress") }
    }.getOrNull()

    private suspend fun driveList(source: NetSource, folderId: String): List<NetEntry> {
        val out = mutableListOf<NetEntry>()
        var page: String? = null
        do {
            val q = URLEncoder.encode("'$folderId' in parents and trashed = false", "UTF-8")
            val url = "https://www.googleapis.com/drive/v3/files?q=$q&pageSize=1000&fields=nextPageToken,files(id,name,mimeType,size)" +
                "&supportsAllDrives=true&includeItemsFromAllDrives=true" + (page?.let { "&pageToken=$it" } ?: "")
            val json = driveCall { t -> Request.Builder().url(url).header("Authorization", "Bearer $t").build() }.use { r ->
                if (!r.isSuccessful) error("Drive said ${r.code}: ${r.body?.string()?.take(200)}")
                JSONObject(r.body!!.string())
            }
            val files = json.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val mime = f.optString("mimeType")
                out += NetEntry(f.getString("id"), f.optString("name"), mime == "application/vnd.google-apps.folder", f.optString("size").toLongOrNull() ?: -1, mime)
            }
            page = json.optString("nextPageToken").ifBlank { null }
        } while (page != null)
        return out
    }

    // ---- ranged open (shared by the stream proxy and downloads) --------------------------------------------------------

    private class Opened(val stream: InputStream, val length: Long, val mime: String?, val onClose: () -> Unit = {}) : java.io.Closeable {
        override fun close() {
            runCatching { stream.close() }
            runCatching { onClose() }
        }
    }

    /** Opens [id] from byte [from]; [length] is the whole file's size when known (-1 otherwise). */
    private suspend fun openRange(source: NetSource, id: String, from: Long): Opened = when (source.kind) {
        NetSourceKind.Smb -> withContext(Dispatchers.IO) {
            val host = source.address.substringBefore(':')
            val port = source.address.substringAfter(':', "445").toIntOrNull() ?: 445
            val conn = smbClient.connect(host, port)
            val auth = if (source.user.isBlank()) AuthenticationContext.guest() else AuthenticationContext(
                source.user.substringAfter('\\'), source.password.toCharArray(), source.user.substringBefore('\\', "").ifBlank { null },
            )
            val session = conn.authenticate(auth)
            val share = session.connectShare(source.share) as DiskShare
            val file = share.openFile(
                id, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
            )
            val length = file.fileInformation.standardInformation.endOfFile
            val input = file.inputStream
            if (from > 0) input.skipFully(from)
            Opened(input, length, guessMime(id), onClose = { file.close(); share.close(); session.close() })
        }
        NetSourceKind.WebDav -> withContext(Dispatchers.IO) {
            val req = davAuth(Request.Builder().url(davUrl(source, id)), source).apply { if (from > 0) header("Range", "bytes=$from-") }.build()
            val r = http.newCall(req).execute()
            if (!r.isSuccessful) { r.close(); error("Server said ${r.code}") }
            Opened(r.body!!.byteStream(), totalLength(r, from), r.header("Content-Type"), onClose = { r.close() })
        }
        NetSourceKind.GoogleDrive -> withContext(Dispatchers.IO) {
            val r = driveCall { t ->
                Request.Builder().url("https://www.googleapis.com/drive/v3/files/$id?alt=media&supportsAllDrives=true")
                    .header("Authorization", "Bearer $t").apply { if (from > 0) header("Range", "bytes=$from-") }.build()
            }
            if (!r.isSuccessful) { val c = r.code; r.close(); error("Drive said $c") }
            Opened(r.body!!.byteStream(), totalLength(r, from), r.header("Content-Type"), onClose = { r.close() })
        }
    }

    private fun totalLength(r: okhttp3.Response, from: Long): Long {
        r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.let { return it }
        val len = r.body?.contentLength() ?: -1
        return if (len >= 0 && r.code == 206) len + from else len
    }

    private fun InputStream.skipFully(n: Long) {
        var left = n
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val s = skip(left)
            if (s > 0) { left -= s; continue }
            val r = read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) break
            left -= r
        }
    }

    // ---- 127.0.0.1 Range proxy for the player --------------------------------------------------------------------------

    private val proxy by lazy { StreamProxy() }

    private inner class StreamProxy {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort

        init {
            thread(name = "coconut-stream-proxy", isDaemon = true) {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: continue
                    thread(name = "coconut-stream", isDaemon = true) { runCatching { serve(socket) }; runCatching { socket.close() } }
                }
            }
        }

        private fun serve(socket: Socket) {
            val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = input.readLine() ?: return
            var rangeFrom = 0L
            var hasRange = false
            while (true) {
                val line = input.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", true)) {
                    Regex("""bytes=(\d+)-""").find(line)?.groupValues?.get(1)?.toLongOrNull()?.let { rangeFrom = it; hasRange = true }
                }
            }
            val method = requestLine.substringBefore(' ')
            val parts = requestLine.split(' ').getOrNull(1)?.trim('/')?.split('/') ?: return
            val out = socket.getOutputStream()
            val source = network.sources.value.firstOrNull { it.id == parts.getOrNull(0) }
            val id = parts.getOrNull(1)?.let { unb64(it) }
            if (source == null || id == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val opened = try {
                kotlinx.coroutines.runBlocking { openRange(source, id, rangeFrom) }
            } catch (e: Exception) {
                out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            opened.use { o ->
                val total = o.length
                val mime = o.mime?.takeIf { it.startsWith("audio") || it.startsWith("video") } ?: guessMime(id)
                val header = StringBuilder()
                if (hasRange && total > 0) {
                    header.append("HTTP/1.1 206 Partial Content\r\n")
                    header.append("Content-Range: bytes $rangeFrom-${total - 1}/$total\r\n")
                    header.append("Content-Length: ${total - rangeFrom}\r\n")
                } else {
                    header.append("HTTP/1.1 200 OK\r\n")
                    if (total > 0) header.append("Content-Length: $total\r\n")
                }
                header.append("Accept-Ranges: bytes\r\nContent-Type: $mime\r\nConnection: close\r\n\r\n")
                out.write(header.toString().toByteArray())
                if (method == "HEAD") return
                o.stream.copyTo(out, 128 * 1024)
                out.flush()
            }
        }
    }

    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun unb64(s: String) = runCatching { String(Base64.decode(s, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)) }.getOrNull()
}

internal fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "mp3" -> "audio/mpeg"
    "m4a", "m4b", "alac", "aac", "mp4" -> "audio/mp4"
    "flac" -> "audio/flac"
    "ogg", "oga" -> "audio/ogg"
    "opus" -> "audio/opus"
    "wav", "wave" -> "audio/wav"
    "aif", "aiff", "aifc" -> "audio/aiff"
    "ape" -> "audio/x-ape"
    "wv" -> "audio/x-wavpack"
    "dsf" -> "audio/x-dsf"
    "dff" -> "audio/x-dff"
    "mka" -> "audio/x-matroska"
    "webm" -> "audio/webm"
    else -> "application/octet-stream"
}

/**
 * Lyrics from `ffmpeg -i` output: a `lyrics…` / `LYRICS` / `UNSYNCEDLYRICS` tag, with ffmpeg's multi-line
 * continuation lines (`    : next line`).
 */
internal fun parseLyricsTag(stderr: String): String? {
    val lines = stderr.lines()
    val keyLine = Regex("""^\s+(lyrics[^:]*|LYRICS|UNSYNCEDLYRICS|unsyncedlyrics|©lyr)\s*:\s?(.*)$""", RegexOption.IGNORE_CASE)
    val cont = Regex("""^\s+:\s?(.*)$""")
    for (i in lines.indices) {
        val m = keyLine.find(lines[i]) ?: continue
        val out = StringBuilder(m.groupValues[2])
        var j = i + 1
        while (j < lines.size) {
            val c = cont.find(lines[j]) ?: break
            out.append('\n').append(c.groupValues[1])
            j++
        }
        return out.toString().trim().ifEmpty { null }
    }
    return null
}
