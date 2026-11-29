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
        col.addView(label("Bläckdroppen – dina aktiviteter rinner ut ur kamerahålet.", 15f, 0xB3FFFFFF.toInt(), false).apply {
            setPadding(0, dp(6), 0, dp(24))
        })

        a11yState = state()
        col.addView(card("1 · Droppen", "Slå på dappri – Droppen under Installerade appar. Den ritar droppen ovanpå statusraden.",
            a11yState, "Öppna tillgänglighet") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        notifState = state()
        col.addView(card("2 · Notisåtkomst", "Låter dappri läsa musik, timers, samtal och navigering.",
            notifState, "Ge åtkomst") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })

        installState = state()
        col.addView(card("3 · Självuppdatering", "Tillåt att dappri installerar sina egna nya versioner från GitHub.",
            installState, "Tillåt") {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        })

        val prefs = getSharedPreferences("dappri", MODE_PRIVATE)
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

        val styles = listOf(
            "ink" to "Bläck – en ö runt kamerahålet i statusraden",
            "halo" to "Halo – tunn ljusring runt kameran",
            "orb" to "Tumboll – gömmer sig i kanten, dra fram den",
            "edge" to "Kantflöde – smal flik i kanten, dra upp eller ner",
            "pearls" to "Pärlband – små pärlor bredvid kameran",
            "tide" to "Tidvatten – tunn linje ovanför navigeringen",
        )
        val current = prefs.getString("style", "ink")
        val group = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = round(0xFF17171F.toInt())
        }
        group.addView(label("Stil", 17f, Color.WHITE, true).apply { setPadding(dp(4), dp(6), 0, dp(4)) })
        styles.forEachIndexed { i, (key, name) ->
            val rb = RadioButton(this).apply {
                id = 100 + i
                text = name
                textSize = 15f
                setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(0xFF7DD3FC.toInt())
                minHeight = dp(48)
            }
            group.addView(rb)
            if (key == current) rb.isChecked = true
        }
        group.setOnCheckedChangeListener { _, id ->
            val key = styles.getOrNull(id - 100)?.first ?: return@setOnCheckedChangeListener
            prefs.edit().putString("style", key).apply()
            Hub.style = key
            Hub.changed()
        }
        col.addView(group, lp(top = 12))

        val themes = listOf(
            "liquid" to "Flytande glas – tonad vätska med ljuskant",
            "frost" to "Frostat glas – mjölkigt glas med ljuskant",
            "ink" to "Bläck – helsvart vätska",
        )
        val curTheme = prefs.getString("theme", "liquid")
        val tgroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = round(0xFF17171F.toInt())
        }
        tgroup.addView(label("Utseende", 17f, Color.WHITE, true).apply { setPadding(dp(4), dp(6), 0, dp(4)) })
        themes.forEachIndexed { i, (key, name) ->
            val rb = RadioButton(this).apply {
                id = 200 + i; text = name; textSize = 15f; setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(0xFF7DD3FC.toInt())
                minHeight = dp(48)
            }
            tgroup.addView(rb)
            if (key == curTheme) rb.isChecked = true
        }
        tgroup.setOnCheckedChangeListener { _, id ->
            val key = themes.getOrNull(id - 200)?.first ?: return@setOnCheckedChangeListener
            prefs.edit().putString("theme", key).apply()
            Hub.theme = key
            Hub.changed()
        }
        col.addView(tgroup, lp(top = 12))

        // ---- Anpassa ----
        val cust = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(16))
            background = round(0xFF17171F.toInt())
        }
        cust.addView(label("Anpassa", 17f, Color.WHITE, true))
        fun applyCfg() { Hub.cfg.load(prefs); Hub.changed() }
        fun slider(name: String, key: String, min: Int, max: Int, def: Int) {
            val v = prefs.getInt(key, def)
            val head = label("$name  ${v}%", 14f, 0xDDFFFFFF.toInt(), false).apply { setPadding(0, dp(12), 0, 0) }
            val sb = SeekBar(this).apply {
                this.max = max - min
                progress = v - min
                progressTintList = android.content.res.ColorStateList.valueOf(0xFF7DD3FC.toInt())
                thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                minimumHeight = dp(40)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                        val nv = p + min
                        head.text = "$name  ${nv}%"
                        prefs.edit().putInt(key, nv).apply(); applyCfg()
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            cust.addView(head); cust.addView(sb)
        }
        slider("Storlek", "c_size", 70, 140, 100)
        slider("Skugga", "c_shadow", 0, 100, 40)
        slider("Täckning", "c_fill", 30, 100, 80)
        slider("Kantljus", "c_rim", 0, 100, 45)
        slider("Rundning", "c_round", 20, 100, 100)

        cust.addView(label("Färg", 14f, 0xDDFFFFFF.toInt(), false).apply { setPadding(0, dp(14), 0, dp(8)) })
        val colorRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val colors = listOf("auto" to 0xFFFF9F7A.toInt(), "blue" to 0xFF7DD3FC.toInt(), "green" to 0xFF86EFAC.toInt(),
            "purple" to 0xFFC4B5FD.toInt(), "mono" to 0xFFE5E7EB.toInt())
        val swatches = mutableListOf<TextView>()
        fun paintSwatches() {
            val cur = prefs.getString("c_color", "auto")
            colors.forEachIndexed { i, (k, col) ->
                swatches[i].background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(col)
                    if (k == cur) setStroke(dp(3), Color.WHITE)
                }
            }
        }
        colors.forEach { (k, _) ->
            val sw = TextView(this).apply {
                text = if (k == "auto") "A" else ""
                gravity = Gravity.CENTER; setTextColor(0xFF0B0D12.toInt()); textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                contentDescription = if (k == "auto") "Färg från omslaget" else "Färg $k"
                setOnClickListener { prefs.edit().putString("c_color", k).apply(); paintSwatches(); applyCfg() }
            }
            swatches += sw
            colorRow.addView(sw, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) })
        }
        paintSwatches()
        cust.addView(colorRow)

        cust.addView(label("Studs", 14f, 0xDDFFFFFF.toInt(), false).apply { setPadding(0, dp(14), 0, dp(4)) })
        val bg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        listOf("low" to "Låg", "med" to "Medel", "high" to "Hög").forEachIndexed { i, (k, n) ->
            val rb = RadioButton(this).apply {
                id = 300 + i; text = n; setTextColor(Color.WHITE); textSize = 14f
                buttonTintList = android.content.res.ColorStateList.valueOf(0xFF7DD3FC.toInt())
                minHeight = dp(48)
            }
            bg.addView(rb, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (k == prefs.getString("c_bounce", "med")) rb.isChecked = true
        }
        bg.setOnCheckedChangeListener { _, id ->
            val k = listOf("low", "med", "high").getOrNull(id - 300) ?: return@setOnCheckedChangeListener
            prefs.edit().putString("c_bounce", k).apply(); applyCfg()
        }
        cust.addView(bg)

        val hide = Switch(this).apply {
            text = "Göm vid notispanel, helskärm och tangentbord"
            setTextColor(Color.WHITE); textSize = 14f
            isChecked = prefs.getBoolean("c_autohide", true)
            minHeight = dp(48)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("c_autohide", on).apply(); applyCfg() }
        }
        cust.addView(hide, lp(top = 10))
        col.addView(cust, lp(top = 12))

        val peekSw = Switch(this).apply {
            text = "Notisdroppar – nya notiser och samtal tittar fram i droppen"
            setTextColor(Color.WHITE)
            textSize = 15f
            isChecked = prefs.getBoolean("peek", true)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = round(0xFF17171F.toInt())
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("peek", on).apply()
                Hub.peekOn = on
            }
        }
        col.addView(peekSw, lp(top = 12))
        col.addView(button("Testa notis") {
            Hub.peek = PeekInfo("test-notis", "Meddelanden", "Mamma", "Kommer ni på middag på söndag?",
                getDrawable(R.mipmap.ic_launcher), false, 0xFF7DD3FC.toInt(), null, false, null, null)
            Hub.changed()
        }, lp(top = 8))
        col.addView(button("Testa samtal") {
            Hub.peek = PeekInfo("test-samtal", "Inkommande samtal", "Mamma", "Mobil",
                getDrawable(R.mipmap.ic_launcher), false, 0xFF22C55E.toInt(), null, true, null, null)
            Hub.changed()
        }, lp(top = 8))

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
                "• Tryck på droppen för att öppna. Svep ner på den för notiser. Håll inne för att öppna appen.",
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
            append("krasch    ${crash ?: "-"}")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStates()
        refreshDiag()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        when (i?.action) {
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
