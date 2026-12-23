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
        /** Samsungs skärmbilder och skärminspelning är samma app. Bara själva inspelningen visas i dappri. */
        const val CAPTURE = "com.samsung.android.app.smartcapture"
        const val REC = "skarminspelning"
        private const val OA = "android.ongoingActivityNoti."
        private val TAP_STOP = Regex("(?i)(tryck|tap|touch).{0,40}(stopp|avslut|stop|end)")
        private val RESUME = Regex("(?i)^(fortsätt|återuppta|starta|spela in|resume|continue|start)")
        private val PAY_WORD = Regex("(?i)(kortköp|köp|betal|skickat|purchase|payment|paid|transaktion)")
        private val PAY_APP = Regex("(?i)(bank|swish|bankgirot|wallet|spay|klarna|nordea|\\.seb|revolut|lunar|paypal|handelsbanken|skandia)")
        private val PAY_SUM = Regex("(?i)\\d+([.,]\\d{1,2})?\\s?(kr|sek)\\b")
        /** System och skärminspelning ska aldrig bli droppar. */
        val IGNORE = setOf(
            "android", "com.android.systemui", CAPTURE,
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
        clearLives()
        try { activeNotifications?.forEach { consider(it) } } catch (e: Exception) { }
        Hub.changed()
    }

    override fun onListenerDisconnected() {
        Hub.listenerUp = false
        try { msm?.removeOnActiveSessionsChangedListener(sessionListener) } catch (e: Exception) { }
        controllers.values.forEach { it.unregisterCallback(callback) }
        controllers.clear()
        Hub.media = null
        clearLives()
        Hub.changed()
    }

    /** Bara det som kommer från notiser: laddning, möte och uppdatering ägs av DropService och ska ligga kvar. */
    private fun clearLives() { Hub.lives.keys.filter { !it.startsWith("dappri-") }.forEach { Hub.lives.remove(it) } }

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
        Hub.changed()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.key == recKey) { // Samsung byter ibland ut inspelningens notis mot en ny: tappa inte tiden
            handler.postDelayed({
                if (recKey != sbn.key) return@postDelayed
                val n = try { activeNotifications?.firstOrNull { isRecording(it) } } catch (e: Exception) { null }
                if (n != null) consider(n) else { recKey = null; Hub.lives.remove(REC) }
                Hub.changed()
            }, 350)
            return
        }
        if (Hub.lives.remove(sbn.key) != null) Hub.changed()
    }

    private var recKey: String? = null
    /** Skärminspelningens egen pågående notis. Skärmbilder och sparade filer är inte pågående och räknas inte. */
    private fun isRecording(s: StatusBarNotification): Boolean {
        val n = s.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) == 0) return false
        val c = (n.channelId ?: "").lowercase()
        return s.packageName == CAPTURE || "screen" in c && "record" in c
    }

    /** Betalning: bara från bank- och betalappar, så att reklam med priser inte räknas. */
    private fun maybePayment(sbn: StatusBarNotification) {
        if (!Hub.cfg.pay || sbn.isOngoing || !PAY_APP.containsMatchIn(sbn.packageName)) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 || System.currentTimeMillis() - sbn.postTime > 60_000) return
        val ex = sbn.notification.extras
        val t = "${ex.getCharSequence(Notification.EXTRA_TITLE) ?: ""} ${ex.getCharSequence(Notification.EXTRA_TEXT) ?: ""}"
        val sum = PAY_SUM.find(t)?.value ?: return
        if (PAY_WORD.containsMatchIn(t)) Hub.toast("Betalt $sum", appLabel(sbn.packageName), "check", secret = true)
    }

    private fun consider(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        note(sbn)
        // Android samlar ibland notiser under en egen rubriknotis. Den är en dubblett av det som redan finns
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) { Hub.lives.remove(sbn.key); return }
        if (isRecording(sbn)) {
            if (!Hub.cfg.rec) return
            val n0 = sbn.notification; val old = Hub.lives[REC]
            val own = if (n0.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)) n0.`when` else 0L
            var acts = actsOf(n0)
            val words = "${n0.extras.getCharSequence(Notification.EXTRA_TITLE) ?: ""} ${n0.extras.getCharSequence(Notification.EXTRA_TEXT) ?: ""}"
            if (acts.isEmpty() && n0.contentIntent != null && TAP_STOP.containsMatchIn(words)) acts = listOf(Act("Stoppa", n0.contentIntent, false))
            recKey = sbn.key
            Hub.lives[REC] = LiveInfo(REC, pkg, "Skärminspelning", "Spelar in skärmen", "", old?.whenMs ?: own.takeIf { it > 0 } ?: sbn.postTime, true, false,
                0, 0, null, null, 0xFFF28B82.toInt(), acts, old?.firstSeen ?: System.currentTimeMillis())
            return
        }
        if (pkg == packageName || pkg in IGNORE) return
        val n = sbn.notification
        val ex = n.extras
        val template = ex.getString(Notification.EXTRA_TEMPLATE) ?: ""
        if (template.contains("MediaStyle")) { Hub.lives.remove(sbn.key); return }

        val chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val countDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        var pMax = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        var pVal = ex.getInt(Notification.EXTRA_PROGRESS, 0)
        val cat = n.category
        val liveCats = setOf(
            Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_STOPWATCH,
            Notification.CATEGORY_ALARM, Notification.CATEGORY_CALL, Notification.CATEGORY_PROGRESS,
        )
        // Android 16: "Live Updates" (befordrade pågående notiser) – flaggan och önskemålet i extras
        val promoted = (n.flags and 0x00040000) != 0 || ex.getBoolean("android.requestPromotedOngoing", false)
        // Android 16/17: förlopp i etapper och mätvärden läses ur notisens stil
        var metrics = emptyList<Metric>()
        if (template.contains("ProgressStyle") || template.contains("MetricStyle")) styleOf(n)?.let { st ->
            if (template.contains("MetricStyle")) metrics = metricsOf(st)
            else (call(st, "getProgressMax") as? Int)?.let { m -> if (m > 0) { pMax = m; pVal = (call(st, "getProgress") as? Int) ?: pVal } }
        }
        // One UI:s egna livenotiser. 2 = visas bara på låsskärmen, av Samsung
        val style = ex.get(OA + "style")?.toString()?.toIntOrNull() ?: 0
        if (style >= 2 && pkg !in CLOCKS) { Hub.lives.remove(sbn.key); return }
        // Samsungs klocka gör om en gående timer till en vanlig notis efter ungefär en minut. Den räknas ändå
        val clockRuns = pkg in CLOCKS && (chrono || cat == Notification.CATEGORY_STOPWATCH)
        val live = clockRuns || sbn.isOngoing && (chrono || cat in liveCats || pMax > 0 || pkg in CLOCKS || promoted || style == 1 || metrics.isNotEmpty())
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
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ex.getString(OA + "primaryInfo") ?: label
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ex.getString(OA + "secondaryInfo") ?: ""
        val accent = if (n.color != 0 && n.color != Notification.COLOR_DEFAULT) Tint.fromColor(n.color).first
        else 0xFFC4B5FD.toInt()

        val seenAt = Hub.lives[sbn.key]?.firstSeen ?: System.currentTimeMillis()
        // Samsungs klocka skickar ingen kronometer: läs tiden ur notisens egen vy
        var whenMs = n.`when`; var ch = chrono; var down = countDown; var tstr: String? = null
        if (!chrono && (pkg in CLOCKS || style == 1)) readClock(n)?.let { r -> if (r.first != null) { whenMs = r.first!!; ch = true; down = r.second } else tstr = r.third }
        // pausad: tiden står still, även om notisen har en klocka
        if (ch && pkg in CLOCKS && n.actions?.any { a -> RESUME.containsMatchIn(a.title ?: "") } == true) {
            tstr = Fmt.dur(kotlin.math.abs(whenMs - (if (chrono) sbn.postTime else System.currentTimeMillis()))); ch = false
        }
        Hub.lives.remove(sbn.key) // flytta sist = senast
        Hub.lives[sbn.key] = LiveInfo(
            sbn.key, pkg, label, title, text, whenMs, ch, down,
            pVal, pMax, n.contentIntent, n.smallIcon, accent, actsOf(n), seenAt,
        ).also {
            it.tstr = tstr; it.metrics = metrics
            it.crit = ex.getCharSequence("android.shortCriticalText")?.toString()?.takeIf { c -> c.isNotBlank() }
        }
    }

    // API-nivå 36 och 37 finns inte i den SDK som appen byggs mot, därför anropas de med namn
    private fun call(o: Any, m: String): Any? = try { o.javaClass.getMethod(m).invoke(o) } catch (e: Throwable) { null }
    private fun styleOf(n: Notification): Any? = try { Notification.Builder.recoverBuilder(this, n).style } catch (e: Throwable) { null }
    private fun metricsOf(st: Any): List<Metric> = ((call(st, "getMetrics") as? List<*>) ?: emptyList<Any>()).filterNotNull().take(3).mapNotNull { m ->
        val v = call(m, "getValue") ?: return@mapNotNull null
        val label = call(m, "getLabel")?.toString() ?: ""
        val timer = call(v, "isTimer") as? Boolean
        if (timer != null) { // tid: går den, eller står den still?
            val paused = call(v, "getPausedDuration") as? java.time.Duration
            if (paused != null) return@mapNotNull Metric(label, Fmt.dur(paused.toMillis()), null, timer)
            val zero = (call(v, "getZeroTime") as? java.time.Instant)?.toEpochMilli()
                ?: (call(v, "getZeroElapsedRealtime") as? Long)?.let { System.currentTimeMillis() - SystemClock.elapsedRealtime() + it }
                ?: return@mapNotNull null
            return@mapNotNull Metric(label, "", zero, timer)
        }
        val raw = call(v, "getValue") ?: return@mapNotNull null
        val unit = call(v, "getUnit")?.toString()?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
        val text = if (raw is Float || raw is Double) String.format(java.util.Locale("sv"), "%.1f", (raw as Number).toDouble()) else raw.toString()
        Metric(label, text + unit, null, false)
    }

    /** Bygger upp notisens egen vy och letar efter en kronometer eller en tid i text. (when, nedräkning, tidstext) */
    private fun readClock(n: Notification): Triple<Long?, Boolean, String?>? = try {
        // Samsungs egen klockvy för livenotiser först, sedan notisens vanliga vyer
        @Suppress("DEPRECATION") val own = n.extras.getParcelable<android.os.Parcelable>(OA + "chronometerRemoteView") as? android.widget.RemoteViews
        var res: Triple<Long?, Boolean, String?>? = null
        for (rv in listOfNotNull(own, n.bigContentView, n.contentView, n.headsUpContentView)) {
            if (res?.first != null) break
            val root = rv.apply(this, android.widget.FrameLayout(this))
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
            walk(root)
        }
        res
    } catch (e: Throwable) { null }

    /** Felsökning: hur de senaste pågående notiserna ser ut, även de som dappri inte visar. */
    private fun note(s: StatusBarNotification) {
        val n = s.notification; val e = n.extras
        if (!s.isOngoing && s.packageName !in CLOCKS && s.packageName != CAPTURE) return
        val own = e.keySet().filter { it.startsWith(OA) }.joinToString(",") { it.removePrefix(OA) }
        Hub.ongoingDbg.remove(s.key)
        Hub.ongoingDbg[s.key] = "${s.packageName.removePrefix("com.")} kanal=${n.channelId} kat=${n.category ?: "-"} pågår=${s.isOngoing} kronometer=${e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)} när=${(n.`when` - System.currentTimeMillis()) / 1000}s flaggor=${Integer.toHexString(n.flags)} knappar=${n.actions?.joinToString("/") { it.title ?: "?" } ?: "-"} samsung=${own.ifEmpty { "-" }}"
        while (Hub.ongoingDbg.size > 10) Hub.ongoingDbg.remove(Hub.ongoingDbg.keys.first())
    }

    private fun actsOf(n: Notification): List<Act> =
        n.actions?.take(5)?.map { Act(it.title?.toString() ?: "", it.actionIntent, !it.remoteInputs.isNullOrEmpty()) } ?: emptyList()

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg.substringAfterLast('.') }
}
