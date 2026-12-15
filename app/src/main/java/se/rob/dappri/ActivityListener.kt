package se.rob.dappri

import android.app.Notification
import android.app.PendingIntent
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

    companion object {
        /** Skärminspelning: blir en pågående aktivitet i Aura, aldrig en notis. */
        /** Klockappar: timer, tidtagarur och alarm räknas alltid som pågående. */
        val CLOCKS = setOf("com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock")
        val RECORDERS = setOf("com.sec.android.app.screenrecorder", "com.samsung.android.screenrecorder")
        private val PAY_WORD = Regex("(?i)(köp|betal|kortköp|swish|purchase|payment|paid|transaktion)")
        private val PAY_SUM = Regex("(?i)\\d+([.,]\\d{1,2})?\\s?(kr|sek)\\b")
        /** System och skärminspelning ska aldrig bli droppar. */
        val IGNORE = setOf(
            "android", "com.android.systemui", "com.samsung.android.app.smartcapture",
            "com.sec.android.app.screenrecorder", "com.samsung.android.screenrecorder",
        )
    }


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
        Hub.inbox.clear()
        Hub.cancelFn = { k -> try { cancelNotification(k) } catch (e: Exception) { } }
        try { activeNotifications?.forEach { consider(it); toInbox(it) } } catch (e: Exception) { }
        Hub.markSeen()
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
        try { maybePayment(sbn) } catch (e: Exception) { }
        try { toInbox(sbn) } catch (e: Exception) { Hub.err("inbox", e) }
        try { maybePeek(sbn) } catch (e: Exception) { Hub.err("peek", e) }
        Hub.changed()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        var changed = Hub.lives.remove(sbn.key) != null
        if (Hub.removePeek(sbn.key)) changed = true
        Hub.inbox.remove(sbn.key)?.let { Hub.toHistory(it); changed = true }
        Hub.seen.remove(sbn.key)
        if (changed) Hub.changed()
    }

    private val seen = HashSet<String>()

    @Suppress("DEPRECATION")
    private fun maybePeek(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (!Hub.peekOn || pkg == packageName || pkg in IGNORE) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        if ((ex.getString(Notification.EXTRA_TEMPLATE) ?: "").contains("MediaStyle")) return
        val chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val isCall = n.category == Notification.CATEGORY_CALL
        val firstTime = seen.add(sbn.key)
        if (seen.size > 400) seen.clear()

        if (isCall && !Hub.cfg.callPeek) return
        // Samsungs popupar påslagna: dappri visar inte samma notis en gång till
        if (!isCall && android.provider.Settings.Global.getInt(contentResolver, "heads_up_notifications_enabled", 1) == 1) return

        if (isCall) {
            // besvarat samtal blir en pågående aktivitet i stället
            if (chrono) { Hub.removePeek(sbn.key); return }
        } else {
            if (sbn.isOngoing) return
            if (!firstTime && n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) return
            val r = NotificationListenerService.Ranking()
            if (currentRanking?.getRanking(sbn.key, r) == true) {
                if (r.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT) return
                if (!r.matchesInterruptionFilter()) return
            }
        }

        var answer: PendingIntent? = ex.getParcelable(Notification.EXTRA_ANSWER_INTENT)
        var decline: PendingIntent? = ex.getParcelable(Notification.EXTRA_DECLINE_INTENT)
            ?: ex.getParcelable(Notification.EXTRA_HANG_UP_INTENT)
        val acts = n.actions
        if (isCall && acts != null && acts.size >= 2) {
            if (decline == null) decline = acts[0].actionIntent
            if (answer == null) answer = acts[acts.size - 1].actionIntent
        }
        val large = n.getLargeIcon()?.loadDrawable(this)
        val dr = large ?: n.smallIcon?.loadDrawable(this)
        val accent = if (n.color != 0) Tint.fromColor(n.color).first else 0xFF7DD3FC.toInt()
        Hub.pushPeek(PeekInfo(
            sbn.key,
            if (isCall) "Inkommande samtal" else appLabel(pkg),
            ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: appLabel(pkg),
            (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.replace('\n', ' ') ?: "",
            dr, large == null, accent, n.contentIntent, isCall, answer, decline,
            app = appLabel(pkg), actions = actsOf(n), time = sbn.postTime, full = fullText(ex),
        ))
    }

    /** Betalning: ringen runt kameran lyser grönt en stund. Inget eget kort, så inget dubbelt. */
    private fun maybePayment(sbn: StatusBarNotification) {
        if (!Hub.cfg.pay || sbn.isOngoing || sbn.packageName == packageName) return
        val ex = sbn.notification.extras
        val s = "${ex.getCharSequence(Notification.EXTRA_TITLE) ?: ""} ${ex.getCharSequence(Notification.EXTRA_TEXT) ?: ""}"
        if (PAY_WORD.containsMatchIn(s) && PAY_SUM.containsMatchIn(s)) {
            Hub.flash(0xFF7AF0B8.toInt(), 1f, 3500)
            Hub.toast(PAY_SUM.find(s)?.value?.let { "Betalt $it" } ?: "Betalning", appLabel(sbn.packageName), "check")
        }
    }

    private fun consider(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg in RECORDERS && sbn.isOngoing) {
            if (!Hub.cfg.rec) { Hub.lives.remove(sbn.key); return }
            val n0 = sbn.notification
            val seen0 = Hub.lives[sbn.key]?.firstSeen ?: System.currentTimeMillis()
            val start = Hub.lives[sbn.key]?.whenMs ?: (if (n0.`when` > 0) n0.`when` else System.currentTimeMillis())
            Hub.lives.remove(sbn.key)
            Hub.lives[sbn.key] = LiveInfo(sbn.key, pkg, "Skärminspelning", "Spelar in skärmen", "", start, true, false,
                0, 0, n0.contentIntent, null, 0xFFF28B82.toInt(), actsOf(n0), seen0)
            return
        }
        if (pkg == packageName || pkg in IGNORE) return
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
        // Android 16: "Live Updates" (befordrade pågående notiser) – flaggan och önskemålet i extras
        val promoted = (n.flags and 0x00040000) != 0 || ex.getBoolean("android.requestPromotedOngoing", false)
        val live = sbn.isOngoing && (chrono || cat in liveCats || pMax > 0 || pkg in CLOCKS || promoted)
        if (sbn.isOngoing) {
            Hub.ongoingDbg.remove(sbn.key)
            Hub.ongoingDbg[sbn.key] = "${pkg.substringAfterLast('.')} kat=${cat ?: "-"} kronometer=$chrono${if (countDown) "↓" else ""} förlopp=$pVal/$pMax när=${(n.`when` - System.currentTimeMillis()) / 1000}s flaggor=${Integer.toHexString(n.flags)} live=$live \"${ex.getCharSequence(Notification.EXTRA_TITLE) ?: ""}\""
            while (Hub.ongoingDbg.size > 8) Hub.ongoingDbg.remove(Hub.ongoingDbg.keys.first())
        }
        if (!live) { Hub.lives.remove(sbn.key); return }

        val tt = "${ex.getCharSequence(Notification.EXTRA_TITLE) ?: ""} ${ex.getCharSequence(Notification.EXTRA_TEXT) ?: ""}".lowercase()
        val label = when {
            pkg in CLOCKS && (tt.contains("tidtag") || tt.contains("stopwatch") || tt.contains("varv")) -> "Tidtagarur"
            pkg in CLOCKS && tt.contains("timer") -> "Timer"
            pkg in CLOCKS && (tt.contains("alarm") || tt.contains("larm")) -> "Alarm"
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

        val seenAt = Hub.lives[sbn.key]?.firstSeen ?: System.currentTimeMillis()
        // Samsungs klocka skickar ingen kronometer: läs tiden ur notisens egen vy
        var whenMs = n.`when`; var ch = chrono; var down = countDown; var tstr: String? = null
        if (!chrono && pkg in CLOCKS) readClock(n)?.let { r -> if (r.first != null) { whenMs = r.first!!; ch = true; down = r.second } else tstr = r.third }
        Hub.lives.remove(sbn.key) // flytta sist = senast
        Hub.lives[sbn.key] = LiveInfo(
            sbn.key, pkg, label, title, text, whenMs, ch, down,
            pVal, pMax, n.contentIntent, n.smallIcon, accent, actsOf(n), seenAt,
        ).also { it.tstr = tstr }
    }

    /** Bygger upp notisens egen vy och letar efter en kronometer eller en tid i text. (when, nedräkning, tidstext) */
    private fun readClock(n: Notification): Triple<Long?, Boolean, String?>? = try {
        val rv = n.bigContentView ?: n.contentView ?: n.headsUpContentView
        if (rv == null) null else {
            val root = rv.apply(this, android.widget.FrameLayout(this))
            var res: Triple<Long?, Boolean, String?>? = null
            val timeRx = Regex("^\\d{1,2}:\\d{2}([:,.]\\d{2})?$")
            fun walk(v: android.view.View) {
                if (res?.first != null) return
                if (v is android.widget.Chronometer) {
                    val base = v.base; val now = SystemClock.elapsedRealtime(); val wall = System.currentTimeMillis()
                    val down = v.isCountDown
                    res = Triple(if (down) wall + (base - now) else wall - (now - base), down, null); return
                }
                if (v is android.widget.TextView && res == null) { val t = v.text?.toString()?.trim() ?: ""; if (timeRx.matches(t)) res = Triple(null, false, t) }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root); res
        }
    } catch (e: Throwable) { null }

    /** Lägg vanliga notiser i dapprins notislista. */
    private fun toInbox(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        val n = sbn.notification
        val ex = n.extras
        val skip = pkg == packageName || pkg in IGNORE || sbn.isOngoing ||
            n.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
            (ex.getString(Notification.EXTRA_TEMPLATE) ?: "").contains("MediaStyle")
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        if (skip || title.isNullOrBlank()) { Hub.inbox.remove(sbn.key); return }
        val large = try { n.getLargeIcon()?.loadDrawable(this) } catch (e: Exception) { null }
        val dr = large ?: try { n.smallIcon?.loadDrawable(this) } catch (e: Exception) { null }
        val accent = if (n.color != 0) Tint.fromColor(n.color).first else 0xFF7DD3FC.toInt()
        Hub.inbox.remove(sbn.key)
        Hub.history.remove(sbn.key); Hub.removedAt.remove(sbn.key)
        if (n.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0) Hub.seen.remove(sbn.key)
        Hub.inbox[sbn.key] = PeekInfo(
            sbn.key, appLabel(pkg), title,
            (ex.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString().replace('\n', ' '),
            dr, large == null, accent, n.contentIntent, false, null, null,
            app = appLabel(pkg), actions = actsOf(n), time = sbn.postTime, full = fullText(ex),
        )
        while (Hub.inbox.size > 60) Hub.inbox.remove(Hub.inbox.keys.first())
    }

    /** Hela texten: lång text, rader eller de senaste meddelandena i en konversation. */
    @Suppress("DEPRECATION")
    private fun fullText(ex: android.os.Bundle): String {
        ex.getCharSequence(Notification.EXTRA_BIG_TEXT)?.let { if (it.isNotBlank()) return it.toString() }
        val msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!msgs.isNullOrEmpty()) {
            return msgs.takeLast(6).mapNotNull { b ->
                (b as? android.os.Bundle)?.let { m ->
                    val who = m.getCharSequence("sender")?.toString()
                    val t = m.getCharSequence("text")?.toString() ?: return@let null
                    if (who.isNullOrBlank()) t else "$who: $t"
                }
            }.joinToString("\n")
        }
        ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.let { if (it.isNotEmpty()) return it.joinToString("\n") }
        return ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
    }

    private fun actsOf(n: Notification): List<Act> =
        n.actions?.take(3)?.map { Act(it.title?.toString() ?: "", it.actionIntent, !it.remoteInputs.isNullOrEmpty()) } ?: emptyList()

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg.substringAfterLast('.') }
}
