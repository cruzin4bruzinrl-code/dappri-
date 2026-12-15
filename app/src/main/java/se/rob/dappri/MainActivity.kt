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
            "aura" to "Aura – glas från kameran och en ljusring som visar läget",
            "ink" to "Bläck – en ö runt kamerahålet i statusraden",
            "halo" to "Halo – tunn ljusring runt kameran",
            "orb" to "Tumboll – gömmer sig i kanten, dra fram den",
            "edge" to "Kantflöde – smal flik i kanten, dra upp eller ner",
            "pearls" to "Pärlband – små pärlor bredvid kameran",
            "tide" to "Tidvatten – tunn linje ovanför navigeringen",
            "clock" to "Klockan – växer ut ur statusradens klocka",
            "corner" to "Hörnet – kvartscirkel i skärmens nedre hörn",
            "bar" to "Ljuslisten – hårfin list längs överkanten",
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

        // ---- Anpassa ----
        fun applyCfg() { Hub.cfg.load(prefs); Hub.changed() }
        fun section(title: String): LinearLayout {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(14), dp(18), dp(12))
                background = round(0xFF17171F.toInt())
            }
            box.addView(label(title.uppercase(), 12f, 0xFFA1A1AD.toInt(), true))
            col.addView(box, lp(top = 12))
            return box
        }
        fun slider(box: LinearLayout, name: String, key: String, min: Int, max: Int, def: Int, unit: String) {
            val v = prefs.getInt(key, def)
            val head = label("$name  $v$unit", 14f, 0xDDFFFFFF.toInt(), false).apply { setPadding(0, dp(10), 0, 0) }
            val sb = SeekBar(this).apply {
                this.max = max - min
                progress = v - min
                progressTintList = android.content.res.ColorStateList.valueOf(0xFFE5E7EB.toInt())
                thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                minimumHeight = dp(40)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                        val nv = p + min
                        head.text = "$name  $nv$unit"
                        prefs.edit().putInt(key, nv).apply(); applyCfg()
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            box.addView(head); box.addView(sb)
        }
        var idSeq = 1000
        fun choice(box: LinearLayout, name: String, key: String, def: String, opts: List<Pair<String, String>>, after: ((String) -> Unit)? = null) {
            box.addView(label(name, 14f, 0xDDFFFFFF.toInt(), false).apply { setPadding(0, dp(12), 0, dp(2)) })
            val g = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
            val cur = prefs.getString(key, def)
            val ids = mutableListOf<Int>()
            opts.forEach { (k, n) ->
                val rb = RadioButton(this).apply {
                    id = idSeq++; text = n; setTextColor(Color.WHITE); textSize = 13f
                    buttonTintList = android.content.res.ColorStateList.valueOf(0xFFE5E7EB.toInt())
                    minHeight = dp(48)
                }
                ids += rb.id
                g.addView(rb, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (k == cur) rb.isChecked = true
            }
            g.setOnCheckedChangeListener { _, id ->
                val k = opts.getOrNull(ids.indexOf(id))?.first ?: return@setOnCheckedChangeListener
                prefs.edit().putString(key, k).apply()
                after?.invoke(k)
                applyCfg()
            }
            box.addView(g)
        }
        fun toggle(box: LinearLayout, name: String, key: String, def: Boolean) {
            box.addView(Switch(this).apply {
                text = name; setTextColor(Color.WHITE); textSize = 14f
                isChecked = prefs.getBoolean(key, def)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply(); applyCfg() }
            })
        }

        val sColor = section("Färg och läge")
        choice(sColor, "Färgton", "c_tone", "neutral", listOf("neutral" to "Neutral", "cover" to "Omslag", "custom" to "Egen"))
        choice(sColor, "Egen färg", "c_color", "blue", listOf("blue" to "Blå", "green" to "Grön", "purple" to "Lila", "orange" to "Orange", "pink" to "Rosa"))
        choice(sColor, "Ljust/mörkt", "c_mode", "dark", listOf("system" to "System", "dark" to "Mörkt", "light" to "Ljust"))

        val sForm = section("Form")
        slider(sForm, "Storlek", "c_size", 70, 140, 100, " %")
        slider(sForm, "Bredd", "c_width", 60, 150, 100, " %")
        slider(sForm, "Rundning", "c_round", 20, 100, 100, " %")
        slider(sForm, "Kantlinje", "c_border", 0, 3, 0, " dp")
        slider(sForm, "Skugga", "c_shadow", 0, 100, 40, " %")
        slider(sForm, "Täckning", "c_fill", 30, 100, 94, " %")

        val sPlace = section("Placering")
        slider(sPlace, "Flytta i sidled", "c_offx", -60, 60, 0, " dp")
        slider(sPlace, "Flytta i höjdled", "c_offy", -6, 30, 0, " dp")
        choice(sPlace, "Sida (Tumboll, Kantflöde, Hörnet)", "c_side", "right", listOf("left" to "Vänster", "right" to "Höger")) { k ->
            prefs.edit().putBoolean("orbRight", k == "right").apply()
        }

        val sContent = section("Innehåll")
        slider(sContent, "Textstorlek", "c_fs", 9, 15, 11, " pt")
        toggle(sContent, "Visa omslag", "c_art", true)
        toggle(sContent, "Visa titel", "c_title", true)
        toggle(sContent, "Visa tid", "c_time", true)

        val sMove = section("Rörelse")
        choice(sMove, "Studs", "c_bounce", "med", listOf("low" to "Låg", "med" to "Medel", "high" to "Hög"))
        choice(sMove, "Hastighet", "c_speed", "normal", listOf("calm" to "Lugn", "normal" to "Normal", "fast" to "Snabb"))
        toggle(sMove, "Gummitöjning", "c_stretch", true)
        toggle(sMove, "Haptik", "c_haptic", true)

        val sShow = section("Visa för")
        toggle(sShow, "Musik och media", "c_music", true)
        toggle(sShow, "Timer, alarm och förlopp", "c_timer", true)
        toggle(sShow, "Samtal", "c_call", true)
        toggle(sShow, "Visa inkommande samtal i dappri (av = bara Samsungs)", "c_callpeek", false)
        toggle(sShow, "dappri tar över samtalsskärmen", "c_calltake", true)
        sShow.addView(button("Tillåt att svara på samtal") {
            requestPermissions(arrayOf(android.Manifest.permission.ANSWER_PHONE_CALLS), 7)
        }, lp(top = 6))
        toggle(sShow, "Navigering", "c_nav", true)
        toggle(sShow, "Laddning och batteri (Aura)", "c_charge", true)
        toggle(sShow, "Betalningar tänder ringen grönt", "c_pay", true)
        toggle(sShow, "Skärminspelning", "c_rec", true)
        toggle(sShow, "Prick när kamera eller mikrofon används", "c_priv", true)
        toggle(sShow, "Nästa möte (inom 15 min)", "c_meet", true)
        sShow.addView(button("Ge dappri tillgång till kalendern") {
            requestPermissions(arrayOf(android.Manifest.permission.READ_CALENDAR), 8)
        }, lp(top = 6))
        toggle(sShow, "Notisräknare och notislista", "c_inbox", true)
        toggle(sShow, "På låsskärmen", "c_lock", true)
        toggle(sShow, "Tyst när Stör ej är på", "c_sleep", false)
        toggle(sShow, "Göm vid notispanel, helskärm och tangentbord", "c_autohide", true)

        // ---- Samsungs popup-aviseringar ----
        val sPop = section("Samsungs popup-aviseringar")
        sPop.addView(label("Stäng av Samsungs popupar för alla appar på en gång, så visas nya notiser bara i droppen. Notispanelen och samtalsskärmen fungerar som vanligt.", 13f, 0xB3FFFFFF.toInt(), false).apply { setPadding(0, dp(8), 0, dp(4)) })
        val popState = label("", 13f, Color.WHITE, true).apply { setPadding(0, dp(6), 0, dp(6)) }
        fun headsUpOn(): Boolean = Settings.Global.getInt(contentResolver, "heads_up_notifications_enabled", 1) == 1
        var popBtn: Button? = null
        fun showPop() {
            val on = headsUpOn()
            popState.text = if (on) "Samsungs popupar: PÅ" else "Samsungs popupar: AV – bara dappri visar nya notiser"
            popBtn?.text = if (on) "Stäng av Samsungs popupar" else "Slå på Samsungs popupar igen"
        }
        sPop.addView(popState)
        val cmd = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
        popBtn = button("Stäng av Samsungs popupar") {
            try {
                Settings.Global.putInt(contentResolver, "heads_up_notifications_enabled", if (headsUpOn()) 0 else 1)
                showPop()
            } catch (e: SecurityException) {
              if (Sz.granted()) {
                popState.text = "Ger behörighet via Shizuku…"
                Thread {
                    try { Sz.setup(packageName) } catch (x: Throwable) { }
                    runOnUiThread {
                        try { Settings.Global.putInt(contentResolver, "heads_up_notifications_enabled", if (headsUpOn()) 0 else 1); showPop() }
                        catch (x: Throwable) { popState.text = "Gick inte via Shizuku: ${x.message}" }
                    }
                }.start()
              } else {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("adb", cmd))
                popState.text = "dappri behöver en engångsbehörighet. Kommandot är kopierat – kör det en gång via adb (t.ex. från Termux), tryck sedan här igen:\n\n$cmd\n\nEnklare: koppla Shizuku under Frostat glas nedan."
              }
            }
        }
        sPop.addView(popBtn!!, lp(top = 6))
        showPop()

        // ---- Frostat glas via Shizuku ----
        val sFrost = section("Frostat glas")
        sFrost.addView(label("Riktig suddning av det som ligger bakom droppen och korten. Kräver Shizuku en gång, sedan sköter dappri resten.", 13f, 0xB3FFFFFF.toInt(), false).apply { setPadding(0, dp(8), 0, dp(4)) })
        val frostState = label("", 13f, Color.WHITE, true).apply { setPadding(0, dp(6), 0, dp(6)) }
        sFrost.addView(frostState)
        showFrost = {
            val blur = try { getSystemService(android.view.WindowManager::class.java).isCrossWindowBlurEnabled } catch (e: Throwable) { false }
            val off = Settings.Global.getInt(contentResolver, "disable_window_blurs", 0) == 1
            val sz = when { !Sz.running() -> "Shizuku: inte igång"; !Sz.granted() -> "Shizuku: igång, inte tillåten"; else -> "Shizuku: kopplad" }
            frostState.text = sz + "\nSuddning i systemet: " + (if (blur) "PÅ – glaset är aktivt" else if (Hub.semOk) "Samsungs egen suddning används" else "AV – glasreflexer används") +
                (if (blur || Hub.semOk) "" else if (off) "\nTryck på Koppla med Shizuku så slås den på." else
                    "\nStäng av Energisparläge och Minska genomskinlighet och oskärpa (Tillgänglighet › Synlighetsförbättringar). Är den ändå AV har Samsung låst den i telefonen.") +
                (if (Hub.frostInfo != "-") "\n(${Hub.frostInfo})" else "")
        }
        fun runSetup() {
            frostState.text = "Kopplar…"
            Thread {
                val r = try { Sz.setup(packageName); null } catch (e: Throwable) { e.message ?: e.javaClass.simpleName }
                runOnUiThread { showFrost(); showPop(); Hub.changed(); if (r != null) frostState.append("\nFel: $r") }
            }.start()
        }
        szListener = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { _, res ->
            if (res == android.content.pm.PackageManager.PERMISSION_GRANTED) runSetup() else showFrost()
        }
        try { rikka.shizuku.Shizuku.addRequestPermissionResultListener(szListener!!) } catch (e: Throwable) { }
        sFrost.addView(button("Koppla med Shizuku") {
            when {
                !Sz.running() -> frostState.text = "Öppna Shizuku-appen och tryck Starta (via trådlös felsökning). Tryck sedan här igen."
                !Sz.granted() -> try { rikka.shizuku.Shizuku.requestPermission(7) } catch (e: Throwable) { frostState.text = "Shizuku: ${e.message}" }
                else -> runSetup()
            }
        }, lp(top = 6))
        slider(sFrost, "Glasets styrka", "c_frost", 0, 100, 50, "%")
        showFrost()


        val peekSw = Switch(this).apply {
            text = "Notisdroppar – nya notiser tittar fram i droppen (bara när Samsungs popupar är avstängda)"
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
            val n = System.currentTimeMillis() % 3
            val who = listOf("Mamma" to "Kommer ni på middag på söndag?", "Jonne" to "Golfen är klar, kan hämtas i morgon.", "Netlify" to "Deploy klar – dappri-preview")[n.toInt()]
            Hub.pushPeek(PeekInfo("test-notis-$n", "Meddelanden", who.first, who.second,
                if (n == 2L) null else getDrawable(R.mipmap.ic_launcher), n == 2L, 0xFF60A5FA.toInt(), null, false, null, null,
                app = if (n == 2L) "Netlify" else "Meddelanden",
                actions = if (n == 2L) emptyList() else listOf(Act("Svara", null, true), Act("Markera som läst", null, false))))
            Hub.changed()
        }, lp(top = 8))
        col.addView(button("Testa samtal i helskärm") {
            Hub.pushPeek(PeekInfo("test-samtal-full", "Inkommande samtal", "Mamma", "Mobil",
                getDrawable(R.mipmap.ic_launcher), false, 0xFF22C55E.toInt(), null, true, null, null))
            Hub.changed()
        }, lp(top = 8))
        col.addView(button("Testa samtal") {
            Hub.pushPeek(PeekInfo("test-samtal", "Inkommande samtal", "Mamma", "Mobil · ringer",
                getDrawable(R.mipmap.ic_launcher), false, 0xFF22C55E.toInt(), null, true, null, null))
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
                "• Tryck på droppen för att öppna. Svep ner på den för Samsungs notispanel. Siffran visar bara nya notiser. Håll inne för att öppna appen.",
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
