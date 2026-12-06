package com.alok.jarvis

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Meeting recorder: the same microphone stream the wake word listens to is written to a WAV file.
 * When it stops, Gemini (free key) turns the audio into transcript + minutes of meeting + action items.
 */
object Meeting {
    class Rec(val title: String, val file: File, val raf: RandomAccessFile, val started: Long) { @Volatile var bytes = 0L }

    @Volatile var active: Rec? = null
    private const val SR = 16000
    private const val MAX_BYTES = 2L * 60 * 60 * SR * 2   // 2 hours

    val isRecording get() = active != null
    fun elapsedSec(): Long = active?.let { (System.currentTimeMillis() - it.started) / 1000 } ?: 0

    private fun dir(c: Context) = File(c.filesDir, "meetings").apply { mkdirs() }

    private fun header(dataLen: Long): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt((36 + dataLen).toInt()); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(SR); b.putInt(SR * 2)
        b.putShort(2); b.putShort(16); b.put("data".toByteArray()); b.putInt(dataLen.toInt())
        return b.array()
    }

    @Synchronized
    fun start(c: Context, title: String): String {
        if (active != null) return "Already recording '${active!!.title}' (${elapsedSec() / 60} min so far)"
        if (JarvisService.instance == null) return "Tejas must be switched on to record"
        val f = File(dir(c), "m${System.currentTimeMillis()}.wav")
        val raf = RandomAccessFile(f, "rw")
        raf.write(header(0))
        active = Rec(title.ifBlank { "Meeting" }, f, raf, System.currentTimeMillis())
        Store(c).log("meeting", "Started recording: ${active!!.title}")
        JarvisService.instance?.refreshNotification()
        return "Recording started: '${active!!.title}'. Say 'Tejas, meeting khatam' or tap Stop to finish."
    }

    /** Called by the wake-word audio thread for every chunk of mic audio */
    fun write(pcm: ShortArray, n: Int) {
        val r = active ?: return
        if (r.bytes >= MAX_BYTES) return
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) bb.putShort(pcm[i])
        synchronized(r) { try { r.raf.write(bb.array()); r.bytes += n * 2 } catch (_: Exception) {} }
    }

    @Synchronized
    fun stop(c: Context): String {
        val r = active ?: return "No meeting is being recorded right now"
        active = null
        synchronized(r) { try { r.raf.seek(0); r.raf.write(header(r.bytes)); r.raf.close() } catch (_: Exception) {} }
        JarvisService.instance?.refreshNotification()
        val mins = ((System.currentTimeMillis() - r.started) / 60000).coerceAtLeast(1)
        if (r.bytes < SR * 2 * 5) { r.file.delete(); return "Recording was too short — nothing saved" }
        Store(c).log("meeting", "Stopped recording: ${r.title} ($mins min)")
        Thread { process(c.applicationContext, r.title, r.file, r.started, mins.toInt()) }.start()
        return "Recording stopped ($mins min). The minutes of meeting will be ready in a few minutes — I'll tell you."
    }

    // ---------------- Gemini: audio → transcript + MoM ----------------
    private fun process(c: Context, title: String, f: File, started: Long, mins: Int) {
        val s = Settings(c)
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(Date(started))
        try {
            if (s.geminiKey.isBlank()) throw RuntimeException("Gemini key missing")
            val fileObj = upload(s.geminiKey, f)
            val name = fileObj.getString("name"); val uri = fileObj.getString("uri")
            waitActive(s.geminiKey, name)
            val prompt = """
This is an audio recording of a work meeting of Alok (TVF / his channels). People may speak Hindi, English or Hinglish.
Return ONLY JSON:
{"title": short meeting title (use "$title" if nothing better),
 "summary": 4-6 sentence summary in simple Hinglish (Devanagari for Hindi words is fine),
 "key_points": [..], "decisions": [..],
 "action_items": [{"task": "...", "owner": "name or 'Alok'", "due": "date/time if said, else ''"}],
 "people": [names mentioned],
 "transcript": full transcript with speaker labels like "Speaker 1:" (keep the original language)}
""".trim()
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                    .put(JSONObject().put("file_data", JSONObject().put("mime_type", "audio/wav").put("file_uri", uri)))
                    .put(JSONObject().put("text", prompt)))))
                .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("maxOutputTokens", 60000))
            var resp: JSONObject? = null
            for (model in listOf("gemini-flash-latest", Brain.FALLBACK)) {
                try {
                    resp = Http.postJson("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
                        mapOf("x-goog-api-key" to s.geminiKey), body, 600_000); break
                } catch (e: Exception) { if (model == Brain.FALLBACK) throw e }
            }
            val parts = resp!!.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            val sb = StringBuilder()
            for (i in 0 until parts.length()) { val p = parts.getJSONObject(i); if (!p.optBoolean("thought")) sb.append(p.optString("text")) }
            val txt = sb.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val m = JSONObject(txt)
            try { delete(s.geminiKey, name) } catch (_: Exception) {}

            val store = Store(c)
            val meeting = JSONObject().put("title", m.optString("title", title).ifBlank { title }).put("date", date).put("minutes", mins)
                .put("summary", m.optString("summary")).put("key_points", m.optJSONArray("key_points") ?: JSONArray())
                .put("decisions", m.optJSONArray("decisions") ?: JSONArray())
                .put("action_items", m.optJSONArray("action_items") ?: JSONArray())
                .put("people", m.optJSONArray("people") ?: JSONArray())
                .put("transcript", m.optString("transcript"))
            val id = store.addMeeting(meeting)
            val items = meeting.getJSONArray("action_items")
            for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                val owner = it.optString("owner")
                store.addTodo("meetings", it.optString("task") + if (owner.isNotBlank() && !owner.equals("Alok", true)) " ($owner)" else "",
                    it.optString("due").ifBlank { null })
            }
            store.log("meeting", "MoM ready: ${meeting.getString("title")} — ${items.length()} action items")
            f.delete()   // audio not kept once the MoM is saved
            notify(c, "MoM ready: ${meeting.getString("title")}", m.optString("summary").take(200))
            JarvisService.instance?.announce("सर, मीटिंग की MoM तैयार है। ${items.length()} action items to-do list में डाल दिए हैं। मीटिंग नंबर $id।")
        } catch (e: Exception) {
            Store(c).log("meeting", "MoM failed for $title: ${e.message}")
            notify(c, "Meeting MoM failed", "Audio is saved. Say 'Tejas, pending meetings process karo' to try again. (${e.message?.take(80)})")
        }
    }

    /** Retry any recordings whose MoM failed earlier */
    fun processPending(c: Context): String {
        val files = dir(c).listFiles { f -> f.name.endsWith(".wav") }?.filter { active?.file != it } ?: emptyList()
        if (files.isEmpty()) return "No pending recordings"
        files.forEach { f ->
            val started = f.name.removePrefix("m").removeSuffix(".wav").toLongOrNull() ?: f.lastModified()
            Thread { process(c.applicationContext, "Meeting", f, started, (f.length() / (SR * 2) / 60).toInt().coerceAtLeast(1)) }.start()
        }
        return "Processing ${files.size} pending recording(s) — I'll tell you when the MoM is ready."
    }

    private fun notify(c: Context, title: String, text: String) {
        Reminders.ensureChannel(c)
        val n = Notification.Builder(c, Reminders.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        c.getSystemService(NotificationManager::class.java).notify(title.hashCode(), n)
    }

    // ---- Gemini File API (resumable upload) ----
    private fun upload(key: String, f: File): JSONObject {
        val start = URL("https://generativelanguage.googleapis.com/upload/v1beta/files").openConnection() as HttpURLConnection
        start.requestMethod = "POST"; start.doOutput = true; start.connectTimeout = 20000; start.readTimeout = 60000
        start.setRequestProperty("x-goog-api-key", key)
        start.setRequestProperty("X-Goog-Upload-Protocol", "resumable")
        start.setRequestProperty("X-Goog-Upload-Command", "start")
        start.setRequestProperty("X-Goog-Upload-Header-Content-Length", f.length().toString())
        start.setRequestProperty("X-Goog-Upload-Header-Content-Type", "audio/wav")
        start.setRequestProperty("Content-Type", "application/json")
        start.outputStream.use { it.write(JSONObject().put("file", JSONObject().put("display_name", f.name)).toString().toByteArray()) }
        if (start.responseCode !in 200..299) throw RuntimeException("upload start HTTP ${start.responseCode}")
        val upUrl = start.getHeaderField("X-Goog-Upload-URL") ?: throw RuntimeException("no upload URL")
        start.disconnect()
        require(upUrl.startsWith("https://"))

        val up = URL(upUrl).openConnection() as HttpURLConnection
        up.requestMethod = "POST"; up.doOutput = true; up.connectTimeout = 20000; up.readTimeout = 300000
        up.setFixedLengthStreamingMode(f.length())
        up.setRequestProperty("X-Goog-Upload-Offset", "0")
        up.setRequestProperty("X-Goog-Upload-Command", "upload, finalize")
        up.outputStream.use { out -> f.inputStream().use { it.copyTo(out, 64 * 1024) } }
        val code = up.responseCode
        val data = (if (code in 200..299) up.inputStream else up.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        up.disconnect()
        if (code !in 200..299) throw RuntimeException("upload HTTP $code ${String(data).take(200)}")
        return JSONObject(String(data)).getJSONObject("file")
    }

    private fun waitActive(key: String, name: String) {
        repeat(60) {
            val c = URL("https://generativelanguage.googleapis.com/v1beta/$name").openConnection() as HttpURLConnection
            c.setRequestProperty("x-goog-api-key", key)
            val st = try { JSONObject(c.inputStream.use { String(it.readBytes()) }).optString("state") } finally { c.disconnect() }
            if (st == "ACTIVE") return
            if (st == "FAILED") throw RuntimeException("Gemini could not read the audio")
            Thread.sleep(3000)
        }
        throw RuntimeException("Gemini took too long to read the audio")
    }

    private fun delete(key: String, name: String) {
        val c = URL("https://generativelanguage.googleapis.com/v1beta/$name").openConnection() as HttpURLConnection
        c.requestMethod = "DELETE"; c.setRequestProperty("x-goog-api-key", key)
        c.responseCode; c.disconnect()
    }
}
