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

    private var overlay: DropOverlay? = null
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
    private val battReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try { onBattery(i) } catch (e: Throwable) { Hub.err("batteri", e) }
        }
    }

    private fun onBattery(i: Intent) {
        if (i.action == Intent.ACTION_BATTERY_LOW) { Hub.flash(0xFFF28B82.toInt(), 0.15f, 4500); return }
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
            Hub.pushPeek(PeekInfo("dappri-ur", "dappri", "Laddare urkopplad", "$pct % kvar", null, true, 0xFF7AF0B8.toInt(),
                null, false, null, null, app = "dappri"))
            Hub.changed()
        }
        wasPlugged = plugged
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
        override fun onReceive(c: Context, i: Intent) = syncLock()
    }

    private fun syncLock() {
        val km = getSystemService(KeyguardManager::class.java)
        val l = km.isKeyguardLocked
        overlay?.setLocked(l)
        aura?.setLocked(l)
        handler.removeCallbacks(lockPoll)
        val on = getSystemService(android.os.PowerManager::class.java).isInteractive
        if (l && on) handler.postDelayed(lockPoll, 700)
    }

    private val lockPoll = Runnable { syncLock() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val prefs = getSharedPreferences("dappri", MODE_PRIVATE)
        Hub.demo = prefs.getBoolean("demo", false)
        Hub.style = prefs.getString("style", "ink") ?: "ink"
        Hub.peekOn = prefs.getBoolean("peek", true)
        Hub.theme = prefs.getString("theme", "liquid") ?: "liquid"
        Hub.cfg.load(prefs)
        val wm = getSystemService(WindowManager::class.java)
        try {
            overlay = DropOverlay(this, wm, this).also { it.attach() }
            Hub.serviceUp = true
        } catch (e: Throwable) {
            Hub.err("start", e)
        }
        try { aura = AuraWindow(this, wm).also { it.attach() } } catch (e: Throwable) { Hub.err("aura", e) }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, f, Context.RECEIVER_EXPORTED)
        val bf = IntentFilter().apply { addAction(Intent.ACTION_BATTERY_CHANGED); addAction(Intent.ACTION_BATTERY_LOW) }
        registerReceiver(battReceiver, bf, Context.RECEIVER_EXPORTED)
        handler.postDelayed(meetCheck, 3_000)
        syncLock()
        handler.postDelayed(updateCheck, 5_000)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        syncLock()
        val t = event?.eventType ?: return
        if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: ""
            if (pkg.isNotEmpty() && pkg != Hub.fgPkg && pkg != packageName) { Hub.fgPkg = pkg; Hub.changed() }
        }
        if (t == AccessibilityEvent.TYPE_WINDOWS_CHANGED || t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) checkEnv()
    }

    private var sawStatusBar = false

    /** Gömmer droppen när notispanelen är nere, i helskärm och för tangentbordet. */
    private fun checkEnv() {
        val ov = overlay ?: return
        val ws = try { windows } catch (e: Exception) { return } ?: return
        val wm = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val d = resources.displayMetrics.density
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        var shade = false; var sb = false; var ime = false
        val names = StringBuilder()
        val r = android.graphics.Rect()
        for (w in ws) {
            w.getBoundsInScreen(r)
            when (w.type) {
                android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> ime = true
                android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    names.append(w.title ?: "?").append(':').append(r.height()).append(' ')
                    if (r.top <= 0 && r.height() in 1..(80 * d).toInt() && r.width() >= wm.width() * 0.9) sb = true
                    if (r.height() > wm.height() * 0.6 && r.width() >= wm.width() * 0.9 && !locked) shade = true
                }
            }
        }
        if (sb) sawStatusBar = true
        val full = sawStatusBar && !sb && !locked
        Hub.env = "panel=$shade helskärm=$full tangentbord=$ime | $names"
        ov.setEnv(shade, full, ime)
        aura?.setEnv(shade, full)
    }
    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfig()
        aura?.onConfig()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Hub.serviceUp = false
        try { unregisterReceiver(screenReceiver) } catch (e: Exception) { }
        try { unregisterReceiver(battReceiver) } catch (e: Exception) { }
        handler.removeCallbacksAndMessages(null)
        overlay?.detach()
        overlay = null
        aura?.detach()
        aura = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.detach()
        overlay = null
        aura?.detach()
        aura = null
        super.onDestroy()
    }
}
