package app.vibecheck.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.widget.RemoteViews
import app.vibecheck.MainActivity
import app.vibecheck.R
import app.vibecheck.data.Prefs
import app.vibecheck.session.Session
import app.vibecheck.session.SessionService
import app.vibecheck.session.SessionUi
import app.vibecheck.session.subtitle

/**
 * VibeCheck's home-screen widget. During a session it shows the song, its album art, the
 * countdown and Keep, Pause and Skip buttons. The rest of the time it shows a Listen button
 * that opens VibeCheck and starts the default playlist.
 *
 * Android doesn't update it on a timer. The session service calls [show] whenever something
 * changes, and Android calls [onUpdate] when a widget is first placed.
 */
class VibeCheckWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        lastFullKey = null
        show(context, Session.ui.value, art = null)
    }

    companion object {
        /** What the last full redraw showed. When only the countdown moves, only the bar is redrawn. */
        private var lastFullKey: List<Any?>? = null
        private const val ART_SIZE_PX = 160

        /** Shows a newly picked default playlist under the Listen button. Does nothing during a session. */
        fun refreshIdle(context: Context) {
            val ui = Session.ui.value
            if (ui.running) return
            lastFullKey = null
            show(context, ui, art = null)
        }

        /** Redraws every VibeCheck widget on the home screen to match [ui]. */
        fun show(context: Context, ui: SessionUi, art: Bitmap?) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, VibeCheckWidget::class.java))
            if (ids.isEmpty()) return

            val track = ui.track
            val fullKey = listOf(
                ui.running, track?.id, track != null && art != null, ui.kept, ui.paused,
                ui.status, ui.playlist?.name, ui.secondsLeft == null, ui.listenSeconds, ui.songSeconds == null, ui.songLength, ui.undoLabel,
                track?.explicit,
            )
            val views = RemoteViews(context.packageName, R.layout.widget)
            setProgress(views, ui)
            // The album art is the heavy part, so it's only sent when something more than the
            // countdown changes. A full redraw replaces everything; a partial one keeps the rest.
            if (fullKey == lastFullKey) {
                manager.partiallyUpdateAppWidget(ids, views)
                return
            }
            lastFullKey = fullKey
            if (ui.running) drawSession(context, views, ui, art) else drawIdle(context, views)
            manager.updateAppWidget(ids, views)
        }

        private fun drawIdle(context: Context, views: RemoteViews) {
            views.setViewVisibility(R.id.widget_idle, View.VISIBLE)
            views.setViewVisibility(R.id.widget_session, View.GONE)
            val playlist = Prefs(context).defaultPlaylistName
            views.setTextViewText(
                R.id.widget_idle_text,
                if (playlist != null) "Ready to play $playlist" else "Pick a playlist in VibeCheck's settings",
            )
            views.setOnClickPendingIntent(R.id.widget_listen, openApp(context, MainActivity.ACTION_LISTEN))
            views.setOnClickPendingIntent(android.R.id.background, openApp(context, null))
        }

        private fun drawSession(context: Context, views: RemoteViews, ui: SessionUi, art: Bitmap?) {
            views.setViewVisibility(R.id.widget_idle, View.GONE)
            views.setViewVisibility(R.id.widget_session, View.VISIBLE)
            val track = ui.track
            views.setTextViewText(R.id.widget_title, track?.name ?: ui.playlist?.name ?: context.getString(R.string.app_name))
            views.setTextViewText(R.id.widget_subtitle, ui.subtitle(withPaused = true))
            views.setViewVisibility(R.id.widget_explicit, if (track?.explicit == true) View.VISIBLE else View.GONE)
            if (track != null && art != null) {
                views.setImageViewBitmap(R.id.widget_art, Bitmap.createScaledBitmap(art, ART_SIZE_PX, ART_SIZE_PX, true))
            } else {
                views.setImageViewResource(R.id.widget_art, R.drawable.brand_monogram)
            }

            // Like the listening page: buttons stay in place and dim when they can't be used.
            val hasSong = track != null
            setEnabled(views, R.id.widget_skip, hasSong)
            setEnabled(views, R.id.widget_undo, ui.undoLabel != null)
            setEnabled(views, R.id.widget_pause, hasSong)
            setEnabled(views, R.id.widget_keep, hasSong && !ui.kept)
            views.setImageViewResource(R.id.widget_pause, if (ui.paused) R.drawable.lc_play else R.drawable.lc_pause)
            views.setContentDescription(R.id.widget_pause, if (ui.paused) "Play" else "Pause")
            views.setContentDescription(R.id.widget_undo, ui.undoLabel ?: "Undo")
            views.setContentDescription(R.id.widget_keep, if (ui.kept) "Kept" else "Keep")

            views.setOnClickPendingIntent(R.id.widget_skip, SessionService.buttonIntent(context, SessionService.ACTION_SKIP))
            views.setOnClickPendingIntent(R.id.widget_undo, SessionService.buttonIntent(context, SessionService.ACTION_UNDO))
            views.setOnClickPendingIntent(R.id.widget_pause, SessionService.buttonIntent(context, SessionService.ACTION_PAUSE))
            views.setOnClickPendingIntent(R.id.widget_keep, SessionService.buttonIntent(context, SessionService.ACTION_KEEP))
            views.setOnClickPendingIntent(android.R.id.background, openApp(context, null))
        }

        /** Dims a button's icon when it can't be used. Tapping it then does nothing, as in the app. */
        private fun setEnabled(views: RemoteViews, id: Int, enabled: Boolean) {
            views.setInt(id, "setImageAlpha", if (enabled) 255 else 90)
        }

        /** The countdown bar, or how far in the song is in hands-on mode. It's the only part that changes every second. */
        private fun setProgress(views: RemoteViews, ui: SessionUi) {
            val secondsLeft = ui.secondsLeft
            val songSeconds = ui.songSeconds
            if (!ui.running || ui.track == null || (secondsLeft == null && songSeconds == null)) {
                views.setViewVisibility(R.id.widget_progress, View.INVISIBLE)
                return
            }
            val total = (if (secondsLeft != null) ui.listenSeconds else ui.songLength).coerceAtLeast(1)
            val elapsed = (if (secondsLeft != null) total - secondsLeft else songSeconds ?: 0).coerceIn(0, total)
            views.setViewVisibility(R.id.widget_progress, View.VISIBLE)
            views.setProgressBar(R.id.widget_progress, total, elapsed, false)
        }

        private fun openApp(context: Context, action: String?): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .setAction(action ?: Intent.ACTION_MAIN)
                // Proves to VibeCheck that the Listen request comes from its own widget.
                .apply { if (action == MainActivity.ACTION_LISTEN) putExtra(MainActivity.EXTRA_WIDGET_KEY, Prefs(context).widgetKey) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(
                context, if (action == null) 10 else 11, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
