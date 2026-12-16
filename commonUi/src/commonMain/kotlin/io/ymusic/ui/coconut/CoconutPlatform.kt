package io.ymusic.ui.coconut

import io.ymusic.mediastore.model.MediaStoreItem
import io.ymusic.mediastore.model.TagFields
import kotlinx.coroutines.flow.StateFlow

/**
 * Coconut's platform hooks for the local-library features YMusic doesn't have (tag editing, embedded lyrics,
 * MusicBrainz, network sources). Android implements it; other shells leave [io.ymusic.ui.AppGraph.coconut] null
 * and the features simply don't show.
 */
interface CoconutPlatform {
    /** Rewrite [item]'s file tags in place (ffmpeg stream copy, no re-encode). [artwork] replaces the cover
     *  when non-null, [lyrics] replaces the embedded lyrics when non-null (blank removes them).
     *  Returns null on success, else a short reason. */
    suspend fun writeTags(item: MediaStoreItem, tags: TagFields, artwork: ByteArray?, lyrics: String?): String?

    /** Lyrics embedded in the file's tags (USLT / LYRICS / ©lyr), or null. */
    suspend fun embeddedLyrics(item: MediaStoreItem): String?

    /** An `.lrc` (or `.txt`) next to the file with the same name, or null. */
    suspend fun sidecarLyrics(item: MediaStoreItem): String?

    /** MusicBrainz recording search (title + artist), best first. */
    suspend fun musicBrainzSearch(title: String, artist: String?): List<MusicBrainzMatch>

    /** Front cover from the Cover Art Archive for a MusicBrainz release, or null. */
    suspend fun coverArt(releaseId: String): ByteArray?

    /** SMB / WebDAV / Google Drive sources; null when the shell has none. */
    val network: NetworkSources?
}

data class MusicBrainzMatch(
    val recordingId: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val releaseId: String?,
    val year: Int?,
    val trackNumber: Int?,
    val genre: String?,
    val score: Int,
)

enum class NetSourceKind(val label: String) { Smb("SMB (Windows share / NAS)"), WebDav("WebDAV"), GoogleDrive("Google Drive") }

/**
 * One saved network source. SMB: [address] is the host (or host:port), [share] the share name.
 * WebDAV: [address] is the base https:// url. Drive: [rootId] is the picked folder's id (empty = My Drive).
 */
data class NetSource(
    val id: String,
    val kind: NetSourceKind,
    val name: String,
    val address: String = "",
    val share: String = "",
    val user: String = "",
    val password: String = "",
    val rootId: String = "",
    val account: String = "",
)

/** A file or folder inside a source. [id] is a path (SMB/WebDAV) or a Drive file id. */
data class NetEntry(
    val id: String,
    val name: String,
    val isFolder: Boolean,
    val size: Long = -1,
    val mimeType: String? = null,
)

interface NetworkSources {
    val sources: StateFlow<List<NetSource>>
    suspend fun save(source: NetSource)
    suspend fun remove(id: String)

    /** Children of [folderId] (null = the source's root), folders first. Throws with a readable message on failure. */
    suspend fun list(source: NetSource, folderId: String?): List<NetEntry>

    /** A local http url that streams [entry] with Range support, for the player. */
    fun streamUrl(source: NetSource, entry: NetEntry): String

    /** Copy [entry] into the download folder and index it into the Library. Null on success, else a reason. */
    suspend fun download(source: NetSource, entry: NetEntry, onProgress: (Float) -> Unit): String?

    /** Whether Google Drive sign-in is set up in this build (an OAuth client id is configured). */
    val driveConfigured: Boolean

    /** Google sign-in with drive.readonly; returns the account email. Throws with a readable message. */
    suspend fun signInDrive(): String
}

/** Audio file extensions Coconut treats as music when browsing a network source. */
val AudioExtensions = setOf(
    "mp3", "m4a", "m4b", "aac", "flac", "alac", "ogg", "oga", "opus", "wav", "wave", "aif", "aiff", "aifc", "ape",
    "wv", "dsf", "dff", "tta", "wma", "mka", "webm", "caf", "w64", "mp4",
)
