package se.rob.dappri

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Region
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * dappri: sidan assets/dappri.html körs i ett genomskinligt fönster ovanpå allt.
 * Android skickar läget (musik, timer, alarm, laddning, lampa …) till sidan, och sidan säger vilka ytor som går att trycka på.
 */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
class AuraWindow(private val ctx: Context, private val wm: WindowManager) : FrameLayout(ctx) {

    private val handler = Handler(Looper.getMainLooper())
    private val d = resources.displayMetrics.density
    private val web = WebView(ctx)
    private var ready = false
    private var attached = false
    private var locked = false
    private var envShade = false; private var envFull = false
    private val region = Region()

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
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
        title = "dappri-aura"
    }

    init {
        web.setBackgroundColor(Color.TRANSPARENT)
        web.settings.javaScriptEnabled = true
        if (android.os.Build.VERSION.SDK_INT >= 35) web.requestedFrameRate = android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH // 120 Hz medan något rör sig
        web.settings.allowFileAccess = true
        web.settings.domStorageEnabled = true
        web.isVerticalScrollBarEnabled = false; web.isHorizontalScrollBarEnabled = false
        web.overScrollMode = OVER_SCROLL_NEVER
        web.addJavascriptInterface(BridgeImpl(), "Bridge")
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    // ---------- livscykel ----------

    private val onHub: () -> Unit = { schedulePush(); if (Hub.toastLive()) handler.postDelayed({ schedulePush() }, 3100) }
    private val tick = object : Runnable {
        override fun run() { push(); handler.postDelayed(this, 15_000L) }
    }

    fun attach() {
        if (attached) return
        try {
            val m = wm.currentWindowMetrics.bounds
            params.width = m.width(); params.height = m.height()
            wm.addView(this, params)
            attached = true
        } catch (e: Throwable) { Hub.err("aura-fönster", e); return }
        web.loadUrl("file:///android_asset/dappri.html")
        Hub.listen(onHub)
        Hub.openFn = { js("AURA.open()") }
        try {
            cam.registerTorchCallback(torchCb, handler)
            findTorch()
        } catch (e: Throwable) { Hub.err("lampa", e) }
        try { ctx.getSystemService(android.media.AudioManager::class.java).registerAudioDeviceCallback(devCb, handler) } catch (e: Throwable) { }
        try { ctx.registerReceiver(ringRx, android.content.IntentFilter(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION), Context.RECEIVER_EXPORTED) } catch (e: Throwable) { }
        handler.postDelayed({ devReady = true }, 3000)
        setTouch(emptyList())
        handler.postDelayed(tick, 15_000L)
    }

    fun detach() {
        Hub.unlisten(onHub); Hub.openFn = null
        handler.removeCallbacksAndMessages(null)
        try { cam.unregisterTorchCallback(torchCb) } catch (e: Throwable) { }
        try { ctx.getSystemService(android.media.AudioManager::class.java).unregisterAudioDeviceCallback(devCb) } catch (e: Throwable) { }
        try { ctx.unregisterReceiver(ringRx) } catch (e: Throwable) { }
        try { wm.removeViewImmediate(this) } catch (e: Exception) { }
        attached = false
        web.destroy()
    }

    fun onConfig() {
        if (!attached) return
        try {
            val m = wm.currentWindowMetrics.bounds
            params.width = m.width(); params.height = m.height(); wm.updateViewLayout(this, params)
        } catch (e: Throwable) { }
        push()
    }

    private var screen = true
    fun setScreen(on: Boolean) { if (on != screen) { screen = on; if (on) push() else js("AURA.outside()") } }
    fun setLocked(l: Boolean) { if (l != locked) { locked = l; push() } }
    fun setEnv(shade: Boolean, full: Boolean) { if (shade != envShade || full != envFull) { envShade = shade; envFull = full; push() } }

    // ---------- tryck: bara Auras egna ytor tar emot tryck, allt annat går till appen under ----------

    private var lastRects = emptyList<IntArray>()

    private fun setTouch(rects: List<IntArray>) {
        lastRects = rects
        region.setEmpty()
        for (r in rects) region.op(r[0], r[1], r[0] + r[2], r[1] + r[3], Region.Op.UNION)
        if (Build.VERSION.SDK_INT >= 34) {
            try { rootSurfaceControl?.setTouchableRegion(region) } catch (e: Exception) { }
        }
        val none = rects.isEmpty()
        val flags = if (none) params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        if (flags != params.flags && attached) {
            params.flags = flags
            try { wm.updateViewLayout(this, params) } catch (e: Exception) { }
            post { if (Build.VERSION.SDK_INT >= 34) try { rootSurfaceControl?.setTouchableRegion(region) } catch (e: Exception) { } }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) { js("AURA.outside()"); return true }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && Build.VERSION.SDK_INT < 34 &&
            !region.contains(ev.x.toInt(), ev.y.toInt())) { js("AURA.outside()"); return false }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- lampan: tänds bara med Samsungs knapp, dappri justerar och släcker ----------

    private val cam by lazy { ctx.getSystemService(CameraManager::class.java) }
    private var torchId: String? = null
    private var torchMax = 1
    private var torchOn = false
    private var torchLvl = 3

    private fun findTorch() {
        for (id in cam.cameraIdList) {
            val ch = cam.getCameraCharacteristics(id)
            if (ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                torchId = id
                torchMax = if (Build.VERSION.SDK_INT >= 33) ch.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1 else 1
                return
            }
        }
    }

    private val torchCb = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, on: Boolean) {
            if (id != torchId) return
            torchOn = on
            if (on) readLevel()
            schedulePush()
        }
        override fun onTorchStrengthLevelChanged(id: String, level: Int) {
            if (id != torchId) return
            if (torchMax > 1) torchLvl = ((level.toFloat() / torchMax) * 5f).roundToInt().coerceIn(1, 5)
            schedulePush()
        }
    }

    // ---------- korta besked: ljudläge och hörlurar ----------
    private var devReady = false
    private var lastRinger = -1
    private val ringRx = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            val m = ctx.getSystemService(android.media.AudioManager::class.java).ringerMode
            if (m == lastRinger) return
            val first = lastRinger == -1; lastRinger = m
            if (first || !Hub.cfg.sound) return
            when (m) {
                android.media.AudioManager.RINGER_MODE_SILENT -> Hub.toast("Ljudlöst", "Inga ljud eller vibrationer", "mute")
                android.media.AudioManager.RINGER_MODE_VIBRATE -> Hub.toast("Vibration", "Ringsignalen är avstängd", "vib")
                else -> Hub.toast("Ljud på", "Ringsignal och aviseringar hörs", "bell")
            }
        }
    }
    private val devCb = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) {
            if (!devReady || !Hub.cfg.sound) return
            val d = added?.firstOrNull { it.isSink && (it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET) } ?: return
            Hub.toast(d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Hörlurar", "Anslutna", "buds")
        }
        override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) {
            if (!devReady || !Hub.cfg.sound) return
            val d = removed?.firstOrNull { it.isSink && (it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET) } ?: return
            Hub.toast(d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Hörlurar", "Frånkopplade", "buds")
        }
    }

    private fun readLevel() {
        val id = torchId ?: return
        if (Build.VERSION.SDK_INT >= 33 && torchMax > 1) {
            try { torchLvl = ((cam.getTorchStrengthLevel(id).toFloat() / torchMax) * 5f).roundToInt().coerceIn(1, 5) } catch (e: Exception) { }
        }
    }

    private fun setLamp(lvl: Int) {
        val id = torchId ?: return
        try {
            if (lvl <= 0) { cam.setTorchMode(id, false); return }
            torchLvl = lvl
            if (Build.VERSION.SDK_INT >= 33 && torchMax > 1 && torchOn) {
                cam.turnOnTorchWithStrengthLevel(id, ((lvl / 5f) * torchMax).roundToInt().coerceIn(1, torchMax))
            }
        } catch (e: Throwable) { Hub.err("lampa", e) }
    }

    // ---------- läget till sidan ----------

    private var lastSeen = ""
    private var pushQueued = false
    private fun schedulePush() {
        if (pushQueued) return
        pushQueued = true
        handler.postDelayed({ pushQueued = false; push() }, 16)
    }

    private fun js(code: String) { if (ready) handler.post { try { web.evaluateJavascript(code, null) } catch (e: Throwable) { } } }

    private var artKey: String? = null
    private val iconData = HashMap<String, String>()

    private val quietCache = HashMap<String, Boolean>()
    /** Tyst läge: appar du valt, och automatiskt i spel, kamera och video. */
    private fun quiet(): Boolean {
        val p = Hub.fgPkg
        if (p.isEmpty() || locked) return false
        if (p in Hub.cfg.quiet) return true
        if (!Hub.cfg.quietAuto) return false
        return quietCache.getOrPut(p) {
            p == "com.sec.android.app.camera" || p == "com.google.android.GoogleCamera" || try {
                val c = ctx.packageManager.getApplicationInfo(p, 0).category
                c == android.content.pm.ApplicationInfo.CATEGORY_GAME || c == android.content.pm.ApplicationInfo.CATEGORY_VIDEO
            } catch (e: Throwable) { false }
        }
    }

    private fun hidden(): Boolean {
        val m = wm.currentWindowMetrics.bounds
        if (m.width() > m.height()) return true
        if (locked && !Hub.cfg.lock) return true
        if (Hub.cfg.autoHide && (envShade || envFull)) return true
        return quiet()
    }

    /** Har du valt att dölja innehåll på låsskärmen gör dappri likadant. */
    private fun secret(): Boolean = locked && try {
        val r = ctx.contentResolver
        android.provider.Settings.Secure.getInt(r, "lock_screen_allow_private_notifications", 1) == 0 ||
            android.provider.Settings.Secure.getInt(r, "lock_screen_show_notifications", 1) == 0
    } catch (e: Throwable) { false }

    fun push() {
        if (!ready || !attached || !screen) return // släckt skärm: inget att rita
        try {
            val hide = hidden()
            if (hide) setTouch(emptyList())
            val o = JSONObject()
            val sec = secret()
            o.put("light", Hub.cfg.light(ctx)); o.put("lock", locked)
            o.put("cfg", JSONObject().put("bounce", Hub.cfg.bounce).put("fluid", Hub.cfg.fluid).put("place", Hub.cfg.place).put("tint", Hub.cfg.tint)); o.put("fg", Hub.fgPkg); o.put("hide", hide)
            // kamerahålet och statusraden, i sidans punkter
            val wmx = wm.currentWindowMetrics
            val cut = wmx.windowInsets.displayCutout?.boundingRects?.minByOrNull { it.top }
            val sb = wmx.windowInsets.getInsets(android.view.WindowInsets.Type.statusBars()).top.toFloat().takeIf { it > 0f } ?: (32f * d)
            val cam = JSONObject()
            if (cut != null && cut.top < 60 * d) {
                cam.put("x", cut.exactCenterX() / d); cam.put("y", cut.exactCenterY() / d)
                cam.put("r", (minOf(cut.width(), cut.height()) / 2f / d).coerceAtMost(9f))
            } else { cam.put("x", wmx.bounds.width() / 2f / d); cam.put("y", 14); cam.put("r", 6) }
            o.put("cam", cam); o.put("sb", sb / d)
            o.put("nb", wmx.windowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom / d)
            o.put("ime", Hub.imeTop.toDouble()); if (Hub.freeRight > 0f) o.put("free", Hub.freeRight.toDouble())

            Hub.currentMedia()?.let { m ->
                val mo = JSONObject()
                mo.put("title", m.title); mo.put("artist", m.artist); mo.put("playing", m.playing)
                mo.put("pos", m.position()); mo.put("sent", System.currentTimeMillis()); mo.put("dur", m.durationMs)
                val k = "${m.title}|${m.artist}|${m.art?.width}"
                if (k != artKey) { artKey = k; mo.put("art", m.art?.let { dataUrl(it, 480, true) } ?: "") } else mo.put("art", "=")
                o.put("media", mo)
            }
            val lives = JSONArray()
            for (l in Hub.currentLives()) {
                if (l.key == Updater.KEY) continue
                val lo = JSONObject()
                lo.put("key", l.key); lo.put("label", l.label)
                val hide1 = sec && l.pkg !in ActivityListener.CLOCKS && l.label != "Laddar" && l.label != "Skärminspelning"
                lo.put("title", if (hide1) l.label else l.title); lo.put("text", if (hide1) "" else l.text)
                if (!hide1) {
                    l.crit?.let { lo.put("crit", it) }
                    if (l.metrics.isNotEmpty()) lo.put("metrics", JSONArray(l.metrics.map { m -> JSONObject().put("l", m.label).put("v", m.value).put("down", m.down).also { j -> m.zero?.let { z -> j.put("zero", z) } } }))
                }
                lo.put("app", if (l.pkg == ctx.packageName) "" else appName(l.pkg)); lo.put("open", l.label != "Skärminspelning" && (l.intent != null || l.pkg != ctx.packageName)); lo.put("when", l.whenMs); lo.put("first", l.firstSeen)
                lo.put("chrono", l.chrono); l.tstr?.let { lo.put("tstr", it) }; lo.put("down", l.countDown); lo.put("prog", l.progress); lo.put("max", l.progressMax)
                lo.put("accent", l.accent and 0xFFFFFF)
                lo.put("acts", JSONArray(l.actions.filter { !it.input && it.title.isNotBlank() }.map { it.title }))
                lo.put("icon", iconFor(l))
                lives.put(lo)
            }
            o.put("lives", lives)
            val seen = (if (hide) "gömd " else "syns ") + (0 until lives.length()).joinToString { i -> lives.getJSONObject(i).let { "${it.getString("label")}[${it.getString("title")}] tid=${it.getBoolean("chrono")} ned=${it.getBoolean("down")} text=${it.optString("tstr")} knappar=${it.getJSONArray("acts").length()} sedan=${(System.currentTimeMillis() - it.getLong("when")) / 1000}s" } }
            if (seen.replace(Regex("sedan=\\S+"), "") != lastSeen) { lastSeen = seen.replace(Regex("sedan=\\S+"), ""); android.util.Log.i("dappri", "visar: $seen") }
            o.put("lamp", JSONObject().put("on", torchOn).put("lvl", torchLvl))
            if (Hub.toastLive()) o.put("toast", JSONObject().put("key", Hub.toastKey).put("title", if (sec && Hub.toastSecret) "Betalning klar" else Hub.toastTitle).put("sub", if (sec && Hub.toastSecret) "" else Hub.toastSub).put("icon", Hub.toastIcon)
                .put("img", Hub.toastImg).put("tap", Hub.toastUri != null).put("ms", Hub.toastMs - (SystemClock.uptimeMillis() - Hub.toastAt)))
            val s = JSONObject.quote(o.toString())
            web.evaluateJavascript("AURA.set($s)", null)
        } catch (e: Throwable) { Hub.err("aura", e) }
    }

    private fun appName(pkg: String): String = try {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { "" }

    /** Appens egen lilla ikon, vit, som bild till sidan. */
    private fun iconFor(l: LiveInfo): String {
        val k = l.pkg + "|" + l.label
        return iconData.getOrPut(k) {
            try {
                val dr = l.icon?.loadDrawable(ctx)?.mutate() ?: return@getOrPut ""
                dr.setTint(Color.WHITE)
                val b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                dr.setBounds(0, 0, 48, 48); dr.draw(Canvas(b))
                dataUrl(b, 48)
            } catch (e: Throwable) { "" }
        }
    }

    private fun dataUrl(b: Bitmap, max: Int, jpg: Boolean = false): String = try {
        val src = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
        val s = maxOf(src.width, src.height).toFloat() / max
        val sc = if (s > 1f) Bitmap.createScaledBitmap(src, (src.width / s).toInt().coerceAtLeast(1), (src.height / s).toInt().coerceAtLeast(1), true) else src
        val out = ByteArrayOutputStream()
        sc.compress(if (jpg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 86, out)
        (if (jpg) "data:image/jpeg;base64," else "data:image/png;base64,") + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } catch (e: Throwable) { "" }

    // ---------- från sidan ----------

    private fun sendPi(pi: PendingIntent?) {
        if (pi == null) return
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(ctx, 0, null, null, null, null, opts.toBundle())
            } else pi.send()
        } catch (e: Exception) { Hub.err("intent", e) }
    }

    private fun haptic() { if (Hub.cfg.haptic) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }

    inner class BridgeImpl {
        @JavascriptInterface fun ready() { handler.post { ready = true; artKey = null; push() } }

        @JavascriptInterface fun hit(json: String) {
            handler.post {
                try {
                    val a = JSONArray(json)
                    val list = ArrayList<IntArray>()
                    for (i in 0 until a.length()) {
                        val r = a.getJSONArray(i)
                        list += intArrayOf((r.getDouble(0) * d).toInt(), (r.getDouble(1) * d).toInt(), (r.getDouble(2) * d).toInt(), (r.getDouble(3) * d).toInt())
                    }
                    if (hidden()) list.clear()
                    setTouch(list)
                } catch (e: Throwable) { Hub.err("aura-tryck", e) }
            }
        }

        @JavascriptInterface fun act(cmd: String, key: String, i: Int) {
            handler.post {
                haptic()
                val m = Hub.currentMedia()
                val tc = m?.controller?.transportControls
                when (cmd) {
                    "shade" -> (ctx as? android.accessibilityservice.AccessibilityService)?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    "play" -> if (tc == null) Hub.toggleDemoPlay() else tc.play()
                    "pause" -> if (tc == null) Hub.toggleDemoPlay() else tc.pause()
                    "next" -> tc?.skipToNext()
                    "prev" -> tc?.skipToPrevious()
                    "seek" -> tc?.seekTo(i.toLong())
                    "toast" -> Hub.toastUri?.let { u ->
                        val it2 = if (i == 1) android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType(Hub.toastMime.ifEmpty { "image/*" })
                            .putExtra(android.content.Intent.EXTRA_STREAM, u).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
                        else android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(u, Hub.toastMime.ifEmpty { "image/*" }).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        try { ctx.startActivity(it2.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Hub.err("visa", e) }
                        Hub.toastAt = 0L; Hub.changed()
                    }
                    "action" -> Hub.currentLives().firstOrNull { it.key == key }?.actions?.filter { !it.input && it.title.isNotBlank() }?.getOrNull(i)?.let { sendPi(it.pi) }
                    "open" -> {
                        if (key == "media") sendPi(m?.controller?.sessionActivity)
                        else {
                            val l = Hub.currentLives().firstOrNull { it.key == key }
                            if (l?.intent != null) sendPi(l.intent)
                            else l?.let { ctx.packageManager.getLaunchIntentForPackage(it.pkg)?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
                                ?.let { try { ctx.startActivity(it) } catch (e: Exception) { } }
                        }
                    }
                }
            }
        }

        @JavascriptInterface fun lamp(lvl: Int) { handler.post { haptic(); setLamp(lvl) } }
    }
}
