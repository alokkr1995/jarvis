package com.alok.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * हमेशा चलने वाली service:
 * "Tejas" सुनो → beep → आपकी बात सुनो → Claude → जवाब बोलो → follow-up सुनो → वापस wake word।
 */
class JarvisService : Service() {

    companion object {
        var instance: JarvisService? = null
        var logListener: ((String) -> Unit)? = null
        var stateListener: ((String) -> Unit)? = null
        var chatListener: ((Boolean, String) -> Unit)? = null
        var currentState = "off"
        fun setState(s: String) {
            currentState = s
            Handler(Looper.getMainLooper()).post { stateListener?.invoke(s) }
        }
        fun chat(fromUser: Boolean, text: String) {
            Handler(Looper.getMainLooper()).post { chatListener?.invoke(fromUser, text) }
        }
        fun log(msg: String) {
            Handler(Looper.getMainLooper()).post { logListener?.invoke(msg) }
        }
        private const val CHANNEL = "jarvis_service"
        const val ACTION_STOP_MEETING = "com.alok.jarvis.STOP_MEETING"
        const val ACTION_START_MEETING = "com.alok.jarvis.START_MEETING"
        private val STOP_WORDS = listOf("बस", "bas", "thank you", "थैंक यू", "धन्यवाद", "stop", "रहने दो", "chup")
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: Settings
    private lateinit var brain: Brain
    private lateinit var voice: Voice
    private var wake: WakeWord? = null
    private var recognizer: SpeechRecognizer? = null
    private var inSession = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        brain = Brain(this)
        voice = Voice(this)
        Reminders.ensureChannel(this)
        startAsForeground()
        startWakeWord()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
        if (Meeting.isRecording) {
            val stop = PendingIntent.getService(this, 2, Intent(this, JarvisService::class.java).setAction(ACTION_STOP_MEETING),
                PendingIntent.FLAG_IMMUTABLE)
            b.setContentTitle("● Recording meeting").setContentText("Tap Stop when the meeting ends")
                .setUsesChronometer(true).setWhen(System.currentTimeMillis() - Meeting.elapsedSec() * 1000)
                .addAction(Notification.Action.Builder(null, "Stop & make MoM", stop).build())
        } else {
            b.setContentTitle("Tejas is online").setContentText("Say \"Tejas\" anytime")
        }
        return b.build()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Tejas online", NotificationManager.IMPORTANCE_LOW))
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }
    }

    fun refreshNotification() {
        main.post {
            try { getSystemService(NotificationManager::class.java).notify(1, buildNotification()) } catch (_: Exception) {}
            setState(currentState)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_MEETING -> Thread { val r = Meeting.stop(this); chat(false, r) }.start()
            ACTION_START_MEETING -> Thread { val r = Meeting.start(this, intent.getStringExtra("title") ?: ""); chat(false, r) }.start()
        }
        return START_STICKY
    }

    /** Speak something on Tejas's own initiative (e.g. MoM ready) — only when idle and the phone is unlocked */
    fun announce(text: String) {
        main.post {
            chat(false, text)
            if (inSession || AppLock.phoneLocked(this)) return@post
            inSession = true
            stopWakeWord()
            setState("speaking")
            voice.speak(text) { inSession = false; startWakeWord() }
        }
    }

    // ---------- Wake word ----------
    private fun startWakeWord() {
        if (inSession) return
        try {
            if (wake == null) {
                wake = WakeWord(this, settings.sensitivity) { main.post { onWake() } }
            }
            wake?.start()
            setState("idle")
            log("Listening for \"Tejas\"")
        } catch (e: Exception) {
            log("Wake word unavailable (${e.message}) — tap the orb to talk")
            setState("idle")
        }
    }

    private fun stopWakeWord() {
        try { wake?.stop() } catch (_: Exception) {}
    }

    private fun onWake() {
        if (inSession) return
        inSession = true
        stopWakeWord()
        brain.resetSession()
        log("Wake word detected")
        ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        main.postDelayed({ listen() }, 350)
    }

    // ---------- Speech → text ----------
    private fun listen() {
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) endSession() else handleUserText(text)
            }
            override fun onError(error: Int) {
                log("No speech (code $error)")
                endSession()
            }
            override fun onReadyForSpeech(params: Bundle?) { setState("listening"); log("Listening") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.language)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        r.startListening(i)
    }

    private fun handleUserText(text: String) {
        log("User: $text")
        chat(true, text)
        val lower = text.lowercase().trim()
        val aboutMeeting = listOf("meeting", "मीटिंग", "record", "रिकॉर्ड").any { lower.contains(it) }
        if (!aboutMeeting && lower.split(" ").size <= 3 && STOP_WORDS.any { lower == it || lower.endsWith(it) }) {
            voice.speak("ठीक है सर।") { endSession() }
            return
        }
        setState("thinking")
        Thread {
            val reply = try { brain.ask(text) } catch (e: Exception) {
                log("Error: ${e.message}"); "सर, अभी इंटरनेट से जुड़ने में दिक्कत आ रही है।"
            }
            main.post {
                log("Tejas: $reply")
                chat(false, reply)
                setState("speaking")
                voice.speak(reply) { listen() }   // जवाब के बाद follow-up सुनो
            }
        }.start()
    }

    private fun endSession() {
        recognizer?.destroy(); recognizer = null
        inSession = false
        main.postDelayed({ startWakeWord() }, 300)
    }

    /** Orb पर tap = "Tejas" बोलने जैसा */
    fun manualWake() = onWake()

    /** Typed message (app screen से test करने के लिए) */
    fun askTyped(text: String) {
        if (inSession) return
        inSession = true
        stopWakeWord()
        handleUserText(text)
    }

    /** Reminder का समय होने पर बोलकर बताना */
    fun speakReminder(text: String?) {
        if (inSession) return
        inSession = true
        stopWakeWord()
        setState("speaking")
        if (text != null) chat(false, "REMINDER: $text")
        voice.speak(if (text != null) "सर, रिमाइंडर: $text" else "सर, आपका एक रिमाइंडर है। फ़ोन अनलॉक करके देख लीजिए।") { inSession = false; startWakeWord() }
    }

    override fun onDestroy() {
        instance = null
        setState("off")
        recognizer?.destroy()
        if (Meeting.isRecording) try { Meeting.stop(this) } catch (_: Exception) {}
        try { wake?.close() } catch (_: Exception) {}
        voice.shutdown()
        super.onDestroy()
    }
}
package com.alok.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * हमेशा चलने वाली service:
 * "Tejas" सुनो → beep → आपकी बात सुनो → Claude → जवाब बोलो → follow-up सुनो → वापस wake word।
 */
class JarvisService : Service() {

    companion object {
        var instance: JarvisService? = null
        var logListener: ((String) -> Unit)? = null
        var stateListener: ((String) -> Unit)? = null
        var chatListener: ((Boolean, String) -> Unit)? = null
        var currentState = "off"
        fun setState(s: String) {
            currentState = s
            Handler(Looper.getMainLooper()).post { stateListener?.invoke(s) }
        }
        fun chat(fromUser: Boolean, text: String) {
            Handler(Looper.getMainLooper()).post { chatListener?.invoke(fromUser, text) }
        }
        fun log(msg: String) {
            Handler(Looper.getMainLooper()).post { logListener?.invoke(msg) }
        }
        private const val CHANNEL = "jarvis_service"
        private val STOP_WORDS = listOf("बस", "bas", "thank you", "थैंक यू", "धन्यवाद", "stop", "रहने दो", "chup")
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: Settings
    private lateinit var brain: Brain
    private lateinit var voice: Voice
    private var wake: WakeWord? = null
    private var recognizer: SpeechRecognizer? = null
    private var inSession = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        brain = Brain(this)
        voice = Voice(this)
        Reminders.ensureChannel(this)
        startAsForeground()
        startWakeWord()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Tejas online", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Tejas is online")
            .setContentText("Say \"Tejas\" anytime")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }
    }

    // ---------- Wake word ----------
    private fun startWakeWord() {
        if (inSession) return
        try {
            if (wake == null) {
                wake = WakeWord(this, settings.sensitivity) { main.post { onWake() } }
            }
            wake?.start()
            setState("idle")
            log("Listening for \"Tejas\"")
        } catch (e: Exception) {
            log("Wake word unavailable (${e.message}) — tap the orb to talk")
            setState("idle")
        }
    }

    private fun stopWakeWord() {
        try { wake?.stop() } catch (_: Exception) {}
    }

    private fun onWake() {
        if (inSession) return
        inSession = true
        stopWakeWord()
        brain.resetSession()
        log("Wake word detected")
        ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        main.postDelayed({ listen() }, 350)
    }

    // ---------- Speech → text ----------
    private fun listen() {
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) endSession() else handleUserText(text)
            }
            override fun onError(error: Int) {
                log("No speech (code $error)")
                endSession()
            }
            override fun onReadyForSpeech(params: Bundle?) { setState("listening"); log("Listening") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.language)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        r.startListening(i)
    }

    private fun handleUserText(text: String) {
        log("User: $text")
        chat(true, text)
        val lower = text.lowercase().trim()
        if (STOP_WORDS.any { lower == it || lower.endsWith(it) }) {
            voice.speak("ठीक है सर।") { endSession() }
            return
        }
        setState("thinking")
        Thread {
            val reply = try { brain.ask(text) } catch (e: Exception) {
                log("Error: ${e.message}"); "सर, अभी इंटरनेट से जुड़ने में दिक्कत आ रही है।"
            }
            main.post {
                log("Tejas: $reply")
                chat(false, reply)
                setState("speaking")
                voice.speak(reply) { listen() }   // जवाब के बाद follow-up सुनो
            }
        }.start()
    }

    private fun endSession() {
        recognizer?.destroy(); recognizer = null
        inSession = false
        main.postDelayed({ startWakeWord() }, 300)
    }

    /** Orb पर tap = "Tejas" बोलने जैसा */
    fun manualWake() = onWake()

    /** Typed message (app screen से test करने के लिए) */
    fun askTyped(text: String) {
        if (inSession) return
        inSession = true
        stopWakeWord()
        handleUserText(text)
    }

    /** Reminder का समय होने पर बोलकर बताना */
    fun speakReminder(text: String?) {
        if (inSession) return
        inSession = true
        stopWakeWord()
        setState("speaking")
        if (text != null) chat(false, "REMINDER: $text")
        voice.speak(if (text != null) "सर, रिमाइंडर: $text" else "सर, आपका एक रिमाइंडर है। फ़ोन अनलॉक करके देख लीजिए।") { inSession = false; startWakeWord() }
    }

    override fun onDestroy() {
        instance = null
        setState("off")
        recognizer?.destroy()
        try { wake?.close() } catch (_: Exception) {}
        voice.shutdown()
        super.onDestroy()
    }
}
