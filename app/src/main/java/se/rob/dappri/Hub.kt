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
) {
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
)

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

object Hub {
    var media: MediaInfo? = null
    val lives = LinkedHashMap<String, LiveInfo>()

    var demo = false
    var serviceUp = false
    var listenerUp = false
    var status = ""
    var lastError: String? = null

    fun err(where: String, e: Throwable) {
        val st = e.stackTrace.take(4).joinToString(" ← ") { "${it.fileName}:${it.lineNumber}" }
        lastError = "$where: ${e.javaClass.simpleName}: ${e.message} @ $st"
        android.util.Log.e("dappri", where, e)
    }
    var style = "ink"
    var theme = "liquid"
    var peek: PeekInfo? = null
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
        if (!demo) return media
        val (acc, ink) = Tint.fromColor(0xFFFF7A59.toInt())
        return MediaInfo(null, "Kun Herran Kammar", "Suno · demo", null, 208_000L, demoPlaying,
            demoPos, demoAt, 1f, "demo", acc, ink)
    }

    fun currentLives(): List<LiveInfo> {
        val real = lives.values.toList()
        if (!demo) return real
        val demoLive = LiveInfo("demo-timer", "demo", "Timer", "Pasta", "Tryck för att öppna",
            demoTimerEnd, true, true, 0, 0, null, null, 0xFFC4B5FD.toInt())
        return listOf(demoLive) + real
    }

    fun toggleDemoPlay() {
        val m = currentMedia() ?: return
        demoPos = m.position()
        demoAt = SystemClock.elapsedRealtime()
        demoPlaying = !demoPlaying
        changed()
    }
}
