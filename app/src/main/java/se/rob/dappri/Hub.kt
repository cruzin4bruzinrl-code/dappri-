package se.rob.dappri

import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.session.MediaController
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min

/** En spelande eller pausad mediasession. */
class MediaInfo(
    val controller: MediaController?,
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val durationMs: Long,
    val playing: Boolean,
    val posMs: Long,
    val posAt: Long,
    val speed: Float,
    val pkg: String,
    val accent: Int,
    val ink: Int,
) {
    fun position(): Long {
        val p = if (playing) posMs + ((SystemClock.elapsedRealtime() - posAt) * speed).toLong() else posMs
        return if (durationMs > 0) p.coerceIn(0L, durationMs) else max(0L, p)
    }
}

/** En pågående "live"-aktivitet: timer, alarm, samtal, navigering, förlopp. */
class LiveInfo(
    val key: String,
    val pkg: String,
    val label: String,
    val title: String,
    val text: String,
    val whenMs: Long,
    val chrono: Boolean,
    val countDown: Boolean,
    val progress: Int,
    val progressMax: Int,
    val intent: PendingIntent?,
    val icon: Icon?,
    val accent: Int,
    val actions: List<Act> = emptyList(),
    val firstSeen: Long = System.currentTimeMillis(),
) {
    /** Tid som appen själv visar i notisen (t.ex. Samsungs stoppur), när den inte skickar en kronometer. */
    var tstr: String? = null
    /** Andel kvar (1 → 0) för nedräkning, eller förlopp (0 → 1). */
    fun level(): Float? {
        if (progressMax > 0) return (progress.toFloat() / progressMax).coerceIn(0f, 1f)
        if (chrono && countDown) {
            val total = (whenMs - firstSeen).coerceAtLeast(1000L)
            return ((whenMs - System.currentTimeMillis()).toFloat() / total).coerceIn(0f, 1f)
        }
        return null
    }

    fun timeText(): String? {
        if (!chrono) return null
        val now = System.currentTimeMillis()
        val ms = if (countDown) whenMs - now else now - whenMs
        return Fmt.dur(max(0L, ms))
    }

    fun fraction(): Float? =
        if (progressMax > 0) (progress.toFloat() / progressMax).coerceIn(0f, 1f) else null
}

/** En ny notis eller ett inkommande samtal som tittar fram en stund. */
class PeekInfo(
    val key: String,
    val label: String,
    val title: String,
    val text: String,
    val drawable: android.graphics.drawable.Drawable?,
    val tint: Boolean,
    val accent: Int,
    val intent: PendingIntent?,
    val call: Boolean,
    val answer: PendingIntent?,
    val decline: PendingIntent?,
    val app: String = label,
    val actions: List<Act> = emptyList(),
    val time: Long = System.currentTimeMillis(),
    val full: String = text,
) {
    /** Har avsändarbild → Droppkortet, annars Meniskkortet. */
    val avatar get() = !tint && drawable != null && !call
}

/** En notisåtgärd: titel, vad som händer, och om den kräver textinmatning. */
class Act(val title: String, val pi: PendingIntent?, val input: Boolean)

object Fmt {
    fun dur(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
    }
}

object Tint {
    val DEFAULT_ACCENT = 0xFFFF9F7A.toInt()
    val DEFAULT_INK = 0xFF050608.toInt()

    fun fromColor(c: Int): Pair<Int, Int> {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        val acc = Color.HSVToColor(floatArrayOf(hsv[0], min(0.85f, max(hsv[1], 0.45f)), max(hsv[2], 0.92f)))
        val ink = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.7f, 0.07f))
        return acc to ink
    }

    fun fromBitmap(b: Bitmap?): Pair<Int, Int> {
        if (b == null || b.isRecycled) return DEFAULT_ACCENT to DEFAULT_INK
        return try {
            val src = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
            val s = Bitmap.createScaledBitmap(src, 8, 8, true)
            var r = 0f; var g = 0f; var bl = 0f; var wsum = 0f
            val hsv = FloatArray(3)
            for (y in 0 until 8) for (x in 0 until 8) {
                val p = s.getPixel(x, y)
                Color.colorToHSV(p, hsv)
                val w = 0.15f + hsv[1] * hsv[2] // färgstarka pixlar väger mer
                r += Color.red(p) * w; g += Color.green(p) * w; bl += Color.blue(p) * w; wsum += w
            }
            fromColor(Color.rgb((r / wsum).toInt(), (g / wsum).toInt(), (bl / wsum).toInt()))
        } catch (e: Throwable) {
            DEFAULT_ACCENT to DEFAULT_INK
        }
    }
}

/** Användarens anpassningar. */
class Cfg {
    var size = 100; var width = 100; var round = 100; var border = 0; var shadow = 40; var fill = 94
    var offX = 0; var offY = 0; var fs = 11
    var tone = "neutral"; var mode = "dark"; var color = "blue"; var side = "right"
    var bounce = "med"; var speed = "normal"
    var frost = 50
    var stretch = true; var haptic = true; var autoHide = true
    var priv = true; var meet = true; var charge = true; var pay = true; var rec = true; var shot = true; var sys = true
    var showArt = true; var showTitle = true; var showTime = true
    var music = true; var timer = true; var call = true; var nav = true; var lock = true; var sleep = false; var inbox = true; var callTakeover = true; var callPeek = false

    fun load(p: android.content.SharedPreferences) {
        size = p.getInt("c_size", 100); width = p.getInt("c_width", 100); round = p.getInt("c_round", 100)
        border = p.getInt("c_border", 0); shadow = p.getInt("c_shadow", 40); fill = p.getInt("c_fill", 94)
        offX = p.getInt("c_offx", 0); offY = p.getInt("c_offy", 0); fs = p.getInt("c_fs", 11)
        tone = p.getString("c_tone", "neutral") ?: "neutral"; mode = p.getString("c_mode", "dark") ?: "dark"
        color = p.getString("c_color", "blue") ?: "blue"; side = p.getString("c_side", "right") ?: "right"
        bounce = p.getString("c_bounce", "med") ?: "med"; speed = p.getString("c_speed", "normal") ?: "normal"
        stretch = p.getBoolean("c_stretch", true); haptic = p.getBoolean("c_haptic", true); autoHide = p.getBoolean("c_autohide", true)
        showArt = p.getBoolean("c_art", true); showTitle = p.getBoolean("c_title", true); showTime = p.getBoolean("c_time", true)
        music = p.getBoolean("c_music", true); timer = p.getBoolean("c_timer", true); call = p.getBoolean("c_call", true)
        nav = p.getBoolean("c_nav", true); lock = p.getBoolean("c_lock", true); sleep = p.getBoolean("c_sleep", false)
        priv = p.getBoolean("c_priv", true); meet = p.getBoolean("c_meet", true); charge = p.getBoolean("c_charge", true)
        pay = p.getBoolean("c_pay", true); rec = p.getBoolean("c_rec", true); shot = p.getBoolean("c_shot", true); sys = p.getBoolean("c_sys", true)
        frost = p.getInt("c_frost", 50); inbox = p.getBoolean("c_inbox", true); callTakeover = p.getBoolean("c_calltake", true); callPeek = p.getBoolean("c_callpeek", false)
    }

    /** Färg på förlopp och detaljer: vit i neutral ton, omslagets färg, eller egen färg. */
    fun accent(): Int? = when (tone) {
        "neutral" -> 0xFFFFFFFF.toInt()
        "cover" -> null
        else -> when (color) {
            "green" -> 0xFF86EFAC.toInt(); "purple" -> 0xFFC4B5FD.toInt(); "orange" -> 0xFFFDBA74.toInt()
            "pink" -> 0xFFF9A8D4.toInt(); else -> 0xFF7DD3FC.toInt()
        }
    }

    /** Vilken grupp en pågående aktivitet hör till. */
    fun allows(l: LiveInfo): Boolean = when (l.label) {
        "Samtal" -> call && callPeek
        "Navigering" -> nav
        "dappri" -> true
        "Laddar" -> charge
        "Möte" -> meet
        "Skärminspelning" -> rec
        else -> timer
    }
}

object Hub {
    val cfg = Cfg()

    var media: MediaInfo? = null
    val lives = LinkedHashMap<String, LiveInfo>()

    var demo = false
    var serviceUp = false
    var listenerUp = false
    var status = ""
    var env = ""
    var fgPkg = ""
    var lastError: String? = null
    @Volatile var blurOk = false
    val semOk: Boolean by lazy { try { Class.forName("android.view.SemBlurInfo"); true } catch (e: Throwable) { false } }
    var frostInfo = "-"

    fun err(where: String, e: Throwable) {
        val st = e.stackTrace.take(4).joinToString(" ← ") { "${it.fileName}:${it.lineNumber}" }
        lastError = "$where: ${e.javaClass.simpleName}: ${e.message} @ $st"
        android.util.Log.e("dappri", where, e)
    }
    var style = "ink"

    /** Felsökning: de senaste pågående notiserna och hur dappri tolkade dem. */
    val ongoingDbg = LinkedHashMap<String, String>()

    /** Aura: ringen runt kameran lyser kort i en färg (grön betalning, rött lågt batteri). */
    var flashColor = 0; var flashFrac = 1f; var flashUntil = 0L
    fun flash(color: Int, frac: Float, ms: Long) { flashColor = color; flashFrac = frac; flashUntil = SystemClock.uptimeMillis() + ms; changed() }
    fun flashing() = SystemClock.uptimeMillis() < flashUntil

    /** Korta besked: visas en stund i dappri och försvinner sedan av sig själva. */
    var toastKey = ""; var toastTitle = ""; var toastSub = ""; var toastIcon = ""; var toastAt = 0L
    /** Bild i beskedet (skärmbild), och filen som öppnas eller delas när man trycker. */
    var toastImg = ""; var toastUri: android.net.Uri? = null; var toastMime = ""; var toastMs = 2600L
    fun toast(title: String, sub: String, icon: String, img: String = "", uri: android.net.Uri? = null, mime: String = "", ms: Long = 2600L) {
        toastAt = SystemClock.uptimeMillis(); toastKey = "t$toastAt"; toastTitle = title; toastSub = sub; toastIcon = icon
        toastImg = img; toastUri = uri; toastMime = mime; toastMs = ms; changed()
    }
    fun toastLive() = toastKey.isNotEmpty() && SystemClock.uptimeMillis() - toastAt < toastMs + 400

    /** Kamera eller mikrofon används just nu (av någon app). */
    var camInUse = false; var micInUse = false
    var theme = "liquid"
    var peek: PeekInfo? = null
        private set
    /** Pärlbandet: notiser som kommit medan en annan visades. */
    val peeks = mutableListOf<PeekInfo>()
    var peekSel = 0
        private set

    fun pushPeek(p: PeekInfo) {
        if (p.call) { peeks.clear(); peeks += p; peekSel = 0 }
        else if (peek?.call == true) return
        else {
            val i = peeks.indexOfFirst { it.key == p.key }
            if (i >= 0) peeks[i] = p else { peeks.add(0, p); if (peeks.size > 6) peeks.removeAt(peeks.size - 1) }
            peekSel = 0
        }
        peek = peeks.getOrNull(peekSel)
    }

    fun removePeek(key: String): Boolean {
        val i = peeks.indexOfFirst { it.key == key }
        if (i < 0) return false
        peeks.removeAt(i)
        peekSel = peekSel.coerceAtMost((peeks.size - 1).coerceAtLeast(0))
        peek = peeks.getOrNull(peekSel)
        return true
    }

    fun selectPeek(i: Int) {
        if (peeks.isEmpty()) return
        peekSel = i.coerceIn(0, peeks.size - 1)
        peek = peeks[peekSel]
    }

    fun clearPeeks() { peeks.clear(); peekSel = 0; peek = null }

    /** Alla vanliga notiser som ligger kvar – dapprins egen notislista. */
    val inbox = LinkedHashMap<String, PeekInfo>()
    var cancelFn: ((String) -> Unit)? = null
    fun inboxList(): List<PeekInfo> = if (cfg.inbox) inbox.values.reversed() else emptyList()

    /** Sedda notiser: öppnad panel eller dapprins lista räknas som läst. */
    val seen = HashSet<String>()
    fun unreadList(): List<PeekInfo> = inboxList().filter { it.key !in seen }
    fun markSeen() { seen.addAll(inbox.keys); seen.retainAll(inbox.keys) }

    /** Historik: borttagna notiser sparas i ett dygn. */
    val history = LinkedHashMap<String, PeekInfo>()
    val removedAt = HashMap<String, Long>()
    fun historyList(): List<PeekInfo> {
        val cut = System.currentTimeMillis() - 24 * 3600_000L
        removedAt.filterValues { it < cut }.keys.toList().forEach { history.remove(it); removedAt.remove(it) }
        return history.values.reversed()
    }
    fun toHistory(p: PeekInfo) {
        history.remove(p.key); history[p.key] = p; removedAt[p.key] = System.currentTimeMillis()
        while (history.size > 120) { val k = history.keys.first(); history.remove(k); removedAt.remove(k) }
    }
    var peekOn = true
    private var demoPlaying = true
    private var demoPos = 92_000L
    private var demoAt = SystemClock.elapsedRealtime()
    private val demoTimerEnd = System.currentTimeMillis() + 5 * 60_000L + 2_000L

    private val listeners = mutableListOf<() -> Unit>()
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    fun changed() { listeners.toList().forEach { it() } }

    fun currentMedia(): MediaInfo? {
        if (!cfg.music) return null
        val m = rawMedia() ?: return null
        val o = cfg.accent() ?: return m
        val ink = Tint.fromColor(o).second
        return MediaInfo(m.controller, m.title, m.artist, m.art, m.durationMs, m.playing, m.posMs, m.posAt, m.speed, m.pkg, o, ink)
    }

    private fun rawMedia(): MediaInfo? {
        if (!demo) return media
        val (acc, ink) = Tint.fromColor(0xFFFF7A59.toInt())
        return MediaInfo(null, "Kun Herran Kammar", "Suno · demo", null, 208_000L, demoPlaying,
            demoPos, demoAt, 1f, "demo", acc, ink)
    }

    fun currentLives(): List<LiveInfo> {
        val list = rawLives().filter { cfg.allows(it) }
        val o = cfg.accent() ?: return list
        return list.map { LiveInfo(it.key, it.pkg, it.label, it.title, it.text, it.whenMs, it.chrono, it.countDown, it.progress, it.progressMax, it.intent, it.icon, o, it.actions, it.firstSeen) }
    }

    private fun rawLives(): List<LiveInfo> {
        val real = lives.values.toList()
        if (!demo) return real
        val demoLive = LiveInfo("demo-timer", "demo", "Timer", "Pasta", "Tryck för att öppna",
            demoTimerEnd, true, true, 0, 0, null, null, 0xFFC4B5FD.toInt())
        return listOf(demoLive) + real
    }

    fun toggleDemoPlay() {
        val m = rawMedia() ?: return
        demoPos = m.position()
        demoAt = SystemClock.elapsedRealtime()
        demoPlaying = !demoPlaying
        changed()
    }
}
