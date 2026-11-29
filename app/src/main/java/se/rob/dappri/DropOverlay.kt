package se.rob.dappri

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Dämpad fjäder (massa 1). k = styvhet, z = dämpningsgrad (<1 ger studs). */
class Spring(v: Float, var k: Float = 340f, var z: Float = 0.62f) {
    var value = v
    var target = v
    var vel = 0f

    fun snap(v: Float) { value = v; target = v; vel = 0f }

    fun step(dt: Float, eps: Float): Boolean {
        val n = 4
        val h = dt / n
        val c = 2f * z * sqrt(k)
        repeat(n) {
            val a = -k * (value - target) - c * vel
            vel += a * h
            value += vel * h
        }
        if (abs(vel) < eps * 8f && abs(value - target) < eps) {
            value = target; vel = 0f
            return false
        }
        return true
    }
}

/** En vätskeform: rundad rektangel där allt fjädrar. */
class Blob {
    val x = Spring(0f); val y = Spring(0f); val w = Spring(0f); val h = Spring(0f); val r = Spring(0f)
    private val all = arrayOf(x, y, w, h, r)

    fun set(nx: Float, ny: Float, nw: Float, nh: Float, nr: Float) {
        x.target = nx; y.target = ny; w.target = nw; h.target = nh; r.target = nr
    }
    fun snapAll() = all.forEach { it.snap(it.target) }
    fun feel(k: Float, z: Float) = all.forEach { it.k = k; it.z = z }
    fun step(dt: Float, eps: Float): Boolean {
        var moving = false
        for (s in all) if (s.step(dt, eps)) moving = true
        return moving
    }
    fun dist(): Float = all.maxOf { abs(it.value - it.target) }
    fun rect(out: RectF = RectF()): RectF { out.set(x.value, y.value, x.value + max(0f, w.value), y.value + max(0f, h.value)); return out }
    fun targetRect(out: RectF = RectF()): RectF { out.set(x.target, y.target, x.target + w.target, y.target + h.target); return out }
    fun radius(): Float = min(r.value, min(max(0f, w.value), max(0f, h.value)) / 2f)
}

/**
 * Bläckdroppen: ritar pågående aktiviteter som vätska som rinner ut ur kamerahålet.
 * Två lager: [goo] (former med blur + alfa-tröskel = metaball) och [content] (text, bild, knappar).
 */
@SuppressLint("ViewConstructor")
class DropOverlay(
    ctx: Context,
    private val wm: WindowManager,
    private val service: AccessibilityService,
) : FrameLayout(ctx) {

    enum class Mode { HIDDEN, COMPACT, SPLIT, OPEN }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    var mode = Mode.HIDDEN
        private set
    private var openIsMedia = true

    private val hole = Blob(); private val a = Blob(); private val b = Blob(); private val neck = Blob()
    private val blobs = arrayOf(hole, neck, a, b)
    private val fade = Spring(0f, 260f, 1f)

    private var cx = 0f; private var cy = 0f; private var hr = 0f
    private var screenW = 0; private var screenH = 0; private var landscape = false
    private var lastStyle = ""
    private val style get() = Hub.style
    private var winX = 0; private var winY = 0
    private val pad get() = dp(30f)

    private val loc = IntArray(2)
    private fun syncOffset() { getLocationOnScreen(loc); winX = loc[0]; winY = loc[1] }

    var locked = false
        private set

    fun setLocked(l: Boolean) {
        if (l == locked) return
        locked = l
        refresh()
    }

    private var inkCur = Tint.DEFAULT_INK
    private var inkTarget = Tint.DEFAULT_INK

    private val params = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setFitInsetsTypes(0)
        title = "dappri"
    }

    private val goo = object : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            val sc = c.save()
            try { drawGoo(c) } catch (e: Throwable) { Hub.err("goo", e) } finally { c.restoreToCount(sc) }
        }

        private fun drawGoo(c: Canvas) {
            syncOffset()
            c.save()
            c.translate(-winX.toFloat(), -winY.toFloat())
            p.color = inkCur
            val breathe = locked && mode == Mode.COMPACT
            val t = SystemClock.uptimeMillis() / 1000f
            for (bl in blobs) {
                bl.rect(r)
                if (breathe && bl === a) r.inset(-dp(2f) * sin(t * 1.8f), dp(1.4f) * sin(t * 1.8f))
                if (r.width() < 0.5f || r.height() < 0.5f) continue
                val rad = bl.radius()
                c.drawRoundRect(r, rad, rad, p)
            }
            c.restore()
        }
    }

    private val content = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            val sc = c.save()
            try { drawContent(c) } catch (e: Throwable) { Hub.err("rita", e) } finally { c.restoreToCount(sc) }
        }
    }

    init {
        clipChildren = false
        addView(goo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val blur = RenderEffect.createBlurEffect(dp(8f), dp(8f), Shader.TileMode.DECAL)
        val cm = ColorMatrix(floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 22f, -9f * 255f,
        ))
        goo.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm), blur))
        neck.feel(300f, 0.7f)
    }

    // ---------- livscykel ----------

    private val onHub: () -> Unit = { try { refresh() } catch (e: Throwable) { Hub.err("refresh", e) } }

    fun attach() {
        measureScreen()
        placeHole()
        blobs.forEach { it.snapAll() }
        wm.addView(this, params)
        Hub.listen(onHub)
        refresh()
    }

    fun detach() {
        Hub.unlisten(onHub)
        Choreographer.getInstance().removeFrameCallback(frame)
        removeCallbacks(tick)
        try { wm.removeViewImmediate(this) } catch (e: Exception) { }
    }

    fun onConfig() {
        measureScreen()
        placeHole()
        hole.snapAll()
        refresh()
    }

    private fun measureScreen() {
        val m = wm.currentWindowMetrics
        screenW = m.bounds.width()
        screenH = m.bounds.height()
        landscape = m.bounds.width() > m.bounds.height()
        val cut = m.windowInsets.displayCutout
        val rect = cut?.boundingRects?.minByOrNull { it.top }
        if (rect != null && rect.top < dp(60f)) {
            cx = rect.exactCenterX()
            cy = rect.exactCenterY()
            hr = min(min(rect.width(), rect.height()) / 2f, dp(8f))
        } else {
            cx = screenW / 2f; cy = dp(14f); hr = dp(6f)
        }
    }

    private fun placeHole() {
        hole.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
    }

    // ---------- tillstånd ----------

    private fun primaryIsMedia(): Boolean = Hub.currentMedia() != null

    private fun refresh() {
        val media = Hub.currentMedia()
        val lives = Hub.currentLives()
        val count = (if (media != null) 1 else 0) + (if (lives.isNotEmpty()) 1 else 0)
        val next = when {
            landscape || count == 0 -> Mode.HIDDEN
            mode == Mode.OPEN && ((openIsMedia && media != null) || (!openIsMedia && lives.isNotEmpty())) -> Mode.OPEN
            count == 1 -> Mode.COMPACT
            else -> Mode.SPLIT
        }
        if (next != mode) { mode = next; fade.snap(0f) }
        Hub.status = "läge=$mode stil=$style låst=$locked fönster=${params.width}x${params.height}@${params.x},${params.y} verkligt=${width}x${height}"
        val styleChanged = style != lastStyle
        lastStyle = style
        inkTarget = if (locked) lockInk(media?.accent ?: Tint.DEFAULT_ACCENT) else media?.ink ?: Tint.DEFAULT_INK
        applyTargets()
        if (styleChanged) { blobs.forEach { it.snapAll() }; fade.snap(0f) }
        kick()
    }

    // Tumboll: bollens mittpunkt och storlek
    private val orbS get() = dp(64f)
    private val orbCx get() = screenW - dp(20f) - orbS / 2
    private val orbCy get() = screenH - dp(210f)
    // Kantflöde: bulornas mittlinje
    private val edgeY get() = screenH * 0.42f

    private fun applyTargets() {
        when (style) {
            "halo" -> layoutHalo()
            "orb" -> layoutOrb()
            "edge" -> layoutEdge()
            else -> layoutInk()
        }
        updateWindow(includeCurrent = true)
    }

    private fun openH() = if (openIsMedia) dp(214f) else dp(158f)

    private fun layoutHalo() {
        if (mode == Mode.OPEN || mode == Mode.HIDDEN) { layoutInk(); return }
        val rr = hr + dp(2f)
        a.set(cx - rr, cy - rr, rr * 2, rr * 2, rr)
        b.set(cx - rr, cy - rr, rr * 2, rr * 2, rr)
        neck.set(cx - hr / 2, cy, hr, 1f, hr / 2)
        a.feel(300f, 0.6f); b.feel(300f, 0.6f)
    }

    private fun layoutOrb() {
        val s = orbS; val bx = orbCx - s / 2; val by = orbCy - s / 2
        when (mode) {
            Mode.HIDDEN -> {
                a.set(orbCx, orbCy, 0f, 0f, 0f); b.set(orbCx, orbCy, 0f, 0f, 0f); neck.set(orbCx, orbCy, 0f, 0f, 0f)
            }
            Mode.COMPACT -> {
                a.set(bx, by, s, s, s / 2)
                b.set(orbCx - dp(10f), orbCy - dp(10f), dp(20f), dp(20f), dp(10f))
                neck.set(orbCx - dp(8f), orbCy - dp(8f), dp(16f), dp(16f), dp(8f))
                a.feel(360f, 0.5f); b.feel(300f, 0.6f)
            }
            Mode.SPLIT -> {
                val sx = orbCx - dp(60f); val sy = orbCy - dp(34f)
                a.set(bx, by, s, s, s / 2)
                b.set(sx - dp(21f), sy - dp(21f), dp(42f), dp(42f), dp(21f))
                val mx = (sx + orbCx) / 2; val my = (sy + orbCy) / 2
                neck.set(mx - dp(10f), my - dp(10f), dp(20f), dp(20f), dp(10f))
                a.feel(360f, 0.5f); b.feel(300f, 0.55f)
            }
            Mode.OPEN -> {
                val h = openH()
                val top = by - dp(18f) - h
                a.set(dp(12f), top, screenW - dp(24f), h, dp(38f))
                b.set(bx, by, s, s, s / 2)
                neck.set(orbCx - dp(12f), top + h - dp(24f), dp(24f), by + dp(30f) - (top + h - dp(24f)), dp(12f))
                a.feel(260f, 0.66f); b.feel(300f, 0.6f)
            }
        }
    }

    private fun layoutEdge() {
        val y = edgeY; val W = screenW.toFloat()
        val off = { bl: Blob -> bl.set(W + dp(6f), y - dp(20f), dp(10f), dp(40f), dp(5f)) }
        when (mode) {
            Mode.HIDDEN -> { off(a); off(b); off(neck) }
            Mode.COMPACT -> {
                a.set(W - dp(32f), y - dp(32f), dp(70f), dp(64f), dp(32f))
                off(b)
                neck.set(W - dp(6f), y - dp(70f), dp(14f), dp(140f), dp(6f))
                a.feel(340f, 0.5f)
            }
            Mode.SPLIT -> {
                a.set(W - dp(32f), y - dp(76f), dp(70f), dp(64f), dp(32f))
                b.set(W - dp(32f), y + dp(12f), dp(70f), dp(64f), dp(32f))
                neck.set(W - dp(6f), y - dp(100f), dp(14f), dp(200f), dp(6f))
                a.feel(340f, 0.5f); b.feel(340f, 0.5f)
            }
            Mode.OPEN -> {
                val h = openH()
                a.set(dp(40f), y - h / 2, W, h, dp(38f))
                off(b)
                neck.set(W - dp(6f), y - h / 2 - dp(20f), dp(14f), h + dp(40f), dp(6f))
                a.feel(260f, 0.66f)
            }
        }
    }

    private fun layoutInk() {
        val top = cy + hr
        when (mode) {
            Mode.HIDDEN -> {
                a.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                b.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                neck.set(cx - hr / 2, cy, hr, 1f, hr / 2)
                a.feel(300f, 0.8f); b.feel(300f, 0.8f)
            }
            Mode.COMPACT -> {
                val big = locked && style == "ink"
                val w = if (big) dp(272f) else dp(204f)
                val h = if (big) dp(50f) else dp(38f)
                a.set(cx - w / 2, top + dp(12f), w, h, h / 2)
                b.set(cx - dp(11f), cy - dp(7f), dp(22f), dp(22f), dp(11f))
                neck.set(cx - dp(7f), cy, dp(14f), top + dp(26f) - cy, dp(7f))
                a.feel(380f, 0.55f); b.feel(320f, 0.6f)
            }
            Mode.OPEN -> {
                val h = openH()
                a.set(dp(12f), top + dp(14f), screenW - dp(24f), h, dp(38f))
                b.set(cx - dp(15f), cy - dp(10f), dp(30f), dp(30f), dp(15f))
                neck.set(cx - dp(12f), cy, dp(24f), top + dp(38f) - cy, dp(12f))
                a.feel(260f, 0.68f); b.feel(300f, 0.6f)
            }
            Mode.SPLIT -> {
                val py = max(cy - dp(15f), dp(2f))
                a.set(cx - dp(16f) - dp(150f), py, dp(150f), dp(30f), dp(15f))
                b.set(cx + dp(16f), py, dp(126f), dp(30f), dp(15f))
                neck.set(cx - dp(40f), cy - dp(5f), dp(80f), dp(10f), dp(5f))
                a.feel(340f, 0.58f); b.feel(340f, 0.58f)
            }
        }
    }

    private val tmp = RectF()
    private val union = RectF()

    private val fixedWindow = Build.VERSION.SDK_INT >= 34
    private val touchRegion = android.graphics.Region()

    private fun updateWindow(includeCurrent: Boolean) {
        if (fixedWindow) {
            // Fönstret flyttas aldrig: bara den tryckbara ytan ändras. Inga hack vid storleksbyte.
            val p = pad.toInt()
            when (style) {
                "orb" -> {
                    val top = (orbCy - orbS / 2 - dp(18f) - dp(214f)).toInt() - p
                    val bottom = (orbCy + orbS / 2).toInt() + p
                    setWin(0, top, screenW, bottom - top, touchable = mode != Mode.HIDDEN)
                }
                "edge" -> {
                    val top = (edgeY - dp(127f)).toInt() - p
                    setWin(0, top, screenW + p, dp(254f).toInt() + 2 * p, touchable = mode != Mode.HIDDEN)
                }
                else -> {
                    val h = (cy + hr + dp(14f) + dp(214f)).toInt() + 2 * p
                    setWin(0, -p, screenW, h, touchable = mode != Mode.HIDDEN)
                }
            }
            updateTouchRegion(includeCurrent)
            return
        }
        if (mode == Mode.HIDDEN && !includeCurrent) {
            setWin(0, 0, 1, 1, touchable = false)
            return
        }
        union.setEmpty()
        for (bl in blobs) {
            union.union(bl.targetRect(tmp))
            if (includeCurrent) union.union(bl.rect(tmp))
        }
        union.inset(-pad, -pad)
        setWin(floor(union.left).toInt(), floor(union.top).toInt(),
            ceil(union.width()).toInt(), ceil(union.height()).toInt(), touchable = mode != Mode.HIDDEN)
    }

    private fun updateTouchRegion(includeCurrent: Boolean) {
        if (!fixedWindow || !isAttachedToWindow) return
        val sc = rootSurfaceControl ?: return
        if (mode == Mode.OPEN) {
            touchRegion.set(0, 0, params.width, params.height)
        } else {
            touchRegion.setEmpty()
            for (bl in arrayOf(a, b, neck)) {
                union.set(bl.targetRect(tmp))
                if (includeCurrent) union.union(bl.rect(tmp))
                val grow = if (style == "halo") dp(16f) else dp(8f)
                union.inset(-grow, -grow)
                union.offset(-params.x.toFloat(), -params.y.toFloat())
                touchRegion.op(floor(union.left).toInt(), floor(union.top).toInt(),
                    ceil(union.right).toInt(), ceil(union.bottom).toInt(), android.graphics.Region.Op.UNION)
            }
        }
        try { sc.setTouchableRegion(touchRegion) } catch (e: Exception) { }
    }

    private var pendingLayout = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post {
            if (pendingLayout) {
                pendingLayout = false
                try { wm.updateViewLayout(this, params) } catch (e: Exception) { Hub.err("layout", e) }
            }
            updateTouchRegion(true)
        }
    }

    private fun setWin(x: Int, y: Int, w: Int, h: Int, touchable: Boolean) {
        val flags = if (touchable) params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (params.x == x && params.y == y && params.width == w && params.height == h && params.flags == flags) return
        params.x = x; params.y = y; params.width = w; params.height = h; params.flags = flags
        if (isAttachedToWindow) {
            try { wm.updateViewLayout(this, params) } catch (e: Exception) { Hub.err("layout", e) }
        } else {
            pendingLayout = true
        }
        goo.invalidate(); content.invalidate()
    }

    // ---------- animation ----------

    private var lastFrame = 0L
    private var running = false

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            try { frameBody(now) } catch (e: Throwable) { Hub.err("frame", e); running = false; lastFrame = 0L }
        }

        private fun frameBody(now: Long) {
            val dt = if (lastFrame == 0L) 1f / 120f else ((now - lastFrame) / 1e9f).coerceIn(0.001f, 0.034f)
            lastFrame = now
            val eps = d * 0.3f
            var moving = false
            for (bl in blobs) if (bl.step(dt, eps)) moving = true
            val dist = max(a.dist(), b.dist())
            fade.target = if (mode != Mode.HIDDEN && dist < dp(6f)) 1f else 0f
            if (fade.step(dt, 0.004f)) moving = true
            if (inkCur != inkTarget) { inkCur = lerpColor(inkCur, inkTarget, 0.12f); moving = true }
            goo.invalidate(); content.invalidate()
            if (moving) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                running = false; lastFrame = 0L
                updateWindow(includeCurrent = false)
                scheduleTick()
            }
        }
    }

    private fun kick() {
        if (running) return
        running = true
        lastFrame = 0L
        removeCallbacks(tick)
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private val tick = Runnable { content.invalidate(); if (locked) goo.invalidate(); scheduleTick() }

    private fun scheduleTick() {
        removeCallbacks(tick)
        if (mode == Mode.HIDDEN || running) return
        val m = Hub.currentMedia()
        val bars = m?.playing == true && mode != Mode.OPEN
        val clock = (m?.playing == true) || Hub.currentLives().any { it.chrono }
        when {
            bars || (locked && mode == Mode.COMPACT) || ((style == "halo" || style == "orb") && mode != Mode.OPEN) -> postDelayed(tick, 33)
            clock -> postDelayed(tick, 500)
        }
    }

    private fun lockInk(accent: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(accent, hsv)
        return Color.HSVToColor(floatArrayOf(hsv[0], min(0.7f, hsv[1] * 0.85f), 0.3f))
    }

    private fun lerpColor(from: Int, to: Int, t: Float): Int {
        fun ch(f: Int, g: Int): Int { val v = f + ((g - f) * t).toInt(); return if (v == f && f != g) g else v }
        return Color.argb(ch(Color.alpha(from), Color.alpha(to)), ch(Color.red(from), Color.red(to)),
            ch(Color.green(from), Color.green(to)), ch(Color.blue(from), Color.blue(to)))
    }

    // ---------- ritning av innehåll ----------

    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rA = RectF(); private val rB = RectF(); private val r2 = RectF()
    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)

    private val btnPrev = RectF(); private val btnPlay = RectF(); private val btnNext = RectF(); private val btnOpen = RectF()

    private fun drawContent(c: Canvas) {
        val al = fade.value.coerceIn(0f, 1f)
        if (al < 0.02f || mode == Mode.HIDDEN) return
        syncOffset()
        c.save()
        c.translate(-winX.toFloat(), -winY.toFloat())
        a.rect(rA); b.rect(rB)
        val media = Hub.currentMedia()
        val live = Hub.currentLives().lastOrNull()
        val st = style
        when {
            mode == Mode.OPEN || mode == Mode.HIDDEN -> {}
            st == "halo" -> halo(c, media, live, al)
            st == "orb" -> {
                if (mode == Mode.COMPACT) orb(c, rA, media, if (media == null) live else null, al)
                else { orb(c, rA, media, null, al); if (live != null) satellite(c, rB, live, al) }
            }
            st == "edge" -> {
                if (mode == Mode.COMPACT) edgeIcon(c, rA, media, if (media == null) live else null, al)
                else { edgeIcon(c, rA, media, null, al); edgeIcon(c, rB, null, live, al) }
            }
            mode == Mode.COMPACT -> {
                if (media != null) chipMedia(c, rA, media, al) else if (live != null) chipLive(c, rA, live, al)
            }
            mode == Mode.SPLIT -> {
                if (media != null) chipMedia(c, rA, media, al)
                if (live != null) chipLive(c, rB, live, al)
            }
        }
        when (mode) {
            Mode.OPEN -> {
                if (openIsMedia && media != null) cardMedia(c, rA, media, al) else if (live != null) cardLive(c, rA, live, al)
            }
            else -> {}
        }
        c.restore()
    }

    private fun progressOf(m: MediaInfo?, l: LiveInfo?): Float = when {
        m != null && m.durationMs > 0 -> m.position().toFloat() / m.durationMs
        l != null -> l.fraction() ?: (if (l.chrono) ((System.currentTimeMillis() / 1000) % 60) / 60f else 0.5f)
        else -> 0f
    }

    /** Halo: en ljusring runt kamerahålet som visar förloppet. */
    private fun halo(c: Canvas, m: MediaInfo?, l: LiveInfo?, al: Float) {
        val acc = m?.accent ?: l?.accent ?: Tint.DEFAULT_ACCENT
        val t = SystemClock.uptimeMillis() / 1000f
        val rr = hr + dp(6f)
        fill.style = Paint.Style.STROKE; fill.strokeCap = Paint.Cap.ROUND
        fill.strokeWidth = dp(2.6f); fill.color = fadeC(0x33FFFFFF, al)
        c.drawCircle(cx, cy, rr, fill)
        fill.color = fadeC(acc, al); fill.strokeWidth = dp(3f)
        r2.set(cx - rr, cy - rr, cx + rr, cy + rr)
        c.drawArc(r2, -90f, 360f * progressOf(m, l).coerceIn(0.02f, 1f), false, fill)
        if (m?.playing == true) {
            val g = 0.5f + 0.5f * sin(t * 3f)
            fill.strokeWidth = dp(1.4f); fill.color = fadeC(acc, al * 0.55f * g)
            c.drawCircle(cx, cy, rr + dp(4f) + dp(2f) * g, fill)
        }
        fill.style = Paint.Style.FILL
        if (m != null && l != null) {
            val ang = t * 1.6f
            fill.color = fadeC(l.accent, al)
            c.drawCircle(cx + kotlin.math.cos(ang) * (rr + dp(9f)), cy + sin(ang) * (rr + dp(9f)), dp(3.2f), fill)
        }
    }

    /** Tumboll: vätskenivån i bollen är förloppet. */
    private fun orb(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        val acc = m?.accent ?: l?.accent ?: Tint.DEFAULT_ACCENT
        val lvl = progressOf(m, l).coerceIn(0.06f, 0.96f)
        val t = SystemClock.uptimeMillis() / 1000f
        c.save()
        path.reset(); path.addOval(r, Path.Direction.CW); c.clipPath(path)
        val surf = r.bottom - r.height() * lvl
        path.reset(); path.moveTo(r.left, r.bottom)
        var x = r.left
        while (x <= r.right + 1f) {
            path.lineTo(x, surf + sin((x - r.left) / r.width() * 6.28f * 1.2f + t * 4f) * dp(2.6f))
            x += dp(3f)
        }
        path.lineTo(r.right, r.bottom); path.close()
        fill.color = fadeC(acc, al * 0.9f)
        c.drawPath(path, fill)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(1f); fill.color = fadeC(0x55FFFFFF, al)
        r2.set(r); r2.inset(dp(1f), dp(1f)); c.drawOval(r2, fill)
        fill.style = Paint.Style.FILL
        c.restore()
        val tt = l?.timeText()
        if (m != null) noteGlyph(c, r.centerX(), r.centerY(), r.height() * 0.4f, fadeC(Color.WHITE, al))
        else if (tt != null) text(c, tt, r.centerX() - textW(tt, 12f, bold) / 2, r.centerY() + sp(4f), 12f, Color.WHITE, bold, r.width(), al)
        else if (l != null) clockGlyph(c, r.centerX(), r.centerY(), r.height() * 0.4f, fadeC(Color.WHITE, al))
    }

    private fun satellite(c: Canvas, r: RectF, l: LiveInfo, al: Float) {
        fill.color = fadeC(l.accent, al * 0.25f)
        c.drawOval(r, fill)
        clockGlyph(c, r.centerX(), r.centerY(), r.height() * 0.5f, fadeC(l.accent, al))
    }

    /** Kantflöde: ikon i den synliga halvan av bulan. */
    private fun edgeIcon(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        val s = dp(28f)
        val icx = r.left + dp(17f); val icy = r.centerY()
        if (m != null) {
            art(c, m.art, RectF(icx - s / 2, icy - s / 2, icx + s / 2, icy + s / 2), s / 2, m.accent, al)
        } else if (l != null) {
            fill.color = fadeC(l.accent, al * 0.25f)
            c.drawCircle(icx, icy, s / 2, fill)
            clockGlyph(c, icx, icy, s * 0.75f, fadeC(l.accent, al))
        }
    }

    private fun fadeC(color: Int, al: Float) = Color.argb((Color.alpha(color) * al).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, face: Typeface, maxW: Float, al: Float, alignRight: Boolean = false) {
        tp.textSize = sp(size); tp.typeface = face; tp.color = fadeC(color, al)
        tp.textAlign = if (alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
        val t = TextUtils.ellipsize(s, tp, max(0f, maxW), TextUtils.TruncateAt.END).toString()
        c.drawText(t, x, y, tp)
        tp.textAlign = Paint.Align.LEFT
    }

    private fun textW(s: String, size: Float, face: Typeface): Float { tp.textSize = sp(size); tp.typeface = face; return tp.measureText(s) }

    private fun art(c: Canvas, bmp: Bitmap?, r: RectF, rad: Float, accent: Int, al: Float) {
        if (bmp != null && !bmp.isRecycled) {
            val src = if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false) else bmp
            val sh = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val m = Matrix()
            val s = max(r.width() / src.width, r.height() / src.height)
            m.setScale(s, s)
            m.postTranslate(r.centerX() - src.width * s / 2f, r.centerY() - src.height * s / 2f)
            sh.setLocalMatrix(m)
            fill.shader = sh
            fill.alpha = (255 * al).toInt()
            c.drawRoundRect(r, rad, rad, fill)
            fill.shader = null
        } else {
            fill.color = fadeC(accent, al)
            c.drawRoundRect(r, rad, rad, fill)
            noteGlyph(c, r.centerX(), r.centerY(), r.height() * 0.42f, fadeC(Color.BLACK, al * 0.75f))
        }
    }

    private fun noteGlyph(c: Canvas, x: Float, y: Float, s: Float, color: Int) {
        fill.color = color
        c.drawCircle(x - s * 0.25f, y + s * 0.3f, s * 0.22f, fill)
        c.drawRect(x - s * 0.08f, y - s * 0.45f, x + s * 0.02f, y + s * 0.3f, fill)
        c.drawRect(x - s * 0.08f, y - s * 0.45f, x + s * 0.35f, y - s * 0.32f, fill)
    }

    private fun clockGlyph(c: Canvas, x: Float, y: Float, s: Float, color: Int) {
        fill.color = color; fill.style = Paint.Style.STROKE; fill.strokeWidth = s * 0.14f; fill.strokeCap = Paint.Cap.ROUND
        c.drawCircle(x, y, s * 0.42f, fill)
        c.drawLine(x, y, x, y - s * 0.24f, fill)
        c.drawLine(x, y, x + s * 0.18f, y + s * 0.1f, fill)
        fill.style = Paint.Style.FILL
    }

    private fun bars(c: Canvas, right: Float, cyy: Float, color: Int, playing: Boolean, al: Float) {
        val t = SystemClock.uptimeMillis() / 1000f
        fill.color = fadeC(color, al)
        for (i in 0 until 4) {
            val ph = if (playing) (0.35f + 0.65f * (0.5f + 0.5f * sin(t * 7.5f + i * 1.3f))) else 0.3f
            val h = dp(15f) * ph
            val x = right - dp(3f) - i * dp(5f)
            r2.set(x - dp(2.4f), cyy - h / 2, x, cyy + h / 2)
            c.drawRoundRect(r2, dp(1.2f), dp(1.2f), fill)
        }
    }

    private fun chipMedia(c: Canvas, r: RectF, m: MediaInfo, al: Float) {
        val p = dp(6f)
        val s = r.height() - 2 * p
        r2.set(r.left + p, r.top + p, r.left + p + s, r.top + p + s)
        art(c, m.art, RectF(r2), s / 2, m.accent, al)
        val tx = r2.right + dp(8f)
        val barsW = dp(24f)
        bars(c, r.right - dp(12f), r.centerY(), m.accent, m.playing, al)
        val tw = r.right - tx - barsW - dp(14f)
        if (r.height() > dp(44f)) {
            text(c, m.title, tx, r.centerY() - sp(2f), 14f, Color.WHITE, bold, tw, al)
            text(c, m.artist, tx, r.centerY() + sp(14f), 12f, 0xB3FFFFFF.toInt(), regular, tw, al)
            fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(1f)
            fill.color = fadeC(0x40FFFFFF, al)
            r2.set(r); r2.inset(dp(0.5f), dp(0.5f))
            c.drawRoundRect(r2, r.height() / 2, r.height() / 2, fill)
            fill.style = Paint.Style.FILL
        } else {
            text(c, m.title, tx, r.centerY() + sp(4.5f), 13f, Color.WHITE, bold, tw, al)
        }
    }

    private fun chipLive(c: Canvas, r: RectF, l: LiveInfo, al: Float) {
        val p = dp(6f)
        val s = r.height() - 2 * p
        val icx = r.left + p + s / 2
        fill.color = fadeC(l.accent, al * 0.22f)
        c.drawCircle(icx, r.centerY(), s / 2, fill)
        clockGlyph(c, icx, r.centerY(), s * 0.8f, fadeC(l.accent, al))
        val time = l.timeText()
        var right = r.right - dp(12f)
        if (time != null) {
            text(c, time, right, r.centerY() + sp(4.5f), 13f, l.accent, bold, dp(90f), al, alignRight = true)
            right -= textW(time, 13f, bold) + dp(8f)
        }
        val tx = r.left + p + s + dp(8f)
        text(c, l.title, tx, r.centerY() + sp(4.5f), 13f, Color.WHITE, bold, right - tx, al)
    }

    private fun cardMedia(c: Canvas, r: RectF, m: MediaInfo, al: Float) {
        val p = dp(18f)
        val artR = RectF(r.left + p, r.top + p, r.left + p + dp(64f), r.top + p + dp(64f))
        art(c, m.art, artR, dp(20f), m.accent, al)
        val tx = artR.right + dp(14f)
        val tw = r.right - p - tx
        text(c, m.title, tx, artR.top + sp(24f), 18f, Color.WHITE, bold, tw, al)
        text(c, m.artist, tx, artR.top + sp(46f), 13f, 0xB3FFFFFF.toInt(), regular, tw, al)

        val py = artR.bottom + dp(20f)
        r2.set(r.left + p, py, r.right - p, py + dp(5f))
        fill.color = fadeC(0x2EFFFFFF, al)
        c.drawRoundRect(r2, dp(2.5f), dp(2.5f), fill)
        val pos = m.position()
        val frac = if (m.durationMs > 0) pos.toFloat() / m.durationMs else 0f
        r2.right = r2.left + (r2.width() * frac.coerceIn(0f, 1f))
        fill.color = fadeC(m.accent, al)
        c.drawRoundRect(r2, dp(2.5f), dp(2.5f), fill)
        text(c, Fmt.dur(pos), r.left + p, py + dp(22f), 11f, 0xB3FFFFFF.toInt(), regular, dp(80f), al)
        if (m.durationMs > 0) text(c, Fmt.dur(m.durationMs), r.right - p, py + dp(22f), 11f, 0xB3FFFFFF.toInt(), regular, dp(80f), al, alignRight = true)

        val by = py + dp(64f)
        val mid = r.centerX()
        fill.color = fadeC(0x1FFFFFFF, al)
        btnPrev.set(mid - dp(94f), by - dp(24f), mid - dp(46f), by + dp(24f))
        btnNext.set(mid + dp(46f), by - dp(24f), mid + dp(94f), by + dp(24f))
        btnPlay.set(mid - dp(29f), by - dp(29f), mid + dp(29f), by + dp(29f))
        c.drawOval(btnPrev, fill); c.drawOval(btnNext, fill)
        fill.color = fadeC(Color.WHITE, al)
        val playRad = if (m.playing) dp(20f) else dp(29f)
        c.drawRoundRect(btnPlay, playRad, playRad, fill)
        skipGlyph(c, btnPrev.centerX(), by, dp(9f), false, fadeC(Color.WHITE, al))
        skipGlyph(c, btnNext.centerX(), by, dp(9f), true, fadeC(Color.WHITE, al))
        val g = fadeC(0xFF0B0D12.toInt(), al)
        fill.color = g
        if (m.playing) {
            c.drawRoundRect(btnPlay.centerX() - dp(8f), by - dp(9f), btnPlay.centerX() - dp(2.5f), by + dp(9f), dp(1.5f), dp(1.5f), fill)
            c.drawRoundRect(btnPlay.centerX() + dp(2.5f), by - dp(9f), btnPlay.centerX() + dp(8f), by + dp(9f), dp(1.5f), dp(1.5f), fill)
        } else {
            path.reset()
            path.moveTo(btnPlay.centerX() - dp(6f), by - dp(10f))
            path.lineTo(btnPlay.centerX() + dp(10f), by)
            path.lineTo(btnPlay.centerX() - dp(6f), by + dp(10f))
            path.close()
            c.drawPath(path, fill)
        }
    }

    private fun skipGlyph(c: Canvas, x: Float, y: Float, s: Float, forward: Boolean, color: Int) {
        fill.color = color
        val dir = if (forward) 1f else -1f
        path.reset()
        path.moveTo(x - dir * s * 0.7f, y - s)
        path.lineTo(x + dir * s * 0.5f, y)
        path.lineTo(x - dir * s * 0.7f, y + s)
        path.close()
        c.drawPath(path, fill)
        val bx = x + dir * s * 0.62f
        c.drawRect(min(bx, bx + dir * s * 0.28f), y - s, max(bx, bx + dir * s * 0.28f), y + s, fill)
    }

    private fun cardLive(c: Canvas, r: RectF, l: LiveInfo, al: Float) {
        val p = dp(20f)
        text(c, l.label.uppercase(), r.left + p, r.top + p + sp(10f), 11f, 0xB3FFFFFF.toInt(), bold, r.width() - 2 * p, al)
        text(c, l.title, r.left + p, r.top + p + sp(34f), 16f, Color.WHITE, bold, r.width() - 2 * p, al)
        val big = l.timeText() ?: l.text
        text(c, big, r.left + p, r.top + p + sp(76f), if (l.timeText() != null) 34f else 16f, l.accent, bold, r.width() - 2 * p - dp(110f), al)

        btnOpen.set(r.right - p - dp(96f), r.bottom - p - dp(44f), r.right - p, r.bottom - p)
        fill.color = fadeC(0x26FFFFFF, al)
        c.drawRoundRect(btnOpen, dp(22f), dp(22f), fill)
        text(c, "Öppna", btnOpen.centerX() - textW("Öppna", 14f, bold) / 2, btnOpen.centerY() + sp(5f), 14f, Color.WHITE, bold, dp(90f), al)

        val f = l.fraction()
        if (f != null) {
            r2.set(r.left + p, r.bottom - p - dp(24f), btnOpen.left - dp(16f), r.bottom - p - dp(19f))
            fill.color = fadeC(0x2EFFFFFF, al); c.drawRoundRect(r2, dp(2.5f), dp(2.5f), fill)
            r2.right = r2.left + r2.width() * f
            fill.color = fadeC(l.accent, al); c.drawRoundRect(r2, dp(2.5f), dp(2.5f), fill)
        } else if (l.timeText() != null && l.text.isNotEmpty()) {
            text(c, l.text, r.left + p, r.bottom - p - dp(16f), 13f, 0xB3FFFFFF.toInt(), regular, btnOpen.left - r.left - p - dp(16f), al)
        }
    }

    // ---------- touch ----------

    private var downX = 0f; private var downY = 0f
    private var moved = false; private var fired = false

    private val longPress = Runnable {
        fired = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        launchPrimary()
        setMode(recomputeCollapsed())
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> {
                if (mode == Mode.OPEN) setMode(recomputeCollapsed())
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; moved = false; fired = false
                if (mode != Mode.OPEN) postDelayed(longPress, 450)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - downY
                if (!moved && (abs(dy) > dp(10f) || abs(e.rawX - downX) > dp(10f))) { moved = true; removeCallbacks(longPress) }
                if (!fired && mode != Mode.OPEN && dy > dp(36f) && (style == "ink" || style == "halo")) {
                    fired = true
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                }
                if (!fired && mode == Mode.OPEN && dy < -dp(36f)) {
                    fired = true
                    setMode(recomputeCollapsed())
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (!moved && !fired) tap(e.rawX, e.rawY)
                return true
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); return true }
        }
        return super.onTouchEvent(e)
    }

    private fun recomputeCollapsed(): Mode {
        val count = (if (Hub.currentMedia() != null) 1 else 0) + (if (Hub.currentLives().isNotEmpty()) 1 else 0)
        return when (count) { 0 -> Mode.HIDDEN; 1 -> Mode.COMPACT; else -> Mode.SPLIT }
    }

    private fun setMode(m: Mode) {
        if (m != mode) fade.snap(0f)
        mode = m
        applyTargets()
        kick()
    }

    private fun squish() {
        a.w.vel += dp(260f); a.x.vel -= dp(130f)
        a.h.vel -= dp(160f); a.y.vel += dp(40f)
        kick()
    }

    private fun tap(x: Float, y: Float) {
        val g = if (style == "halo") -dp(16f) else -dp(6f)
        val hitA = a.rect(rA).also { it.inset(g, g) }.contains(x, y)
        val hitB = b.rect(rB).also { it.inset(g, g) }.contains(x, y)
        when (mode) {
            Mode.COMPACT -> { openIsMedia = primaryIsMedia(); performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); setMode(Mode.OPEN) }
            Mode.SPLIT -> {
                when {
                    hitA -> { openIsMedia = true; setMode(Mode.OPEN) }
                    hitB -> { openIsMedia = false; setMode(Mode.OPEN) }
                    else -> squish()
                }
            }
            Mode.OPEN -> {
                if (!hitA) { setMode(recomputeCollapsed()); return }
                val m = Hub.currentMedia()
                val tc = m?.controller?.transportControls
                val slop = dp(8f)
                fun RectF.hit() = RectF(this).apply { inset(-slop, -slop) }.contains(x, y)
                if (openIsMedia && m != null) {
                    when {
                        btnPlay.hit() -> {
                            if (tc == null) Hub.toggleDemoPlay() else if (m.playing) tc.pause() else tc.play()
                            squish()
                        }
                        btnPrev.hit() -> { tc?.skipToPrevious(); squish() }
                        btnNext.hit() -> { tc?.skipToNext(); squish() }
                        else -> { launchPrimary(); setMode(recomputeCollapsed()) }
                    }
                } else {
                    launchPrimary(); setMode(recomputeCollapsed())
                }
            }
            Mode.HIDDEN -> {}
        }
    }

    private fun launchPrimary() {
        val pi: PendingIntent? = if (mode == Mode.OPEN && !openIsMedia || Hub.currentMedia() == null) {
            Hub.currentLives().lastOrNull()?.intent
        } else {
            Hub.currentMedia()?.controller?.sessionActivity
        }
        if (pi == null) {
            val l = Hub.currentLives().lastOrNull()
            if (l?.key == Updater.KEY || l == null) return
            context.packageManager.getLaunchIntentForPackage(l.pkg)?.let {
                it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(it) } catch (e: Exception) { }
            }
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(context, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
        } catch (e: Exception) { }
    }

    @Suppress("unused")
    private fun tintFilter(color: Int) = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
}
