package io.ymusic.player

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Coconut: plays what ExoPlayer has no extractor/decoder for (APE, DSF/DFF, WavPack, TTA, AIFF, CAF, W64, and
 * ALAC on phones without an ALAC MediaCodec) by decoding it once with YMusic's bundled ffmpeg into a cached,
 * bit-exact FLAC (DSD is converted to 24-bit/176.4 kHz PCM, which Android can actually output). The cache is
 * keyed on uri + size + mtime and trimmed to [CACHE_LIMIT_BYTES], oldest first.
 */
internal object LosslessFallback {
    private val EXTENSIONS = setOf("ape", "dsf", "dff", "wv", "tta", "aif", "aiff", "aifc", "caf", "w64")
    private val MIME_HINTS = listOf("ape", "dsf", "dsd", "dff", "wavpack", "x-wv", "tta", "aiff", "x-caf")
    private const val CACHE_LIMIT_BYTES = 2L * 1024 * 1024 * 1024
    private val inFlight = ConcurrentHashMap<String, Any>()

    private fun cacheDir(context: Context) = File(context.cacheDir, "coconut-lossless").apply { mkdirs() }

    private fun displayName(context: Context, uri: Uri): String? = when (uri.scheme) {
        ContentResolver.SCHEME_CONTENT -> runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
        else -> uri.lastPathSegment
    }

    /** True when ExoPlayer can't open [uri] by itself, judged by extension and MIME type. */
    fun needsTranscode(context: Context, uri: Uri): Boolean {
        if (uri.scheme == "http" || uri.scheme == "https") return false
        val ext = displayName(context, uri)?.substringAfterLast('.', "")?.lowercase()
        if (ext != null && ext in EXTENSIONS) return true
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.lowercase() ?: return false
        return MIME_HINTS.any { mime.contains(it) }
    }

    private fun key(context: Context, uri: Uri): String {
        var size = -1L
        var mtime = -1L
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
            File(uri.path ?: "").let { size = it.length(); mtime = it.lastModified() }
        } else {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) size = c.getLong(0)
                }
            }
        }
        val digest = MessageDigest.getInstance("SHA-1").digest("$uri|$size|$mtime".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** The finished FLAC for [uri] if one is cached. */
    fun cached(context: Context, uri: Uri): Uri? =
        File(cacheDir(context), key(context, uri) + ".flac").takeIf { it.length() > 0 }?.let {
            it.setLastModified(System.currentTimeMillis())
            Uri.fromFile(it)
        }

    /** Decode [uri] to a cached FLAC (blocking; call off the main thread). Null when ffmpeg is missing or fails. */
    fun transcode(context: Context, uri: Uri): Uri? {
        cached(context, uri)?.let { return it }
        val ffmpeg = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so").takeIf { it.exists() } ?: return null
        val dir = cacheDir(context)
        val key = key(context, uri)
        val lock = inFlight.getOrPut(key) { Any() }
        synchronized(lock) {
            cached(context, uri)?.let { return it }
            val ext = displayName(context, uri)?.substringAfterLast('.', "bin")?.lowercase() ?: "bin"
            val input = if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
                File(uri.path ?: return null)
            } else {
                // ffmpeg reads a plain file: some of these demuxers (APE, DSF) need to seek.
                File(dir, "$key.in.$ext").also { tmp ->
                    context.contentResolver.openInputStream(uri)?.use { inp -> tmp.outputStream().use { inp.copyTo(it, 1 shl 16) } }
                        ?: return null
                }
            }
            val part = File(dir, "$key.part.flac")
            val out = File(dir, "$key.flac")
            try {
                val isDsd = ext == "dsf" || ext == "dff"
                val args = mutableListOf(
                    ffmpeg.absolutePath, "-hide_banner", "-nostdin", "-y", "-i", input.absolutePath,
                    "-map", "0:a:0", "-map_metadata", "0", "-vn",
                )
                if (isDsd) args += listOf("-af", "aresample=176400", "-sample_fmt", "s32", "-bits_per_raw_sample", "24")
                args += listOf("-c:a", "flac", "-compression_level", "0", "-f", "flac", part.absolutePath)
                val process = ProcessBuilder(args).redirectErrorStream(true).redirectOutput(File(dir, "$key.log")).start()
                if (!process.waitFor(15, TimeUnit.MINUTES)) {
                    process.destroy()
                    return null
                }
                if (process.exitValue() != 0 || part.length() == 0L) return null
                part.renameTo(out)
                trim(dir)
                return Uri.fromFile(out)
            } finally {
                if (input.parentFile == dir) input.delete()
                part.delete()
                File(dir, "$key.log").delete()
                inFlight.remove(key)
            }
        }
    }

    private fun trim(dir: File) {
        val files = dir.listFiles { f -> f.name.endsWith(".flac") && !f.name.contains(".part.") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= CACHE_LIMIT_BYTES) break
            total -= f.length()
            f.delete()
        }
    }
}
