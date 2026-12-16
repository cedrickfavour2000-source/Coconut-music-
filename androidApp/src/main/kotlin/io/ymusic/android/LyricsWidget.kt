package io.ymusic.android

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import androidx.media3.session.R as Media3R
import io.ymusic.player.PlayableItem
import io.ymusic.ui.AppGraph
import io.ymusic.ui.coconutLrcLines
import io.ymusic.ui.coconutLyricsFor
import io.ymusic.ui.showsPause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Coconut's lyrics widget: the current synced line (or the start of plain lyrics) with prev / play / next. */
class LyricsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        LyricsWidgetUpdater.pushLast(context)
    }
}

object LyricsWidgetUpdater {
    private var last: RemoteViews? = null

    fun pushLast(context: Context) {
        val views = last ?: render(context, null, "Play a song with lyrics", null, false)
        push(context, views)
    }

    private fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, LyricsWidget::class.java))

    private fun push(context: Context, views: RemoteViews) {
        val ids = ids(context)
        if (ids.isNotEmpty()) AppWidgetManager.getInstance(context).updateAppWidget(ids, views)
    }

    private fun command(context: Context, action: String): PendingIntent {
        val intent = Intent(context, PlaybackService::class.java).setAction(action)
        return if (Build.VERSION.SDK_INT >= 26) {
            PendingIntent.getForegroundService(context, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE)
        } else {
            PendingIntent.getService(context, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE)
        }
    }

    private fun render(context: Context, track: String?, now: String, next: String?, playing: Boolean): RemoteViews =
        RemoteViews(context.packageName, R.layout.widget_lyrics).apply {
            setTextViewText(R.id.lyrics_track, track ?: "Coconut lyrics")
            setTextViewText(R.id.lyrics_now, now)
            setTextViewText(R.id.lyrics_next, next.orEmpty())
            setImageViewResource(R.id.lyrics_play, if (playing) Media3R.drawable.media3_icon_pause else Media3R.drawable.media3_icon_play)
            setOnClickPendingIntent(R.id.lyrics_play, command(context, if (playing) ACTION_WIDGET_PAUSE else ACTION_WIDGET_PLAY))
            setOnClickPendingIntent(R.id.lyrics_prev, command(context, ACTION_WIDGET_PREV))
            setOnClickPendingIntent(R.id.lyrics_next_btn, command(context, ACTION_WIDGET_NEXT))
            setOnClickPendingIntent(
                R.id.lyrics_root,
                PendingIntent.getActivity(context, 7, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
        }

    /** Follows the player: reloads lyrics on a track change, re-renders when the line or play state changes. */
    fun attach(context: Context, scope: CoroutineScope, graph: AppGraph) {
        scope.launch {
            var itemKey: Any? = null
            var lyrics: String? = null
            var lastRendered = ""
            while (true) {
                delay(if (ids(context).isEmpty()) 5_000 else 400)
                if (ids(context).isEmpty()) continue
                val item = graph.player.queue.value.currentItem
                val key = item?.let { (it as? PlayableItem.LocalMedia)?.mediaId ?: it.displayTitle }
                if (key != itemKey) {
                    itemKey = key
                    lyrics = (item as? PlayableItem.LocalMedia)?.mediaId?.let { id -> runCatching { coconutLyricsFor(graph, id) }.getOrNull() }
                }
                val playing = graph.player.status.value.showsPause()
                val pos = graph.player.progress.value.positionMs
                val text = lyrics
                val (now, next) = when {
                    item == null -> "Nothing playing" to null
                    text == null -> "No lyrics for this song" to "Add them in Song info → Lyrics"
                    else -> coconutLrcLines(text, pos) ?: (text.lines().filter { it.isNotBlank() }.take(3).joinToString("\n") to null)
                }
                val sig = "$key|$now|$next|$playing"
                if (sig == lastRendered) continue
                lastRendered = sig
                val views = render(context, item?.displayTitle, now, next, playing)
                last = views
                push(context, views)
            }
        }
    }
}
