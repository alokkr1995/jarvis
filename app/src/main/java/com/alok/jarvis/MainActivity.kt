package com.alok.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Home screen: greeting · orb · today's numbers · quick actions · conversation */
class MainActivity : SecureActivity() {
    private lateinit var orb: OrbView
    private lateinit var status: TextView
    private lateinit var chatBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var power: TextView
    private lateinit var updateBtn: TextView
    private lateinit var recPill: TextView
    private lateinit var greet: TextView
    private lateinit var input: EditText
    private val stat = HashMap<String, TextView>()
    private var updateChecked = false
    private val main = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { renderRec(); main.postDelayed(this, 1000) }
    }
    private fun dp(v: Float) = Ui.dp(this, v)

    private fun pill(fill: Int, stroke: Int?, radius: Float = 100f) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1f), stroke)
    }

    private fun glowPill(radius: Float = 100f) =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.GOLD, Ui.FLAME)).apply { cornerRadius = dp(radius).toFloat() }

    private fun label(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); typeface = Ui.REGULAR
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = Ui.GridBackground(this@MainActivity) }
        Ui.applyInsets(root, dp(18f), dp(10f), dp(18f), dp(12f))

        // ---- Top bar ----
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val brand = label("TEJAS", 15f, Ui.GOLD).apply { typeface = Ui.MEDIUM; letterSpacing = 0.5f }
        brand.post {
            brand.paint.shader = LinearGradient(0f, 0f, brand.width.toFloat(), 0f, Ui.GOLD, Ui.FLAME, Shader.TileMode.CLAMP)
            brand.invalidate()
        }
        top.addView(brand, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        recPill = label("● REC", 12f, Ui.TEXT).apply {
            typeface = Ui.MEDIUM; gravity = Gravity.CENTER; visibility = View.GONE
            background = pill(Ui.alpha(Ui.RED, 60), Ui.RED); setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { startService(Intent(this@MainActivity, JarvisService::class.java).setAction(JarvisService.ACTION_STOP_MEETING)) }
        }
        top.addView(recPill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8f) })
        updateBtn = label("Update", 12f, Ui.TEXT).apply {
            typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            background = pill(Ui.alpha(Ui.PANEL, 200), Ui.LINE); setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { Updater.check(this@MainActivity, silent = false) }
        }
        top.addView(updateBtn)
        power = label("", 12f, Ui.TEXT).apply {
            typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { togglePower() }
        }
        top.addView(power, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
        top.addView(label("⚙", 18f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(2f) })
        root.addView(top)

        // ---- Scrolling page ----
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(page)

        greet = label("", 26f, Ui.TEXT).apply { typeface = Ui.LIGHT }
        page.addView(greet, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })
        page.addView(label(SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(Date()), 13f, Ui.MUTED))

        orb = OrbView(this).apply { onCore = { onCoreTap() }; contentDescription = "Talk to Tejas" }
        page.addView(orb, LinearLayout.LayoutParams(MATCH_PARENT, dp(230f)).apply { topMargin = dp(4f) })
        status = label("", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER; letterSpacing = 0.04f }
        page.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(18f) })

        // ---- Today cards ----
        val cardsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val cards = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cardsScroll.addView(cards)
        fun card(key: String, title: String, icon: String, ask: String) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = pill(Ui.alpha(Ui.PANEL, 230), Ui.LINE, 20f)
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                setOnClickListener { askFromUi(ask) }
            }
            c.addView(label("$icon  $title", 11f, Ui.MUTED).apply { letterSpacing = 0.08f })
            val v = label("—", 24f, Ui.TEXT).apply { typeface = Ui.LIGHT }
            stat[key] = v
            c.addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6f) })
            cards.addView(c, LinearLayout.LayoutParams(dp(132f), WRAP_CONTENT).apply { marginEnd = dp(10f) })
        }
        card("tasks", "TASKS", "✓", "मेरे pending tasks बताओ")
        card("msgs", "MESSAGES", "✉", "आज के नए messages और mails का summary दो")
        card("calls", "MISSED CALLS", "☎", "किसे call back करना है?")
        card("cal", "CALENDAR", "◷", "आज के calendar में क्या है?")
        card("views", "VIRALENS", "↗", "Viralens पर आज का हाल बताओ")
        page.addView(cardsScroll)

        // ---- Input (built early so chips can use it) ----
        input = EditText(this).apply {
            hint = "Ask Tejas anything…"; setHintTextColor(Ui.MUTED); setTextColor(Ui.TEXT); textSize = 15f
            typeface = Ui.REGULAR; background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
        }

        // ---- Quick actions ----
        val chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chipsScroll.addView(chips)
        fun chip(t: String, accent: Boolean = false, onTap: () -> Unit) {
            chips.addView(label(t, 13f, if (accent) Ui.BG else Ui.TEXT).apply {
                typeface = Ui.MEDIUM
                background = if (accent) glowPill() else pill(Ui.alpha(Ui.PANEL2, 230), Ui.LINE)
                setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
                setOnClickListener { onTap() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8f) })
        }
        chip("☀  Briefing", accent = true) { askFromUi("आज का पूरा briefing दो") }
        chip("●  Record meeting") {
            if (Meeting.isRecording) startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_STOP_MEETING))
            else withService { startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_START_MEETING)) }
        }
        chip("✉  Read messages") { askFromUi("नए messages पढ़कर सुनाओ") }
        chip("☎  Call back") { askFromUi("किसे call back करना है?") }
        chip("✎  Work log") { askFromUi("आज मैंने क्या-क्या काम किया?") }
        chip("✦  Ask Claude") { input.requestFocus(); input.setText("Claude से कहो: "); input.setSelection(input.text.length) }
        page.addView(chipsScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12f) })

        // ---- Conversation ----
        chatBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8f), 0, dp(8f)) }
        page.addView(chatBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // ---- Input row ----
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = pill(Ui.alpha(Ui.PANEL2, 245), Ui.LINE)
            setPadding(dp(18f), dp(4f), dp(6f), dp(4f))
        }
        val send = label("↑", 18f, Ui.BG).apply {
            typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.GOLD, Ui.FLAME)).apply { shape = GradientDrawable.OVAL }
        }
        fun doSend() {
            val t = input.text.toString().trim()
            if (t.isEmpty()) return
            input.setText(""); askFromUi(t)
        }
        send.setOnClickListener { doSend() }
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { doSend(); true } else false }
        inputRow.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        inputRow.addView(send, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        root.addView(inputRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

        setContentView(root)
        askPermissions()
    }

    override fun onUnlocked() {
        JarvisService.stateListener = { render(it) }
        JarvisService.chatListener = { u, t -> addBubble(u, t) }
        render(if (JarvisService.instance == null) "off" else JarvisService.currentState)
        greet.text = greeting()
        refreshStats()
        main.removeCallbacks(ticker); main.post(ticker)
        if (!updateChecked) {
            updateChecked = true
            Updater.check(this, silent = true) {
                updateBtn.text = "Update ●"; updateBtn.setTextColor(Ui.BG); updateBtn.background = glowPill()
            }
            if (!Settings(this).hasBrain) startActivity(Intent(this, QuickSetupActivity::class.java))
        }
    }

    override fun onPause() {
        JarvisService.stateListener = null
        JarvisService.chatListener = null
        main.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && AppLock.isUnlocked) when (KeyGrabber.grab(this)) {
            "gemini" -> toast("Gemini key saved ✓")
        }
    }

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when (h) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..21 -> "Good evening"; else -> "Hello" }
        return "$part, Alok"
    }

    /** Today's numbers for the cards (computed off the main thread) */
    private fun refreshStats() {
        Thread {
            val store = Store(this); val phone = Phone(this)
            val granted = { p: String -> checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED }
            val tasks = try { store.pendingCount().toString() } catch (_: Exception) { "—" }
            val msgs = if (Inbox.enabled(this)) Inbox.counts(this, hoursSinceMidnight()).values.sum().toString() else "Off"
            val calls = if (granted(Manifest.permission.READ_CALL_LOG)) phone.missedToday().toString() else "—"
            val cal = if (granted(Manifest.permission.READ_CALENDAR)) phone.eventsToday().toString() else "—"
            main.post { stat["tasks"]?.text = tasks; stat["msgs"]?.text = msgs; stat["calls"]?.text = calls; stat["cal"]?.text = cal }
            val views = if (Settings(this).viralensKey.isBlank()) "Set key" else Viralens.todayViews(this)?.let { fmt(it) } ?: "—"
            main.post { stat["views"]?.text = views }
        }.start()
    }

    private fun hoursSinceMidnight() = Calendar.getInstance().get(Calendar.HOUR_OF_DAY) + 1
    private fun fmt(n: Int) = when { n >= 1_000_000 -> "%.1fM".format(n / 1e6); n >= 1000 -> "%.1fK".format(n / 1e3); else -> n.toString() }

    private fun renderRec() {
        val rec = Meeting.isRecording
        orb.recording = rec
        recPill.visibility = if (rec) View.VISIBLE else View.GONE
        if (rec) { val s = Meeting.elapsedSec(); recPill.text = "● REC %d:%02d  ■".format(s / 60, s % 60) }
    }

    private fun render(s: String) {
        orb.state = s
        renderRec()
        status.text = when (s) {
            "idle" -> if (Meeting.isRecording) "Recording the meeting…" else "Say \"Tejas\" or tap the orb"
            "listening" -> "Listening…"
            "thinking" -> "Thinking…"
            "speaking" -> "Speaking…"
            "error" -> "Something's wrong — check Settings"
            else -> "Tejas is off · tap the orb to start"
        }
        status.setTextColor(when (s) { "error" -> Ui.RED; "listening" -> Ui.SKY; "thinking" -> Ui.VIOLET; else -> Ui.MUTED })
        val on = JarvisService.instance != null
        power.text = if (on) "● On" else "○ Off"
        power.setTextColor(if (on) Ui.BG else Ui.TEXT)
        power.background = if (on) glowPill() else pill(Ui.alpha(Ui.PANEL, 200), Ui.LINE)
        if (s == "idle") refreshStats()
    }

    private fun addBubble(fromUser: Boolean, text: String) {
        val b = TextView(this).apply {
            this.text = text; textSize = 15f; setLineSpacing(0f, 1.3f); typeface = Ui.REGULAR
            setTextColor(if (fromUser) Ui.BG else Ui.TEXT)
            background = if (fromUser) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.GOLD, Ui.FLAME))
                .apply { cornerRadius = dp(18f).toFloat() } else pill(Ui.alpha(Ui.PANEL, 235), Ui.LINE, 18f)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            maxWidth = (resources.displayMetrics.widthPixels * 0.80f).toInt()
        }
        chatBox.addView(b, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            topMargin = dp(10f)
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** Ask from a button / card / the text box — starts Tejas first if it's off */
    private fun askFromUi(text: String) = withService { JarvisService.instance?.askTyped(text) }

    private fun withService(then: () -> Unit) {
        if (JarvisService.instance != null) { then(); return }
        if (!startTejas()) return
        main.postDelayed({ if (JarvisService.instance != null) then() else toast("Tejas is starting — try again in a second") }, 1500)
    }

    private fun onCoreTap() {
        val svc = JarvisService.instance
        if (svc == null) togglePower() else svc.manualWake()
    }

    private fun startTejas(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); toast("Microphone permission is required"); return false
        }
        if (!Settings(this).hasBrain) { startActivity(Intent(this, QuickSetupActivity::class.java)); return false }
        startForegroundService(Intent(this, JarvisService::class.java))
        orb.postDelayed({ render(JarvisService.currentState) }, 600)
        return true
    }

    private fun togglePower() {
        if (JarvisService.instance != null) {
            stopService(Intent(this, JarvisService::class.java))
            orb.postDelayed({ render("off") }, 300)
            return
        }
        startTejas()
    }

    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
package com.alok.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Minimal main screen */
class MainActivity : SecureActivity() {
    private lateinit var orb: OrbView
    private lateinit var status: TextView
    private lateinit var chatBox: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var power: TextView
    private lateinit var updateBtn: TextView
    private var updateChecked = false
    private fun dp(v: Float) = Ui.dp(this, v)

    private fun pill(fill: Int, stroke: Int?, radius: Float = 100f) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1f), stroke)
    }

    private fun label(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); typeface = Ui.REGULAR
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        Ui.applyInsets(root, dp(20f), dp(14f), dp(20f), dp(14f))

        // ---- Top bar: name · update · power · settings ----
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(label("TEJAS", 15f, Ui.TEXT).apply { typeface = Ui.LIGHT; letterSpacing = 0.45f },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        updateBtn = label("Update", 12f, Ui.TEXT).apply {
            typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            background = pill(Ui.BG, Ui.LINE); setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { Updater.check(this@MainActivity, silent = false) }
        }
        top.addView(updateBtn)
        power = label("", 12f, Ui.TEXT).apply {
            typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener { togglePower() }
        }
        top.addView(power, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8f) })
        top.addView(label("⚙", 18f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(4f) })
        root.addView(top)

        // ---- Orb + status ----
        orb = OrbView(this).apply { onCore = { onCoreTap() }; contentDescription = "Talk to Tejas" }
        root.addView(orb, LinearLayout.LayoutParams(MATCH_PARENT, dp(240f)).apply { topMargin = dp(12f) })
        status = label("", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        root.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(16f) })

        // ---- Conversation ----
        chatScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        chatBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatScroll.addView(chatBox)
        root.addView(chatScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // ---- Input ----
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = pill(Ui.PANEL2, Ui.LINE)
            setPadding(dp(18f), dp(4f), dp(6f), dp(4f))
        }
        val input = EditText(this).apply {
            hint = "Ask Tejas…"; setHintTextColor(Ui.MUTED); setTextColor(Ui.TEXT); textSize = 15f
            typeface = Ui.REGULAR; background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        val send = label("↑", 18f, Ui.BG).apply {
            typeface = Ui.MEDIUM; gravity = Gravity.CENTER; background = pill(Ui.CYAN, null)
        }
        fun doSend() {
            val t = input.text.toString().trim()
            if (t.isEmpty()) return
            val svc = JarvisService.instance
            if (svc == null) { toast("Turn Tejas on first (top right)"); return }
            svc.askTyped(t); input.setText("")
        }
        send.setOnClickListener { doSend() }
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { doSend(); true } else false }
        inputRow.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        inputRow.addView(send, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        root.addView(inputRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10f) })

        setContentView(root)
        askPermissions()
    }

    override fun onUnlocked() {
        JarvisService.stateListener = { render(it) }
        JarvisService.chatListener = { u, t -> addBubble(u, t) }
        render(if (JarvisService.instance == null) "off" else JarvisService.currentState)
        if (!updateChecked) {
            updateChecked = true
            Updater.check(this, silent = true) {
                updateBtn.text = "Update ●"; updateBtn.setTextColor(Ui.BG); updateBtn.background = pill(Ui.AMBER, null)
            }
            if (!Settings(this).hasBrain) startActivity(Intent(this, QuickSetupActivity::class.java))
        }
    }

    override fun onPause() {
        JarvisService.stateListener = null
        JarvisService.chatListener = null
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && AppLock.isUnlocked) when (KeyGrabber.grab(this)) {
            "gemini" -> toast("Gemini key saved ✓")
        }
    }

    private fun render(s: String) {
        orb.state = s
        status.text = when (s) {
            "idle" -> "Say \"Tejas\" or tap the orb"
            "listening" -> "Listening…"
            "thinking" -> "Thinking…"
            "speaking" -> "Speaking…"
            "error" -> "Something's wrong — check Settings"
            else -> "Tejas is off"
        }
        status.setTextColor(if (s == "error") Ui.RED else Ui.MUTED)
        val on = JarvisService.instance != null
        power.text = if (on) "● On" else "○ Off"
        power.setTextColor(if (on) Ui.BG else Ui.TEXT)
        power.background = if (on) pill(Ui.CYAN, null) else pill(Ui.BG, Ui.LINE)
    }

    private fun addBubble(fromUser: Boolean, text: String) {
        val b = TextView(this).apply {
            this.text = text; textSize = 15f; setLineSpacing(0f, 1.25f); typeface = Ui.REGULAR
            setTextColor(if (fromUser) Ui.MUTED else Ui.TEXT)
            if (!fromUser) { background = pill(Ui.PANEL, null, 18f); setPadding(dp(14f), dp(10f), dp(14f), dp(10f)) }
            maxWidth = (resources.displayMetrics.widthPixels * 0.78f).toInt()
            gravity = if (fromUser) Gravity.END else Gravity.START
        }
        chatBox.addView(b, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            topMargin = dp(10f)
        })
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun onCoreTap() {
        val svc = JarvisService.instance
        if (svc == null) togglePower() else svc.manualWake()
    }

    private fun togglePower() {
        if (JarvisService.instance != null) {
            stopService(Intent(this, JarvisService::class.java))
            orb.postDelayed({ render("off") }, 300)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); toast("Microphone permission is required"); return
        }
        if (!Settings(this).hasBrain) {
            startActivity(Intent(this, QuickSetupActivity::class.java)); return
        }
        startForegroundService(Intent(this, JarvisService::class.java))
        orb.postDelayed({ render(JarvisService.currentState) }, 600)
    }

    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
