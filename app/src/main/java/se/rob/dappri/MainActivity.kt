package se.rob.dappri

import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    private lateinit var a11yState: TextView
    private lateinit var notifState: TextView
    private lateinit var installState: TextView
    private lateinit var updateText: TextView
    private lateinit var diag: TextView
    private lateinit var calState: TextView
    private lateinit var mediaState: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = 0xFF0B0D12.toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(56), dp(22), dp(40))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF0B0D12.toInt())
            addView(col)
        }
        setContentView(scroll)

        col.addView(label("dappri", 40f, Color.WHITE, true))
        col.addView(label("Tumhjulet – svep i sidled mellan allt som pågår, håll in för att spola eller ställa lampan, dra ner för mer. Inne i appar en smal remsa runt kameran.", 15f, 0xB3FFFFFF.toInt(), false).apply {
            setPadding(0, dp(6), 0, dp(24))
        })

        a11yState = state()
        col.addView(card("1 · Visa dappri", "Slå på dappri under Installerade appar i Tillgänglighet. Då kan dappri ligga ovanpå allt.",
            a11yState, "Öppna tillgänglighet") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        notifState = state()
        col.addView(card("2 · Notisåtkomst", "Låter dappri se musik, timer, tidtagarur, alarm, vägbeskrivning och nedladdningar.",
            notifState, "Ge åtkomst") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })

        installState = state()
        col.addView(card("3 · Självuppdatering", "Tillåt att dappri installerar sina egna nya versioner från GitHub.",
            installState, "Tillåt") {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        })

        calState = state()
        col.addView(card("4 · Kalender", "Valfritt: visar nästa möte med nedräkning 15 minuter innan.",
            calState, "Ge tillgång till kalendern") {
            requestPermissions(arrayOf(android.Manifest.permission.READ_CALENDAR), 8)
        })

        mediaState = state()
        col.addView(card("5 · Bilder och videor", "Valfritt: visar skärmbilden och sparade skärminspelningar i dappri, med Visa och Dela.",
            mediaState, "Ge tillgång till bilder") {
            requestPermissions(arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO), 9)
        })

        val prefs = getSharedPreferences("dappri", MODE_PRIVATE)
        prefs.edit().putString("style", "aura").apply()
        Hub.style = "aura"
        val demo = Switch(this).apply {
            text = "Demoläge – visa låtsasmusik och en timer"
            setTextColor(Color.WHITE)
            textSize = 15f
            isChecked = prefs.getBoolean("demo", false)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = round(0xFF17171F.toInt())
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("demo", on).apply()
                Hub.demo = on
                Hub.changed()
            }
        }
        col.addView(demo, lp(top = 12))

        fun applyCfg() { Hub.cfg.load(prefs); Hub.changed() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
            background = round(0xFF17171F.toInt())
        }
        box.addView(label("VISA I DAPPRI", 12f, 0xFFA1A1AD.toInt(), true))
        col.addView(box, lp(top = 12))
        fun toggle(name: String, key: String, def: Boolean) {
            box.addView(Switch(this).apply {
                text = name; setTextColor(Color.WHITE); textSize = 14f
                isChecked = prefs.getBoolean(key, def)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply(); applyCfg() }
            })
        }
        toggle("Musik och media", "c_music", true)
        toggle("Timer, tidtagarur, alarm och nedladdningar", "c_timer", true)
        toggle("Vägbeskrivning", "c_nav", true)
        toggle("Laddning och lågt batteri", "c_charge", true)
        toggle("Betalningar tänder ringen grönt", "c_pay", true)
        toggle("Skärminspelning", "c_rec", true)
        toggle("Skärmbilder och sparade inspelningar", "c_shot", true)
        toggle("Stör ej, flygplansläge och energisparläge", "c_sys", true)
        toggle("Nästa möte (inom 15 min)", "c_meet", true)
        toggle("Prick när kamera eller mikrofon används", "c_priv", true)
        toggle("På låsskärmen", "c_lock", true)
        toggle("Göm vid notispanel och helskärm", "c_autohide", true)
        toggle("Haptik", "c_haptic", true)

        updateText = label("Version v${BuildConfig.VERSION_CODE}", 14f, 0xB3FFFFFF.toInt(), false)
        val upd = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = round(0xFF17171F.toInt())
            addView(updateText)
            addView(button("Sök uppdatering") { checkUpdate(install = true) }, lp(top = 10))
        }
        col.addView(upd, lp(top = 12))

        col.addView(label(
            "Tips\n" +
                "• Grått och låst? Appinfo › ⋮ › Tillåt begränsade inställningar, och försök igen.\n" +
                "• Stäng av Samsungs egen Now Bar i Inställningar (sök \"Now bar\") så krockar de inte.\n" +
                "• Tryck på glaset för att fälla ut. Svep i sidled för att byta, svep uppåt för att gömma. Tryck på kameran för att ta fram det igen.",
            13f, 0x99FFFFFF.toInt(), false,
        ).apply { setLineSpacing(0f, 1.35f) }, lp(top = 22))

        diag = label("", 12f, 0xCCFFFFFF.toInt(), false).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = round(0xFF1F1A12.toInt())
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
        }
        col.addView(label("Felsökning", 17f, Color.WHITE, true), lp(top = 22))
        col.addView(diag, lp(top = 8))
        col.addView(button("Uppdatera felsökning") { refreshDiag() }, lp(top = 8))
        col.addView(button("Rensa kraschlogg") {
            getSharedPreferences("dappri", MODE_PRIVATE).edit().remove("crash").apply(); Hub.lastError = null; refreshDiag()
        }, lp(top = 8))

        handleIntent(intent)
    }

    private var showFrost: () -> Unit = {}
    private var szListener: rikka.shizuku.Shizuku.OnRequestPermissionResultListener? = null

    override fun onDestroy() {
        try { szListener?.let { rikka.shizuku.Shizuku.removeRequestPermissionResultListener(it) } } catch (e: Throwable) { }
        super.onDestroy()
    }

    private fun refreshDiag() {
        val m = Hub.currentMedia()
        val crash = getSharedPreferences("dappri", MODE_PRIVATE).getString("crash", null)
        diag.text = buildString {
            appendLine("version   v${BuildConfig.VERSION_CODE}")
            appendLine("droppen   ${if (Hub.serviceUp) "igång" else "INTE igång"}")
            appendLine("notiser   ${if (Hub.listenerUp) "ansluten" else "INTE ansluten"}")
            appendLine("media     ${m?.title ?: "-"} ${if (m?.playing == true) "(spelar)" else ""}")
            appendLine("aktivitet ${Hub.currentLives().size} st")
            appendLine("status    ${Hub.status}")
            appendLine("miljö     ${Hub.env}")
            appendLine("fel       ${Hub.lastError ?: "-"}")
            appendLine("glas      ${if (Hub.blurOk) "android" else if (Hub.semOk) "samsung" else "av"} · ${Hub.frostInfo}")
            appendLine("krasch    ${crash ?: "-"}")
            appendLine("pågående notiser (senaste):")
            if (Hub.ongoingDbg.isEmpty()) append("  inga") else append(Hub.ongoingDbg.values.reversed().joinToString("\n") { "  $it" })
        }
    }

    override fun onResume() {
        super.onResume()
        try { showFrost() } catch (e: Throwable) { }
        refreshStates()
        refreshDiag()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            "se.rob.dappri.DEMO" -> { val on = i.getBooleanExtra("on", true); getSharedPreferences("dappri", MODE_PRIVATE).edit().putBoolean("demo", on).apply(); Hub.demo = on; Hub.changed(); finish() }
            Updater.ACTION_UPDATE -> checkUpdate(install = true)
            Updater.ACTION_STATUS -> {
                when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if (confirm != null) startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    PackageInstaller.STATUS_SUCCESS -> updateText.text = "Uppdaterad!"
                    else -> updateText.text = "Installationen avbröts: " +
                        (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "okänt fel")
                }
            }
        }
    }

    private fun checkUpdate(install: Boolean) {
        updateText.text = "Söker…"
        Thread {
            val r = try { Updater.check() } catch (e: Exception) { null }
            runOnUiThread {
                if (r == null) {
                    updateText.text = "Version v${BuildConfig.VERSION_CODE} – senaste"
                } else if (install) {
                    if (!packageManager.canRequestPackageInstalls()) {
                        updateText.text = "v${r.code} finns. Slå på steg 3 först."
                        return@runOnUiThread
                    }
                    updateText.text = "Laddar ner v${r.code}…"
                    Thread {
                        try {
                            Updater.install(this, r)
                            runOnUiThread { updateText.text = "Installerar v${r.code}…" }
                        } catch (e: Exception) {
                            runOnUiThread { updateText.text = "Nedladdning misslyckades: ${e.message}" }
                        }
                    }.start()
                } else {
                    updateText.text = "v${r.code} finns"
                }
            }
        }.start()
    }

    private fun refreshStates() {
        val a11yOn = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains("$packageName/") == true
        val nm = getSystemService(NotificationManager::class.java)
        val notifOn = nm.isNotificationListenerAccessGranted(ComponentName(this, ActivityListener::class.java))
        val installOn = packageManager.canRequestPackageInstalls()
        setState(a11yState, a11yOn); setState(notifState, notifOn); setState(installState, installOn)
        setState(calState, checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        setState(mediaState, checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }

    // ---------- små UI-hjälpare ----------

    private fun round(color: Int, r: Int = 24) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat()
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    private fun label(t: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun state() = label("", 12f, Color.WHITE, true).apply {
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }

    private fun setState(v: TextView, on: Boolean) {
        v.text = if (on) "PÅ" else "AV"
        v.setTextColor(if (on) 0xFF0B0D12.toInt() else Color.WHITE)
        v.background = round(if (on) 0xFF7DD3FC.toInt() else 0xFF3A3A48.toInt(), 12)
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 14f
        setTextColor(0xFF0B0D12.toInt())
        background = round(Color.WHITE, 22)
        minHeight = dp(48)
        setOnClickListener { onClick() }
    }

    private fun card(title: String, desc: String, stateView: TextView, btn: String, onClick: () -> Unit): View {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label(title, 17f, Color.WHITE, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stateView)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = round(0xFF17171F.toInt())
            addView(head)
            addView(label(desc, 14f, 0xB3FFFFFF.toInt(), false).apply { setPadding(0, dp(6), 0, dp(12)) })
            addView(button(btn, onClick))
            layoutParams = lp(top = 12)
        }
    }
}
