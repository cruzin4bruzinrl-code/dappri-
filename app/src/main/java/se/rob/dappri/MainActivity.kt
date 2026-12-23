package se.rob.dappri

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.view.WindowInsetsController
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Inställningarna: sidan assets/installningar.html. Allt som ändras syns direkt i dappri. */
class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("dappri", MODE_PRIVATE) }
    private lateinit var web: WebView
    private var ready = false
    private var upd = ""
    private var insTop = 0; private var insBot = 0

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        Hub.cfg.load(prefs)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.allowFileAccess = true
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.addJavascriptInterface(Bridge(), "App")
        web.setOnApplyWindowInsetsListener { _, i ->
            val b = i.getInsets(android.view.WindowInsets.Type.systemBars()); val d = resources.displayMetrics.density
            insTop = (b.top / d).toInt(); insBot = (b.bottom / d).toInt(); send(); i
        }
        setContentView(web)
        bars()
        web.loadUrl("file:///android_asset/installningar.html")
        try { rikka.shizuku.Shizuku.addRequestPermissionResultListener(sz) } catch (e: Throwable) { }
        handleIntent(intent)
    }

    private val sz = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { _, r -> if (r == PackageManager.PERMISSION_GRANTED) grant() }

    private fun bars() {
        val l = Hub.cfg.light(this); val m = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        web.setBackgroundColor(if (l) 0xFFF3F5FA.toInt() else 0xFF0B0C10.toInt())
        window.insetsController?.setSystemBarsAppearance(if (l) m else 0, m)
    }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); bars(); send() }
    override fun onResume() { super.onResume(); send() }
    override fun onStop() { super.onStop(); if (Hub.demo) { Hub.demo = false; Hub.changed() } }
    override fun onDestroy() {
        try { rikka.shizuku.Shizuku.removeRequestPermissionResultListener(sz) } catch (e: Throwable) { }
        web.destroy(); super.onDestroy()
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(c, p, r); send() }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun send() {
        if (!ready) return
        val c = Hub.cfg; val nm = getSystemService(NotificationManager::class.java)
        val o = JSONObject()
        o.put("v", BuildConfig.VERSION_CODE); o.put("light", c.light(this)); o.put("top", insTop); o.put("bot", insBot); o.put("upd", upd); o.put("demo", Hub.demo)
        o.put("ok", JSONObject().put("svc", Pause.on(this)).put("notif", nm.isNotificationListenerAccessGranted(ComponentName(this, ActivityListener::class.java)))
            .put("inst", packageManager.canRequestPackageInstalls()).put("cal", has(Manifest.permission.READ_CALENDAR)).put("bank", Pause.allowed(this)))
        o.put("cfg", JSONObject().put("bounce", c.bounce).put("fluid", c.fluid).put("theme2", c.theme).put("place", c.place).put("c_tint", c.tint).put("c_haptic", c.haptic).put("c_lock", c.lock).put("c_autohide", c.autoHide)
            .put("c_music", c.music).put("c_timer", c.timer).put("c_nav", c.nav).put("c_meet", c.meet).put("c_pay", c.pay).put("c_rec", c.rec)
            .put("s_charge", c.charge).put("s_sound", c.sound).put("s_sys", c.sys).put("quiet_auto", c.quietAuto))
        DropService.instance?.lookForChip(); o.put("chip", if (Hub.oneChip) 2 else if (Hub.oneChipAt > 0) 1 else 0)
        o.put("quiet", JSONArray(c.quiet.toList()))
        o.put("diag", buildString {
            appendLine("dappri ${if (Hub.serviceUp) "igång" else "inte igång"}, notiser ${if (Hub.listenerUp) "anslutna" else "inte anslutna"}")
            appendLine("Samsungs piller: ${if (Hub.oneChip) "syns" else if (Hub.oneChipAt > 0) "har synts" else "inte sett"}"); appendLine("app: ${Hub.fgPkg}"); appendLine("miljö: ${Hub.env}"); appendLine("fel: ${Hub.lastError ?: "inget"}"); appendLine("krasch: ${prefs.getString("crash", null) ?: "ingen"}")
            append(Hub.ongoingDbg.values.reversed().joinToString("\n"))
        })
        web.evaluateJavascript("SET(${o})", null)
    }

    private fun toast(t: String) { upd = t; send() }

    private fun grant() {
        Thread {
            val r = try { Sz.grant(packageName) } catch (e: Throwable) { e.message ?: "fel" }
            runOnUiThread { if (Pause.allowed(this)) send() else toast("Shizuku svarade: ${r.take(120)}") }
        }.start()
    }

    private fun go(a: String) {
        when (a) {
            "svc" -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            "notif" -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            "inst" -> startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            "cal" -> requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 8)
            "goodlock" -> startActivity((packageManager.getLaunchIntentForPackage("com.samsung.android.goodlock")
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://galaxystore.samsung.com/detail/com.samsung.android.goodlock"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "bank" -> if (Sz.granted()) grant() else if (Sz.running()) rikka.shizuku.Shizuku.requestPermission(7) else toast("Starta Shizuku först och försök igen.")
            "tile" -> if (Build.VERSION.SDK_INT >= 33) getSystemService(android.app.StatusBarManager::class.java)
                .requestAddTileService(ComponentName(this, BankTile::class.java), "dappri", android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_fg), mainExecutor) { }
            "pause" -> { val on = Pause.on(this); if (!Pause.set(this, !on)) toast("Tryck på Tillåt med Shizuku först."); web.postDelayed({ send() }, 600) }
            "try" -> { Hub.demo = true; Hub.changed(); web.postDelayed({ Hub.openFn?.invoke() }, 250) }
            "open" -> Hub.openFn?.invoke()
            "demo0" -> { Hub.demo = false; Hub.changed() }
            "update" -> checkUpdate()
            "clear" -> { prefs.edit().remove("crash").apply(); Hub.lastError = null; send() }
        }
    }

    inner class Bridge {
        @JavascriptInterface fun ready() { runOnUiThread { ready = true; send() } }
        @JavascriptInterface fun go(a: String) { runOnUiThread { try { this@MainActivity.go(a) } catch (e: Throwable) { Hub.err("inställning", e); toast("Det gick inte att öppna.") } } }
        @JavascriptInterface fun set(k: String, v: String) {
            runOnUiThread {
                val e = prefs.edit()
                when (k) {
                    "bounce", "fluid" -> e.putInt(k, v.toIntOrNull() ?: 50)
                    "theme2", "place" -> e.putString(k, v)
                    "quiet" -> { val a = JSONArray(v); e.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
                    else -> e.putBoolean(k, v == "true")
                }
                e.apply(); Hub.cfg.load(prefs); Hub.changed()
                if (k == "theme2") { bars(); send() }
            }
        }
        @JavascriptInterface fun apps() {
            Thread {
                val a = JSONArray()
                try {
                    val pm = packageManager
                    pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                        .distinctBy { it.activityInfo.packageName }.filter { it.activityInfo.packageName != packageName }
                        .map { it to it.loadLabel(pm).toString() }.sortedBy { it.second.lowercase() }.forEach { (i, n) ->
                            val b = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888); val dr = i.loadIcon(pm)
                            dr.setBounds(0, 0, 72, 72); dr.draw(Canvas(b)); val out = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 90, out)
                            a.put(JSONObject().put("p", i.activityInfo.packageName).put("n", n).put("i", "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)))
                        }
                } catch (e: Throwable) { Hub.err("applista", e) }
                runOnUiThread { web.evaluateJavascript("APPS($a)", null) }
            }.start()
        }
    }

    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            "se.rob.dappri.DEMO" -> { Hub.demo = i.getBooleanExtra("on", true); Hub.changed(); moveTaskToBack(true) }
            Updater.ACTION_UPDATE -> checkUpdate()
            Updater.ACTION_STATUS -> when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm != null) startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> toast("Uppdaterad!")
                else -> toast("Installationen avbröts: " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "okänt fel"))
            }
        }
    }

    private fun checkUpdate() {
        toast("Söker…")
        Thread {
            val r = try { Updater.check() } catch (e: Exception) { null }
            runOnUiThread {
                if (r == null) { toast("Du har den senaste versionen."); return@runOnUiThread }
                if (!packageManager.canRequestPackageInstalls()) { toast("v${r.code} finns. Tillåt självuppdatering först."); return@runOnUiThread }
                toast("Laddar ner v${r.code}…")
                Thread {
                    try { Updater.install(this, r); runOnUiThread { toast("Installerar v${r.code}…") } }
                    catch (e: Exception) { runOnUiThread { toast("Nedladdningen misslyckades: ${e.message}") } }
                }.start()
            }
        }.start()
    }
}
