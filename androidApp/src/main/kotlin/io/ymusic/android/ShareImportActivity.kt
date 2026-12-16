package io.ymusic.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coconut "Share → Add to Coconut": audio files shared from any app (one or many) are copied into the Library's
 * download folder and indexed, so they show up in the Library like any other local song.
 */
class ShareImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = sharedUris(intent)
        if (uris.isEmpty()) {
            Toast.makeText(this, "Nothing to import", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val app = application as YMusicApplication
        // Copy while we hold the share grant (it lives as long as this activity's task), then report.
        Toast.makeText(this, "Adding ${uris.size} file${if (uris.size > 1) "s" else ""} to Coconut…", Toast.LENGTH_SHORT).show()
        app.appScope.launch {
            app.graphAsync().await()
            val coconut = app.coconut
            var ok = 0
            var lastError: String? = null
            for (uri in uris) {
                val err = if (coconut == null) "not ready" else runCatching {
                    val name = displayName(uri) ?: uri.lastPathSegment ?: "shared-audio"
                    val mime = contentResolver.getType(uri) ?: guessMime(name)
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.use { coconut.importStream(name, mime, it) } ?: "can't read"
                    }
                }.getOrElse { it.message ?: it.toString() }
                if (err == null) ok++ else lastError = err
            }
            withContext(Dispatchers.Main) {
                val msg = if (lastError == null) "Added $ok to your Library" else "Added $ok of ${uris.size}. $lastError"
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }
}
