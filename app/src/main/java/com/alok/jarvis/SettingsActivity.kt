package com.alok.jarvis

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup: keys, voice, language, models, personality, custom rules */
class SettingsActivity : SecureActivity() {
    private var tts: TextToSpeech? = null
    private val refreshers = mutableListOf<() -> Unit>()

    override fun onResume() { super.onResume(); refreshers.forEach { it() } }
    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }

    private fun eraseAll() {
        stopService(Intent(this, JarvisService::class.java))
        try {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("jarvis_master_v1")
        } catch (_: Exception) {}
        (getSystemService(android.app.ActivityManager::class.java)).clearApplicationUserData()   // wipes and closes the app
    }
    private fun dp(v: Float) = Ui.dp(this, v)

    private fun mono(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        typeface = if (bold) Ui.MONO_BOLD else Ui.MONO
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        val s = Settings(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            }
        Ui.applyInsets(col, dp(18f), dp(16f), dp(18f), dp(40f))

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(mono("◀ BACK", 11f, Ui.CYAN, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL, Ui.LINE, Ui.CYAN, 6f)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(76f), dp(36f)))
        top.addView(mono("   SYSTEM SETUP", 18f, Ui.TEXT, bold = true).apply { letterSpacing = 0.12f })
        col.addView(top)

        fun section(title: String, subtitle: String): LinearLayout {
            col.addView(mono("// $title", 12f, Ui.CYAN, bold = true).apply {
                letterSpacing = 0.12f; setPadding(dp(2f), dp(24f), 0, dp(2f))
            })
            col.addView(mono(subtitle, 10f, Ui.MUTED).apply { setPadding(dp(2f), 0, 0, dp(8f)) })
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.HudPanel(this@SettingsActivity)
                setPadding(dp(14f), dp(6f), dp(14f), dp(14f))
            }
            col.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return c
        }

        fun field(parent: LinearLayout, label: String, value: String, secret: Boolean = false, multi: Boolean = false): EditText {
            parent.addView(mono(label, 11f, Ui.TEXT).apply { setPadding(0, dp(12f), 0, dp(6f)); letterSpacing = 0.05f })
            val e = EditText(this).apply {
                setText(value); setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); textSize = 13f
                typeface = Ui.MONO
                background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL2, Ui.LINE, Ui.CYAN_DIM, 5f)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                inputType = when {
                    secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    else -> InputType.TYPE_CLASS_TEXT
                }
                if (multi) { minLines = 3; gravity = Gravity.TOP or Gravity.START }
                if (secret) hint = if (value.isNotBlank()) "•••• saved" else "paste key"
            }
            parent.addView(e, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return e
        }

        val keys = section("API KEYS", "Stored only on this phone")
        val gem = field(keys, "GEMINI KEY  [brain · FREE · aistudio.google.com]", s.geminiKey, secret = true)
        val ant = field(keys, "ANTHROPIC KEY  [brain · paid · optional, used instead of Gemini]", s.anthropicKey, secret = true)
        val oai = field(keys, "OPENAI KEY  [GPT · optional]", s.openaiKey, secret = true)
        val ele = field(keys, "ELEVENLABS KEY  [voice · optional]", s.elevenKey, secret = true)
        val vlk = field(keys, "VIRALENS KEY  [same key you use to open Viralens]", s.viralensKey, secret = true)

        // ---- Phone control ----
        val ctrl = section("PHONE CONTROL", "Lets Tejas open apps, call and message for you")
        fun ctrlButton(title: String, ok: () -> Boolean, open: () -> Unit) {
            val b = mono("", 12f, Ui.TEXT, bold = true).apply {
                setPadding(dp(4f), dp(14f), dp(4f), dp(14f))
                setOnClickListener { open() }
            }
            fun refresh() { val y = ok(); b.text = (if (y) "✓  " else "○  ") + title + (if (y) "" else "  — tap to turn on"); b.setTextColor(if (y) Ui.GREEN else Ui.TEXT) }
            refresh(); refreshers += { refresh() }
            ctrl.addView(b)
        }
        ctrlButton("Allow app control (open apps / calls from background)",
            { AndroidSettings.canDrawOverlays(this) }) {
            startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
        }
        ctrlButton("Read messages & mail (WhatsApp, SMS, Gmail, Instagram…)",
            { Inbox.enabled(this) }) {
            Toast.makeText(this, "Find Tejas in the list → turn it On", Toast.LENGTH_LONG).show()
            startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        ctrlButton("Calls, calendar & contacts access",
            { listOf(android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.READ_CALENDAR,
                android.Manifest.permission.WRITE_CALENDAR, android.Manifest.permission.READ_CONTACTS,
                android.Manifest.permission.CALL_PHONE).all { checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED } }) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.READ_CALENDAR,
                android.Manifest.permission.WRITE_CALENDAR, android.Manifest.permission.READ_CONTACTS,
                android.Manifest.permission.CALL_PHONE, android.Manifest.permission.SEND_SMS), 7)
        }
        ctrlButton("Auto-send (WhatsApp, Claude, ChatGPT) — Accessibility",
            { AutoSend.isEnabled(this) }) {
            Toast.makeText(this, "Installed apps → Tejas auto-send → On", Toast.LENGTH_LONG).show()
            startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        ctrl.addView(mono("If Samsung says \"Restricted setting\": App info → Tejas → ⋮ (top right) → Allow restricted settings, then try again.", 10f, Ui.MUTED).apply {
            setLineSpacing(0f, 1.25f); setPadding(dp(4f), dp(4f), dp(4f), 0)
        })

        // ---- Phone voice picker ----
        val pv = section("TEJAS VOICE", "Free Google Hindi voice · tap to hear the next one")
        val voiceBtn = mono("Loading voices…", 12f, Ui.TEXT, bold = true).apply { setPadding(dp(4f), dp(14f), dp(4f), dp(14f)) }
        pv.addView(voiceBtn)
        tts = TextToSpeech(this, TextToSpeech.OnInitListener { st ->
            if (st != TextToSpeech.SUCCESS) { voiceBtn.text = "Google voice not available"; return@OnInitListener }
            val t = tts ?: return@OnInitListener
            t.setLanguage(java.util.Locale("hi", "IN"))
            val list = Voice.hindiVoices(t)
            if (list.isEmpty()) { voiceBtn.text = "No Hindi voice — install Hindi in Google TTS settings"; return@OnInitListener }
            var idx = list.indexOfFirst { it.name == s.ttsVoice }.coerceAtLeast(0)
            fun show() { voiceBtn.text = "▶  Voice ${idx + 1} of ${list.size}   (${list[idx].name})" }
            show()
            voiceBtn.setOnClickListener {
                idx = (idx + 1) % list.size
                s.ttsVoice = list[idx].name; show()
                t.setVoice(list[idx]); t.setPitch(0.92f)
                t.speak("नमस्ते सर, मैं तेजस हूँ। बताइए, क्या करना है?", TextToSpeech.QUEUE_FLUSH, null, "test")
            }
        }, Voice.GOOGLE_TTS)

        val voice = section("VOICE + LANGUAGE", "ElevenLabs is optional — without it Tejas uses the Google voice above")
        val voiceId = field(voice, "ELEVENLABS VOICE ID", s.voiceId)
        val lang = field(voice, "SPEECH LANGUAGE  [hi-IN or en-IN]", s.language)
        val sens = field(voice, "\"TEJAS\" WAKE SENSITIVITY  [0.0 – 1.0 · higher wakes more easily]", s.sensitivity.toString())

        val brain = section("BRAIN", "Models and personality")
        val gmm = field(brain, "GEMINI MODEL", s.geminiModel)
        val cm = field(brain, "CLAUDE MODEL", s.claudeModel)
        val gm = field(brain, "GPT MODEL", s.gptModel)
        val pers = field(brain, "PERSONALITY", s.personality, multi = true)
        val rules = field(brain, "CUSTOM RULES  [Tejas can add these by voice too]", s.customRules, multi = true)

        col.addView(mono("SAVE CONFIGURATION", 13f, Ui.BG, bold = true).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.12f
            background = Ui.HudPanel(this@SettingsActivity, Ui.CYAN, Ui.CYAN, Ui.TEXT, 10f)
            setOnClickListener {
                s.anthropicKey = ant.text.toString()
                s.geminiKey = gem.text.toString(); s.geminiModel = gmm.text.toString()
                s.openaiKey = oai.text.toString(); s.elevenKey = ele.text.toString()
                s.viralensKey = vlk.text.toString()
                s.voiceId = voiceId.text.toString(); s.language = lang.text.toString()
                s.sensitivity = sens.text.toString().toFloatOrNull() ?: 0.5f
                s.claudeModel = cm.text.toString(); s.gptModel = gm.text.toString()
                s.personality = pers.text.toString(); s.customRules = rules.text.toString()
                Toast.makeText(this@SettingsActivity, "Saved. Restart Tejas to apply changes.", Toast.LENGTH_LONG).show()
                finish()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(52f)).apply { topMargin = dp(28f) })

        col.addView(mono("BATTERY: SET TEJAS TO UNRESTRICTED", 11f, Ui.CYAN, bold = true).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.08f
            background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL, Ui.LINE, Ui.CYAN, 8f)
            setOnClickListener { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)).apply { topMargin = dp(12f) })

        col.addView(mono("CHECK FOR UPDATES", 11f, Ui.AMBER, bold = true).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.08f
            background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL, Ui.LINE, Ui.AMBER, 8f)
            setOnClickListener { Updater.check(this@SettingsActivity, silent = false) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)).apply { topMargin = dp(12f) })

        // ---- Security ----
        val sec = section("SECURITY", "How Tejas protects your phone and data")
        sec.addView(mono(
            "✓ Fingerprint / face / PIN needed to open Tejas (re-locks 30 s after you leave)\n" +
            "✓ Keys, notes and to-dos encrypted with a hardware key that never leaves the phone\n" +
            "✓ No screenshots or screen recording of Tejas; hidden in the recent-apps view\n" +
            "✓ While the phone is locked, voice can't call, message, read messages, record or read your notes\n" +
            "✓ Reminder text hidden on the lock screen\n" +
            "✓ Wake word runs offline — audio is only sent out after you say \"Tejas\"\n" +
            "✓ HTTPS only · no backups · updates must be signed with Tejas's own key",
            10f, Ui.MUTED).apply { setLineSpacing(0f, 1.4f); setPadding(dp(4f), dp(10f), dp(4f), dp(6f)) })
        sec.addView(mono("LOCK TEJAS NOW", 12f, Ui.TEXT, bold = true).apply {
            setPadding(dp(4f), dp(14f), dp(4f), dp(8f))
            setOnClickListener { AppLock.lockNow(); finishAffinity() }
        })
        sec.addView(mono("ERASE ALL TEJAS DATA", 12f, Ui.RED, bold = true).apply {
            setPadding(dp(4f), dp(8f), dp(4f), dp(14f))
            setOnClickListener {
                android.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Erase everything?")
                    .setMessage("Deletes all keys, notes, to-dos, rules and settings from this phone. This can't be undone.")
                    .setPositiveButton("ERASE") { _, _ -> eraseAll() }
                    .setNegativeButton("CANCEL", null).show()
            }
        })

        val build = packageManager.getPackageInfo(packageName, 0).longVersionCode
        col.addView(mono("INSTALLED BUILD $build", 9f, Ui.MUTED).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(10f), 0, 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        setContentView(ScrollView(this).apply { background = Ui.GridBackground(this@SettingsActivity); addView(col) })
    }
}
package com.alok.jarvis

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup: keys, voice, language, models, personality, custom rules */
class SettingsActivity : SecureActivity() {
    private var tts: TextToSpeech? = null
    private val refreshers = mutableListOf<() -> Unit>()

    override fun onResume() { super.onResume(); refreshers.forEach { it() } }
    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }

    private fun eraseAll() {
        stopService(Intent(this, JarvisService::class.java))
        try {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("jarvis_master_v1")
        } catch (_: Exception) {}
        (getSystemService(android.app.ActivityManager::class.java)).clearApplicationUserData()   // wipes and closes the app
    }
    private fun dp(v: Float) = Ui.dp(this, v)

    private fun mono(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        typeface = if (bold) Ui.MONO_BOLD else Ui.MONO
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        val s = Settings(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            }
        Ui.applyInsets(col, dp(18f), dp(16f), dp(18f), dp(40f))

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(mono("◀ BACK", 11f, Ui.CYAN, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL, Ui.LINE, Ui.CYAN, 6f)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(76f), dp(36f)))
        top.addView(mono("   SYSTEM SETUP", 18f, Ui.TEXT, bold = true).apply { letterSpacing = 0.12f })
        col.addView(top)

        fun section(title: String, subtitle: String): LinearLayout {
            col.addView(mono("// $title", 12f, Ui.CYAN, bold = true).apply {
                letterSpacing = 0.12f; setPadding(dp(2f), dp(24f), 0, dp(2f))
            })
            col.addView(mono(subtitle, 10f, Ui.MUTED).apply { setPadding(dp(2f), 0, 0, dp(8f)) })
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.HudPanel(this@SettingsActivity)
                setPadding(dp(14f), dp(6f), dp(14f), dp(14f))
            }
            col.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return c
        }

        fun field(parent: LinearLayout, label: String, value: String, secret: Boolean = false, multi: Boolean = false): EditText {
            parent.addView(mono(label, 11f, Ui.TEXT).apply { setPadding(0, dp(12f), 0, dp(6f)); letterSpacing = 0.05f })
            val e = EditText(this).apply {
                setText(value); setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); textSize = 13f
                typeface = Ui.MONO
                background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL2, Ui.LINE, Ui.CYAN_DIM, 5f)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                inputType = when {
                    secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    else -> InputType.TYPE_CLASS_TEXT
                }
                if (multi) { minLines = 3; gravity = Gravity.TOP or Gravity.START }
                if (secret) hint = if (value.isNotBlank()) "•••• saved" else "paste key"
            }
            parent.addView(e, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return e
        }

        val keys = section("API KEYS", "Stored only on this phone")
        val gem = field(keys, "GEMINI KEY  [brain · FREE · aistudio.google.com]", s.geminiKey, secret = true)
        val ant = field(keys, "ANTHROPIC KEY  [brain · paid · optional, used instead of Gemini]", s.anthropicKey, secret = true)
        val oai = field(keys, "OPENAI KEY  [GPT · optional]", s.openaiKey, secret = true)
        val ele = field(keys, "ELEVENLABS KEY  [voice · optional]", s.elevenKey, secret = true)

        // ---- Phone control ----
        val ctrl = section("PHONE CONTROL", "Lets Tejas open apps, call and message for you")
        fun ctrlButton(title: String, ok: () -> Boolean, open: () -> Unit) {
            val b = mono("", 12f, Ui.TEXT, bold = true).apply {
                setPadding(dp(4f), dp(14f), dp(4f), dp(14f))
                setOnClickListener { open() }
            }
            fun refresh() { val y = ok(); b.text = (if (y) "✓  " else "○  ") + title + (if (y) "" else "  — tap to turn on"); b.setTextColor(if (y) Ui.GREEN else Ui.TEXT) }
            refresh(); refreshers += { refresh() }
            ctrl.addView(b)
        }
        ctrlButton("Allow app control (open apps / calls from background)",
            { AndroidSettings.canDrawOverlays(this) }) {
            startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
        }
        ctrlButton("WhatsApp auto-send (Accessibility → Tejas)",
            { AutoSend.isEnabled(this) }) {
            Toast.makeText(this, "Installed apps → Tejas WhatsApp auto-send → On", Toast.LENGTH_LONG).show()
            startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        ctrl.addView(mono("If Samsung says \"Restricted setting\": App info → Tejas → ⋮ (top right) → Allow restricted settings, then try again.", 10f, Ui.MUTED).apply {
            setLineSpacing(0f, 1.25f); setPadding(dp(4f), dp(4f), dp(4f), 0)
        })

        // ---- Phone voice picker ----
        val pv = section("TEJAS VOICE", "Free Google Hindi voice · tap to hear the next one")
        val voiceBtn = mono("Loading voices…", 12f, Ui.TEXT, bold = true).apply { setPadding(dp(4f), dp(14f), dp(4f), dp(14f)) }
        pv.addView(voiceBtn)
        tts = TextToSpeech(this, TextToSpeech.OnInitListener { st ->
            if (st != TextToSpeech.SUCCESS) { voiceBtn.text = "Google voice not available"; return@OnInitListener }
            val t = tts ?: return@OnInitListener
            t.setLanguage(java.util.Locale("hi", "IN"))
            val list = Voice.hindiVoices(t)
            if (list.isEmpty()) { voiceBtn.text = "No Hindi voice — install Hindi in Google TTS settings"; return@OnInitListener }
            var idx = list.indexOfFirst { it.name == s.ttsVoice }.coerceAtLeast(0)
            fun show() { voiceBtn.text = "▶  Voice ${idx + 1} of ${list.size}   (${list[idx].name})" }
            show()
            voiceBtn.setOnClickListener {
                idx = (idx + 1) % list.size
                s.ttsVoice = list[idx].name; show()
                t.setVoice(list[idx]); t.setPitch(0.92f)
                t.speak("नमस्ते सर, मैं तेजस हूँ। बताइए, क्या करना है?", TextToSpeech.QUEUE_FLUSH, null, "test")
            }
        }, Voice.GOOGLE_TTS)

        val voice = section("VOICE + LANGUAGE", "ElevenLabs is optional — without it Tejas uses the Google voice above")
        val voiceId = field(voice, "ELEVENLABS VOICE ID", s.voiceId)
        val lang = field(voice, "SPEECH LANGUAGE  [hi-IN or en-IN]", s.language)
        val sens = field(voice, "\"TEJAS\" WAKE SENSITIVITY  [0.0 – 1.0 · higher wakes more easily]", s.sensitivity.toString())

        val brain = section("BRAIN", "Models and personality")
        val gmm = field(brain, "GEMINI MODEL", s.geminiModel)
        val cm = field(brain, "CLAUDE MODEL", s.claudeModel)
        val gm = field(brain, "GPT MODEL", s.gptModel)
        val pers = field(brain, "PERSONALITY", s.personality, multi = true)
        val rules = field(brain, "CUSTOM RULES  [Tejas can add these by voice too]", s.customRules, multi = true)

        col.addView(mono("SAVE CONFIGURATION", 13f, Ui.BG, bold = true).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.12f
            background = Ui.HudPanel(this@SettingsActivity, Ui.CYAN, Ui.CYAN, Ui.TEXT, 10f)
            setOnClickListener {
                s.anthropicKey = ant.text.toString()
                s.geminiKey = gem.text.toString(); s.geminiModel = gmm.text.toString()
                s.openaiKey = oai.text.toString(); s.elevenKey = ele.text.toString()
                s.voiceId = voiceId.text.toString(); s.language = lang.text.toString()
                s.sensitivity = sens.text.toString().toFloatOrNull() ?: 0.5f
                s.claudeModel = cm.text.toString(); s.gptModel = gm.text.toString()
                s.personality = pers.text.toString(); s.customRules = rules.text.toString()
                Toast.makeText(this@SettingsActivity, "Saved. Restart Tejas to apply changes.", Toast.LENGTH_LONG).show()
                finish()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(52f)).apply { topMargin = dp(28f) })

        col.addView(mono("BATTERY: SET TEJAS TO UNRESTRICTED", 11f, Ui.CYAN, bold = true).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.08f
            background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL, Ui.LINE, Ui.CYAN, 8f)
            setOnClickListener { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)).apply { topMargin = dp(12f) })

        col.addView(mono("CHECK FOR UPDATES", 11f, Ui.AMBER, bold = true).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.08f
            background = Ui.HudPanel(this@SettingsActivity, Ui.PANEL, Ui.LINE, Ui.AMBER, 8f)
            setOnClickListener { Updater.check(this@SettingsActivity, silent = false) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)).apply { topMargin = dp(12f) })

        // ---- Security ----
        val sec = section("SECURITY", "How Tejas protects your phone and data")
        sec.addView(mono(
            "✓ Fingerprint / face / PIN needed to open Tejas (re-locks 30 s after you leave)\n" +
            "✓ Keys, notes and to-dos encrypted with a hardware key that never leaves the phone\n" +
            "✓ No screenshots or screen recording of Tejas; hidden in the recent-apps view\n" +
            "✓ While the phone is locked, voice can't call, message, open apps or read your notes\n" +
            "✓ Reminder text hidden on the lock screen\n" +
            "✓ Wake word runs offline — audio is only sent out after you say \"Tejas\"\n" +
            "✓ HTTPS only · no backups · updates must be signed with Tejas's own key",
            10f, Ui.MUTED).apply { setLineSpacing(0f, 1.4f); setPadding(dp(4f), dp(10f), dp(4f), dp(6f)) })
        sec.addView(mono("LOCK TEJAS NOW", 12f, Ui.TEXT, bold = true).apply {
            setPadding(dp(4f), dp(14f), dp(4f), dp(8f))
            setOnClickListener { AppLock.lockNow(); finishAffinity() }
        })
        sec.addView(mono("ERASE ALL TEJAS DATA", 12f, Ui.RED, bold = true).apply {
            setPadding(dp(4f), dp(8f), dp(4f), dp(14f))
            setOnClickListener {
                android.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Erase everything?")
                    .setMessage("Deletes all keys, notes, to-dos, rules and settings from this phone. This can't be undone.")
                    .setPositiveButton("ERASE") { _, _ -> eraseAll() }
                    .setNegativeButton("CANCEL", null).show()
            }
        })

        val build = packageManager.getPackageInfo(packageName, 0).longVersionCode
        col.addView(mono("INSTALLED BUILD $build", 9f, Ui.MUTED).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(10f), 0, 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        setContentView(ScrollView(this).apply { background = Ui.GridBackground(this@SettingsActivity); addView(col) })
    }
}
