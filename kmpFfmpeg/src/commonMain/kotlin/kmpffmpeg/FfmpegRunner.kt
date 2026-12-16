package kmpffmpeg

import kmpcommon.uri.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.IOException
import okio.buffer
import kotlin.time.Duration.Companion.milliseconds

/**
 * Coconut: runs one ffmpeg job over logical inputs (content:// on Android goes through [inputResolver]'s
 * ymix proxy, like the scanner). [args] may name inputs as `{in0}`, `{in1}`…, each replaced by the
 * resolved spec of [inputs] at that index. Output goes wherever [args] say (normally a plain file path).
 * Used by the tag editor (rewrite tags with `-c copy`) and the lossless fallback (decode to FLAC).
 */
class FfmpegRunner(
    private val ffmpegBinary: String,
    private val inputResolver: FfInputResolver = FfInputResolver.Passthrough,
) {
    class Result(val exitCode: Int, val stderr: String) {
        val ok: Boolean get() = exitCode == 0
    }

    suspend fun run(args: List<String>, inputs: List<Uri>, timeoutMs: Long = 10 * 60_000L): Result =
        withContext(Dispatchers.Default) {
            val resolved = mutableListOf<FfInput>()
            try {
                inputs.forEach { resolved += inputResolver.resolve(it) }
                val argv = args.map { arg ->
                    var a = arg
                    resolved.forEachIndexed { i, input -> a = a.replace("{in$i}", input.spec) }
                    a
                }
                KmpProcessBuilder(ffmpegBinary)
                    .appendArg("-hide_banner", "-nostdin", "-y")
                    .appendArgs(argv)
                    .discardStdout()
                    .start()
                    .autoClose { process ->
                        resolved.forEach { it.onProcessStarted(process) }
                        val readStderr = process.scope.async { process.stderr.buffer().readUtf8() }
                        val stderr = try {
                            withTimeout(timeoutMs.milliseconds) { readStderr.await() }
                        } catch (e: TimeoutCancellationException) {
                            throw IOException("ffmpeg timed out after ${timeoutMs}ms", e)
                        }
                        Result(process.exitCode.await(), stderr.takeLast(200_000))
                    }
            } finally {
                resolved.forEach { runCatching { it.close() } }
            }
        }
}
