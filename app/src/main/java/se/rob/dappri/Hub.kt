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
    /** Android 16/17: appens egen korta text, och mätvärden. */
    var crit: String? = null
    var metrics: List<Metric> = emptyList()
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
    var bounce = 50; var fluid = 50
    /** dark, light eller auto (följer telefonen) */
    var theme = "dark"
    /** top = under kameran, bottom = nere vid tummen */
    var place = "top"
    /** Ljuset i glaset tar färg från skivomslaget. */
    var tint = true
    var haptic = true; var lock = false; var autoHide = true
    var music = true; var timer = true; var nav = true; var meet = true; var pay = false; var rec = true
    /** Sådant som One UI redan visar själv: av från början så att inget visas dubbelt. */
    var charge = false; var sound = false; var sys = false
    var quietAuto = true; var quiet: Set<String> = emptySet()

    fun load(p: android.content.SharedPreferences) {
        // v51: allt som One UI redan visar själv stängs av en gång, så att inget dyker upp dubbelt
        if (!p.getBoolean("en_gang_51", false)) p.edit().putBoolean("en_gang_51", true).putBoolean("s_charge", false).putBoolean("s_sound", false)
            .putBoolean("s_sys", false).putBoolean("c_pay", false).putBoolean("c_lock", false).remove("s_shot").commit()
        bounce = p.getInt("bounce", 50); fluid = p.getInt("fluid", 50)
        theme = p.getString("theme2", "dark") ?: "dark"
        place = p.getString("place", "top") ?: "top"
        tint = p.getBoolean("c_tint", true); haptic = p.getBoolean("c_haptic", true); lock = p.getBoolean("c_lock", false); autoHide = p.getBoolean("c_autohide", true)
        music = p.getBoolean("c_music", true); timer = p.getBoolean("c_timer", true); nav = p.getBoolean("c_nav", true)
        meet = p.getBoolean("c_meet", true); pay = p.getBoolean("c_pay", false); rec = p.getBoolean("c_rec", true)
        charge = p.getBoolean("s_charge", false); sound = p.getBoolean("s_sound", false); sys = p.getBoolean("s_sys", false)
        quietAuto = p.getBoolean("quiet_auto", true); quiet = p.getStringSet("quiet", emptySet())?.toSet() ?: emptySet()
    }

    fun light(c: android.content.Context): Boolean = when (theme) {
        "light" -> true
        "auto" -> c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK != android.content.res.Configuration.UI_MODE_NIGHT_YES
        else -> false
    }

    fun allows(l: LiveInfo): Boolean = when (l.label) {
        "Samtal" -> false // Samsungs egen samtalsvy sköter samtal
        "Navigering" -> nav
        "dappri" -> true
        "Laddar" -> charge
        "Möte" -> meet
        "Skärminspelning" -> rec
        else -> timer
    }
}

/** Android 17: ett av upp till tre mätvärden i en notis. zero = klockslag då tiden är noll, om värdet tickar. */
class Metric(val label: String, val value: String, val zero: Long?, val down: Boolean)

object Hub {
    val cfg = Cfg()
    var media: MediaInfo? = null
    val lives = LinkedHashMap<String, LiveInfo>()

    var demo = false
    var serviceUp = false
    var listenerUp = false
    var env = ""
    /** Samsungs eget piller (Now Bar) i statusraden: syns nu, och när det senast syntes. */
    var oneChip = false; var oneChipAt = 0L
    var fgPkg = ""
    /** Var Samsungs ikoner börjar till höger i statusraden, och tangentbordets överkant. I punkter. */
    var freeRight = 0f; var imeTop = 0f
    var lastError: String? = null

    fun err(where: String, e: Throwable) {
        val st = e.stackTrace.take(4).joinToString(" ← ") { "${it.fileName}:${it.lineNumber}" }
        lastError = "$where: ${e.javaClass.simpleName}: ${e.message} @ $st"
        android.util.Log.e("dappri", where, e)
    }

    /** Felsökning: de senaste pågående notiserna och hur dappri tolkade dem. */
    val ongoingDbg = LinkedHashMap<String, String>()

    /** Korta besked: visas en stund och försvinner sedan av sig själva. secret = innehållet döljs på låsskärmen. */
    var toastKey = ""; var toastTitle = ""; var toastSub = ""; var toastIcon = ""; var toastAt = 0L; var toastSecret = false
    var toastImg = ""; var toastUri: android.net.Uri? = null; var toastMime = ""; var toastMs = 2800L
    fun toast(title: String, sub: String, icon: String, img: String = "", uri: android.net.Uri? = null, mime: String = "", ms: Long = 2800L, secret: Boolean = false) {
        toastAt = SystemClock.uptimeMillis(); toastKey = "t$toastAt"; toastTitle = title; toastSub = sub; toastIcon = icon; toastSecret = secret
        toastImg = img; toastUri = uri; toastMime = mime; toastMs = ms; changed()
    }
    fun toastLive() = toastKey.isNotEmpty() && SystemClock.uptimeMillis() - toastAt < toastMs + 400

    private var demoPlaying = true
    private var demoPos = 71_000L
    private var demoAt = SystemClock.elapsedRealtime()
    private var demoEnd = 0L

    private val listeners = mutableListOf<() -> Unit>()
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    fun changed() { listeners.toList().forEach { it() } }
    /** Öppnar fältet, till exempel från snabbknappen i inställningarna. */
    var openFn: (() -> Unit)? = null

    fun currentMedia(): MediaInfo? = when {
        !cfg.music -> null
        demo -> MediaInfo(null, "Isvägen", "Prov", null, 214_000L, demoPlaying, demoPos, demoAt, 1f, "demo", 0, 0)
        else -> media
    }

    fun currentLives(): List<LiveInfo> {
        val real = lives.values.filter { cfg.allows(it) }
        if (!demo) return real
        val now = System.currentTimeMillis()
        if (demoEnd < now) demoEnd = now + 5 * 60_000L
        return listOf(LiveInfo("demo-timer", "demo", "Timer", "Prov", "", demoEnd, true, true, 0, 0, null, null, 0, firstSeen = demoEnd - 8 * 60_000L)) + real
    }

    fun toggleDemoPlay() {
        val m = currentMedia() ?: return
        demoPos = m.position(); demoAt = SystemClock.elapsedRealtime(); demoPlaying = !demoPlaying
        changed()
    }
}
