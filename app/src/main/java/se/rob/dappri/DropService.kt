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

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = syncLock()
    }

    private fun syncLock() {
        val km = getSystemService(KeyguardManager::class.java)
        val l = km.isKeyguardLocked
        overlay?.setLocked(l)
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
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, f, Context.RECEIVER_EXPORTED)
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
    }
    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfig()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Hub.serviceUp = false
        try { unregisterReceiver(screenReceiver) } catch (e: Exception) { }
        handler.removeCallbacksAndMessages(null)
        overlay?.detach()
        overlay = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.detach()
        overlay = null
        super.onDestroy()
    }
}
