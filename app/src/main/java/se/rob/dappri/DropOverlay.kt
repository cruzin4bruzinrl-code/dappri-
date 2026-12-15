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
import android.graphics.PointF
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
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

/** Global studs-inställning. */
object Feel { var zMul = 1f; var kMul = 1f }

/** En vätskeform: rundad rektangel där allt fjädrar. */
class Blob {
    val x = Spring(0f); val y = Spring(0f); val w = Spring(0f); val h = Spring(0f); val r = Spring(0f)
    private val all = arrayOf(x, y, w, h, r)

    fun set(nx: Float, ny: Float, nw: Float, nh: Float, nr: Float) {
        x.target = nx; y.target = ny; w.target = nw; h.target = nh; r.target = nr
    }
    fun snapAll() = all.forEach { it.snap(it.target) }
    fun feel(k: Float, z: Float) = all.forEach { it.k = k * Feel.kMul; it.z = min(0.97f, z * Feel.zMul) }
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
 * Droppen: pågående aktiviteter och notiser som vätska. Sex stilar på olika platser.
 * Två lager: [goo] (former med blur + alfa-tröskel = metaball) och [content] (text, bild, knappar).
 * Fönstret täcker hela skärmen och flyttas aldrig; bara den tryckbara ytan följer formerna.
 */
@SuppressLint("ViewConstructor")
class DropOverlay(
    ctx: Context,
    private val wm: WindowManager,
    private val service: AccessibilityService,
) : FrameLayout(ctx) {

    enum class Mode { HIDDEN, COMPACT, SPLIT, OPEN, PEEK }

    companion object {
        val CALL_UI = setOf(
            "com.samsung.android.incallui", "com.android.incallui", "com.samsung.android.dialer",
            "com.google.android.dialer", "com.android.dialer",
        )
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    var mode = Mode.HIDDEN
        private set
    private var openIsMedia = true

    private val hole = Blob(); private val a = Blob(); private val b = Blob(); private val neck = Blob()
    private val e1 = Blob(); private val e2 = Blob(); private val e3 = Blob()
    private val extras = arrayOf(e1, e2, e3)
    private val blobs = arrayOf(hole, neck, a, b, e1, e2, e3)
    private var lightUi = false
    private fun calcLight(): Boolean = when (Hub.cfg.mode) {
        "light" -> true
        "dark" -> false
        else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) !=
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }
    private val neutral get() = Hub.cfg.tone == "neutral"
    private fun hap(type: Int) { if (Hub.cfg.haptic) performHapticFeedback(type) }
    private val fade = Spring(0f, 260f, 1f)

    private var cx = 0f; private var cy = 0f; private var hr = 0f
    private var screenW = 0; private var screenH = 0; private var navH = 0f; private var landscape = false
    private var winX = 0; private var winY = 0
    private val pad get() = dp(30f)
    private var lastStyle = ""
    private var lastSide = Hub.cfg.side
    private val style get() = Hub.style

    private val prefs = ctx.getSharedPreferences("dappri", Context.MODE_PRIVATE)
    private var orbRight = prefs.getBoolean("orbRight", true)
    private var orbYFrac = prefs.getFloat("orbY", -1f)
    private var dragging = false
    private var dragX = 0f; private var dragY = 0f
    private var grabDx = 0f; private var grabDy = 0f
    private var slosh = 0f

    // Gummitöjning: hur långt formen dras mot fingret (px)
    private var pullX = 0f; private var pullY = 0f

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

    private inner class GooView(private val rim: Boolean, private val shadow: Boolean = false) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            val sc = c.save()
            try { drawGoo(c) } catch (e: Throwable) { Hub.err("goo", e) } finally { c.restoreToCount(sc) }
        }

        private fun drawGoo(c: Canvas) {
            val cfg = Hub.cfg
            if (rim && cfg.border <= 0) return
            if (shadow && cfg.shadow <= 0) return
            syncOffset()
            c.translate(-winX.toFloat(), -winY.toFloat())
            val inset = if (!rim && !shadow && cfg.border > 0) dp(cfg.border.toFloat()) else 0f
            val rf = 0.3f + 0.7f * cfg.round / 100f
            val topC: Int; val botC: Int
            if (style == "aura") {
                // Aura: ljust, kallt glas som i prototypen – suddningen bakom syns igenom
                topC = 0xFF5C6273.toInt(); botC = 0xFF2C3040.toInt()
            } else if (cfg.tone == "neutral") {
                if (lightUi) { topC = 0xFFFAFAFB.toInt(); botC = 0xFFEDEDF0.toInt() }
                else { topC = 0xFF2B2B2E.toInt(); botC = 0xFF1C1C1E.toInt() }
            } else {
                val acc = cfg.accent() ?: Hub.currentMedia()?.accent ?: Hub.currentLives().lastOrNull()?.accent ?: Tint.DEFAULT_ACCENT
                val hsv = FloatArray(3); Color.colorToHSV(acc, hsv)
                topC = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.55f, 0.40f)); botC = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.7f, 0.13f))
            }
            val breathe = locked && mode == Mode.COMPACT && style == "ink"
            val t = SystemClock.uptimeMillis() / 1000f
            for (bl in blobs) {
                bl.rect(r)
                if (breathe && bl === a) r.inset(-dp(2f) * sin(t * 1.8f), dp(1.4f) * sin(t * 1.8f))
                if (bl !== hole) r.inset(inset, inset)
                if (r.width() < 0.5f || r.height() < 0.5f) continue
                if (shadow && (bl === hole || bl === neck)) continue
                if ((rim || shadow) && bl === hole) continue
                val base = if (bl === hole) bl.radius() else bl.radius() * rf
                val rad = max(0f, base - if (bl !== hole) inset else 0f)
                when {
                    shadow -> { p.shader = null; p.color = Color.BLACK }
                    rim -> { p.shader = null; p.color = if (lightUi && cfg.tone == "neutral") Color.BLACK else Color.WHITE }
                    bl === hole -> { p.shader = null; p.color = Color.BLACK }
                    else -> p.shader = android.graphics.LinearGradient(0f, r.top, 0f, r.bottom, topC, botC, Shader.TileMode.CLAMP)
                }
                c.drawRoundRect(r, rad, rad, p)
                // glasreflex: mjukt ljus överst i formen
                if (!rim && !shadow && bl !== hole && cfg.frost > 0 && r.height() > dp(10f)) {
                    val k = cfg.frost / 100f
                    val hiA = ((if (lightUi && cfg.tone == "neutral") 0.55f else 0.16f) * k * 255).toInt()
                    p.shader = android.graphics.LinearGradient(0f, r.top, 0f, r.top + r.height() * 0.55f,
                        Color.argb(hiA, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
                    c.drawRoundRect(r, rad, rad, p)
                }
            }
            p.shader = null
        }
    }

    // ---------- frostat glas: systemets suddning bakom varje form ----------
    private fun frostOn() = Hub.cfg.frost > 0 && ((Hub.blurOk && !frostFail) || (Hub.semOk && !semFail))

    // ---------- Samsungs egen suddning (SemBlurInfo) ----------
    private var semFail = false
    private val semViews = HashMap<Blob, View>()
    private val semKey = HashMap<Blob, Long>()
    private var semBuilder: Class<*>? = null
    private var semSet: java.lang.reflect.Method? = null

    private fun semPrepare(): Boolean {
        if (semSet != null) return true
        return try {
            val info = Class.forName("android.view.SemBlurInfo")
            semBuilder = Class.forName("android.view.SemBlurInfo\$Builder")
            semSet = View::class.java.getMethod("semSetBlurInfo", info)
            true
        } catch (e: Throwable) { semFail = true; Hub.frostInfo = "samsung saknas: ${e.javaClass.simpleName}"; false }
    }

    private fun semInfo(radius: Int, corner: Float): Any? {
        val bc = semBuilder ?: return null
        val b = bc.getConstructor(Int::class.javaPrimitiveType).newInstance(0)
        bc.getMethod("setRadius", Int::class.javaPrimitiveType).invoke(b, radius)
        try { bc.getMethod("setBackgroundCornerRadius", Float::class.javaPrimitiveType).invoke(b, corner) } catch (e: Throwable) { }
        try { bc.getMethod("setBackgroundColor", Int::class.javaPrimitiveType).invoke(b, 0) } catch (e: Throwable) { }
        return bc.getMethod("build").invoke(b)
    }

    private fun hideSem() { semViews.values.forEach { if (it.visibility != View.GONE) it.visibility = View.GONE } }

    private fun drawSem() {
        if (!semPrepare()) return
        val cfg = Hub.cfg
        val rf = 0.3f + 0.7f * cfg.round / 100f
        val radius = (6 + cfg.frost * 1.2f).toInt()
        for (bl in blobs) {
            if (bl === hole || bl === neck) continue
            val v = semViews.getOrPut(bl) {
                View(context).also { addView(it, 0, LayoutParams(1, 1)) }
            }
            bl.rect(fr)
            if (fr.width() < 3f || fr.height() < 3f) { if (v.visibility != View.GONE) v.visibility = View.GONE; continue }
            fr.offset(-winX.toFloat(), -winY.toFloat())
            v.visibility = View.VISIBLE
            val l = (fr.left + 1f).toInt(); val t = (fr.top + 1f).toInt(); val r = (fr.right - 1f).toInt(); val b = (fr.bottom - 1f).toInt()
            if (v.left != l || v.top != t || v.right != r || v.bottom != b) v.layout(l, t, r, b)
            val corner = max(0f, bl.radius() * rf - 1f)
            val key = radius.toLong() * 100000L + corner.toLong()
            if (semKey[bl] != key) {
                try {
                    semSet?.invoke(v, semInfo(radius, corner)); semKey[bl] = key
                    if (!Hub.frostInfo.contains("samsung ok")) Hub.frostInfo = "samsung ok"
                } catch (e: Throwable) {
                    semFail = true; hideSem()
                    val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                    Hub.frostInfo = "samsung fel: ${c.javaClass.simpleName} ${c.message ?: ""}".take(90)
                    post { applyThemeAlpha() }
                    return
                }
            }
        }
    }
    private var frostFail = false
    private val frostDr = HashMap<Blob, Drawable>()
    private var mRad: java.lang.reflect.Method? = null
    private var mCorner: java.lang.reflect.Method? = null
    private var mColor: java.lang.reflect.Method? = null
    private val fr = RectF()

    private fun newBlur(): Drawable? = try {
        val vri = View::class.java.getMethod("getViewRootImpl").invoke(this)
        val d = vri.javaClass.getMethod("createBackgroundBlurDrawable").invoke(vri) as Drawable
        if (mRad == null) {
            mRad = d.javaClass.getMethod("setBlurRadius", Int::class.javaPrimitiveType)
            mCorner = d.javaClass.getMethod("setCornerRadius", Float::class.javaPrimitiveType)
            mColor = d.javaClass.getMethod("setColor", Int::class.javaPrimitiveType)
        }
        Hub.frostInfo = Hub.frostInfo.substringBefore(" ·") + " · glas ok"
        d
    } catch (e: Throwable) {
        frostFail = true; Hub.frostInfo = "glas fel: ${e.javaClass.simpleName} ${e.message ?: ""}".take(90); null
    }

    private val frost = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            val sc = c.save()
            try { drawFrost(c) } catch (e: Throwable) { Hub.err("frost", e) } finally { c.restoreToCount(sc) }
        }
    }

    private fun drawFrost(c: Canvas) {
        if (!frostOn()) { hideSem(); return }
        val cfg = Hub.cfg
        syncOffset()
        if (!Hub.blurOk) { drawSem(); return }
        hideSem()
        c.translate(-winX.toFloat(), -winY.toFloat())
        val rf = 0.3f + 0.7f * cfg.round / 100f
        val radius = dp(6f + cfg.frost * 0.34f).toInt()
        for (bl in blobs) {
            if (bl === hole || bl === neck) continue
            bl.rect(fr)
            if (fr.width() < 3f || fr.height() < 3f) continue
            val d = frostDr[bl] ?: newBlur()?.also { frostDr[bl] = it } ?: return
            mRad?.invoke(d, radius)
            mCorner?.invoke(d, max(0f, bl.radius() * rf - 1f))
            mColor?.invoke(d, 0)
            d.setBounds((fr.left + 1f).toInt(), (fr.top + 1f).toInt(), (fr.right - 1f).toInt(), (fr.bottom - 1f).toInt())
            d.draw(c)
        }
    }

    private val blurListener = java.util.function.Consumer<Boolean> { on ->
        Hub.blurOk = on
        post { applyThemeAlpha(); frost.invalidate(); goo.invalidate() }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        semKey.clear(); frost.invalidate()
    }

    private val gooShadow = GooView(false, shadow = true)
    private val gooRim = GooView(true)
    private val goo = GooView(false)

    private fun applyThemeAlpha() {
        val cfg = Hub.cfg
        lightUi = calcLight()
        val fillA = cfg.fill / 100f
        // kort (öppna och notiser) är alltid helt täckande, så inget lyser igenom
        goo.alpha = if (mode == Mode.OPEN || mode == Mode.PEEK) 1f else if (locked) max(fillA, 0.92f) else fillA
        if (frostOn()) {
            // glaset syns igenom: tonen blir halvgenomskinlig ovanpå suddningen
            val glass = 0.9f - cfg.frost / 100f * 0.45f
            goo.alpha = if (locked) max(glass, 0.8f) else glass
        }
        if (style == "aura") goo.alpha = if (mode == Mode.OPEN || mode == Mode.PEEK) (if (frostOn()) 0.86f else 0.97f) else if (frostOn()) 0.62f else 0.9f
        gooRim.alpha = if (cfg.border > 0) (if (lightUi && cfg.tone == "neutral") 0.16f else 0.35f) else 0f
        Feel.kMul = when (cfg.speed) { "calm" -> 0.55f; "fast" -> 1.7f; else -> 1f }
        gooShadow.alpha = cfg.shadow / 100f * 0.75f
        gooShadow.translationY = dp(2f) + dp(4f) * cfg.shadow / 100f
        Feel.zMul = when (cfg.bounce) { "low" -> 1.4f; "high" -> 0.7f; else -> 1f }
    }

    private val content = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            val sc = c.save()
            try { drawContent(c) } catch (e: Throwable) { Hub.err("rita", e) } finally { c.restoreToCount(sc) }
        }
    }

    init {
        clipChildren = false
        addView(frost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(gooShadow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(gooRim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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
        gooRim.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm), blur))
        gooShadow.setRenderEffect(RenderEffect.createBlurEffect(dp(9f), dp(9f), Shader.TileMode.DECAL))
        neck.feel(300f, 0.7f)
    }

    // ---------- livscykel ----------

    private val onHub: () -> Unit = { try { refresh() } catch (e: Throwable) { Hub.err("refresh", e) } }

    // ---------- kamera och mikrofon används ----------
    private val camBusy = HashSet<String>()
    private var torchOn = false
    private val camCb = object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(id: String) { camBusy += id; syncCam() }
        override fun onCameraAvailable(id: String) { camBusy -= id; syncCam() }
    }
    private val torchCb = object : android.hardware.camera2.CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, on: Boolean) { torchOn = on; syncCam() }
    }
    private fun syncCam() {
        val v = camBusy.isNotEmpty() && !torchOn
        if (v != Hub.camInUse) { Hub.camInUse = v; post { content.invalidate(); Hub.changed() } }
    }
    private val micCb = object : android.media.AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>?) {
            val v = !configs.isNullOrEmpty()
            if (v != Hub.micInUse) { Hub.micInUse = v; content.invalidate(); Hub.changed() }
        }
    }

    fun attach() {
        try {
            val cm = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
            cm.registerAvailabilityCallback(camCb, handler); cm.registerTorchCallback(torchCb, handler)
            context.getSystemService(android.media.AudioManager::class.java).registerAudioRecordingCallback(micCb, handler)
        } catch (e: Throwable) { Hub.err("kamera/mik", e) }
        measureScreen()
        placeHole()
        blobs.forEach { it.snapAll() }
        wm.addView(this, params)
        try { Hub.blurOk = wm.isCrossWindowBlurEnabled; wm.addCrossWindowBlurEnabledListener(context.mainExecutor, blurListener) } catch (e: Throwable) { }
        Hub.listen(onHub)
        refresh()
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    fun detach() {
        try {
            val cm = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
            cm.unregisterAvailabilityCallback(camCb); cm.unregisterTorchCallback(torchCb)
            context.getSystemService(android.media.AudioManager::class.java).unregisterAudioRecordingCallback(micCb)
        } catch (e: Throwable) { }
        Hub.unlisten(onHub)
        try { wm.removeCrossWindowBlurEnabledListener(blurListener) } catch (e: Throwable) { }
        Choreographer.getInstance().removeFrameCallback(frame)
        removeCallbacks(tick)
        removeCallbacks(peekTimeout)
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
        navH = m.windowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom.toFloat()
        sbH = m.windowInsets.getInsets(android.view.WindowInsets.Type.statusBars()).top.toFloat().takeIf { it > 0f } ?: dp(32f)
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
    private var shownPeek: PeekInfo? = null

    private var envShade = false; private var envFull = false; private var envIme = false

    fun setEnv(shade: Boolean, full: Boolean, ime: Boolean) {
        if (shade == envShade && full == envFull && ime == envIme) return
        envShade = shade; envFull = full; envIme = ime
        if (shade) Hub.markSeen()
        refresh()
    }

    private fun sleeping(): Boolean {
        if (!Hub.cfg.sleep) return false
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        return nm.currentInterruptionFilter > android.app.NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun suppressed(): Boolean {
        if (!Hub.cfg.autoHide) return false
        if (envShade || envFull) return true
        return envIme && (style == "orb" || style == "tide" || style == "edge")
    }

    private val tuck = Runnable {
        if (style == "orb" && !dragging && (mode == Mode.COMPACT || mode == Mode.SPLIT) && !tucked) {
            tucked = true; applyTargets(); kick()
        }
    }

    private fun scheduleTuck() {
        removeCallbacks(tuck)
        if (style == "orb") postDelayed(tuck, 4000)
    }

    private var openInbox = false
    private fun acts() = (if (Hub.currentMedia() != null) 1 else 0) + (if (Hub.currentLives().isNotEmpty()) 1 else 0)
    private fun inboxOnly() = acts() == 0 && Hub.unreadList().isNotEmpty()
    private var showHist = false
    private var inboxShowing = false
    private fun listNow() = if (showHist) Hub.historyList() else Hub.inboxList()

    private fun collapsedMode(): Mode {
        val count = acts() + (if (inboxOnly()) 1 else 0)
        return when {
            landscape || count == 0 || suppressed() -> Mode.HIDDEN
            count == 1 -> Mode.COMPACT
            else -> Mode.SPLIT
        }
    }

    private fun refresh() {
        val media = Hub.currentMedia()
        val lives = Hub.currentLives()
        // samtal visas inte i droppen när telefonens egen samtalsskärm redan är framme
        val peek = Hub.peek?.takeUnless { it.call && (!Hub.cfg.callPeek || (Hub.fgPkg in CALL_UI && !Hub.cfg.callTakeover)) }
        val next = when {
            style == "aura" -> Mode.HIDDEN // Aura ritas av AuraWindow
            landscape -> Mode.HIDDEN
            locked && !Hub.cfg.lock && !(peek?.call ?: false) -> Mode.HIDDEN
            peek != null && (peek.call || (!suppressed() && !sleeping())) -> Mode.PEEK
            suppressed() -> Mode.HIDDEN
            mode == Mode.OPEN && openInbox && (showHist || Hub.inboxList().isNotEmpty()) -> Mode.OPEN
            mode == Mode.OPEN && !openInbox && ((openIsMedia && media != null) || (!openIsMedia && lives.isNotEmpty())) -> Mode.OPEN
            else -> collapsedMode()
        }
        if (peek !== shownPeek) {
            if (peek?.key != shownPeek?.key) { peekExpanded = false; peekSpring.snap(0f) }
            shownPeek = peek
            removeCallbacks(peekTimeout)
            if (peek != null && !peek.call && !peekExpanded) postDelayed(peekTimeout, if (Hub.peeks.size > 1) 9000L else 6000L)
        }
        Hub.status = "läge=$mode stil=$style låst=$locked fönster=${params.width}x${params.height}@${params.x},${params.y} verkligt=${width}x${height}"
        if (Hub.cfg.side != lastSide) { lastSide = Hub.cfg.side; orbRight = lastSide != "left" }
        val styleChanged = style != lastStyle
        lastStyle = style
        lightUi = calcLight()
        if (next != mode) {
            if (style == "aura" && mode == Mode.HIDDEN && next != Mode.HIDDEN && (locked || next == Mode.OPEN || next == Mode.PEEK)) auraIntro = SystemClock.uptimeMillis()
            mode = next; fade.snap(0f)
            if (mode == Mode.COMPACT || mode == Mode.SPLIT) scheduleTuck() else tucked = false
        }
        inkTarget = if (locked) lockInk(media?.accent ?: Tint.DEFAULT_ACCENT) else media?.ink ?: Tint.DEFAULT_INK
        applyThemeAlpha()
        applyTargets()
        if (styleChanged) { blobs.forEach { it.snapAll() }; fade.snap(0f) }
        kick()
    }

    private val peekTimeout = Runnable { dismissPeek() }

    private fun dismissPeek() {
        if (Hub.peek != null) { Hub.clearPeeks(); Hub.changed() }
    }

    // ---------- geometri per stil ----------

    private val top get() = cy + hr
    private val sc get() = Hub.cfg.size / 100f
    private var sbH = 0f
    private var tucked = false
    private var edgeYFrac = prefs.getFloat("edgeY", 0.3f)
    private val orbS get() = dp(56f) * sc
    private val orbCx get() = when {
        dragging && style == "orb" -> dragX
        tucked -> if (orbRight) screenW + orbS * 0.12f else -orbS * 0.12f
        orbRight -> screenW - dp(16f) - orbS / 2
        else -> dp(16f) + orbS / 2
    }
    private val orbCy get() = if (dragging && style == "orb") dragY else if (orbYFrac > 0f) orbYFrac * screenH else screenH - dp(230f)
    private val edgeY get() = if (dragging && style == "edge") dragY else edgeYFrac * screenH

    private fun openH(): Float = when {
        mode == Mode.PEEK -> {
            val p = Hub.peek
            when {
                p == null -> dp(96f)
                p.call -> dp(116f)
                Hub.peeks.size > 1 -> dp(128f) + (if (peekExpanded) peekExtra(p) else 0f)
                p.avatar -> dp(82f) + (if (peekExpanded) peekExtra(p) else 0f)
                else -> dp(76f) + (if (peekExpanded) peekExtra(p) else 0f)
            }
        }
        openInbox -> { val ch = inboxContentH(true); dp(52f) + inboxViewport(ch) + dp(8f) }
        openIsMedia -> dp(214f)
        else -> dp(158f)
    }

    private fun applyTargets() {
        val nowInbox = mode == Mode.OPEN && openInbox
        if (inboxShowing && !nowInbox) { Hub.markSeen(); showHist = false; inboxScroll = 0f }
        inboxShowing = nowInbox
        when (style) {
            "halo" -> layoutHalo()
            "orb" -> layoutOrb()
            "edge" -> layoutEdge()
            "pearls" -> layoutPearls()
            "tide" -> layoutTide()
            "clock" -> layoutClock()
            "corner" -> layoutCorner()
            "bar" -> layoutBar()
            "aura" -> layoutAura()
            else -> layoutInk()
        }
        if (leftSide() && (style == "edge" || style == "corner")) mirror()
        if (fullCall()) {
            val W = screenW.toFloat(); val H = screenH.toFloat()
            a.set(0f, 0f, W, H, dp(44f)); a.feel(200f, 0.62f)
            b.set(cx - hr, cy - hr, hr * 2, hr * 2, hr); neck.set(cx, cy, 0f, 0f, 0f)
            for (e in extras) e.set(W / 2, H / 2, 0f, 0f, 0f)
        } else if (dropCard()) placeDrops()
        else if (!(style == "orb" && bloom())) {
            val ex = a.x.target + a.w.target / 2; val ey = a.y.target + a.h.target / 2
            for (e in extras) { e.set(ex, ey, 0f, 0f, 0f); e.feel(320f, 0.7f) }
        }
        applyPull()
        updateWindow(includeCurrent = true)
    }

    private fun dropCard() = mode == Mode.PEEK && Hub.peek?.avatar == true && Hub.peeks.size <= 1 && !peekExpanded
    private fun dropActs() = Hub.peek?.actions?.take(2) ?: emptyList()

    /** Droppkortet: avsändarbubbla till vänster, åtgärdsdroppar under kortet. */
    private fun placeDrops() {
        val ax = a.x.target; val ay = a.y.target; val aw = a.w.target; val ah = a.h.target
        val av = dp(58f)
        e1.set(ax - dp(4f), ay + ah / 2 - av / 2, av, av, av / 2); e1.feel(260f, 0.5f)
        val acts = dropActs()
        val ds = dp(46f)
        for (i in 0 until 2) {
            val e = extras[i + 1]
            if (i < acts.size) {
                val x = ax + aw - dp(18f) - ds - (acts.size - 1 - i) * (ds + dp(16f))
                e.set(x, ay + ah + dp(4f), ds, ds, ds / 2); e.feel(220f - i * 30f, 0.42f)
            } else e.set(ax + aw / 2, ay + ah / 2, 0f, 0f, 0f)
        }
    }

    /** Gummitöjning: dra ut formen mot fingret, med mjuk gräns. */
    private fun applyPull() {
        if (pullX == 0f && pullY == 0f) return
        val bl = a
        if (pullX > 0) bl.w.target += pullX else { bl.x.target += pullX; bl.w.target -= pullX }
        if (pullY > 0) bl.h.target += pullY else { bl.y.target += pullY; bl.h.target -= pullY }
        val shrink = (abs(pullX) + abs(pullY)) * 0.12f
        if (abs(pullX) > abs(pullY)) { bl.y.target += shrink / 2; bl.h.target -= shrink }
        else { bl.x.target += shrink / 2; bl.w.target -= shrink }
    }

    private fun rubber(dv: Float): Float {
        val lim = dp(70f)
        val s = if (dv < 0) -1f else 1f
        return s * lim * (1f - kotlin.math.exp(-abs(dv) / lim))
    }

    private fun mediaOpen() = mode == Mode.OPEN && !openInbox && openIsMedia && Hub.currentMedia() != null
    private fun bloom() = mediaOpen()

    /** Höjden på ön i statusraden. */
    private val bandH get() = (sbH - dp(5f)).coerceIn(dp(22f), dp(32f)) * sc
    private fun cardTopBand() = cy + bandH / 2 + dp(10f)

    private val wf get() = Hub.cfg.width / 100f
    private val ox get() = dp(Hub.cfg.offX.toFloat())
    private val oy get() = dp(Hub.cfg.offY.toFloat())
    private fun islandL() = dp(118f) * sc * wf
    private fun badgeRoom() = if (Hub.unreadList().isNotEmpty() && acts() > 0) dp(30f) else 0f
    private fun islandR(split: Boolean) = (if (split) dp(100f) else dp(44f)) * sc * wf + badgeRoom()

    // ---------- Aura ----------
    /** På låsskärmen: glaskort under statusraden. I appar: smal remsa runt kameran, inget över innehållet. */
    private val auraBig get() = locked
    private fun auraTop() = max(sbH, cy + hr + dp(4f)) + dp(8f)
    private var auraIntro = 0L
    private val auraPath = Path()
    private val auraPm = android.graphics.PathMeasure()
    private val auraSeg = Path()

    private fun layoutAura() {
        val top = auraTop()
        when (mode) {
            Mode.HIDDEN -> layoutInk()
            Mode.COMPACT, Mode.SPLIT -> {
                if (!auraBig) { layoutInk(); return }
                val w = dp(214f) * sc * wf; val h = dp(52f) * sc
                a.set(cx - w / 2 + ox, top + oy, w, h, h / 2)
                if (mode == Mode.SPLIT) { val s = dp(40f) * sc; b.set(cx + w / 2 + dp(10f) + ox, top + oy + (h - s) / 2, s, s, s / 2) }
                else b.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                neck.set(cx - dp(11f), cy, dp(22f), top + oy + dp(16f) - cy, dp(11f))
                a.feel(300f, 0.6f); b.feel(260f, 0.5f)
            }
            Mode.OPEN, Mode.PEEK -> {
                val h = openH()
                a.set(dp(12f), top, screenW - dp(24f), h, dp(30f))
                b.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                neck.set(cx - dp(11f), cy, dp(22f), top + dp(18f) - cy, dp(11f))
                a.feel(260f, 0.68f); b.feel(300f, 0.6f)
            }
        }
    }

    /** Geminis färger längs ringen: blå, lila, rosa. */
    private fun gemC(u: Float): Int {
        val t = u.coerceIn(0f, 1f) * 2f
        val (c0, c1) = if (t < 1f) 0xFF4285F4.toInt() to 0xFF9B72CB.toInt() else 0xFF9B72CB.toInt() to 0xFFD96570.toInt()
        val f = if (t < 1f) t else t - 1f
        return Color.rgb((Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f).toInt(), (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f).toInt(),
            (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f).toInt())
    }

    /** Ringen runt kameran visar läget: tid kvar, förlopp, laddning. Färgade besked tänder hela ringen. */
    private fun auraRing(c: Canvas, al: Float) {
        val m = Hub.currentMedia(); val l = Hub.currentLives().lastOrNull()
        var frac = 1f; var col: Int? = null; var amp = 0.85f
        when {
            Hub.flashing() -> { col = Hub.flashColor; frac = Hub.flashFrac; amp = 1f }
            (mode == Mode.OPEN && !openIsMedia && l != null) || (m == null && l != null) -> { frac = l.level() ?: 1f; col = l.accent }
            m != null -> frac = if (m.durationMs > 0) (m.position().toFloat() / m.durationMs).coerceIn(0f, 1f) else 1f
            else -> return
        }
        val n = 48; val rr = dp(21f)
        for (i in 0 until n) {
            val u = i / n.toFloat(); val ang = (-Math.PI / 2 + u * Math.PI * 2).toFloat(); val on = u < frac
            val base = if (on) (col ?: gemC(u)) else Color.WHITE
            fill.color = Color.argb(((if (on) amp else 0.12f) * 255 * al).toInt(), Color.red(base), Color.green(base), Color.blue(base))
            c.drawCircle(cx + kotlin.math.cos(ang) * rr, cy + kotlin.math.sin(ang) * rr, if (on) dp(1.5f) else dp(1f), fill)
        }
    }

    /** Prickar bredvid kameran när kamera (grön) eller mikrofon (orange) används. */
    private fun auraPriv(c: Canvas) {
        if (!Hub.cfg.priv || (!Hub.camInUse && !Hub.micInUse)) return
        var x = if ((mode == Mode.COMPACT || mode == Mode.SPLIT) && !auraBig) a.rect(tmp).right + dp(8f) else cx + dp(32f)
        for ((on, col) in listOf(Hub.camInUse to 0xFF81C995.toInt(), Hub.micInUse to 0xFFFDBA74.toInt())) {
            if (!on) continue
            fill.color = col; c.drawCircle(x, cy, dp(3.2f), fill); x += dp(9f)
        }
    }

    /** Ett Gemini-band ritar upp kortets kant när dappri dyker upp. */
    private fun auraRibbon(c: Canvas) {
        val t = (SystemClock.uptimeMillis() - auraIntro) / 1000f
        if (t > 1.1f || auraIntro == 0L) return
        val r = a.targetRect(tmp)
        if (r.width() < dp(20f)) return
        val rad = min(a.r.target, min(r.width(), r.height()) / 2f)
        auraPath.reset(); auraPath.addRoundRect(r, rad, rad, Path.Direction.CW)
        auraPm.setPath(auraPath, true)
        val len = auraPm.length
        val start = r.width() / 2f - rad // mitten upptill räknat från där vägen börjar
        val f = ease(((t - 0.1f) / 0.6f))
        val half = len / 2f * f
        val alpha = if (t < 0.85f) 1f else 1f - (t - 0.85f) / 0.25f
        fill.style = Paint.Style.STROKE; fill.strokeCap = Paint.Cap.ROUND
        fill.shader = android.graphics.LinearGradient(r.left, r.top, r.right, r.bottom, intArrayOf(0xFF4285F4.toInt(), 0xFF9B72CB.toInt(), 0xFFD96570.toInt()), null, Shader.TileMode.CLAMP)
        for ((w, k) in listOf(dp(7f) to 0.18f, dp(2.4f) to 1f)) {
            fill.strokeWidth = w; fill.alpha = (255 * k * alpha).toInt().coerceIn(0, 255)
            auraSeg.reset()
            // medurs från mitten upptill
            seg(start, start + half, len)
            // moturs från mitten upptill
            seg(start - half, start, len)
            c.drawPath(auraSeg, fill)
        }
        fill.shader = null; fill.style = Paint.Style.FILL; fill.alpha = 255
        if (t < 0.3f) { // stjärnan föds i kameran
            val s = dp(9f) * ease(t / 0.25f); star(c, cx, cy + dp(18f) * ease(t / 0.3f), s, alpha)
        }
    }

    private fun seg(from: Float, to: Float, len: Float) {
        var a0 = from; var b0 = to
        while (a0 < 0f) { a0 += len; b0 += len }
        if (b0 <= len) auraPm.getSegment(a0, b0, auraSeg, true)
        else { auraPm.getSegment(a0, len, auraSeg, true); auraPm.getSegment(0f, b0 - len, auraSeg, true) }
    }

    /** Geminis fyrspetsiga stjärna. */
    private fun star(c: Canvas, x: Float, y: Float, s: Float, al: Float) {
        if (s < 0.5f) return
        path.reset()
        for (i in 0 until 4) {
            val an = i * Math.PI.toFloat() / 2f; val an2 = an + Math.PI.toFloat() / 2f
            val px = x + kotlin.math.cos(an) * s; val py = y + kotlin.math.sin(an) * s
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            path.quadTo(x, y, x + kotlin.math.cos(an2) * s, y + kotlin.math.sin(an2) * s)
        }
        path.close()
        fill.shader = android.graphics.LinearGradient(x - s, y - s, x + s, y + s, intArrayOf(0xFF4285F4.toInt(), 0xFF9B72CB.toInt(), 0xFFD96570.toInt()), null, Shader.TileMode.CLAMP)
        fill.alpha = (255 * al).toInt().coerceIn(0, 255)
        c.drawPath(path, fill)
        fill.shader = null; fill.alpha = 255
    }

    /** Glasets kant: en tunn ljus linje runt formen och ett ljusband överst, som i prototypen. */
    private fun auraGlass(c: Canvas, r: RectF, al: Float) {
        if (r.width() < dp(16f) || r.height() < dp(12f)) return
        val rad = min(r.height(), r.width()) / 2f
        val rr = min(rad, dp(30f))
        c.save()
        path.reset(); path.addRoundRect(r, rr, rr, Path.Direction.CW); c.clipPath(path)
        fill.shader = android.graphics.LinearGradient(0f, r.top, 0f, r.top + r.height() * 0.6f,
            Color.argb((70 * al).toInt(), 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rr, rr, fill); fill.shader = null
        c.restore()
        fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(1f)
        fill.color = Color.argb((60 * al).toInt(), 255, 255, 255)
        r2.set(r); r2.inset(dp(0.5f), dp(0.5f)); c.drawRoundRect(r2, rr, rr, fill)
        fill.style = Paint.Style.FILL
    }

    /** Aura i appar: huvudsaken till vänster om kameran (bild + takt, eller ikon + tid), resten som små ikoner till höger. Ingen avklippt titel. */
    private fun auraSlim(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        if (r.width() < dp(40f)) return
        val cyy = r.centerY(); val base = cyy + sp(4f)
        val s = r.height() - dp(8f)
        val leftEnd = cx - hr - dp(7f)
        val icx = r.left + dp(4f) + s / 2
        if (m != null) {
            art(c, m.art, RectF(icx - s / 2, cyy - s / 2, icx + s / 2, cyy + s / 2), s / 2, m.accent, al)
            bars(c, leftEnd - dp(2f), cyy, Color.WHITE, m.playing, al)
        } else if (l != null) {
            fill.color = fadeC(l.accent, al * 0.25f); c.drawCircle(icx, cyy, s / 2, fill)
            liveGlyph(c, l, icx, cyy, s * 0.7f, fadeC(l.accent, al))
            val v = l.timeText() ?: l.fraction()?.let { "${(it * 100).toInt()}%" } ?: ""
            text(c, v, leftEnd, base, 11.5f, Color.WHITE, bold, leftEnd - icx - s / 2 - dp(4f), al, alignRight = true)
        }
        val rs = cx + hr + dp(8f); val re = r.right - dp(9f) - badgeRoom()
        if (m != null && l != null) {
            liveGlyph(c, l, rs + dp(7f), cyy, dp(13f), fadeC(l.accent, al))
            val v = l.timeText() ?: l.fraction()?.let { "${(it * 100).toInt()}%" }
            if (v != null) text(c, v, re, base, 11.5f, l.accent, bold, re - rs - dp(18f), al, alignRight = true)
        } else if (m != null) {
            text(c, Fmt.dur(m.position()), re, base, 11.5f, 0xD9FFFFFF.toInt(), bold, re - rs, al, alignRight = true)
        } else if (l != null && l.label.isNotBlank()) {
            text(c, l.label, re, base, 11f, 0xB3FFFFFF.toInt(), regular, re - rs, al, alignRight = true)
        }
    }

    /** Aura i appar: en tunn ljuslinje i Geminis färger längs remsans underkant visar förloppet. */
    private fun auraLine(c: Canvas, r: RectF, al: Float) {
        if (r.width() < dp(40f)) return
        val m = Hub.currentMedia(); val l = Hub.currentLives().lastOrNull()
        val frac = when {
            m != null -> if (m.durationMs > 0) (m.position().toFloat() / m.durationMs).coerceIn(0f, 1f) else return
            l != null -> l.level() ?: return
            else -> return
        }
        val inset = r.height() / 2f
        val x0 = r.left + inset; val x1 = r.right - inset
        val y = r.bottom - dp(2.2f)
        val h = dp(1.6f)
        fill.color = fadeC(0x1FFFFFFF, al)
        c.drawRoundRect(x0, y - h / 2, x1, y + h / 2, h, h, fill)
        val xe = x0 + (x1 - x0) * frac
        if (xe - x0 < 0.5f) return
        fill.shader = if (m == null && l != null) null else android.graphics.LinearGradient(x0, 0f, x1, 0f,
            intArrayOf(0xFF4285F4.toInt(), 0xFF9B72CB.toInt(), 0xFFD96570.toInt()), null, Shader.TileMode.CLAMP)
        if (fill.shader == null) fill.color = fadeC(l!!.accent, al) else fill.alpha = (255 * al).toInt()
        c.drawRoundRect(x0, y - h / 2, xe, y + h / 2, h, h, fill)
        // en liten glödande spets visar "nu"
        fill.shader = null
        val tip = if (m != null) gemC(frac) else l!!.accent
        fill.color = Color.argb((90 * al).toInt(), Color.red(tip), Color.green(tip), Color.blue(tip))
        c.drawCircle(xe, y, dp(3f), fill)
        fill.color = Color.argb((255 * al).toInt(), Color.red(tip), Color.green(tip), Color.blue(tip))
        c.drawCircle(xe, y, dp(1.4f), fill)
    }

    /** Aura hopfälld på låsskärmen: ikon, stor text, liten text och en knapp. */
    private fun auraChip(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        if (r.width() < dp(80f)) return
        val s = dp(34f) * sc; val icx = r.left + dp(9f) + s / 2; val cyy = r.centerY()
        var right = r.right - dp(12f)
        val tx = icx + s / 2 + dp(10f)
        if (m != null) {
            art(c, m.art, RectF(icx - s / 2, cyy - s / 2, icx + s / 2, cyy + s / 2), dp(10f), m.accent, al)
            val br = dp(18f)
            circleBtn(c, btnPlay, right - br + dp(4f), cyy, br, fadeC(0x24FFFFFF, al))
            playGlyph(c, right - br + dp(4f), cyy, br * 0.42f, m.playing, fadeC(Color.WHITE, al))
            right -= br * 2 + dp(4f)
            text(c, m.title, tx, cyy - sp(1.5f), 14.5f, Color.WHITE, bold, right - tx, al)
            text(c, m.artist, tx, cyy + sp(14f), 12f, 0xA6FFFFFF.toInt(), regular, right - tx, al)
        } else if (l != null) {
            btnPlay.setEmpty()
            fill.color = fadeC(l.accent, al * 0.22f); c.drawCircle(icx, cyy, s / 2, fill)
            liveGlyph(c, l, icx, cyy, s * 0.55f, fadeC(l.accent, al))
            val f = l.fraction()
            val big = l.timeText() ?: f?.let { "${(it * 100).toInt()} %" } ?: l.title
            val small = when {
                l.label == "Möte" -> l.title
                l.timeText() != null || f != null -> l.title.takeIf { it.isNotBlank() && it != big } ?: l.label
                else -> l.text.ifBlank { l.label }
            }
            text(c, big, tx, cyy - sp(1.5f), 15f, Color.WHITE, bold, right - tx, al)
            text(c, small, tx, cyy + sp(14f), 12f, 0xA6FFFFFF.toInt(), regular, right - tx, al)
        }
    }

    private fun layoutInk() {
        val bh = bandH
        when (mode) {
            Mode.HIDDEN -> {
                a.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                b.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                neck.set(cx - hr / 2, cy, hr, 1f, hr / 2)
                a.feel(300f, 0.8f); b.feel(300f, 0.8f)
            }
            Mode.COMPACT, Mode.SPLIT -> {
                // en ö runt kamerahålet, inne i statusraden
                val only = inboxOnly()
                val l = if (only) dp(52f) * sc else islandL(); val r = if (only) dp(62f) * sc else islandR(mode == Mode.SPLIT)
                a.set(cx - l + ox, cy - bh / 2 + oy, l + r, bh, bh / 2)
                b.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                neck.set(cx - hr / 2, cy - hr / 2, hr, hr, hr / 2)
                a.feel(380f, 0.55f); b.feel(320f, 0.6f)
            }
            Mode.OPEN, Mode.PEEK -> {
                val h = openH()
                val ct = cardTopBand()
                a.set(dp(12f), ct, screenW - dp(24f), h, dp(30f))
                // ön krymper till en liten droppe runt hålet medan kortet är öppet
                b.set(cx - dp(14f), cy - dp(9f), dp(28f), dp(18f) + bh / 2, dp(14f))
                neck.set(cx - dp(12f), cy, dp(24f), ct + dp(20f) - cy, dp(12f))
                a.feel(260f, 0.68f); b.feel(300f, 0.6f)
            }
        }
    }

    private fun leftSide() = Hub.cfg.side == "left"

    /** Spegla alla former till vänster sida. */
    private fun mirror() {
        val W = screenW.toFloat()
        for (bl in arrayOf(a, b, neck, e1, e2, e3)) bl.x.target = W - (bl.x.target + bl.w.target)
    }

    /** Klockan: aktiviteten växer ut ur statusradens klocka. */
    private fun clockLeft() = dp(8f) + ox
    private fun clockW(split: Boolean) = (dp(124f) + if (split) dp(58f) else 0f) * sc * wf + badgeRoom()

    private fun layoutClock() {
        val bh = bandH; val x0 = clockLeft(); val y0 = cy - bh / 2 + oy
        when (mode) {
            Mode.HIDDEN -> { a.set(x0, cy, 0f, 0f, 0f); b.set(x0, cy, 0f, 0f, 0f); neck.set(x0, cy, 0f, 0f, 0f) }
            Mode.COMPACT, Mode.SPLIT -> {
                a.set(x0, y0, clockW(mode == Mode.SPLIT), bh, bh / 2)
                b.set(x0 + dp(10f), cy, 0f, 0f, 0f); neck.set(x0 + dp(10f), cy, 0f, 0f, 0f)
                a.feel(360f, 0.55f)
            }
            Mode.OPEN, Mode.PEEK -> {
                val h = if (mediaOpen()) dp(214f) else openH()
                val ct = cy + bh / 2 + dp(10f) + oy
                a.set(dp(8f), ct, min(screenW - dp(16f), dp(340f)), h, dp(30f))
                b.set(x0, y0, dp(62f) * sc, bh, bh / 2)
                neck.set(x0 + dp(18f), cy, dp(22f), ct + dp(20f) - cy, dp(11f))
                a.feel(260f, 0.66f); b.feel(320f, 0.6f)
            }
        }
    }

    /** Hörnet: en kvartscirkel i skärmens nedre hörn. */
    private fun layoutCorner() {
        val W = screenW.toFloat(); val H = screenH.toFloat()
        val R = dp(46f) * sc
        when (mode) {
            Mode.HIDDEN -> { a.set(W, H, 0f, 0f, 0f); b.set(W, H, 0f, 0f, 0f); neck.set(W, H, 0f, 0f, 0f) }
            Mode.COMPACT -> {
                a.set(W - R, H - R, 2 * R, 2 * R, R)
                b.set(W, H, 0f, 0f, 0f); neck.set(W, H, 0f, 0f, 0f)
                a.feel(320f, 0.45f)
            }
            Mode.SPLIT -> {
                a.set(W - R, H - R, 2 * R, 2 * R, R)
                val s2 = R * 0.72f
                b.set(W - R * 0.62f - s2 / 2, H - R * 2.05f - s2 / 2, s2, s2, s2 / 2)
                neck.set(W - R * 0.7f - dp(9f), H - R * 1.45f - dp(9f), dp(18f), dp(18f), dp(9f))
                a.feel(320f, 0.45f); b.feel(260f, 0.45f)
            }
            Mode.OPEN, Mode.PEEK -> {
                val h = if (mediaOpen()) dp(214f) else openH()
                val w = dp(286f)
                val top0 = H - navH - h - dp(16f)
                a.set(W - w, top0, w + dp(40f), h, dp(34f))
                b.set(W - R * 0.8f, H - R * 0.8f, R * 1.6f, R * 1.6f, R * 0.8f)
                neck.set(W - dp(34f), top0 + h - dp(24f), dp(24f), H - (top0 + h - dp(24f)), dp(12f))
                a.feel(260f, 0.62f)
            }
        }
    }

    /** Ljuslisten: hårfin list längs överkanten (ritas i innehållslagret). */
    private fun layoutBar() {
        val W = screenW.toFloat()
        when (mode) {
            Mode.OPEN, Mode.PEEK -> {
                val h = if (mediaOpen()) dp(214f) else openH()
                a.set(dp(12f), sbH + dp(6f), W - dp(24f), h, dp(30f))
                b.set(W / 2, 0f, 0f, 0f, 0f); neck.set(W / 2, 0f, 0f, 0f, 0f)
                a.feel(260f, 0.66f)
            }
            else -> {
                a.set(W / 2, sbH, 0f, 0f, 0f); b.set(W / 2, 0f, 0f, 0f, 0f); neck.set(W / 2, 0f, 0f, 0f, 0f)
                if (inboxOnly() && mode == Mode.COMPACT) { hole.set(cx - hr, cy - hr, hr * 2, hr * 2, hr); a.set(cx - hr, cy - hr, hr * 2, hr * 2, hr); inboxDrop() }
            }
        }
    }

    private fun layoutHalo() {
        if (mediaOpen()) {
            val D = dp(256f)
            a.set(cx - D / 2, cy + bandH / 2 + dp(14f), D, D, D / 2)
            b.set(cx - dp(13f), cy - dp(8f), dp(26f), dp(26f), dp(13f))
            neck.set(cx - dp(10f), cy, dp(20f), bandH / 2 + dp(24f), dp(10f))
            a.feel(240f, 0.6f); return
        }
        if (mode != Mode.COMPACT && mode != Mode.SPLIT) { layoutInk(); return }
        val rr = hr + dp(2f)
        a.set(cx - rr, cy - rr, rr * 2, rr * 2, rr)
        if (inboxOnly()) inboxDrop() else {
            b.set(cx - rr, cy - rr, rr * 2, rr * 2, rr)
            neck.set(cx - hr / 2, cy, hr, 1f, hr / 2)
        }
        a.feel(300f, 0.6f); b.feel(300f, 0.6f)
    }

    /** Bara notiser i Halo/Ljuslisten: en liten droppe med klocka och antal flyter ut ur hålet. */
    private fun inboxDrop() {
        val h = dp(24f) * sc
        val t = Hub.inboxList().size.toString()
        val w = dp(34f) + textW(t, 11.5f, bold)
        b.set(cx + hr + dp(7f), cy - h / 2, w, h, h / 2)
        neck.set(cx, cy - dp(5f), hr + dp(14f), dp(10f), dp(5f))
        b.feel(300f, 0.5f)
    }

    private fun layoutPearls() {
        val ps = bandH
        when (mode) {
            Mode.COMPACT -> {
                a.set(cx + hr + dp(10f), cy - ps / 2, ps, ps, ps / 2)
                b.set(cx - hr, cy - hr, hr * 2, hr * 2, hr)
                neck.set(cx, cy - dp(5f), hr + dp(16f), dp(10f), dp(5f))
                a.feel(320f, 0.42f); b.feel(300f, 0.6f)
            }
            Mode.SPLIT -> {
                a.set(cx - hr - dp(10f) - ps, cy - ps / 2, ps, ps, ps / 2)
                b.set(cx + hr + dp(10f), cy - ps / 2, ps, ps, ps / 2)
                neck.set(cx - hr - dp(16f), cy - dp(5f), 2 * hr + dp(32f), dp(10f), dp(5f))
                a.feel(320f, 0.42f); b.feel(300f, 0.42f)
            }
            else -> {
                if (mediaOpen()) {
                    val w = dp(206f); val h = dp(312f)
                    val t0 = cy + ps / 2 + dp(14f)
                    a.set(cx - w / 2, t0, w, h, w / 2)
                    b.set(cx + hr + dp(10f), cy - ps / 2, ps, ps, ps / 2)
                    neck.set(cx - dp(9f), cy, dp(18f), t0 + dp(16f) - cy, dp(9f))
                    a.feel(230f, 0.5f)
                } else layoutInk()
            }
        }
    }

    /** Tidvatten: en tunn linje ovanför navigeringen (ritas i innehållslagret). */
    private val lineY get() = screenH - navH - dp(9f) - oy

    private fun layoutTide() {
        val W = screenW.toFloat(); val y = lineY
        when (mode) {
            Mode.HIDDEN, Mode.COMPACT, Mode.SPLIT -> {
                a.set(W / 2, y, 0f, 0f, 0f); b.set(W / 2, y, 0f, 0f, 0f); neck.set(W / 2, y, 0f, 0f, 0f)
                a.feel(300f, 0.7f)
            }
            Mode.OPEN, Mode.PEEK -> {
                val oh = if (mediaOpen()) dp(136f) else openH()
                a.set(dp(12f), y - dp(8f) - oh, W - dp(24f), oh, dp(30f))
                b.set(W / 2, y, 0f, 0f, 0f)
                neck.set(W / 2 - dp(9f), y - dp(20f), dp(18f), dp(14f), dp(7f))
                a.feel(260f, 0.62f)
            }
        }
    }

    private fun layoutOrb() {
        val s = orbS; val bx = orbCx - s / 2; val by = orbCy - s / 2
        val dir = if (orbRight) -1f else 1f
        val k = if (dragging) 700f else 320f
        val z = if (dragging) 0.8f else 0.42f
        when (mode) {
            Mode.HIDDEN -> {
                a.set(orbCx, orbCy, 0f, 0f, 0f); b.set(orbCx, orbCy, 0f, 0f, 0f); neck.set(orbCx, orbCy, 0f, 0f, 0f)
            }
            Mode.COMPACT -> {
                a.set(bx, by, s, s, s / 2)
                b.set(orbCx - dp(10f), orbCy - dp(10f), dp(20f), dp(20f), dp(10f))
                neck.set(orbCx - dp(8f), orbCy - dp(8f), dp(16f), dp(16f), dp(8f))
                a.feel(k, z); b.feel(k * 0.8f, z); neck.feel(k * 0.9f, z)
            }
            Mode.SPLIT -> {
                val sx = orbCx + dir * s * 0.95f; val sy = orbCy - s * 0.55f
                val ss = s * 0.66f
                a.set(bx, by, s, s, s / 2)
                b.set(sx - ss / 2, sy - ss / 2, ss, ss, ss / 2)
                val mx = (sx + orbCx) / 2; val my = (sy + orbCy) / 2
                neck.set(mx - dp(9f), my - dp(9f), dp(18f), dp(18f), dp(9f))
                a.feel(k, z); b.feel(k * 0.45f, 0.5f); neck.feel(k * 0.6f, 0.55f)
            }
            Mode.OPEN, Mode.PEEK -> if (bloom()) {
                val B = dp(100f)
                val ocx = if (orbRight) screenW - dp(20f) - B / 2 else dp(20f) + B / 2
                a.set(ocx - B / 2, orbCy - B / 2, B, B, B / 2)
                val up = orbCy > dp(260f)
                val sx = if (orbRight) -1f else 1f
                val sy = if (up) -1f else 1f
                val R = dp(104f)
                val angs = floatArrayOf(0f, 45f, 90f)
                val sizes = floatArrayOf(dp(50f), dp(64f), dp(50f))
                for (i in 0 until 3) {
                    val ang = Math.toRadians(angs[i].toDouble())
                    val ex = ocx + sx * (R * kotlin.math.cos(ang)).toFloat()
                    val ey = orbCy + sy * (R * kotlin.math.sin(ang)).toFloat()
                    val sz = sizes[i]
                    extras[i].set(ex - sz / 2, ey - sz / 2, sz, sz, sz / 2)
                    extras[i].feel(260f - i * 30f, 0.45f)
                }
                val pw = dp(230f); val ph = dp(52f)
                val px = if (orbRight) ocx + B / 2 - pw else ocx - B / 2
                val py = if (up) orbCy - R - dp(64f) - ph else orbCy + R + dp(64f)
                b.set(px, py, pw, ph, ph / 2)
                neck.set(ocx - dp(8f), orbCy - dp(8f), dp(16f), dp(16f), dp(8f))
                a.feel(300f, 0.45f); b.feel(220f, 0.5f)
            } else {
                val h = openH()
                val above = by - dp(18f) - h > dp(60f)
                val cTop = if (above) by - dp(18f) - h else by + s + dp(18f)
                a.set(dp(12f), cTop, screenW - dp(24f), h, dp(30f))
                b.set(bx, by, s, s, s / 2)
                val ny = if (above) cTop + h - dp(24f) else by + s / 2
                val nh = if (above) by + dp(30f) - ny else cTop + dp(24f) - ny
                neck.set(orbCx - dp(12f), ny, dp(24f), nh, dp(12f))
                a.feel(260f, 0.66f); b.feel(300f, 0.6f); neck.feel(300f, 0.7f)
            }
        }
    }

    private fun layoutEdge() {
        val y = edgeY; val W = screenW.toFloat()
        val T = dp(48f) * sc
        val off = { bl: Blob -> bl.set(W + dp(6f), y - dp(20f), dp(10f), dp(40f), dp(5f)) }
        when (mode) {
            Mode.HIDDEN -> { off(a); off(b); off(neck) }
            Mode.COMPACT -> {
                a.set(W - T * 0.5f, y - T / 2, T * 1.3f, T, T / 2)
                off(b)
                neck.set(W - dp(5f), y - T * 1.1f, dp(12f), T * 2.2f, dp(6f))
                a.feel(340f, 0.45f)
            }
            Mode.SPLIT -> {
                a.set(W - T * 0.5f, y - T * 1.12f, T * 1.3f, T, T / 2)
                b.set(W - T * 0.5f, y + T * 0.12f, T * 1.3f, T, T / 2)
                neck.set(W - dp(5f), y - T * 1.5f, dp(12f), T * 3f, dp(6f))
                a.feel(340f, 0.45f); b.feel(340f, 0.45f)
            }
            Mode.OPEN, Mode.PEEK -> if (mediaOpen()) {
                val w = dp(168f); val h = dp(392f)
                val yc = y.coerceIn(h / 2 + dp(40f), screenH - h / 2 - dp(60f))
                a.set(W - w, yc - h / 2, w + dp(40f), h, dp(40f))
                off(b)
                neck.set(W - dp(5f), yc - h / 2 - dp(20f), dp(12f), h + dp(40f), dp(6f))
                a.feel(240f, 0.55f)
            } else {
                val h = openH()
                val yc = y.coerceIn(h / 2 + dp(40f), screenH - h / 2 - dp(60f))
                a.set(dp(40f), yc - h / 2, W, h, dp(30f))
                off(b)
                neck.set(W - dp(5f), yc - h / 2 - dp(20f), dp(12f), h + dp(40f), dp(6f))
                a.feel(260f, 0.66f)
            }
        }
    }

    // ---------- fönster ----------

    private val tmp = RectF()
    private val union = RectF()
    private val fixedWindow = Build.VERSION.SDK_INT >= 34
    private val touchRegion = android.graphics.Region()
    private var pendingLayout = false

    private fun updateWindow(includeCurrent: Boolean) {
        if (fixedWindow) {
            val p = pad.toInt()
            setWin(0, -p, screenW + p, screenH + 2 * p, touchable = mode != Mode.HIDDEN)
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
            val grow = if (style == "halo") dp(16f) else dp(8f)
            for (bl in arrayOf(a, b, neck, e1, e2, e3)) {
                union.set(bl.targetRect(tmp))
                if (includeCurrent) union.union(bl.rect(tmp))
                if (union.width() < 1f || union.height() < 1f) continue
                union.inset(-grow, -grow)
                union.offset(-params.x.toFloat(), -params.y.toFloat())
                touchRegion.op(floor(union.left).toInt(), floor(union.top).toInt(),
                    ceil(union.right).toInt(), ceil(union.bottom).toInt(), android.graphics.Region.Op.UNION)
            }
            if (style == "tide" && (mode == Mode.COMPACT || mode == Mode.SPLIT)) {
                val y = lineY - params.y
                touchRegion.op((screenW * 0.25f).toInt(), (y - dp(20f)).toInt(), (screenW * 0.75f).toInt(), (y + dp(14f)).toInt(), android.graphics.Region.Op.UNION)
            }
            if (style == "bar" && (mode == Mode.COMPACT || mode == Mode.SPLIT)) {
                touchRegion.op((screenW * 0.3f).toInt(), 0, (screenW * 0.7f).toInt(), (sbH * 0.6f).toInt() - params.y, android.graphics.Region.Op.UNION)
            }
            if (!btnBadge.isEmpty) {
                touchRegion.op((btnBadge.left - params.x).toInt() - dp(10f).toInt(), (btnBadge.top - params.y).toInt() - dp(10f).toInt(),
                    (btnBadge.right - params.x).toInt() + dp(10f).toInt(), (btnBadge.bottom - params.y).toInt() + dp(10f).toInt(), android.graphics.Region.Op.UNION)
            }
            // medan man drar: hela skärmen så fingret inte tappas
            if (dragging || pullX != 0f || pullY != 0f) touchRegion.set(0, 0, params.width, params.height)
        }
        try { sc.setTouchableRegion(touchRegion) } catch (e: Exception) { }
    }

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
        frost.invalidate(); goo.invalidate(); gooRim.invalidate(); gooShadow.invalidate(); content.invalidate()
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
            val stretching = dragging || pullX != 0f || pullY != 0f
            fade.target = if (mode != Mode.HIDDEN && (dist < dp(6f) || stretching)) 1f else 0f
            if (fade.step(dt, 0.004f)) moving = true
            if (callSpring.step(dt, d * 0.3f)) moving = true
            if (animKey != null) { if (rowSpring.step(dt, d * 0.3f)) moving = true else animKey = null }
            if (expandedKey != null) {
                if (expandSpring.step(dt, 0.002f)) moving = true
                else if (expandSpring.target == 0f) { expandedKey = null; applyTargets(); moving = true }
            }
            if (pendingGone.isNotEmpty() && mode == Mode.OPEN) moving = true
            if (peekSpring.step(dt, 0.002f)) moving = true
            if (abs(flingV) > dp(40f)) {
                inboxScroll = (inboxScroll + flingV * dt).coerceIn(0f, maxScroll)
                flingV *= Math.pow(0.05, dt.toDouble()).toFloat()
                if (inboxScroll <= 0f || inboxScroll >= maxScroll) flingV = 0f
                moving = true
            } else flingV = 0f
            if (inkCur != inkTarget) { inkCur = lerpColor(inkCur, inkTarget, 0.12f); moving = true }
            if (slosh > 0.1f) { slosh *= 0.94f; moving = true } else slosh = 0f
            frost.invalidate(); goo.invalidate(); gooRim.invalidate(); gooShadow.invalidate(); content.invalidate()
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

    private val tick = Runnable { content.invalidate(); if (locked) { frost.invalidate(); goo.invalidate(); gooRim.invalidate() }; scheduleTick() }

    private fun scheduleTick() {
        removeCallbacks(tick)
        if (running) return
        if (mode == Mode.HIDDEN) { if (style == "aura" && Hub.flashing()) postDelayed(tick, 33); return }
        val m = Hub.currentMedia()
        val collapsed = mode == Mode.COMPACT || mode == Mode.SPLIT
        val bars = m?.playing == true && collapsed
        val animated = collapsed && (style == "halo" || style == "orb" || style == "tide" || (locked && style == "ink"))
        val clock = (m?.playing == true) || Hub.currentLives().any { it.chrono } || style == "clock"
        val cardAnim = (mode == Mode.OPEN && (m?.playing == true || Hub.currentLives().any { it.level() != null })) ||
            (mode == Mode.PEEK && Hub.peek?.call == true)
        val auraAnim = style == "aura" && (SystemClock.uptimeMillis() - auraIntro < 1200 || Hub.flashing())
        when {
            auraAnim -> postDelayed(tick, 16)
            bars || animated || cardAnim -> postDelayed(tick, 33)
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
    private val btnAnswer = RectF(); private val btnDecline = RectF()

    private fun drawContent(c: Canvas) {
        val al = fade.value.coerceIn(0f, 1f)
        if (false && style == "aura") {
            syncOffset()
            c.save(); c.translate(-winX.toFloat(), -winY.toFloat())
            auraPriv(c)
            if (mode != Mode.HIDDEN && (auraBig || mode == Mode.OPEN || mode == Mode.PEEK)) { auraRibbon(c); auraRing(c, max(al, if (Hub.flashing()) 1f else 0f)) }
            else if (Hub.flashing()) auraRing(c, 1f)
            c.restore()
        }
        if (al < 0.02f || mode == Mode.HIDDEN) return
        syncOffset()
        c.translate(-winX.toFloat(), -winY.toFloat())
        a.rect(rA); b.rect(rB)
        actRects.clear(); if (mode != Mode.PEEK) { dropRects.clear(); pearlRects.clear() }
        if (mode == Mode.PEEK) expActs.clear()
        val media = Hub.currentMedia()
        val live = Hub.currentLives().lastOrNull()
        val compact = mode == Mode.COMPACT
        if (!neutral) { gloss(c, rA, al); if (mode == Mode.SPLIT) gloss(c, rB, al) }
        if ((mode == Mode.OPEN || mode == Mode.PEEK) && style == "clock") clockText(c, rB, al)
        if ((style == "corner" || style == "edge") && (mode == Mode.OPEN || mode == Mode.PEEK)) {
            rA.left = max(rA.left, 0f); rA.right = min(rA.right, screenW.toFloat())
        }
        when (mode) {
            Mode.OPEN -> if (openInbox) { cardInbox(c, rA, al); return } else {
                if (openIsMedia && media != null) {
                    when (style) {
                        "halo" -> discMedia(c, rA, media, al)
                        "pearls" -> capsuleMedia(c, rA, media, al)
                        "orb" -> bloomMedia(c, rA, rB, media, al)
                        "edge" -> sheetMedia(c, rA, media, al)
                        "tide" -> tideMedia(c, rA, media, al)
                        else -> cardDisc(c, rA, media, al)
                    }
                } else if (live != null) {
                    if (live.level() != null) cardHourglass(c, rA, live, al) else cardLive(c, rA, live, al)
                }
                return
            }
            Mode.PEEK -> {
                val p = Hub.peek ?: return
                when {
                    p.call && fullCall() -> cardCallFull(c, rA, p, al)
                    p.call -> cardCall(c, rA, p, al)
                    Hub.peeks.size > 1 -> cardGroup(c, rA, al)
                    p.avatar -> cardDrop(c, rA, p, al)
                    else -> cardMeniscus(c, rA, p, al)
                }
                return
            }
            else -> {}
        }
        val m1 = media
        val l1 = if (compact && media == null) live else null
        btnBadge.setEmpty()
        if (inboxOnly()) { inboxMini(c, rA, al); return }
        badge(c, rA, al)
        when (style) {
            "halo" -> halo(c, media, live, al)
            "orb" -> {
                orb(c, rA, m1, l1, al)
                if (!compact && live != null) satellite(c, rB, live, al)
            }
            "edge" -> {
                edgeIcon(c, rA, m1, l1, al)
                if (!compact) edgeIcon(c, rB, null, live, al)
            }
            "pearls" -> {
                pearl(c, rA, m1, l1, al)
                if (!compact && live != null) pearl(c, rB, null, live, al)
            }
            "tide" -> tideLine(c, media, live, al)
            "clock" -> clockChip(c, rA, m1, l1, if (compact) null else live, al)
            "corner" -> {
                cornerIcon(c, rA, m1, l1, al)
                if (!compact && live != null) satellite(c, rB, live, al)
            }
            "bar" -> barLine(c, media, live, al)
            "aura" -> if (!auraBig) { auraGlass(c, rA, al); auraSlim(c, rA, media, live, al); auraLine(c, rA, al) } else {
                auraGlass(c, rA, al); if (!compact) auraGlass(c, rB, al)
                auraChip(c, rA, m1, l1, al)
                if (!compact && live != null) liveGlyph(c, live, rB.centerX(), rB.centerY(), rB.height() * 0.46f, fadeC(live.accent, al))
            }
            else -> bandChip(c, rA, m1, l1, if (compact) null else live, al)
        }
    }

    /** Glans: ett mjukt ljusband överst, som på en glasyta. */
    private fun gloss(c: Canvas, r: RectF, al: Float) {
        if (r.width() < dp(20f) || r.height() < dp(20f)) return
        val rad = min(r.width(), r.height()) / 2f
        c.save()
        path.reset(); path.addRoundRect(r, min(rad, dp(44f)), min(rad, dp(44f)), Path.Direction.CW); c.clipPath(path)
        val gh = min(r.height() * 0.45f, dp(40f))
        fill.shader = android.graphics.LinearGradient(0f, r.top, 0f, r.top + gh,
            fadeC(0x4DFFFFFF, al), 0x00FFFFFF, Shader.TileMode.CLAMP)
        r2.set(r.left + r.width() * 0.08f, r.top + dp(1.5f), r.right - r.width() * 0.08f, r.top + gh)
        c.drawRoundRect(r2, gh, gh, fill)
        fill.shader = null
        c.restore()
    }

    private fun circleBtn(c: Canvas, rr: RectF, x: Float, y: Float, rad: Float, color: Int) {
        rr.set(x - rad, y - rad, x + rad, y + rad)
        fill.color = color; c.drawOval(rr, fill)
    }

    private fun playGlyph(c: Canvas, x: Float, y: Float, s: Float, playing: Boolean, color: Int) =
        icon(c, if (playing) R.drawable.ic_pause else R.drawable.ic_play, x, y, s * 2.7f, color)

    /** Tre kontroller i rad med valfri mittpunkt och avstånd. */
    private fun controlsRow(c: Canvas, mx: Float, y: Float, gap: Float, m: MediaInfo, al: Float, small: Float = dp(22f), big: Float = dp(28f)) {
        circleBtn(c, btnPrev, mx - gap, y, small, fadeC(0x24FFFFFF, al))
        circleBtn(c, btnNext, mx + gap, y, small, fadeC(0x24FFFFFF, al))
        circleBtn(c, btnPlay, mx, y, big, fadeC(Color.WHITE, al))
        skipGlyph(c, mx - gap, y, small * 0.4f, false, fadeC(Color.WHITE, al))
        skipGlyph(c, mx + gap, y, small * 0.4f, true, fadeC(Color.WHITE, al))
        playGlyph(c, mx, y, big * 0.42f, m.playing, fadeC(0xFF0B0D12.toInt(), al))
    }

    private fun centerText(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, face: Typeface, maxW: Float, al: Float) {
        tp.textSize = sp(size); tp.typeface = face
        val t = TextUtils.ellipsize(s, tp, maxW, TextUtils.TruncateAt.END).toString()
        text(c, t, x - textW(t, size, face) / 2, y, size, color, face, maxW + dp(4f), al)
    }

    /** Halo öppen: en rund urtavla med förloppsringen runt kanten. */
    private fun discMedia(c: Canvas, r: RectF, m: MediaInfo, al: Float) {
        val mx = r.centerX()
        fill.style = Paint.Style.STROKE; fill.strokeCap = Paint.Cap.ROUND; fill.strokeWidth = dp(5f)
        r2.set(r); r2.inset(dp(9f), dp(9f))
        fill.color = fadeC(0x26FFFFFF, al); c.drawOval(r2, fill)
        fill.color = fadeC(m.accent, al)
        val f = if (m.durationMs > 0) m.position().toFloat() / m.durationMs else 0f
        c.drawArc(r2, -90f, 360f * f.coerceIn(0.01f, 1f), false, fill)
        fill.style = Paint.Style.FILL
        val ad = dp(92f)
        art(c, m.art, RectF(mx - ad / 2, r.top + dp(30f), mx + ad / 2, r.top + dp(30f) + ad), ad / 2, m.accent, al)
        centerText(c, m.title, mx, r.top + dp(146f), 16f, Color.WHITE, bold, dp(180f), al)
        centerText(c, m.artist, mx, r.top + dp(166f), 12f, 0xB3FFFFFF.toInt(), regular, dp(160f), al)
        controlsRow(c, mx, r.top + dp(206f), dp(60f), m, al, dp(20f), dp(26f))
    }

    /** Pärlband öppen: pärlan sträcks ut till en hög kapsel. */
    private fun capsuleMedia(c: Canvas, r: RectF, m: MediaInfo, al: Float) {
        val mx = r.centerX()
        val ad = dp(120f)
        art(c, m.art, RectF(mx - ad / 2, r.top + dp(22f), mx + ad / 2, r.top + dp(22f) + ad), ad / 2, m.accent, al)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(3f); fill.strokeCap = Paint.Cap.ROUND
        r2.set(mx - ad / 2 - dp(6f), r.top + dp(16f), mx + ad / 2 + dp(6f), r.top + dp(28f) + ad)
        fill.color = fadeC(0x26FFFFFF, al); c.drawOval(r2, fill)
        fill.color = fadeC(m.accent, al)
        val f = if (m.durationMs > 0) m.position().toFloat() / m.durationMs else 0f
        c.drawArc(r2, -90f, 360f * f.coerceIn(0.01f, 1f), false, fill)
        fill.style = Paint.Style.FILL
        centerText(c, m.title, mx, r.top + dp(178f), 16f, Color.WHITE, bold, r.width() - dp(36f), al)
        centerText(c, m.artist, mx, r.top + dp(198f), 12f, 0xB3FFFFFF.toInt(), regular, r.width() - dp(44f), al)
        centerText(c, Fmt.dur(m.position()), mx, r.top + dp(222f), 11f, 0x99FFFFFF.toInt(), regular, dp(80f), al)
        controlsRow(c, mx, r.top + dp(262f), dp(58f), m, al, dp(20f), dp(26f))
    }

    /** Tumboll öppen: bollen visar omslaget, kontrollerna är egna droppar. */
    private fun bloomMedia(c: Canvas, ball: RectF, pill: RectF, m: MediaInfo, al: Float) {
        r2.set(ball); r2.inset(dp(6f), dp(6f))
        art(c, m.art, RectF(r2), r2.width() / 2, m.accent, al)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(3.5f); fill.strokeCap = Paint.Cap.ROUND
        r2.set(ball); r2.inset(dp(2f), dp(2f))
        fill.color = fadeC(m.accent, al)
        val f = if (m.durationMs > 0) m.position().toFloat() / m.durationMs else 0f
        c.drawArc(r2, -90f, 360f * f.coerceIn(0.01f, 1f), false, fill)
        fill.style = Paint.Style.FILL
        e1.rect(btnNext); e2.rect(btnPlay); e3.rect(btnPrev)
        if (btnPlay.width() > dp(20f)) {
            fill.color = fadeC(Color.WHITE, al * 0.95f)
            r2.set(btnPlay); r2.inset(dp(5f), dp(5f)); c.drawOval(r2, fill)
            playGlyph(c, btnPlay.centerX(), btnPlay.centerY(), btnPlay.width() * 0.17f, m.playing, fadeC(0xFF0B0D12.toInt(), al))
            skipGlyph(c, btnNext.centerX(), btnNext.centerY(), btnNext.width() * 0.17f, true, fadeC(Color.WHITE, al))
            skipGlyph(c, btnPrev.centerX(), btnPrev.centerY(), btnPrev.width() * 0.17f, false, fadeC(Color.WHITE, al))
        }
        if (pill.width() > dp(60f)) {
            text(c, m.title, pill.left + dp(20f), pill.top + sp(22f), 14f, Color.WHITE, bold, pill.width() - dp(40f), al)
            text(c, m.artist, pill.left + dp(20f), pill.top + sp(39f), 11f, 0xB3FFFFFF.toInt(), regular, pill.width() - dp(40f), al)
        }
    }

    /** Kantflöde öppen: en hög sidopanel med lodräta kontroller och en lodrät vätskemätare. */
    private fun sheetMedia(c: Canvas, r: RectF, m: MediaInfo, al: Float) {
        val left = r.left; val vis = r.width()
        val mx = left + vis / 2 + if (leftSide()) -dp(4f) else dp(4f)
        val ad = dp(100f)
        art(c, m.art, RectF(mx - ad / 2, r.top + dp(24f), mx + ad / 2, r.top + dp(24f) + ad), dp(30f), m.accent, al)
        centerText(c, m.title, mx, r.top + dp(152f), 14f, Color.WHITE, bold, vis - dp(40f), al)
        centerText(c, m.artist, mx, r.top + dp(170f), 11f, 0xB3FFFFFF.toInt(), regular, vis - dp(44f), al)
        val bx = if (leftSide()) r.right - dp(20f) else left + dp(14f); val t0 = r.top + dp(36f); val t1 = r.bottom - dp(36f)
        r2.set(bx, t0, bx + dp(6f), t1)
        fill.color = fadeC(0x26FFFFFF, al); c.drawRoundRect(r2, dp(3f), dp(3f), fill)
        val f = if (m.durationMs > 0) m.position().toFloat() / m.durationMs else 0f
        r2.top = t1 - (t1 - t0) * f.coerceIn(0f, 1f)
        fill.color = fadeC(m.accent, al); c.drawRoundRect(r2, dp(3f), dp(3f), fill)
        circleBtn(c, btnPrev, mx, r.top + dp(222f), dp(24f), fadeC(0x24FFFFFF, al))
        circleBtn(c, btnPlay, mx, r.top + dp(286f), dp(32f), fadeC(Color.WHITE, al))
        circleBtn(c, btnNext, mx, r.top + dp(350f), dp(24f), fadeC(0x24FFFFFF, al))
        skipGlyph(c, mx, r.top + dp(222f), dp(9f), false, fadeC(Color.WHITE, al))
        playGlyph(c, mx, r.top + dp(286f), dp(13f), m.playing, fadeC(0xFF0B0D12.toInt(), al))
        skipGlyph(c, mx, r.top + dp(350f), dp(9f), true, fadeC(Color.WHITE, al))
    }

    /** Tidvatten öppen: bred bas där vätskan fyller hela kortet. */
    private fun tideMedia(c: Canvas, r: RectF, m: MediaInfo, al: Float) {
        tideFill(c, r, m, null, al)
        val ad = dp(76f)
        val ar = RectF(r.left + dp(18f), r.centerY() - ad / 2, r.left + dp(18f) + ad, r.centerY() + ad / 2)
        art(c, m.art, ar, dp(24f), m.accent, al)
        val cx0 = r.right - dp(110f)
        controlsRow(c, cx0, r.centerY(), dp(56f), m, al, dp(20f), dp(26f))
        val tx = ar.right + dp(14f)
        val tw = (cx0 - dp(82f)) - tx
        text(c, m.title, tx, r.centerY() - sp(6f), 16f, Color.WHITE, bold, tw, al)
        text(c, m.artist, tx, r.centerY() + sp(12f), 12f, 0xB3FFFFFF.toInt(), regular, tw, al)
        text(c, Fmt.dur(m.position()) + " / " + Fmt.dur(m.durationMs), tx, r.centerY() + sp(30f), 11f, 0x99FFFFFF.toInt(), regular, tw, al)
    }

    /** Pärlband: omslag/ikon i en pärla med en förloppsring runt. */
    private fun pearl(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        if (r.width() < dp(10f)) return
        val acc = m?.accent ?: l?.accent ?: Tint.DEFAULT_ACCENT
        r2.set(r); r2.inset(dp(5f), dp(5f))
        if (m != null) art(c, m.art, RectF(r2), r2.width() / 2, acc, al)
        else {
            fill.color = fadeC(acc, al * 0.22f); c.drawOval(r2, fill)
            clockGlyph(c, r2.centerX(), r2.centerY(), r2.width() * 0.6f, fadeC(acc, al))
        }
        fill.style = Paint.Style.STROKE; fill.strokeCap = Paint.Cap.ROUND; fill.strokeWidth = dp(2.4f)
        r2.set(r); r2.inset(dp(2f), dp(2f))
        fill.color = fadeC(0x33FFFFFF, al); c.drawOval(r2, fill)
        fill.color = fadeC(acc, al)
        c.drawArc(r2, -90f, 360f * progressOf(m, l).coerceIn(0.02f, 1f), false, fill)
        fill.style = Paint.Style.FILL
    }

    /** Tidvatten: vätskan fyller baren från vänster med en vågig kant. */
    private fun tideFill(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        val acc = m?.accent ?: l?.accent ?: Tint.DEFAULT_ACCENT
        val f = progressOf(m, l).coerceIn(0.04f, 1f)
        val t = SystemClock.uptimeMillis() / 1000f
        c.save()
        path.reset(); path.addRoundRect(r, r.height() / 2, r.height() / 2, Path.Direction.CW); c.clipPath(path)
        val edge = r.left + r.width() * f
        path.reset(); path.moveTo(r.left, r.top)
        var y = r.top
        while (y <= r.bottom + 1f) {
            path.lineTo(edge + sin((y - r.top) / r.height() * 6.28f + t * 3.5f) * dp(4f), y)
            y += dp(3f)
        }
        path.lineTo(r.left, r.bottom); path.close()
        fill.color = fadeC(acc, al * 0.35f)
        c.drawPath(path, fill)
        c.restore()
    }

    private fun cardPeek(c: Canvas, r: RectF, p: PeekInfo, al: Float) {
        val pd = dp(16f)
        val ic = dp(44f)
        val icx = r.left + pd + ic / 2
        val icy = if (p.call) r.top + pd + ic / 2 else r.centerY()
        fill.color = fadeC(p.accent, al * 0.22f)
        c.drawCircle(icx, icy, ic / 2, fill)
        p.drawable?.let { dr ->
            val inset = if (p.tint) ic * 0.24f else 0f
            dr.setBounds((icx - ic / 2 + inset).toInt(), (icy - ic / 2 + inset).toInt(), (icx + ic / 2 - inset).toInt(), (icy + ic / 2 - inset).toInt())
            if (p.tint) dr.setTint(p.accent) else dr.setTintList(null)
            dr.alpha = (255 * al).toInt()
            if (!p.tint) {
                c.save(); path.reset(); path.addCircle(icx, icy, ic / 2, Path.Direction.CW); c.clipPath(path)
                dr.draw(c); c.restore()
            } else dr.draw(c)
        }
        val tx = icx + ic / 2 + dp(12f)
        val tw = r.right - pd - tx
        val ty = icy - ic / 2
        text(c, p.label, tx, ty + sp(11f), 11f, 0xB3FFFFFF.toInt(), bold, tw, al)
        text(c, p.title, tx, ty + sp(29f), if (p.call) 19f else 15f, Color.WHITE, bold, tw, al)
        if (p.text.isNotEmpty()) text(c, p.text, tx, ty + sp(47f), 13f, 0xCCFFFFFF.toInt(), regular, tw, al)
        if (p.call) {
            val by = r.bottom - pd - dp(24f)
            val bw = (r.width() - 3 * pd) / 2
            btnDecline.set(r.left + pd, by - dp(24f), r.left + pd + bw, by + dp(24f))
            btnAnswer.set(btnDecline.right + pd, by - dp(24f), r.right - pd, by + dp(24f))
            fill.color = fadeC(0xFFEF4444.toInt(), al); c.drawRoundRect(btnDecline, dp(24f), dp(24f), fill)
            fill.color = fadeC(0xFF22C55E.toInt(), al); c.drawRoundRect(btnAnswer, dp(24f), dp(24f), fill)
            text(c, "Avvisa", btnDecline.centerX() - textW("Avvisa", 15f, bold) / 2, by + sp(5f), 15f, Color.WHITE, bold, bw, al)
            text(c, "Svara", btnAnswer.centerX() - textW("Svara", 15f, bold) / 2, by + sp(5f), 15f, Color.WHITE, bold, bw, al)
        } else {
            btnAnswer.setEmpty(); btnDecline.setEmpty()
        }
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
            path.lineTo(x, surf + sin((x - r.left) / r.width() * 6.28f * 1.2f + t * 4f) * (dp(2.6f) + slosh))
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
        liveGlyph(c, l, r.centerX(), r.centerY(), r.height() * 0.5f, fadeC(l.accent, al))
    }

    /** Kantflöde: ikon i den synliga halvan av bulan. */
    /** Bläck: innehållet i ön, uppdelat runt kamerahålet. */
    private fun bandChip(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, right: LiveInfo?, al: Float) {
        if (r.width() < dp(40f)) return
        val leftEnd = cx - hr - dp(7f)
        val base = r.centerY() + sp(4f)
        val s = r.height() - dp(6f)
        val icx = r.left + dp(3f) + s / 2
        val fz = 11.5f * fsF
        if (m != null) {
            val cfg = Hub.cfg
            var tx = r.left + dp(8f)
            if (cfg.showArt) { art(c, m.art, RectF(icx - s / 2, r.centerY() - s / 2, icx + s / 2, r.centerY() + s / 2), s / 2, m.accent, al); tx = icx + s / 2 + dp(6f) }
            if (cfg.showTitle) text(c, m.title, tx, base, fz, Color.WHITE, bold, leftEnd - tx, al)
        } else if (l != null) {
            fill.color = fadeC(l.accent, al * 0.25f); c.drawCircle(icx, r.centerY(), s / 2, fill)
            liveGlyph(c, l, icx, r.centerY(), s * 0.7f, fadeC(l.accent, al))
            text(c, l.title, icx + s / 2 + dp(6f), base, 11.5f, Color.WHITE, bold, leftEnd - (icx + s / 2 + dp(6f)), al)
        }
        val rs = cx + hr + dp(7f); val re = r.right - dp(9f) - badgeRoom()
        val rl = right ?: (if (m == null) l else null)
        val tt = rl?.timeText()
        when {
            right != null -> {
                liveGlyph(c, right, rs + dp(7f), r.centerY(), dp(13f), fadeC(right.accent, al))
                text(c, tt ?: right.title, re, base, 11.5f, right.accent, bold, re - rs - dp(18f), al, alignRight = true)
            }
            m != null && Hub.cfg.showTime && m.durationMs > 0 && !m.playing ->
                text(c, Fmt.dur(m.position()), re, base, 11.5f * fsF, m.accent, bold, re - rs, al, alignRight = true)
            m != null -> bars(c, re, r.centerY(), m.accent, m.playing, al)
            tt != null && rl != null -> text(c, tt, re, base, 11.5f, rl.accent, bold, re - rs, al, alignRight = true)
        }
    }

    private val timeFmt by lazy { android.text.format.DateFormat.getTimeFormat(context) }
    private fun clockStr(): String = timeFmt.format(java.util.Date())

    private fun clockText(c: Canvas, r: RectF, al: Float) {
        if (r.width() < dp(30f)) return
        text(c, clockStr(), r.left + dp(10f), r.centerY() + sp(4f), 12f * fsF, Color.WHITE, bold, r.width() - dp(14f), al)
    }

    private val fsF get() = Hub.cfg.fs / 11f

    /** Klockan: tiden står kvar, aktiviteten växer ut till höger om den. */
    private fun clockChip(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, right: LiveInfo?, al: Float) {
        if (r.width() < dp(40f)) return
        val base = r.centerY() + sp(4f)
        val ct = clockStr()
        text(c, ct, r.left + dp(10f), base, 12f * fsF, Color.WHITE, bold, dp(60f), al)
        var x = r.left + dp(10f) + textW(ct, 12f * fsF, bold) + dp(7f)
        fill.color = fadeC(0x66FFFFFF, al); c.drawCircle(x, r.centerY(), dp(2f), fill)
        x += dp(7f)
        val s = r.height() - dp(10f)
        val cfg = Hub.cfg
        if (m != null) {
            if (cfg.showArt) { art(c, m.art, RectF(x, r.centerY() - s / 2, x + s, r.centerY() + s / 2), s / 2, m.accent, al); x += s + dp(5f) }
            val left = m.durationMs - m.position()
            val rem = if (m.durationMs > 0 && left >= 1000) "-" + Fmt.dur(left) else Fmt.dur(m.position())
            if (cfg.showTime && rem.isNotEmpty()) { text(c, rem, x, base, 11.5f * fsF, m.accent, bold, dp(60f), al); x += textW(rem, 11.5f * fsF, bold) + dp(6f) }
        } else if (l != null) {
            liveGlyph(c, l, x + s / 2, r.centerY(), s * 0.8f, fadeC(l.accent, al)); x += s + dp(5f)
            text(c, l.timeText() ?: l.title, x, base, 11.5f * fsF, l.accent, bold, r.right - x - dp(8f), al)
        }
        if (right != null) {
            val tt = right.timeText() ?: right.title
            text(c, tt, r.right - dp(10f) - badgeRoom(), base, 11.5f * fsF, right.accent, bold, dp(56f), al, alignRight = true)
        }
    }

    /** Hörnet: omslaget i hörnet med en förloppsring. */
    private fun cornerIcon(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        if (r.width() < dp(20f)) return
        val R = r.width() / 2
        val left = leftSide()
        val icx = if (left) r.centerX() + R * 0.42f else r.centerX() - R * 0.42f
        val icy = r.centerY() - R * 0.42f
        val s = R * 0.66f
        val acc = m?.accent ?: l?.accent ?: Tint.DEFAULT_ACCENT
        if (m != null) art(c, m.art, RectF(icx - s / 2, icy - s / 2, icx + s / 2, icy + s / 2), s / 2, acc, al)
        else { fill.color = fadeC(acc, al * 0.22f); c.drawCircle(icx, icy, s / 2, fill); clockGlyph(c, icx, icy, s * 0.7f, fadeC(acc, al)) }
        fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(2.4f); fill.strokeCap = Paint.Cap.ROUND
        r2.set(icx - s / 2 - dp(4f), icy - s / 2 - dp(4f), icx + s / 2 + dp(4f), icy + s / 2 + dp(4f))
        fill.color = fadeC(0x33FFFFFF, al); c.drawOval(r2, fill)
        fill.color = fadeC(acc, al); c.drawArc(r2, -90f, 360f * progressOf(m, l).coerceIn(0.02f, 1f), false, fill)
        fill.style = Paint.Style.FILL
    }

    /** Ljuslisten: hårfin lysande list i skärmens överkant. */
    private fun barLine(c: Canvas, m: MediaInfo?, l: LiveInfo?, al: Float) {
        val W = screenW.toFloat()
        val h = dp(2.6f) * sc
        val acc = m?.accent ?: l?.accent ?: Tint.DEFAULT_ACCENT
        val f = (if (m != null) progressOf(m, null) else progressOf(null, l)).coerceIn(0.02f, 1f)
        r2.set(0f, 0f, W, h)
        fill.color = fadeC(0x33FFFFFF, al); c.drawRect(r2, fill)
        r2.right = W * f
        fill.color = fadeC(acc, al)
        fill.setShadowLayer(dp(5f), 0f, 0f, fadeC(acc, al))
        c.drawRect(r2, fill)
        fill.clearShadowLayer()
        if (m != null && l != null) {
            val f2 = progressOf(null, l).coerceIn(0.02f, 1f)
            r2.set(W * (1 - f2), 0f, W, h * 0.7f)
            fill.color = fadeC(l.accent, al * 0.8f); c.drawRect(r2, fill)
        }
    }

    /** Tidvatten: tunn vätskelinje ovanför navigeringen. */
    private fun tideLine(c: Canvas, m: MediaInfo?, l: LiveInfo?, al: Float) {
        val W = screenW.toFloat(); val y = lineY
        val segs = if (m != null && l != null) listOf(Triple(W * 0.3f, W * 0.49f, 0), Triple(W * 0.51f, W * 0.7f, 1))
        else listOf(Triple(W * 0.3f, W * 0.7f, if (m != null) 0 else 1))
        val h = dp(4.5f) * sc
        for ((x0, x1, which) in segs) {
            val acc = if (which == 0) m?.accent ?: Tint.DEFAULT_ACCENT else l?.accent ?: Tint.DEFAULT_ACCENT
            val f = if (which == 0) progressOf(m, null) else progressOf(null, l)
            r2.set(x0, y - h / 2, x1, y + h / 2)
            fill.color = fadeC(0x4DFFFFFF, al); c.drawRoundRect(r2, h / 2, h / 2, fill)
            r2.right = x0 + (x1 - x0) * f.coerceIn(0.03f, 1f)
            fill.color = fadeC(acc, al)
            fill.setShadowLayer(dp(6f), 0f, 0f, fadeC(acc, al * 0.8f))
            c.drawRoundRect(r2, h / 2, h / 2, fill)
            fill.clearShadowLayer()
        }
    }

    private fun edgeIcon(c: Canvas, r: RectF, m: MediaInfo?, l: LiveInfo?, al: Float) {
        val s = r.height() * 0.46f
        val icx = if (leftSide()) r.right - r.height() * 0.27f else r.left + r.height() * 0.27f; val icy = r.centerY()
        if (m != null) {
            art(c, m.art, RectF(icx - s / 2, icy - s / 2, icx + s / 2, icy + s / 2), s / 2, m.accent, al)
        } else if (l != null) {
            fill.color = fadeC(l.accent, al * 0.25f)
            c.drawCircle(icx, icy, s / 2, fill)
            liveGlyph(c, l, icx, icy, s * 0.75f, fadeC(l.accent, al))
        }
    }

    private fun fadeC(color: Int, al: Float): Int {
        var r = Color.red(color); var g = Color.green(color); var b = Color.blue(color)
        if (lightUi && neutral && max(r, max(g, b)) - min(r, min(g, b)) < 24) { r = 255 - r; g = 255 - g; b = 255 - b }
        return Color.argb((Color.alpha(color) * al).toInt(), r, g, b)
    }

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

    private val icCache = HashMap<Int, android.graphics.drawable.Drawable>()

    /** Ritar en riktig vektorikon, tonad. */
    private fun icon(c: Canvas, res: Int, x: Float, y: Float, size: Float, color: Int) {
        val dr = icCache.getOrPut(res) { context.getDrawable(res)!!.mutate() }
        dr.setTint(color)
        dr.setBounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt())
        dr.draw(c)
    }

    private fun noteGlyph(c: Canvas, x: Float, y: Float, s: Float, color: Int) = icon(c, R.drawable.ic_music, x, y, s * 1.7f, color)

    private fun clockGlyph(c: Canvas, x: Float, y: Float, s: Float, color: Int) = icon(c, R.drawable.ic_timer, x, y, s * 1.15f, color)

    private val appIcons = HashMap<String, android.graphics.drawable.Drawable?>()

    /** Appens egen ikon för en pågående aktivitet (t.ex. Klockans timerikon), annars timerikon. */
    private fun liveGlyph(c: Canvas, l: LiveInfo, x: Float, y: Float, s: Float, color: Int) {
        val dr = appIcons.getOrPut(l.key) { try { l.icon?.loadDrawable(context)?.mutate() } catch (e: Exception) { null } }
        if (dr == null) { clockGlyph(c, x, y, s, color); return }
        val size = s * 1.05f
        dr.setTint(color)
        dr.setBounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt())
        dr.draw(c)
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
        liveGlyph(c, l, icx, r.centerY(), s * 0.8f, fadeC(l.accent, al))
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

    private fun skipGlyph(c: Canvas, x: Float, y: Float, s: Float, forward: Boolean, color: Int) =
        icon(c, if (forward) R.drawable.ic_next else R.drawable.ic_prev, x, y, s * 2.6f, color)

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

    // ---------- dappris kort ----------

    private val callSpring = Spring(0f, 300f, 0.5f)
    private var ballGrab = false
    private val btnBall = RectF()
    private val pearlRects = mutableListOf<RectF>()
    private val actRects = mutableListOf<RectF>()
    private val dropRects = mutableListOf<RectF>()

    private fun rel(t: Long): String {
        val d = (System.currentTimeMillis() - t) / 60000
        return when { d < 1 -> "nu"; d < 60 -> "$d min"; else -> android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(t)) }
    }

    /** Text på flera rader med ellips. Returnerar höjden. */
    private fun para(c: Canvas, s: String, x: Float, y: Float, w: Float, size: Float, color: Int, lines: Int, al: Float): Float {
        if (s.isEmpty() || w < dp(20f)) return 0f
        tp.textSize = sp(size); tp.typeface = regular; tp.color = fadeC(color, al); tp.textAlign = Paint.Align.LEFT
        val lay = android.text.StaticLayout.Builder.obtain(s, 0, s.length, tp, w.toInt())
            .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0f, 1.08f).build()
        c.save(); c.translate(x, y); lay.draw(c); c.restore()
        return lay.height.toFloat()
    }

    private fun avatarIn(c: Canvas, p: PeekInfo, cxx: Float, cyy: Float, rad: Float, al: Float) {
        val dr = p.drawable
        if (dr == null) {
            fill.color = fadeC(p.accent, al); c.drawCircle(cxx, cyy, rad, fill)
            val ch = p.title.take(1).uppercase()
            text(c, ch, cxx - textW(ch, 16f, bold) / 2, cyy + sp(6f), 16f, 0xFF111111.toInt(), bold, rad * 2, al)
            return
        }
        c.save()
        path.reset(); path.addCircle(cxx, cyy, rad, Path.Direction.CW); c.clipPath(path)
        fill.color = fadeC(p.accent, al * 0.25f); c.drawCircle(cxx, cyy, rad, fill)
        val inset = if (p.tint) rad * 0.45f else 0f
        dr.setBounds((cxx - rad + inset).toInt(), (cyy - rad + inset).toInt(), (cxx + rad - inset).toInt(), (cyy + rad - inset).toInt())
        if (p.tint) dr.setTint(p.accent) else dr.setTintList(null)
        dr.alpha = (255 * al).toInt()
        dr.draw(c)
        c.restore()
    }

    /** Meniskkortet: appnamnet löper lodrätt i appens färg, texten får hela bredden. */
    private fun cardMeniscus(c: Canvas, r: RectF, p: PeekInfo, al: Float) {
        val sw = dp(28f)
        c.save()
        c.translate(r.left + sw / 2 + dp(2f), r.centerY())
        c.rotate(-90f)
        val lab = p.app.uppercase()
        tp.letterSpacing = 0.14f
        text(c, lab, -min(textW(lab, 9.5f, bold), r.height() - dp(24f)) / 2, sp(3.5f), 9.5f, p.accent, bold, r.height() - dp(24f), al)
        tp.letterSpacing = 0f
        c.restore()
        fill.color = fadeC(0x14FFFFFF, al)
        c.drawRect(r.left + sw + dp(2f), r.top + dp(16f), r.left + sw + dp(3f), r.bottom - dp(16f), fill)
        val tx = r.left + sw + dp(14f)
        val tw = r.right - dp(18f) - tx
        val tm = rel(p.time)
        val exp = peekExpanded || peekSpring.value > 0.01f
        val top = if (exp) r.top + dp(14f) else r.centerY() - sp(19f)
        text(c, tm, r.right - dp(18f), top + sp(13f), 11f, 0x88FFFFFF.toInt(), regular, dp(60f), al, alignRight = true)
        text(c, p.title, tx, top + sp(14f), 15.5f, Color.WHITE, bold, tw - textW(tm, 11f, regular) - dp(10f), al)
        if (exp) peekFull(c, r, p, tx, top + sp(20f), al)
        else text(c, p.text, tx, top + sp(34f), 13.5f, 0xD0FFFFFF.toInt(), regular, tw, al)
    }

    /** Droppkortet: avsändarbubblan har flutit ihop med kortet, åtgärderna hänger under. */
    private fun cardDrop(c: Canvas, r: RectF, p: PeekInfo, al: Float) {
        val av = e1.rect(RectF())
        if (av.width() > dp(10f)) avatarIn(c, p, av.centerX(), av.centerY(), av.width() / 2 - dp(4f), al)
        val tx = max(av.right + dp(10f), r.left + dp(18f))
        val tw = r.right - dp(18f) - tx
        val exp = peekExpanded || peekSpring.value > 0.01f
        val top = if (exp) r.top + dp(12f) else r.centerY() - sp(26f)
        text(c, "${p.app} · ${rel(p.time)}", tx, top + sp(11f), 11f, 0x88FFFFFF.toInt(), regular, tw, al)
        text(c, p.title, tx, top + sp(29f), 15.5f, Color.WHITE, bold, tw, al)
        if (exp) peekFull(c, r, p, tx, top + sp(35f), al)
        else text(c, p.text, tx, top + sp(47f), 13.5f, 0xD0FFFFFF.toInt(), regular, tw, al)
        dropRects.clear()
        dropActs().forEachIndexed { i, act ->
            val rr = extras[i + 1].rect(RectF())
            if (rr.width() < dp(16f)) return@forEachIndexed
            dropRects += RectF(rr)
            icon(c, if (act.input) R.drawable.ic_reply else R.drawable.ic_check, rr.centerX(), rr.centerY(), rr.width() * 0.46f, fadeC(Color.WHITE, al))
            val lab = act.title
            tp.textSize = sp(10f)
            val lw = min(textW(lab, 10f, bold), dp(84f))
            text(c, lab, rr.centerX() - lw / 2, rr.bottom + sp(13f), 10f, 0xCCFFFFFF.toInt(), bold, dp(84f), al)
        }
    }

    /** Kasta bollen: kasta bilden åt höger för att svara, vänster för att avvisa. */
    private fun cardCall(c: Canvas, r: RectF, p: PeekInfo, al: Float) {
        val maxDx = r.width() / 2 - dp(44f)
        val t = SystemClock.uptimeMillis() / 1000f
        val v = callSpring.value + if (!ballGrab && abs(callSpring.value) < 1f) sin(t * 2.2f) * dp(7f) else 0f
        val k = (v / maxDx).coerceIn(-1f, 1f)
        c.save()
        path.reset(); path.addRoundRect(r, r.height() / 2, r.height() / 2, Path.Direction.CW); c.clipPath(path)
        val red = Color.argb((255 * al * (0.22f + 0.5f * max(0f, -k))).toInt(), 239, 68, 68)
        val green = Color.argb((255 * al * (0.22f + 0.5f * max(0f, k))).toInt(), 34, 197, 94)
        fill.shader = android.graphics.LinearGradient(r.left, 0f, r.right, 0f,
            intArrayOf(red, Color.TRANSPARENT, Color.TRANSPARENT, green), floatArrayOf(0f, 0.38f, 0.62f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r, fill); fill.shader = null
        c.restore()
        centerText(c, p.title, r.centerX(), r.top + dp(16f) + sp(14f), 16f, Color.WHITE, bold, r.width() - dp(60f), al)
        centerText(c, p.text.ifEmpty { "Ringer" }, r.centerX(), r.top + dp(16f) + sp(31f), 11.5f, 0x99FFFFFF.toInt(), regular, r.width() - dp(80f), al)
        icon(c, R.drawable.ic_call_end, r.left + dp(34f), r.bottom - dp(30f), dp(22f), fadeC(0xFFFCA5A5.toInt(), al))
        text(c, "AVVISA", r.left + dp(52f), r.bottom - dp(26f), 11f, 0xFFFCA5A5.toInt(), bold, dp(70f), al)
        icon(c, R.drawable.ic_call, r.right - dp(34f), r.bottom - dp(30f), dp(20f), fadeC(0xFF86EFAC.toInt(), al))
        text(c, "SVARA", r.right - dp(52f), r.bottom - dp(26f), 11f, 0xFF86EFAC.toInt(), bold, dp(70f), al, alignRight = true)
        val bx = r.centerX() + v.coerceIn(-maxDx, maxDx); val by = r.bottom - dp(30f)
        val br = dp(21f)
        fill.color = fadeC(0x4DFFFFFF, al); c.drawCircle(bx, by, br + dp(3f), fill)
        avatarIn(c, p, bx, by, br, al)
        btnBall.set(bx - br, by - br, bx + br, by + br)
        btnDecline.set(r.left, r.bottom - dp(44f), r.left + dp(110f), r.bottom)
        btnAnswer.set(r.right - dp(110f), r.bottom - dp(44f), r.right, r.bottom)
    }

    /** Kasta bollen i helskärm: droppen har runnit ut över hela skärmen. */
    private fun cardCallFull(c: Canvas, r: RectF, p: PeekInfo, al: Float) {
        val W = screenW.toFloat(); val H = screenH.toFloat()
        val maxDx = callMax()
        val t = SystemClock.uptimeMillis() / 1000f
        val v = callSpring.value + if (!ballGrab && abs(callSpring.value) < 1f) sin(t * 2.2f) * dp(10f) else 0f
        val k = (v / maxDx).coerceIn(-1f, 1f)
        // färgen sprider sig från den sida bollen dras mot
        val red = Color.argb((255 * al * (0.10f + 0.45f * max(0f, -k))).toInt(), 239, 68, 68)
        val green = Color.argb((255 * al * (0.10f + 0.45f * max(0f, k))).toInt(), 34, 197, 94)
        fill.shader = android.graphics.LinearGradient(0f, 0f, W, 0f,
            intArrayOf(red, Color.TRANSPARENT, Color.TRANSPARENT, green), floatArrayOf(0f, 0.4f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r, fill); fill.shader = null
        val top = sbH + dp(60f)
        centerText(c, "INKOMMANDE SAMTAL", W / 2, top, 12f, 0x88FFFFFF.toInt(), bold, W - dp(60f), al)
        centerText(c, p.title, W / 2, top + dp(48f), 34f, Color.WHITE, bold, W - dp(48f), al)
        centerText(c, p.text.ifEmpty { "Ringer" }, W / 2, top + dp(76f), 15f, 0xAAFFFFFF.toInt(), regular, W - dp(60f), al)
        // stor bild som andas
        val pr = dp(78f) * (1f + 0.025f * sin(t * 2f))
        val pcy = H * 0.42f
        fill.color = fadeC(0x14FFFFFF, al); c.drawCircle(W / 2, pcy, pr + dp(18f) + dp(6f) * sin(t * 2f), fill)
        avatarIn(c, p, W / 2, pcy, pr, al)
        // spår för bollen
        val ty = H - navH - dp(120f)
        val track = RectF(dp(24f), ty - dp(42f), W - dp(24f), ty + dp(42f))
        fill.color = fadeC(0x14FFFFFF, al); c.drawRoundRect(track, dp(42f), dp(42f), fill)
        icon(c, R.drawable.ic_call_end, track.left + dp(42f), ty, dp(28f), fadeC(0xFFFCA5A5.toInt(), al))
        icon(c, R.drawable.ic_call, track.right - dp(42f), ty, dp(26f), fadeC(0xFF86EFAC.toInt(), al))
        centerText(c, "Avvisa", track.left + dp(42f), ty + dp(62f), 13f, 0xFFFCA5A5.toInt(), bold, dp(90f), al)
        centerText(c, "Svara", track.right - dp(42f), ty + dp(62f), 13f, 0xFF86EFAC.toInt(), bold, dp(90f), al)
        centerText(c, "Kasta bilden åt ett håll", W / 2, ty + dp(62f), 12f, 0x77FFFFFF.toInt(), regular, W / 2, al)
        val bx = W / 2 + v.coerceIn(-maxDx, maxDx)
        val br = dp(34f)
        fill.color = fadeC(0x40FFFFFF, al); c.drawCircle(bx, ty, br + dp(4f), fill)
        avatarIn(c, p, bx, ty, br, al)
        btnBall.set(bx - br, ty - br, bx + br, ty + br)
        btnDecline.set(track.left, track.top, track.left + dp(84f), track.bottom)
        btnAnswer.set(track.right - dp(84f), track.top, track.right, track.bottom)
    }

    /** Pärlbandet: varje avsändare är en pärla på samma tråd. */
    private fun cardGroup(c: Canvas, r: RectF, al: Float) {
        val list = Hub.peeks
        val n = list.size
        val y = r.top + dp(28f)
        val x0 = r.left + dp(40f); val x1 = r.right - dp(40f)
        fill.color = fadeC(0x33FFFFFF, al)
        c.drawRect(x0, y - dp(1.2f), x1, y + dp(1.2f), fill)
        pearlRects.clear()
        val step = if (n > 1) (x1 - x0) / (n - 1) else 0f
        list.forEachIndexed { i, p ->
            val sel = i == Hub.peekSel
            val rad = if (sel) dp(19f) else dp(12f)
            val px = x0 + step * i
            fill.color = fadeC(0xFF1C1C1E.toInt(), al); c.drawCircle(px, y, rad + dp(3f), fill)
            avatarIn(c, p, px, y, rad, al)
            if (sel) {
                fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(2f); fill.color = fadeC(Color.WHITE, al)
                c.drawCircle(px, y, rad + dp(3f), fill); fill.style = Paint.Style.FILL
            }
            pearlRects += RectF(px - dp(22f), y - dp(24f), px + dp(22f), y + dp(24f))
        }
        val p = list.getOrNull(Hub.peekSel) ?: return
        val tx = r.left + dp(20f); val tw = r.width() - dp(40f)
        val top = y + dp(26f)
        text(c, "${p.app} · ${rel(p.time)}", tx, top + sp(10f), 11f, 0x88FFFFFF.toInt(), regular, tw, al)
        text(c, "${Hub.peekSel + 1}/$n", r.right - dp(20f), top + sp(10f), 11f, 0x88FFFFFF.toInt(), bold, dp(50f), al, alignRight = true)
        text(c, p.title, tx, top + sp(27f), 15f, Color.WHITE, bold, tw, al)
        if (peekExpanded || peekSpring.value > 0.01f) peekFull(c, r, p, tx, top + sp(33f), al)
        else text(c, p.text, tx, top + sp(45f), 13.5f, 0xD0FFFFFF.toInt(), regular, tw, al)
    }

    /** Timglaset: hela kortet töms (eller fylls) i takt med tiden. */
    private fun cardHourglass(c: Canvas, r: RectF, l: LiveInfo, al: Float) {
        val f = l.level() ?: 0f
        val t = SystemClock.uptimeMillis() / 1000f
        c.save()
        path.reset(); path.addRoundRect(r, dp(30f), dp(30f), Path.Direction.CW); c.clipPath(path)
        val surf = r.bottom - r.height() * f
        path.reset(); path.moveTo(r.left, r.bottom)
        var x = r.left
        while (x <= r.right + 1f) {
            path.lineTo(x, surf + sin((x - r.left) / r.width() * 12.56f + t * 3f) * dp(4f))
            x += dp(4f)
        }
        path.lineTo(r.right, r.bottom); path.close()
        fill.color = fadeC(0x1FFFFFFF, al); c.drawPath(path, fill)
        c.restore()
        val tx = r.left + dp(22f)
        text(c, "${l.title} · ${l.label}", tx, r.top + dp(18f) + sp(11f), 12f, 0x99FFFFFF.toInt(), regular, r.width() - dp(140f), al)
        val big = l.timeText() ?: "${(f * 100).toInt()} %"
        text(c, big, tx, r.top + dp(22f) + sp(52f), 46f, Color.WHITE, bold, r.width() - dp(140f), al)
        if (l.text.isNotEmpty()) para(c, l.text, tx, r.top + dp(22f) + sp(62f), r.width() - dp(150f), 12.5f, 0xB3FFFFFF.toInt(), 2, al)
        actRects.clear()
        val acts = l.actions.take(2)
        acts.forEachIndexed { i, act ->
            val bw = dp(104f); val bh = dp(40f)
            val by = r.bottom - dp(16f) - (acts.size - i) * (bh + dp(8f)) + dp(8f)
            val rr = RectF(r.right - dp(16f) - bw, by, r.right - dp(16f), by + bh)
            val solid = i == acts.size - 1
            fill.color = fadeC(if (solid) Color.WHITE else 0x26FFFFFF, al); c.drawRoundRect(rr, bh / 2, bh / 2, fill)
            centerText(c, act.title, rr.centerX(), rr.centerY() + sp(4.5f), 13f, if (solid) 0xFF111111.toInt() else Color.WHITE, bold, bw - dp(16f), al)
            actRects += rr
        }
    }

    /** Skivan: omslaget snurrar ut ur kanten, förloppet är en våg längs nederkanten. */
    private fun cardDisc(c: Canvas, r: RectF, m: MediaInfo, al: Float) {
        val t = SystemClock.uptimeMillis() / 1000f
        val D = min(dp(158f), r.height() - dp(30f))
        val dcx = r.left + dp(20f); val dcy = r.top + r.height() * 0.44f
        c.save()
        path.reset(); path.addRoundRect(r, dp(30f), dp(30f), Path.Direction.CW); c.clipPath(path)
        c.save()
        c.rotate(if (m.playing) (t * 24f) % 360f else (m.position() / 100f) % 360f, dcx, dcy)
        art(c, m.art, RectF(dcx - D / 2, dcy - D / 2, dcx + D / 2, dcy + D / 2), D / 2, m.accent, al)
        c.restore()
        fill.color = fadeC(0xFF1C1C1E.toInt(), al); c.drawCircle(dcx, dcy, dp(9f), fill)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(1f); fill.color = fadeC(0x33FFFFFF, al)
        c.drawCircle(dcx, dcy, D / 2 * 0.62f, fill); fill.style = Paint.Style.FILL
        // våg längs nederkanten
        val wy = r.bottom - dp(16f)
        val f = if (m.durationMs > 0) (m.position().toFloat() / m.durationMs).coerceIn(0f, 1f) else 0f
        val xEnd = r.left + dp(20f) + (r.width() - dp(40f)) * f
        fill.style = Paint.Style.STROKE; fill.strokeWidth = dp(1.6f); fill.strokeCap = Paint.Cap.ROUND
        fill.color = fadeC(0x33FFFFFF, al); c.drawLine(xEnd, wy, r.right - dp(20f), wy, fill)
        path.reset(); path.moveTo(r.left + dp(20f), wy)
        var x = r.left + dp(20f)
        val amp = if (m.playing) dp(3.2f) else dp(1f)
        while (x <= xEnd) { path.lineTo(x, wy + sin((x - r.left) / dp(9f) + t * 6f) * amp); x += dp(3f) }
        fill.strokeWidth = dp(2.6f); fill.color = fadeC(m.accent, al); c.drawPath(path, fill)
        fill.style = Paint.Style.FILL
        c.restore()
        val tx = dcx + D / 2 + dp(18f)
        val tw = r.right - dp(20f) - tx
        text(c, m.title, tx, r.top + dp(28f) + sp(14f), 17f, Color.WHITE, bold, tw, al)
        text(c, m.artist, tx, r.top + dp(28f) + sp(34f), 13f, 0x99FFFFFF.toInt(), regular, tw, al)
        text(c, Fmt.dur(m.position()) + " / " + Fmt.dur(m.durationMs), tx, r.top + dp(28f) + sp(54f), 11f, 0x77FFFFFF.toInt(), regular, tw, al)
        controlsRow(c, tx + tw / 2, r.top + r.height() * 0.66f, min(dp(56f), tw / 2 - dp(8f)), m, al, dp(20f), dp(27f))
    }

    // ---------- notislistan ----------

    private val btnBadge = RectF()
    private val btnClear = RectF()
    private val btnHist = RectF()
    private val rowRects = mutableListOf<RectF>()
    private val rowKeys = mutableListOf<String>()
    private var swipeKey: String? = null
    private var listArea = RectF()
    private var inboxScroll = 0f
    private var maxScroll = 0f
    private var flingV = 0f
    private var scrolling = false
    private var scrollStart = 0f
    private var vt: android.view.VelocityTracker? = null
    private var rowDx = 0f

    private fun badgeHit(x: Float, y: Float) = !btnBadge.isEmpty && RectF(btnBadge).apply { inset(-dp(10f), -dp(10f)) }.contains(x, y)

    /** Var märket med antal notiser sitter i varje stil. */
    private fun badgeSpot(r: RectF): PointF = when (style) {
        "halo", "bar" -> PointF(cx + hr + dp(16f), cy)
        "tide" -> PointF(screenW / 2f, lineY - dp(22f))
        "edge" -> if (leftSide()) PointF(r.right - dp(8f), r.top + dp(4f)) else PointF(r.left + dp(8f), r.top + dp(4f))
        "corner" -> PointF(r.centerX() + (if (leftSide()) dp(10f) else -dp(10f)), r.centerY() - r.height() * 0.48f)
        "ink", "clock" -> PointF(r.right - dp(17f), r.centerY())
        "pearls" -> PointF(r.right + dp(18f), r.centerY())
        "orb" -> PointF(if (orbRight) r.left + dp(4f) else r.right - dp(4f), r.top + dp(6f))
        else -> PointF(r.right - dp(10f), r.top + dp(10f))
    }

    private fun badge(c: Canvas, r: RectF, al: Float) {
        val n = Hub.unreadList().size
        if (n == 0 || r.width() < dp(8f)) { btnBadge.setEmpty(); return }
        val p = badgeSpot(r)
        val t = if (n > 99) "99+" else n.toString()
        val w = max(dp(22f), textW(t, 11f, bold) + dp(12f)); val h = dp(20f)
        btnBadge.set(p.x - w / 2, p.y - h / 2, p.x + w / 2, p.y + h / 2)
        fill.color = fadeC(Color.WHITE, al); c.drawRoundRect(btnBadge, h / 2, h / 2, fill)
        text(c, t, p.x - textW(t, 11f, bold) / 2, p.y + sp(4f), 11f, 0xFF111111.toInt(), bold, w, al)
    }

    /** Bara notiser, inga aktiviteter: varje stil visar klocka och antal i sin egen form. */
    private fun inboxMini(c: Canvas, r: RectF, al: Float) {
        val list = Hub.unreadList()
        val n = list.size
        val t = if (n > 99) "99+" else n.toString()
        fun bellCount(x: Float, y: Float, size: Float = 11.5f) {
            val w = dp(16f) + dp(4f) + textW(t, size, bold)
            icon(c, R.drawable.ic_bell, x - w / 2 + dp(8f), y, dp(14f), fadeC(Color.WHITE, al))
            text(c, t, x - w / 2 + dp(20f), y + sp(size * 0.36f), size, Color.WHITE, bold, w, al)
        }
        when (style) {
            "halo", "bar" -> { b.rect(rB); if (rB.width() > dp(20f)) bellCount(rB.centerX(), rB.centerY()); btnBadge.set(rB) }
            "tide" -> {
                val y = lineY - dp(16f)
                val w = dp(40f) + textW(t, 11.5f, bold); val h = dp(24f)
                btnBadge.set(screenW / 2f - w / 2, y - h / 2, screenW / 2f + w / 2, y + h / 2)
                fill.color = fadeC(0xFF1C1C1E.toInt(), al); c.drawRoundRect(btnBadge, h / 2, h / 2, fill)
                bellCount(btnBadge.centerX(), btnBadge.centerY())
                fill.color = fadeC(0x4DFFFFFF, al); c.drawRoundRect(screenW * 0.42f, lineY - dp(2f), screenW * 0.58f, lineY + dp(2f), dp(2f), dp(2f), fill)
            }
            "pearls" -> {
                centerText(c, t, r.centerX(), r.centerY() + sp(4.5f), 12.5f, Color.WHITE, bold, r.width(), al)
                btnBadge.set(r)
            }
            "orb" -> {
                icon(c, R.drawable.ic_bell, r.centerX(), r.centerY() - r.height() * 0.13f, r.width() * 0.34f, fadeC(Color.WHITE, al))
                centerText(c, t, r.centerX(), r.centerY() + r.height() * 0.3f, 11.5f, Color.WHITE, bold, r.width(), al)
                btnBadge.set(r)
            }
            "edge" -> {
                val x = if (leftSide()) r.right - r.height() * 0.27f else r.left + r.height() * 0.27f
                icon(c, R.drawable.ic_bell, x, r.centerY() - dp(8f), dp(15f), fadeC(Color.WHITE, al))
                centerText(c, t, x, r.centerY() + dp(13f), 11f, Color.WHITE, bold, dp(30f), al)
                btnBadge.set(r)
            }
            "corner" -> {
                val R0 = r.width() / 2
                val x = if (leftSide()) r.centerX() + R0 * 0.42f else r.centerX() - R0 * 0.42f
                val y = r.centerY() - R0 * 0.42f
                icon(c, R.drawable.ic_bell, x, y - dp(7f), dp(17f), fadeC(Color.WHITE, al))
                centerText(c, t, x, y + dp(14f), 11.5f, Color.WHITE, bold, dp(36f), al)
                btnBadge.set(r)
            }
            "clock" -> {
                val base = r.centerY() + sp(4f)
                val ct = clockStr()
                text(c, ct, r.left + dp(10f), base, 12f * fsF, Color.WHITE, bold, dp(60f), al)
                val x = r.left + dp(10f) + textW(ct, 12f * fsF, bold) + dp(7f)
                fill.color = fadeC(0x66FFFFFF, al); c.drawCircle(x, r.centerY(), dp(2f), fill)
                bellCount(x + dp(8f) + (dp(20f) + textW(t, 11.5f, bold)) / 2, r.centerY())
                btnBadge.set(r)
            }
            else -> {
                // Bläck: appikoner till vänster om hålet, klocka och antal till höger
                val s = min(r.height() - dp(8f), dp(20f))
                var x = r.left + dp(5f) + s / 2
                list.take(2).forEach { p ->
                    fill.color = fadeC(0xFF1C1C1E.toInt(), al); c.drawCircle(x, r.centerY(), s / 2 + dp(1.5f), fill)
                    avatarIn(c, p, x, r.centerY(), s / 2, al)
                    x += s * 0.75f
                }
                val rs = cx + hr + dp(6f)
                bellCount((rs + r.right - dp(6f)) / 2, r.centerY())
                btnBadge.set(r)
            }
        }
    }

    /** Notiser som svepts bort men kan ångras i 3 sekunder. */
    private val pendingGone = LinkedHashMap<String, Long>()
    private val goneFrom = HashMap<String, Float>()
    private val undoRects = mutableListOf<Pair<RectF, String>>()
    private val rowSpring = Spring(0f, 420f, 0.75f)
    private var animKey: String? = null
    private var crossed = false
    private val ROW get() = dp(58f)
    private val GONE_MS = 3000L
    private val SHRINK_MS = 260L

    /** Utfälld notis som just kommit (droppkort/meniskkort/pärlband). */
    private var peekExpanded = false
    private val peekSpring = Spring(0f, 240f, 0.9f)
    private val peekTextW get() = screenW - dp(24f) - dp(84f)

    private fun peekExtra(p: PeekInfo): Float = max(0f, fullLayout(p, peekTextW).height - sp(17f)) + dp(56f)

    /** Hela texten och knappar under rubriken i ett utfällt notiskort. */
    private fun peekFull(c: Canvas, r: RectF, p: PeekInfo, tx: Float, ty: Float, al: Float) {
        val k = peekSpring.value.coerceIn(0f, 1f)
        c.save(); c.clipRect(r)
        val lay = fullLayout(p, min(r.right - dp(18f) - tx, peekTextW))
        tp.color = fadeC(0xD9FFFFFF.toInt(), al * k)
        c.translate(tx, ty); lay.draw(c)
        c.restore()
        if (k < 0.6f) return
        val ba = al * ((k - 0.6f) / 0.4f)
        val btns = mutableListOf<Pair<String, () -> Unit>>()
        btns += "Öppna" to { sendPi(p.intent); dismissPeek() }
        p.actions.filter { !it.input && it.pi != null }.take(2).forEach { a -> btns += a.title to { hap(HapticFeedbackConstants.CONFIRM); sendPi(a.pi); dismissPeek() } }
        btns += "Stäng" to { dismissPeek() }
        val gap = dp(8f); val by = r.bottom - dp(48f)
        val bw = (r.width() - dp(28f) - gap * (btns.size - 1)) / btns.size
        btns.forEachIndexed { i, (label, act) ->
            val br = RectF(r.left + dp(14f) + i * (bw + gap), by, r.left + dp(14f) + i * (bw + gap) + bw, by + dp(38f))
            val primary = i == 0
            fill.color = fadeC(if (primary) Color.WHITE else 0x26FFFFFF, ba); c.drawRoundRect(br, dp(19f), dp(19f), fill)
            centerText(c, label, br.centerX(), br.centerY() + sp(4.5f), 12.5f, if (primary) 0xFF111111.toInt() else Color.WHITE, bold, bw - dp(10f), ba)
            expActs += br to act
        }
    }

    /** Utfälld notis i listan. */
    private var expandedKey: String? = null
    private val expandSpring = Spring(0f, 240f, 0.9f)
    private val expActs = mutableListOf<Pair<RectF, () -> Unit>>()

    private val purge = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val done = pendingGone.filter { now - it.value >= GONE_MS + SHRINK_MS }.keys.toList()
            done.forEach { k ->
                pendingGone.remove(k); goneFrom.remove(k)
                if (Hub.inbox.containsKey(k)) Hub.cancelFn?.invoke(k) else { Hub.history.remove(k); Hub.removedAt.remove(k); Hub.changed() }
            }
            if (done.isNotEmpty()) { applyTargets(); kick() }
            if (pendingGone.isNotEmpty()) postDelayed(this, 60)
            content.invalidate()
        }
    }

    private fun swipeAway(key: String, fromDx: Float) {
        hap(HapticFeedbackConstants.CONFIRM)
        pendingGone[key] = SystemClock.uptimeMillis()
        goneFrom[key] = fromDx
        if (expandedKey == key) { expandedKey = null; expandSpring.snap(0f) }
        removeCallbacks(purge); postDelayed(purge, 60)
        scheduleTick()
        content.invalidate()
    }

    private fun ease(t: Float): Float { val x = t.coerceIn(0f, 1f); return 1f - (1f - x) * (1f - x) * (1f - x) }

    private val innerW get() = screenW - dp(24f) - dp(16f) - dp(70f)

    private fun fullLayout(p: PeekInfo, w: Float): android.text.StaticLayout {
        tp.textSize = sp(13.5f); tp.typeface = regular; tp.textAlign = Paint.Align.LEFT
        val s = p.full.ifBlank { p.text }
        return android.text.StaticLayout.Builder.obtain(s, 0, s.length, tp, max(1, w.toInt()))
            .setMaxLines(12).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0f, 1.12f).build()
    }

    private fun expandedExtra(p: PeekInfo): Float =
        max(0f, fullLayout(p, innerW).height - sp(17f)) + dp(58f)

    /** Radens höjd just nu (med animationer) eller som mål (för kortets storlek). */
    private fun rowH(p: PeekInfo, target: Boolean, now: Long): Float {
        val g = pendingGone[p.key]
        if (g != null) {
            val t = now - g - GONE_MS
            return if (t <= 0) ROW else ROW * (1f - ease(t / SHRINK_MS.toFloat()))
        }
        if (p.key == expandedKey) {
            val k = if (target) expandSpring.target else expandSpring.value
            return ROW + expandedExtra(p) * k.coerceIn(0f, 1f)
        }
        return ROW
    }

    private fun inboxContentH(target: Boolean): Float {
        val now = SystemClock.uptimeMillis()
        return listNow().sumOf { rowH(it, target, now).toDouble() }.toFloat()
    }

    private fun inboxViewport(contentH: Float): Float =
        min(contentH, if (expandedKey != null) max(ROW * 5, screenH * 0.6f) else ROW * 5)

    /** Dapprins notislista: tryck för att fälla ut, svep för att ta bort (med ångra). */
    private fun cardInbox(c: Canvas, r: RectF, al: Float) {
        val list = listNow()
        val shown = list.count { it.key !in pendingGone }
        val head = if (showHist) "Historik" else "Notiser"
        text(c, head, r.left + dp(20f), r.top + dp(18f) + sp(11f), 16f, Color.WHITE, bold, dp(120f), al)
        text(c, shown.toString(), r.left + dp(20f) + textW(head, 16f, bold) + dp(8f), r.top + dp(18f) + sp(11f), 13f, 0x88FFFFFF.toInt(), bold, dp(40f), al)
        btnClear.set(r.right - dp(16f) - dp(84f), r.top + dp(10f), r.right - dp(16f), r.top + dp(42f))
        btnHist.set(btnClear.left - dp(8f) - dp(84f), btnClear.top, btnClear.left - dp(8f), btnClear.bottom)
        fill.color = fadeC(0x1FFFFFFF, al)
        if (list.isNotEmpty()) {
            c.drawRoundRect(btnClear, dp(16f), dp(16f), fill)
            centerText(c, if (showHist) "Töm" else "Rensa alla", btnClear.centerX(), btnClear.centerY() + sp(4.5f), 12.5f, Color.WHITE, bold, dp(80f), al)
        }
        c.drawRoundRect(btnHist, dp(16f), dp(16f), fill)
        centerText(c, if (showHist) "Notiser" else "Historik", btnHist.centerX(), btnHist.centerY() + sp(4.5f), 12.5f, Color.WHITE, bold, dp(80f), al)
        if (list.isEmpty()) centerText(c, if (showHist) "Inget borttaget det senaste dygnet" else "Inga notiser",
            r.centerX(), r.top + dp(52f) + ROW / 2 + sp(4f), 13f, 0x88FFFFFF.toInt(), regular, r.width() - dp(32f), al)
        rowRects.clear(); rowKeys.clear(); undoRects.clear(); expActs.clear()
        val now = SystemClock.uptimeMillis()
        val listTop = r.top + dp(52f)
        val contentH = inboxContentH(false)
        val listH = min(r.bottom - dp(8f) - listTop, contentH).coerceAtLeast(0f)
        listArea.set(r.left, listTop, r.right, listTop + listH)
        maxScroll = max(0f, contentH - listH)
        inboxScroll = inboxScroll.coerceIn(0f, maxScroll)
        c.save()
        c.clipRect(r.left, listTop - dp(2f), r.right, listTop + listH)
        var y = listTop - inboxScroll
        for (p in list) {
            val h = rowH(p, false, now)
            val y0 = y; y += h
            if (h < 1f || y0 > listTop + listH || y0 + h < listTop) continue
            val base = RectF(r.left + dp(8f), y0, r.right - dp(8f), y0 + h - dp(4f))
            rowRects += RectF(base); rowKeys += p.key
            val gone = pendingGone[p.key]
            if (gone != null) { goneRow(c, base, p, now - gone, al); continue }
            val dx = when (p.key) { swipeKey -> rowDx; animKey -> rowSpring.value; else -> 0f }
            if (dx != 0f) {
                val k = (abs(dx) / dp(110f)).coerceIn(0f, 1f)
                fill.color = Color.argb((255 * al * (0.25f + 0.6f * k)).toInt(), 239, 68, 68)
                c.drawRoundRect(base, dp(18f), dp(18f), fill)
                val ix = if (dx > 0) base.left + dp(30f) else base.right - dp(30f)
                icon(c, R.drawable.ic_close, ix, base.top + dp(27f) - if (k >= 1f) dp(7f) else 0f, dp(22f) * (0.8f + 0.3f * k), fadeC(Color.WHITE, al))
                if (k >= 1f) centerText(c, "Släpp", ix, base.top + dp(27f) + dp(16f), 10.5f, Color.WHITE, bold, dp(60f), al)
            }
            val rr = RectF(base).apply { offset(dx, 0f) }
            drawRow(c, rr, p, al)
        }
        c.restore()
        if (maxScroll > 0f) {
            val th = max(dp(24f), listH * listH / contentH)
            val ty = listTop + (listH - th) * (inboxScroll / maxScroll)
            fill.color = fadeC(0x55FFFFFF, al)
            c.drawRoundRect(r.right - dp(5f), ty, r.right - dp(2f), ty + th, dp(2f), dp(2f), fill)
        }
    }

    private fun drawRow(c: Canvas, rr: RectF, p: PeekInfo, al: Float) {
        val exp = if (p.key == expandedKey) expandSpring.value.coerceIn(0f, 1f) else 0f
        fill.color = fadeC(if (exp > 0f) 0xFF2E2E33.toInt() else 0xFF26262A.toInt(), al); c.drawRoundRect(rr, dp(18f), dp(18f), fill)
        avatarIn(c, p, rr.left + dp(30f), rr.top + dp(27f), dp(17f), al)
        if (!showHist && p.key !in Hub.seen) { fill.color = fadeC(0xFF60A5FA.toInt(), al); c.drawCircle(rr.left + dp(9f), rr.top + dp(27f), dp(3.5f), fill) }
        val tx = rr.left + dp(56f); val tw = rr.right - dp(14f) - tx
        val tm = rel(p.time)
        text(c, tm, rr.right - dp(14f), rr.top + dp(9f) + sp(10f), 10.5f, 0x77FFFFFF.toInt(), regular, dp(56f), al, alignRight = true)
        text(c, "${p.app} · ${p.title}", tx, rr.top + dp(9f) + sp(11f), 13.5f, Color.WHITE, bold, tw - textW(tm, 10.5f, regular) - dp(8f), al)
        if (exp <= 0.01f) {
            text(c, p.text, tx, rr.top + dp(9f) + sp(28f), 12.5f, 0xB3FFFFFF.toInt(), regular, tw, al)
            return
        }
        // utfälld: hela texten tonar in, knappar längst ner
        c.save()
        c.clipRect(rr)
        val lay = fullLayout(p, min(tw, innerW))
        tp.color = fadeC(0xD9FFFFFF.toInt(), al * exp)
        c.translate(tx, rr.top + dp(9f) + sp(15f)); lay.draw(c)
        c.restore()
        if (exp < 0.6f) return
        val ba = al * ((exp - 0.6f) / 0.4f)
        val by = rr.bottom - dp(46f)
        val btns = mutableListOf<Pair<String, () -> Unit>>()
        btns += "Öppna" to { sendPi(p.intent); openInbox = false; setMode(collapsedMode()) }
        p.actions.filter { !it.input && it.pi != null }.take(2).forEach { a -> btns += a.title to { hap(HapticFeedbackConstants.CONFIRM); sendPi(a.pi) } }
        btns += "Ta bort" to { swipeAway(p.key, 0f) }
        val gap = dp(8f)
        val bw = (rr.width() - dp(24f) - gap * (btns.size - 1)) / btns.size
        btns.forEachIndexed { i, (label, act) ->
            val br = RectF(rr.left + dp(12f) + i * (bw + gap), by, rr.left + dp(12f) + i * (bw + gap) + bw, by + dp(38f))
            val primary = i == 0
            fill.color = fadeC(if (primary) Color.WHITE else 0x26FFFFFF, ba); c.drawRoundRect(br, dp(19f), dp(19f), fill)
            centerText(c, label, br.centerX(), br.centerY() + sp(4.5f), 12.5f, if (primary) 0xFF111111.toInt() else Color.WHITE, bold, bw - dp(10f), ba)
            expActs += br to act
        }
    }

    /** Borttagen rad: glider ut, ångra tonar in, nedräkningen rinner jämnt, raden krymper ihop. */
    private fun goneRow(c: Canvas, base: RectF, p: PeekInfo, t: Long, al: Float) {
        val slide = (t / 240f).coerceIn(0f, 1f)
        if (slide < 1f) {
            val from = goneFrom[p.key] ?: 0f
            val dir = if (from < 0f) -1f else 1f
            val dx = from + (dir * base.width() * 1.1f - from) * ease(slide)
            fill.color = Color.argb((255 * al * 0.85f * (1f - slide)).toInt(), 239, 68, 68)
            c.drawRoundRect(base, dp(18f), dp(18f), fill)
            drawRow(c, RectF(base).apply { offset(dx, 0f) }, p, al * (1f - slide * 0.5f))
        }
        val inA = ((t - 120) / 260f).coerceIn(0f, 1f)
        val shrink = ((t - GONE_MS) / SHRINK_MS.toFloat()).coerceIn(0f, 1f)
        val a = al * ease(inA) * (1f - shrink)
        if (a <= 0.01f) return
        val left = 1f - (t.toFloat() / GONE_MS).coerceIn(0f, 1f)
        fill.color = fadeC(0x14FFFFFF, a); c.drawRoundRect(base, dp(18f), dp(18f), fill)
        c.save()
        path.reset(); path.addRoundRect(base, dp(18f), dp(18f), Path.Direction.CW); c.clipPath(path)
        fill.color = fadeC(0x24FFFFFF, a)
        c.drawRect(base.left, base.top, base.left + base.width() * left, base.bottom, fill)
        c.restore()
        val cy0 = base.centerY()
        icon(c, R.drawable.ic_check, base.left + dp(26f), cy0, dp(20f), fadeC(0xFF86EFAC.toInt(), a))
        text(c, "Borttagen", base.left + dp(46f), cy0 + sp(4.5f), 13.5f, Color.WHITE, bold, dp(120f), a)
        val ub = RectF(base.right - dp(96f), cy0 - dp(17f), base.right - dp(10f), cy0 + dp(17f))
        fill.color = fadeC(Color.WHITE, a); c.drawRoundRect(ub, ub.height() / 2, ub.height() / 2, fill)
        centerText(c, "Ångra", ub.centerX(), ub.centerY() + sp(4.5f), 13f, 0xFF111111.toInt(), bold, dp(80f), a)
        if (shrink <= 0f) undoRects += ub to p.key
    }

    private fun tapInbox(x: Float, y: Float, hitA: Boolean) {
        undoRects.firstOrNull { RectF(it.first).apply { inset(-dp(6f), -dp(6f)) }.contains(x, y) }?.let {
            pendingGone.remove(it.second); goneFrom.remove(it.second)
            hap(HapticFeedbackConstants.CONTEXT_CLICK); applyTargets(); kick(); content.invalidate(); return
        }
        expActs.firstOrNull { RectF(it.first).apply { inset(-dp(4f), -dp(4f)) }.contains(x, y) }?.let { it.second(); content.invalidate(); return }
        if (btnHist.contains(x, y)) {
            hap(HapticFeedbackConstants.CONTEXT_CLICK)
            showHist = !showHist; inboxScroll = 0f; expandedKey = null; expandSpring.snap(0f)
            pendingGone.clear(); goneFrom.clear()
            applyTargets(); kick(); content.invalidate(); return
        }
        if (btnClear.contains(x, y) && showHist) {
            hap(HapticFeedbackConstants.CONFIRM)
            Hub.history.clear(); Hub.removedAt.clear(); pendingGone.clear(); goneFrom.clear()
            applyTargets(); kick(); content.invalidate(); return
        }
        if (btnClear.contains(x, y)) {
            hap(HapticFeedbackConstants.CONFIRM)
            Hub.inboxList().map { it.key }.forEach { Hub.cancelFn?.invoke(it) }
            pendingGone.clear(); goneFrom.clear(); expandedKey = null
            openInbox = false; setMode(collapsedMode()); return
        }
        val i = rowRects.indexOfFirst { it.contains(x, y) }
        if (i >= 0 && rowKeys[i] !in pendingGone) {
            val key = rowKeys[i]
            hap(HapticFeedbackConstants.CONTEXT_CLICK)
            if (key == expandedKey && expandSpring.target > 0f) {
                expandSpring.target = 0f
            } else {
                expandedKey = key; expandSpring.snap(0f); expandSpring.target = 1f
                // se till att den utfällda raden syns
                var top = 0f
                for (p in listNow()) { if (p.key == key) break; top += rowH(p, true, SystemClock.uptimeMillis()) }
                inboxScroll = min(inboxScroll, top)
            }
            applyTargets(); kick(); return
        }
        if (!hitA) { expandedKey = null; expandSpring.snap(0f); openInbox = false; setMode(collapsedMode()) }
    }

    // ---------- touch ----------

    private var downX = 0f; private var downY = 0f
    private var moved = false; private var fired = false
    private var canDrag = false; private var canPull = false

    private val longPress = Runnable {
        fired = true
        hap(HapticFeedbackConstants.LONG_PRESS)
        launchPrimary()
        setMode(collapsedMode())
    }

    private val topStyle get() = style == "ink" || style == "halo" || style == "pearls" || style == "aura"

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> {
                if (mode == Mode.OPEN) setMode(collapsedMode())
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; moved = false; fired = false
                val inA = a.rect(rA).also { it.inset(-dp(10f), -dp(10f)) }.contains(downX, downY)
                val collapsed = mode == Mode.COMPACT || mode == Mode.SPLIT
                val inB = b.rect(rB).also { it.inset(-dp(10f), -dp(10f)) }.contains(downX, downY)
                canDrag = collapsed && ((style == "orb" && inA) || (style == "edge" && (inA || inB)))
                ballGrab = mode == Mode.PEEK && Hub.peek?.call == true &&
                    RectF(btnBall).apply { inset(-dp(16f), -dp(16f)) }.contains(downX, downY)
                val group = mode == Mode.PEEK && Hub.peeks.size > 1
                val inList = mode == Mode.OPEN && openInbox && listArea.contains(downX, downY)
                swipeKey = if (inList) rowRects.indexOfFirst { it.contains(downX, downY) }.let { i -> rowKeys.getOrNull(i)?.takeIf { it !in pendingGone } } else null
                scrolling = false; flingV = 0f; scrollStart = inboxScroll; crossed = false
                vt?.recycle(); vt = if (inList) android.view.VelocityTracker.obtain().also { it.addMovement(e) } else null
                rowDx = 0f
                canPull = Hub.cfg.stretch && !canDrag && !ballGrab && !group && vt == null && mode != Mode.HIDDEN && inA
                removeCallbacks(tuck)
                if (canDrag) { grabDx = orbCx - downX; grabDy = (if (style == "edge") edgeY else orbCy) - downY }
                if (mode == Mode.COMPACT || mode == Mode.SPLIT) postDelayed(longPress, 450)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX; val dy = e.rawY - downY
                if (!moved && (abs(dy) > dp(10f) || abs(dx) > dp(10f))) {
                    moved = true; removeCallbacks(longPress)
                    if (canDrag) dragging = true
                }
                vt?.addMovement(e)
                if (vt != null && moved && (scrolling || (abs(dy) > abs(dx) && rowDx == 0f))) {
                    scrolling = true; swipeKey = null
                    inboxScroll = (scrollStart - dy).coerceIn(0f, maxScroll); content.invalidate()
                    return true
                }
                if (swipeKey != null && abs(dx) > abs(dy)) {
                    rowDx = dx; content.invalidate()
                    val over = abs(dx) > dp(110f)
                    if (over != crossed) { crossed = over; hap(HapticFeedbackConstants.CLOCK_TICK) }
                    return true
                }
                if (ballGrab) {
                    val maxDx = callMax()
                    callSpring.snap(dx.coerceIn(-maxDx - dp(20f), maxDx + dp(20f))); content.invalidate(); return true
                }
                if (!moved || fired) return true
                if (mode == Mode.PEEK && Hub.peeks.size > 1 && abs(dx) > dp(36f) && abs(dx) > abs(dy)) {
                    fired = true
                    Hub.selectPeek(Hub.peekSel + if (dx < 0) 1 else -1)
                    hap(HapticFeedbackConstants.CONTEXT_CLICK); Hub.changed(); return true
                }
                if (style == "bar" && (mode == Mode.COMPACT || mode == Mode.SPLIT) && dy > dp(24f)) {
                    fired = true; openInbox = inboxOnly(); openIsMedia = primaryIsMedia(); setMode(Mode.OPEN); return true
                }
                if (dragging) {
                    val nx = e.rawX + grabDx; val ny = e.rawY + grabDy
                    if (tucked) tucked = false
                    slosh = min(dp(10f), slosh + (abs(nx - dragX) + abs(ny - dragY)) * 0.08f)
                    dragX = nx; dragY = ny
                    applyTargets(); kick()
                } else if (canPull) {
                    // gummitöjning mot fingret, med mjuk gräns
                    pullX = rubber(dx); pullY = rubber(dy)
                    applyTargets(); kick()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                val dx = e.rawX - downX; val dy = e.rawY - downY
                if (scrolling) {
                    vt?.let { it.computeCurrentVelocity(1000); flingV = -it.yVelocity }
                    vt?.recycle(); vt = null; scrolling = false
                    kick(); canPull = false; canDrag = false; return true
                }
                vt?.recycle(); vt = null
                val key = swipeKey
                if (key != null && moved && rowDx != 0f) {
                    if (abs(rowDx) > dp(110f)) swipeAway(key, rowDx)
                    else { rowSpring.snap(rowDx); rowSpring.target = 0f; animKey = key; kick() }
                    swipeKey = null; rowDx = 0f; crossed = false; content.invalidate()
                    canPull = false; canDrag = false; return true
                }
                swipeKey = null
                if (ballGrab) {
                    ballGrab = false
                    val maxDx = callMax()
                    val v = callSpring.value
                    when {
                        v > maxDx * 0.65f -> answerCall(true)
                        v < -maxDx * 0.65f -> answerCall(false)
                        else -> { callSpring.target = 0f; kick() }
                    }
                    canPull = false; canDrag = false
                    return true
                }
                if (canPull && moved && mode == Mode.PEEK && dropCard() && dy > dp(50f) && dropRects.isNotEmpty()) {
                    val i = dropRects.indices.minByOrNull { abs(dropRects[it].centerX() - e.rawX) } ?: 0
                    pullX = 0f; pullY = 0f; canPull = false
                    fireAct(i)
                    return true
                }
                if (dragging) {
                    finishDrag()
                } else if (canPull && moved) {
                    val far = abs(dx) > dp(110f) || abs(dy) > dp(110f)
                    pullX = 0f; pullY = 0f
                    squish()
                    if (far && !fired) releaseFar(dx, dy)
                    applyTargets(); kick()
                } else if (e.actionMasked == MotionEvent.ACTION_UP && !moved && !fired) {
                    tap(e.rawX, e.rawY)
                } else if (moved && !fired && mode == Mode.OPEN) {
                    setMode(collapsedMode())
                }
                canPull = false; canDrag = false
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    /** Dragen förbi gränsen: gör något roligt beroende på läge. */
    private fun releaseFar(dx: Float, dy: Float) {
        hap(HapticFeedbackConstants.CONFIRM)
        when (mode) {
            Mode.PEEK -> dismissPeek()
            Mode.OPEN -> setMode(collapsedMode())
            else -> if (topStyle && dy > 0 && abs(dy) > abs(dx)) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            } else {
                openInbox = inboxOnly(); openIsMedia = primaryIsMedia(); setMode(Mode.OPEN)
            }
        }
    }

    /** Hela skärmen när telefonen är låst eller Samsungs samtalsskärm ligger framme. */
    private fun fullCall() = mode == Mode.PEEK && Hub.peek?.call == true && Hub.cfg.callTakeover &&
        (Hub.fgPkg in CALL_UI || locked || Hub.peek?.key == "test-samtal-full")

    private fun callMax() = if (fullCall()) screenW / 2f - dp(70f) else a.rect(RectF()).width() / 2 - dp(44f)

    @Suppress("DEPRECATION")
    private fun answerCall(yes: Boolean) {
        val p = Hub.peek ?: return
        hap(HapticFeedbackConstants.CONFIRM)
        val pi = if (yes) p.answer else p.decline
        if (pi != null) sendPi(pi) else try {
            val tm = context.getSystemService(android.telecom.TelecomManager::class.java)
            if (yes) tm.acceptRingingCall() else tm.endCall()
        } catch (e: Exception) { Hub.err("samtal", e) }
        callSpring.snap(0f)
        Hub.clearPeeks(); Hub.changed()
    }

    private fun fireAct(i: Int) {
        val p = Hub.peek ?: return
        val act = dropActs().getOrNull(i) ?: return
        hap(HapticFeedbackConstants.CONFIRM)
        if (act.input || act.pi == null) sendPi(p.intent) else sendPi(act.pi)
        dismissPeek()
    }

    private fun finishDrag() {
        if (style == "edge") {
            edgeYFrac = dragY.coerceIn(dp(120f), screenH - dp(160f)) / screenH
            dragging = false
            prefs.edit().putFloat("edgeY", edgeYFrac).apply()
            hap(HapticFeedbackConstants.CONTEXT_CLICK)
            applyTargets(); kick()
            return
        }
        scheduleTuck()
        orbRight = dragX > screenW / 2f
        val y = dragY.coerceIn(dp(140f), screenH - dp(150f))
        orbYFrac = y / screenH
        dragging = false
        prefs.edit().putBoolean("orbRight", orbRight).putFloat("orbY", orbYFrac).apply()
        hap(HapticFeedbackConstants.CONTEXT_CLICK)
        applyTargets()
        a.x.vel += if (orbRight) dp(400f) else -dp(400f)
        kick()
    }

    private fun setMode(m: Mode) {
        if (m != mode) fade.snap(0f)
        mode = m
        applyThemeAlpha()
        applyTargets()
        kick()
    }

    private fun squish() {
        a.w.vel += dp(260f); a.x.vel -= dp(130f)
        a.h.vel -= dp(160f); a.y.vel += dp(40f)
        kick()
    }

    private fun sendPi(pi: PendingIntent?) {
        if (pi == null) return
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(context, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
        } catch (e: Exception) { Hub.err("intent", e) }
    }

    private fun tap(x: Float, y: Float) {
        val g = if (style == "halo") -dp(16f) else -dp(6f)
        val hitA = a.rect(rA).also { it.inset(g, g) }.contains(x, y)
        val hitB = b.rect(rB).also { it.inset(g, g) }.contains(x, y)
        when (mode) {
            Mode.PEEK -> {
                val p = Hub.peek ?: return
                if (p.call) {
                    when {
                        btnAnswer.contains(x, y) -> answerCall(true)
                        btnDecline.contains(x, y) -> answerCall(false)
                    }
                    return
                }
                if (Hub.peeks.size > 1) {
                    val i = pearlRects.indexOfFirst { it.contains(x, y) }
                    if (i >= 0) { Hub.selectPeek(i); hap(HapticFeedbackConstants.CONTEXT_CLICK); Hub.changed(); return }
                }
                if (peekExpanded) {
                    expActs.firstOrNull { RectF(it.first).apply { inset(-dp(4f), -dp(4f)) }.contains(x, y) }?.let { it.second(); return }
                    if (hitA) { sendPi(p.intent); dismissPeek() } else dismissPeek()
                    return
                }
                val di = dropRects.indexOfFirst { RectF(it).apply { inset(-dp(6f), -dp(6f)) }.contains(x, y) }
                val hitAv = e1.rect(RectF()).contains(x, y)
                when {
                    dropCard() && di >= 0 -> fireAct(di)
                    hitA || hitAv -> {
                        // fäll ut: hela texten och knappar, och låt kortet stanna kvar
                        peekExpanded = true; peekSpring.snap(0f); peekSpring.target = 1f
                        removeCallbacks(peekTimeout)
                        hap(HapticFeedbackConstants.CONTEXT_CLICK)
                        applyTargets(); kick()
                    }
                    else -> dismissPeek()
                }
            }
            Mode.COMPACT -> {
                if (tucked) { tucked = false; applyTargets(); kick(); scheduleTuck(); return }
                if (auraPlayHit(x, y)) return
                if (inboxOnly() || badgeHit(x, y)) { openInbox = true; hap(HapticFeedbackConstants.CONTEXT_CLICK); setMode(Mode.OPEN); return }
                openInbox = false
                openIsMedia = primaryIsMedia()
                hap(HapticFeedbackConstants.CONTEXT_CLICK)
                setMode(Mode.OPEN)
            }
            Mode.SPLIT -> {
                if (tucked) { tucked = false; applyTargets(); kick(); scheduleTuck(); return }
                if (badgeHit(x, y)) { openInbox = true; hap(HapticFeedbackConstants.CONTEXT_CLICK); setMode(Mode.OPEN); return }
                openInbox = false
                if (auraPlayHit(x, y)) return
                when {
                    style == "ink" || (style == "aura" && !auraBig) -> { openIsMedia = x < cx; setMode(Mode.OPEN) }
                    style == "tide" -> { openIsMedia = x < screenW / 2f; setMode(Mode.OPEN) }
                    style == "bar" -> { openIsMedia = x < screenW / 2f; setMode(Mode.OPEN) }
                    style == "clock" -> { openIsMedia = x < rA.centerX(); setMode(Mode.OPEN) }
                    hitA -> { openIsMedia = true; setMode(Mode.OPEN) }
                    hitB -> { openIsMedia = false; setMode(Mode.OPEN) }
                    else -> squish()
                }
            }
            Mode.OPEN -> {
                if (openInbox) { tapInbox(x, y, hitA); return }
                val m = Hub.currentMedia()
                val onBtn = openIsMedia && m != null && listOf(btnPlay, btnPrev, btnNext).any {
                    RectF(it).apply { inset(-dp(8f), -dp(8f)) }.contains(x, y)
                }
                if (!hitA && !onBtn && !(style == "orb" && hitB)) { setMode(collapsedMode()); return }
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
                        else -> { launchPrimary(); setMode(collapsedMode()) }
                    }
                } else {
                    val ai = actRects.indexOfFirst { RectF(it).apply { inset(-dp(6f), -dp(6f)) }.contains(x, y) }
                    val l = Hub.currentLives().lastOrNull()
                    if (ai >= 0 && l != null) { hap(HapticFeedbackConstants.CONTEXT_CLICK); sendPi(l.actions.getOrNull(ai)?.pi) }
                    else { launchPrimary(); setMode(collapsedMode()) }
                }
            }
            Mode.HIDDEN -> {}
        }
    }

    /** Aura på låsskärmen: spela/pausa direkt på det hopfällda kortet. */
    private fun auraPlayHit(x: Float, y: Float): Boolean {
        if (style != "aura" || !auraBig || btnPlay.isEmpty) return false
        if (!RectF(btnPlay).apply { inset(-dp(8f), -dp(8f)) }.contains(x, y)) return false
        val m = Hub.currentMedia() ?: return false
        val tc = m.controller?.transportControls
        if (tc == null) Hub.toggleDemoPlay() else if (m.playing) tc.pause() else tc.play()
        squish(); return true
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
        sendPi(pi)
    }
}
