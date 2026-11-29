package se.rob.dappri

import android.app.Notification
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Läser mediasessioner och pågående notiser och lägger dem i [Hub]. */
class ActivityListener : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var msm: MediaSessionManager? = null
    private val controllers = HashMap<MediaSession.Token, MediaController>()
    private var tintKey: String? = null
    private var tint = Tint.DEFAULT_ACCENT to Tint.DEFAULT_INK

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = refreshMedia()
        override fun onMetadataChanged(metadata: MediaMetadata?) = refreshMedia()
        override fun onSessionDestroyed() {
            handler.post { sessionsChanged(safeSessions()) }
        }
    }

    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        sessionsChanged(list)
    }

    private fun cn() = ComponentName(this, ActivityListener::class.java)

    private fun safeSessions(): List<MediaController>? =
        try { msm?.getActiveSessions(cn()) } catch (e: SecurityException) { null }

    override fun onListenerConnected() {
        Hub.listenerUp = true
        val m = getSystemService(MediaSessionManager::class.java)
        msm = m
        try {
            m.addOnActiveSessionsChangedListener(sessionListener, cn(), handler)
        } catch (e: SecurityException) { }
        sessionsChanged(safeSessions())
        Hub.lives.clear()
        try { activeNotifications?.forEach { consider(it) } } catch (e: Exception) { }
        Hub.changed()
    }

    override fun onListenerDisconnected() {
        Hub.listenerUp = false
        try { msm?.removeOnActiveSessionsChangedListener(sessionListener) } catch (e: Exception) { }
        controllers.values.forEach { it.unregisterCallback(callback) }
        controllers.clear()
        Hub.media = null
        Hub.lives.clear()
        Hub.changed()
    }

    private fun sessionsChanged(list: List<MediaController>?) {
        val l = list ?: emptyList()
        val tokens = l.map { it.sessionToken }.toSet()
        controllers.keys.filter { it !in tokens }.forEach { controllers.remove(it)?.unregisterCallback(callback) }
        for (c in l) {
            if (!controllers.containsKey(c.sessionToken)) {
                c.registerCallback(callback, handler)
                controllers[c.sessionToken] = c
            }
        }
        refreshMedia()
    }

    private fun refreshMedia() {
        val cs = controllers.values.toList()
        val pick = cs.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: cs.firstOrNull {
                val s = it.playbackState?.state
                s == PlaybackState.STATE_PAUSED || s == PlaybackState.STATE_BUFFERING
            }
        val md = pick?.metadata
        if (pick == null || md == null) {
            if (Hub.media != null) { Hub.media = null; Hub.changed() }
            return
        }
        val st = pick.playbackState
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: appLabel(pick.packageName)
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: appLabel(pick.packageName)
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val key = "$title|$artist|${art?.width}x${art?.height}"
        if (key != tintKey) { tintKey = key; tint = Tint.fromBitmap(art) }
        val playing = st?.state == PlaybackState.STATE_PLAYING
        Hub.media = MediaInfo(
            pick, title, artist, art,
            md.getLong(MediaMetadata.METADATA_KEY_DURATION),
            playing,
            st?.position ?: 0L,
            st?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            st?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            pick.packageName, tint.first, tint.second,
        )
        Hub.changed()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        consider(sbn)
        Hub.changed()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (Hub.lives.remove(sbn.key) != null) Hub.changed()
    }

    private fun consider(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return
        val n = sbn.notification
        val ex = n.extras
        val template = ex.getString(Notification.EXTRA_TEMPLATE) ?: ""
        if (template.contains("MediaStyle")) { Hub.lives.remove(sbn.key); return }

        val chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val countDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        val pMax = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val pVal = ex.getInt(Notification.EXTRA_PROGRESS, 0)
        val cat = n.category
        val liveCats = setOf(
            Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_STOPWATCH,
            Notification.CATEGORY_ALARM, Notification.CATEGORY_CALL, Notification.CATEGORY_PROGRESS,
        )
        val live = sbn.isOngoing && (chrono || cat in liveCats || pMax > 0)
        if (!live) { Hub.lives.remove(sbn.key); return }

        val label = when {
            cat == Notification.CATEGORY_ALARM -> "Alarm"
            cat == Notification.CATEGORY_STOPWATCH -> "Tidtagarur"
            cat == Notification.CATEGORY_CALL -> "Samtal"
            cat == Notification.CATEGORY_NAVIGATION -> "Navigering"
            chrono && countDown -> "Timer"
            else -> appLabel(pkg)
        }
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: label
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val accent = if (n.color != 0 && n.color != Notification.COLOR_DEFAULT) Tint.fromColor(n.color).first
        else 0xFFC4B5FD.toInt()

        Hub.lives.remove(sbn.key) // flytta sist = senast
        Hub.lives[sbn.key] = LiveInfo(
            sbn.key, pkg, label, title, text, n.`when`, chrono, countDown,
            pVal, pMax, n.contentIntent, n.smallIcon, accent,
        )
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg.substringAfterLast('.') }
}
