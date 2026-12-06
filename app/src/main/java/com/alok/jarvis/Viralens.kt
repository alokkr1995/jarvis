package com.alok.jarvis

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Reads Alok's Viralens dashboard data (same encrypted file the Viralens app uses). */
object Viralens {
    private const val URL_DATA = "https://alokkr1995.github.io/viralens/data.enc.json"
    private var keyCache: Pair<String, ByteArray>? = null   // salt+pass → derived key
    @Volatile private var dataCache: Pair<Long, JSONObject>? = null

    private fun derive(pass: String, salt: ByteArray, iter: Int): ByteArray {
        val id = Base64.encodeToString(salt, Base64.NO_WRAP) + "|" + pass.hashCode() + "|" + iter
        keyCache?.let { if (it.first == id) return it.second }
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pass.toCharArray(), salt, iter, 256)).encoded
        keyCache = id to k
        return k
    }

    /** Full decrypted Viralens data (cached for 10 minutes) */
    fun data(c: Context, force: Boolean = false): JSONObject {
        val cached = dataCache
        if (!force && cached != null && System.currentTimeMillis() - cached.first < 10 * 60_000) return cached.second
        val pass = Settings(c).viralensKey
        if (pass.isBlank()) throw IllegalStateException("Viralens key is not set in Tejas Settings")
        val con = URL("$URL_DATA?t=${System.currentTimeMillis() / 60000}").openConnection() as HttpURLConnection
        con.connectTimeout = 15000; con.readTimeout = 30000
        val blob = try { JSONObject(con.inputStream.use { String(it.readBytes()) }) } finally { con.disconnect() }
        val salt = Base64.decode(blob.getString("salt"), Base64.DEFAULT)
        val key = derive(pass, salt, blob.optInt("iter", 250000))
        val iv = Base64.decode(blob.getString("iv"), Base64.DEFAULT)
        val ct = Base64.decode(blob.getString("ct"), Base64.DEFAULT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val z = try { cipher.doFinal(ct) } catch (e: Exception) { throw IllegalStateException("Wrong Viralens key") }
        val inf = Inflater(); inf.setInput(z)
        val out = ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
        while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && inf.needsInput()) break; out.write(buf, 0, n) }
        inf.end()
        val d = JSONObject(String(out.toByteArray(), Charsets.UTF_8))
        dataCache = System.currentTimeMillis() to d
        return d
    }

    fun todayViews(c: Context): Int? = try { data(c).optJSONObject("today")?.optInt("views") } catch (_: Exception) { null }

    /** Compact report for the brain (keeps tokens small) */
    fun report(c: Context, query: String): String = try {
        val d = data(c, force = true)
        val r = JSONObject().put("updated", d.optString("updated"))
        r.put("totals", d.optJSONObject("totals"))
        d.optJSONObject("today")?.let { t ->
            val posted = JSONArray()
            t.optJSONArray("posted")?.let { p -> for (i in 0 until minOf(p.length(), 6)) posted.put(p.opt(i)) }
            r.put("today", JSONObject().put("views", t.optInt("views")).put("yesterday", t.optInt("yesterday"))
                .put("byPlatform", t.optJSONObject("byPlatform")).put("followersGained", t.optJSONObject("followers"))
                .put("posted", posted))
        }
        r.put("benchmarks", d.optJSONObject("benchmarks"))
        val pieces = d.optJSONArray("pieces") ?: JSONArray()
        val q = query.trim().lowercase()
        val list = (0 until pieces.length()).map { pieces.getJSONObject(it) }
        fun brief(p: JSONObject) = JSONObject().put("title", p.optString("title")).put("date", p.optString("date").take(10))
            .put("series", p.optString("series")).put("views", p.optInt("views")).put("today", p.optInt("today"))
            .put("likes", p.optInt("likes")).put("shares", p.optInt("shares")).put("saves", p.optInt("saves"))
            .put("verdict", p.optString("verdict")).put("vsMedian", p.optDouble("vsMedian", 0.0))
            .put("why", p.optJSONArray("why") ?: JSONArray())
        if (q.isNotBlank() && q != "today" && q != "summary") {
            val hits = JSONArray()
            list.filter { it.optString("title").lowercase().contains(q) || it.optString("series").lowercase().contains(q) }
                .take(8).forEach { hits.put(brief(it)) }
            r.put("matches", hits)
        }
        val week = list.filter { it.optString("date") >= java.time.LocalDate.now().minusDays(7).toString() }
        r.put("top_this_week", JSONArray().apply { week.sortedByDescending { it.optInt("views") }.take(5).forEach { put(brief(it)) } })
        r.put("weak_this_week", JSONArray().apply { week.filter { it.optString("verdict") != "early" }
            .sortedBy { it.optDouble("vsMedian", 0.0) }.take(3).forEach { put(brief(it)) } })
        r.put("series", JSONArray().apply { d.optJSONArray("series")?.let { s -> for (i in 0 until s.length()) {
            val x = s.getJSONObject(i); put(JSONObject().put("name", x.optString("name")).put("pieces", x.optInt("pieces"))
                .put("views", x.optInt("views")).put("median", x.optInt("median")))
        } } })
        val comments = d.optJSONArray("comments") ?: JSONArray()
        var unreplied = 0; for (i in 0 until comments.length()) if (!comments.getJSONObject(i).optBoolean("replied")) unreplied++
        r.put("unreplied_comments", unreplied)
        r.put("brand_mails", (d.optJSONArray("brands") ?: JSONArray()).length())
        r.put("alerts", JSONArray().apply { d.optJSONArray("mails")?.let { m -> for (i in 0 until minOf(m.length(), 5)) {
            val x = m.getJSONObject(i); put(JSONObject().put("from", x.optString("from")).put("subject", x.optString("subject"))
                .put("date", x.optString("date").take(10)).put("kind", x.optString("kind")))
        } } })
        r.toString()
    } catch (e: IllegalStateException) {
        "Viralens: ${e.message}. Ask Alok to put his Viralens key in Tejas → Settings → Viralens key."
    } catch (e: Exception) {
        "Viralens data could not be loaded right now (${e.message})"
    }
}
