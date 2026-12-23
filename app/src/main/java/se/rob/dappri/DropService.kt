package se.rob.dappri

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/** Håller Droppen-fönstret ovanpå statusraden och söker uppdateringar. */
class DropService : AccessibilityService() {

    companion object { var instance: DropService? = null; private set }

    private var aura: AuraWindow? = null
    private val handler = Handler(Looper.getMainLooper())

    private val updateCheck = object : Runnable {
        override fun run() {
            Thread {
                val r = try { Updater.check() } catch (e: Exception) { null }
                handler.post {
                    if (r != null) {
                        val i = Intent(this@DropService, MainActivity::class.java)
                            .setAction(Updater.ACTION_UPDATE)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        val pi = PendingIntent.getActivity(this@DropService, 3, i,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                        Hub.lives[Updater.KEY] = LiveInfo(
                            Updater.KEY, packageName, "dappri", "Ny version v${r.code}",
                            "Tryck för att installera", 0L, false, false, 0, 0, pi, null,
                            0xFF7DD3FC.toInt(),
                        )
                        Hub.changed()
                    }
                }
            }.start()
            handler.postDelayed(this, 6 * 60 * 60 * 1000L)
        }
    }

    // ---------- Aura: laddning, batteri och nästa möte ----------
    private var wasPlugged: Boolean? = null
    private var lastPct = -1
    private val battReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try { onBattery(i) } catch (e: Throwable) { Hub.err("batteri", e) }
        }
    }

    private fun onBattery(i: Intent) {
        if (i.action == Intent.ACTION_BATTERY_LOW) { if (Hub.cfg.charge) Hub.toast("Lågt batteri", "Sätt i laddaren snart", "batt"); return }
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) level * 100 / scale else return
        val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        val key = "dappri-ladd"
        if (plugged && Hub.cfg.charge) {
            val txt = if (pct >= 100) "Fulladdad" else "$pct %"
            val old = Hub.lives[key]
            if (old == null || old.progress != pct) {
                Hub.lives[key] = LiveInfo(key, packageName, "Laddar", if (pct >= 100) "Fulladdad" else "Laddar", txt, 0L, false, false,
                    pct, 100, null, null, 0xFF7AF0B8.toInt(), firstSeen = old?.firstSeen ?: System.currentTimeMillis())
                Hub.changed()
            }
        } else if (Hub.lives.remove(key) != null) Hub.changed()
        if (wasPlugged == true && !plugged && Hub.cfg.charge) {
            Hub.toast("Laddare urkopplad", "$pct % kvar", "plug")
        }
        if (wasPlugged == false && plugged && Hub.cfg.charge) Hub.toast("Laddar", "$pct %", "bolt")
        if (plugged && pct >= 100 && lastPct in 0..99 && Hub.cfg.charge) Hub.toast("Fulladdad", "Du kan dra ur laddaren", "bolt")
        lastPct = pct
        wasPlugged = plugged
    }

    /** Korta besked för Stör ej, flygplansläge och energisparläge. */
    private val sysReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!Hub.cfg.sys) return
            try {
                when (i.action) {
                    android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                        val f = getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter
                        if (f == android.app.NotificationManager.INTERRUPTION_FILTER_ALL) Hub.toast("Stör ej av", "Aviseringar hörs igen", "bell")
                        else Hub.toast("Stör ej på", "Aviseringar tystas", "moon")
                    }
                    Intent.ACTION_AIRPLANE_MODE_CHANGED -> if (i.getBooleanExtra("state", false)) Hub.toast("Flygplansläge på", "Mobilnät och samtal av", "plane") else Hub.toast("Flygplansläge av", "Mobilnätet ansluter", "plane")
                    android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> if (getSystemService(android.os.PowerManager::class.java).isPowerSaveMode) Hub.toast("Energisparläge på", "Batteriet räcker längre", "leaf") else Hub.toast("Energisparläge av", "Full prestanda", "leaf")
                }
            } catch (e: Throwable) { Hub.err("system", e) }
        }
    }

    private val meetCheck = object : Runnable {
        override fun run() {
            try { checkMeeting() } catch (e: Throwable) { Hub.err("kalender", e) }
            handler.postDelayed(this, 60_000L)
        }
    }

    /** Nästa möte inom 15 minuter blir en nedräkning i dappri. */
    private fun checkMeeting() {
        val key = "dappri-mote"
        val ok = Hub.cfg.meet && checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!ok) { if (Hub.lives.remove(key) != null) Hub.changed(); return }
        val now = System.currentTimeMillis()
        val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, now - 5 * 60_000L); android.content.ContentUris.appendId(it, now + 15 * 60_000L)
        }.build()
        val cols = arrayOf(android.provider.CalendarContract.Instances.EVENT_ID, android.provider.CalendarContract.Instances.TITLE,
            android.provider.CalendarContract.Instances.BEGIN, android.provider.CalendarContract.Instances.EVENT_LOCATION,
            android.provider.CalendarContract.Instances.ALL_DAY)
        var found: LiveInfo? = null
        contentResolver.query(uri, cols, null, null, android.provider.CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
            while (cur.moveToNext()) {
                if (cur.getInt(4) != 0) continue
                val begin = cur.getLong(2)
                if (begin < now - 5 * 60_000L) continue
                val id = cur.getLong(0)
                val view = Intent(Intent.ACTION_VIEW, android.content.ContentUris.withAppendedId(android.provider.CalendarContract.Events.CONTENT_URI, id))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val pi = PendingIntent.getActivity(this, 11, view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val seen = Hub.lives[key]?.takeIf { it.whenMs == begin }?.firstSeen ?: System.currentTimeMillis()
                found = LiveInfo(key, packageName, "Möte", cur.getString(1) ?: "Möte", cur.getString(3) ?: "", begin, true, true,
                    0, 0, pi, null, 0xFFD7AEFB.toInt(), firstSeen = seen)
                break
            }
        }
        val f = found
        if (f == null) { if (Hub.lives.remove(key) != null) Hub.changed() }
        else if (Hub.lives[key]?.whenMs != f.whenMs || Hub.lives[key]?.title != f.title) { Hub.lives[key] = f; Hub.changed() }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { syncLock(); aura?.setScreen(i.action != Intent.ACTION_SCREEN_OFF); handler.postDelayed({ try { checkEnv() } catch (e: Throwable) { } }, 500) }
    }

    private fun syncLock() {
        val km = getSystemService(KeyguardManager::class.java)
        val l = km.isKeyguardLocked
        aura?.setLocked(l)
        handler.removeCallbacks(lockPoll)
        val on = getSystemService(android.os.PowerManager::class.java).isInteractive
        if (l && on) handler.postDelayed(lockPoll, 700)
    }

    private val lockPoll = Runnable { syncLock() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Hub.demo = false
        Hub.cfg.load(getSharedPreferences("dappri", MODE_PRIVATE))
        val wm = getSystemService(WindowManager::class.java)
        try {
            aura = AuraWindow(this, wm).also { it.attach() }
            Hub.serviceUp = true
        } catch (e: Throwable) {
            Hub.err("start", e)
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, f, Context.RECEIVER_EXPORTED)
        val bf = IntentFilter().apply { addAction(Intent.ACTION_BATTERY_CHANGED); addAction(Intent.ACTION_BATTERY_LOW) }
        registerReceiver(battReceiver, bf, Context.RECEIVER_EXPORTED)
        val sf = IntentFilter().apply {
            addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED); addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        registerReceiver(sysReceiver, sf, Context.RECEIVER_EXPORTED)
        handler.postDelayed(meetCheck, 3_000)
        syncLock()
        handler.postDelayed(updateCheck, 5_000)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        syncLock()
        val t = event?.eventType ?: return
        if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: ""
            if (pkg.isNotEmpty() && pkg != packageName && pkg !in OVERLAYS) evPkg = pkg
        }
        // direkt, så att dappri hinner undan för Samsungs panel, och igen när fönsterlistan har satt sig
        if (t == AccessibilityEvent.TYPE_WINDOWS_CHANGED || t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            for (r in listOf(envNow, envCheck, envLate)) handler.removeCallbacks(r)
            handler.post(envNow); handler.postDelayed(envCheck, 220); handler.postDelayed(envLate, 900)
        }
    }

    private var sawStatusBar = false
    private var evPkg: String? = null
    private val envCheck = Runnable { try { checkEnv(false) } catch (e: Throwable) { Hub.err("miljö", e) } }
    private val envNow = Runnable { try { checkEnv(false) } catch (e: Throwable) { Hub.err("miljö", e) } }
    private val envLate = Runnable { try { checkEnv(true) } catch (e: Throwable) { Hub.err("miljö", e) } }
    /** Fönster som lägger sig ovanpå appen utan att byta app: ska inte ändra dapprins läge. */
    private val OVERLAYS = setOf("com.samsung.android.app.smartcapture", "com.android.systemui", "com.samsung.android.app.cocktailbarservice", "com.sec.android.app.screenrecorder", "com.samsung.android.screenrecorder")

    /** Gömmer droppen när notispanelen är nere, i helskärm och för tangentbordet. */
    private fun checkEnv(late: Boolean = false) {
        val ov = aura ?: return
        val ws = try { windows } catch (e: Exception) { return } ?: return
        val wm = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val d = resources.displayMetrics.density
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        var shade = false; var sb = false; var ime = 0f; var bar: android.view.accessibility.AccessibilityWindowInfo? = null; var appPkg: String? = null
        val names = StringBuilder()
        val r = android.graphics.Rect()
        for (w in ws) {
            w.getBoundsInScreen(r)
            when (w.type) {
                android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> if (r.height() > 60 * d) ime = r.top / d
                android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION -> if (appPkg == null && (w.isActive || w.isFocused))
                    appPkg = try { w.root?.packageName?.toString() } catch (e: Exception) { null }
                android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    names.append(w.title ?: "?").append(':').append(r.height()).append(' ')
                    if (r.top <= 0 && r.height() in 1..(80 * d).toInt() && r.width() >= wm.width() * 0.9) { sb = true; bar = w }
                    if (r.height() > wm.height() * 0.6 && r.width() >= wm.width() * 0.9 && !locked && fromSystem(w)) shade = true
                }
            }
        }
        if (sb) sawStatusBar = true
        // vilken app som faktiskt syns: läses ur fönstren, inte ur händelser som kan utebli
        val fg = if (!appPkg.isNullOrEmpty()) appPkg else if (late) evPkg else null
        if (!fg.isNullOrEmpty() && fg != packageName && fg !in OVERLAYS && fg != Hub.fgPkg) {
            Hub.fgPkg = fg; android.util.Log.i("dappri", "fg=$fg" + if (appPkg.isNullOrEmpty()) " (händelse)" else ""); Hub.changed()
        }
        val full = sawStatusBar && !sb && !locked
        Hub.env = "panel=$shade helskärm=$full tangentbord=$ime ledigt=${Hub.freeRight} | $names"
        if (late) bar?.let { Hub.freeRight = freeRight(it, wm.width(), d); lookForChip(it) }
        if (Hub.imeTop != ime) { Hub.imeTop = ime; Hub.changed() }
        ov.setEnv(shade, full)
    }
    /** Panelen hör till systemets gränssnitt. Skärminspelarens stora osynliga fönster är inte panelen och ska inte gömma dappri. */
    private fun fromSystem(w: android.view.accessibility.AccessibilityWindowInfo): Boolean = try {
        val p = w.root?.packageName?.toString(); p == null || p == "com.android.systemui"
    } catch (e: Throwable) { true }

    /** Syns Samsungs eget piller i statusraden visar One UI samma sak som dappri. */
    fun lookForChip(b: android.view.accessibility.AccessibilityWindowInfo? = null) {
        try {
            val h = 80 * resources.displayMetrics.density; val r = android.graphics.Rect()
            val roots = if (b != null) listOf(b.root) else windows.filter { it.getBoundsInScreen(r); it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM && r.top <= 0 && r.height() < h }.map { it.root }
            Hub.oneChip = roots.filterNotNull().any { n -> CHIPS.any { id -> n.findAccessibilityNodeInfosByViewId("com.android.systemui:id/$id").any { it.isVisibleToUser && it.getBoundsInScreen(r).let { r.width() > 0 } } } }
            if (Hub.oneChip) Hub.oneChipAt = System.currentTimeMillis()
        } catch (e: Throwable) { }
    }
    private val CHIPS = listOf("ongoing_activity_capsule", "samsung_ongoing_activity_chip_container", "samsung_ongoing_cast_chip", "ongoing_call_chip")

    /** Var Samsungs ikoner börjar till höger om kameran. 0 = går inte att läsa. */
    private fun freeRight(w: android.view.accessibility.AccessibilityWindowInfo, width: Int, d: Float): Float {
        val from = width / 2f + 16 * d; var min = Float.MAX_VALUE; var left = 90
        val r = android.graphics.Rect()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?) {
            if (n == null || left-- <= 0) return
            if (n.childCount == 0) { n.getBoundsInScreen(r); if (n.isVisibleToUser && r.width() in 1..(width / 3) && r.left > from) min = minOf(min, r.left.toFloat()) }
            else for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        try { walk(w.root) } catch (e: Throwable) { return 0f }
        return if (min == Float.MAX_VALUE) 0f else min / d
    }

    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        aura?.onConfig()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Hub.serviceUp = false; instance = null
        try { unregisterReceiver(screenReceiver) } catch (e: Exception) { }
        try { unregisterReceiver(battReceiver) } catch (e: Exception) { }
        try { unregisterReceiver(sysReceiver) } catch (e: Exception) { }
        handler.removeCallbacksAndMessages(null)
        aura?.detach()
        aura = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        aura?.detach()
        aura = null
        instance = null
        super.onDestroy()
    }
}
