package com.alok.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Everything Tejas remembers — notes, to-dos, reminders, meetings (MoM) and a log of the work it did —
 * in one encrypted file on the phone.
 */
class Store(context: Context) {
    companion object { private val LOCK = Any() }

    private val file = File(context.filesDir, "jarvis_data.bin")
    private val legacy = File(context.filesDir, "jarvis_data.json")   // old plain-text file

    private fun load(): JSONObject {
        if (legacy.exists()) {   // migrate once to the encrypted file, then wipe the plain copy
            val o = try { JSONObject(legacy.readText()) } catch (_: Exception) { null }
            if (o != null) save(o)
            legacy.writeBytes(ByteArray(legacy.length().toInt()))
            legacy.delete()
        }
        val text = if (file.exists()) Crypto.readFile(file) else null
        val o = text?.let { try { JSONObject(it) } catch (_: Exception) { null } } ?: JSONObject()
        for (k in listOf("notes", "todos", "reminders", "meetings", "log")) if (!o.has(k)) o.put(k, JSONArray())
        if (!o.has("next_id")) o.put("next_id", 1)
        return o
    }

    private fun save(o: JSONObject) = Crypto.writeFile(file, o.toString())

    private fun nextId(o: JSONObject): Int {
        val id = o.optInt("next_id", 1)
        o.put("next_id", id + 1)
        return id
    }

    private fun <T> tx(block: (JSONObject) -> T): T = synchronized(LOCK) { block(load()) }
    private fun <T> write(block: (JSONObject) -> T): T = synchronized(LOCK) { val o = load(); val r = block(o); save(o); r }

    private fun trim(a: JSONArray, max: Int) { while (a.length() > max) a.remove(0) }
    private fun day(ms: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date(ms))
    private fun stamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(Date(ms))

    // ---------------- Work log ----------------
    fun log(kind: String, text: String) = write { o ->
        val a = o.getJSONArray("log")
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("kind", kind).put("text", text.take(300)))
        trim(a, 3000)
    }

    fun workLog(days: Int): String = tx { o ->
        val since = System.currentTimeMillis() - days.coerceIn(1, 60) * 86_400_000L
        val a = o.getJSONArray("log"); val out = JSONArray()
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            if (e.getLong("t") >= since) out.put(JSONObject().put("time", stamp(e.getLong("t")))
                .put("kind", e.getString("kind")).put("text", e.getString("text")))
        }
        if (out.length() == 0) "No activity logged in the last $days day(s)" else out.toString()
    }

    fun todayCount(): Int = tx { o ->
        val today = day(System.currentTimeMillis()); val a = o.getJSONArray("log"); var n = 0
        for (i in 0 until a.length()) if (day(a.getJSONObject(i).getLong("t")) == today) n++
        n
    }

    // ---------------- Notes ----------------
    fun addNote(text: String, tag: String): String = write { o ->
        val id = nextId(o)
        o.getJSONArray("notes").put(JSONObject().put("id", id).put("text", text).put("tag", tag)
            .put("time", System.currentTimeMillis()))
        "Note #$id saved (tag: $tag)"
    }

    fun searchNotes(query: String): String = tx { o ->
        val notes = o.getJSONArray("notes"); val q = query.lowercase(); val out = JSONArray()
        for (i in notes.length() - 1 downTo 0) {
            val n = notes.getJSONObject(i)
            if (q.isBlank() || n.getString("text").lowercase().contains(q) || n.getString("tag").lowercase().contains(q)) out.put(n)
            if (out.length() >= 20) break
        }
        if (out.length() == 0) "No notes found" else out.toString()
    }

    fun notesCount(): Int = tx { it.getJSONArray("notes").length() }

    // ---------------- To-dos ----------------
    fun addTodo(list: String, text: String, due: String?): String = write { o ->
        val id = nextId(o)
        o.getJSONArray("todos").put(JSONObject().put("id", id).put("list", list.lowercase()).put("text", text)
            .put("due", due ?: "").put("done", false).put("created", System.currentTimeMillis()))
        "Task #$id added to '$list'"
    }

    fun listTodos(list: String?, includeDone: Boolean): String = tx { o ->
        val todos = o.getJSONArray("todos"); val out = JSONArray()
        for (i in 0 until todos.length()) {
            val t = todos.getJSONObject(i)
            if (!includeDone && t.getBoolean("done")) continue
            if (!list.isNullOrBlank() && t.getString("list") != list.lowercase()) continue
            out.put(t)
        }
        if (out.length() == 0) "No pending tasks" else out.toString()
    }

    fun pendingCount(): Int = tx { o ->
        val todos = o.getJSONArray("todos"); var n = 0
        for (i in 0 until todos.length()) if (!todos.getJSONObject(i).getBoolean("done")) n++
        n
    }

    fun completeTodo(id: Int): String = write { o ->
        val todos = o.getJSONArray("todos")
        var r = "Task #$id not found"
        for (i in 0 until todos.length()) {
            val t = todos.getJSONObject(i)
            if (t.getInt("id") == id) {
                t.put("done", true).put("doneAt", System.currentTimeMillis()); r = "Task #$id done: ${t.getString("text")}"
            }
        }
        r
    }

    // ---------------- Reminders (for listing; the alarm itself lives in AlarmManager) ----------------
    fun addReminder(text: String, at: Long) = write { o ->
        val a = o.getJSONArray("reminders")
        a.put(JSONObject().put("text", text).put("at", at))
        // drop reminders older than a week
        val keep = JSONArray(); val cut = System.currentTimeMillis() - 7 * 86_400_000L
        for (i in 0 until a.length()) if (a.getJSONObject(i).getLong("at") > cut) keep.put(a.getJSONObject(i))
        o.put("reminders", keep)
    }

    fun upcomingReminders(): String = tx { o ->
        val a = o.getJSONArray("reminders"); val now = System.currentTimeMillis(); val out = JSONArray()
        for (i in 0 until a.length()) {
            val r = a.getJSONObject(i)
            if (r.getLong("at") >= now) out.put(JSONObject().put("text", r.getString("text")).put("at", stamp(r.getLong("at"))))
        }
        if (out.length() == 0) "No upcoming reminders" else out.toString()
    }

    // ---------------- Meetings (MoM) ----------------
    fun addMeeting(m: JSONObject): Int = write { o ->
        val id = nextId(o)
        o.getJSONArray("meetings").put(m.put("id", id))
        id
    }

    fun listMeetings(limit: Int): String = tx { o ->
        val a = o.getJSONArray("meetings"); val out = JSONArray()
        for (i in a.length() - 1 downTo 0) {
            val m = a.getJSONObject(i)
            out.put(JSONObject().put("id", m.getInt("id")).put("title", m.optString("title"))
                .put("date", m.optString("date")).put("minutes", m.optInt("minutes"))
                .put("summary", m.optString("summary").take(300)))
            if (out.length() >= limit) break
        }
        if (out.length() == 0) "No meetings recorded yet" else out.toString()
    }

    fun getMeeting(query: String): String = tx { o ->
        val a = o.getJSONArray("meetings"); val q = query.lowercase().trim()
        var best: JSONObject? = null
        for (i in a.length() - 1 downTo 0) {
            val m = a.getJSONObject(i)
            if (q.isBlank() || q == "last" || q == "latest" || m.optInt("id").toString() == q ||
                m.optString("title").lowercase().contains(q) || m.optString("date").contains(q)) { best = m; break }
        }
        val m = best ?: return@tx "No meeting found for '$query'"
        val c = JSONObject(m.toString())
        c.put("transcript", c.optString("transcript").take(6000))   // keep the reply small
        c.toString()
    }

    fun meetingsToday(): Int = tx { o ->
        val today = day(System.currentTimeMillis()); val a = o.getJSONArray("meetings"); var n = 0
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("date").startsWith(today)) n++
        n
    }
}
package com.alok.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Notes और to-do lists फ़ोन में एक encrypted file में रहते हैं।
 * (Phase 3 में इन्हें Google Drive / Google Tasks से sync करेंगे।)
 */
class Store(context: Context) {
    private val file = File(context.filesDir, "jarvis_data.bin")
    private val legacy = File(context.filesDir, "jarvis_data.json")   // old plain-text file

    @Synchronized
    private fun load(): JSONObject {
        if (legacy.exists()) {   // migrate once to the encrypted file, then wipe the plain copy
            val o = try { JSONObject(legacy.readText()) } catch (_: Exception) { null }
            if (o != null) save(o)
            legacy.writeBytes(ByteArray(legacy.length().toInt()))
            legacy.delete()
        }
        val text = if (file.exists()) Crypto.readFile(file) else null
        return text?.let { try { JSONObject(it) } catch (_: Exception) { null } }
            ?: JSONObject().put("notes", JSONArray()).put("todos", JSONArray()).put("next_id", 1)
    }

    @Synchronized
    private fun save(o: JSONObject) = Crypto.writeFile(file, o.toString())

    @Synchronized
    private fun nextId(o: JSONObject): Int {
        val id = o.optInt("next_id", 1)
        o.put("next_id", id + 1)
        return id
    }

    @Synchronized
    fun addNote(text: String, tag: String): String {
        val o = load()
        val id = nextId(o)
        o.getJSONArray("notes").put(
            JSONObject().put("id", id).put("text", text).put("tag", tag)
                .put("time", System.currentTimeMillis())
        )
        save(o)
        return "Note #$id saved (tag: $tag)"
    }

    @Synchronized
    fun searchNotes(query: String): String {
        val notes = load().getJSONArray("notes")
        val q = query.lowercase()
        val out = JSONArray()
        for (i in notes.length() - 1 downTo 0) {
            val n = notes.getJSONObject(i)
            if (q.isBlank() || n.getString("text").lowercase().contains(q) ||
                n.getString("tag").lowercase().contains(q)) out.put(n)
            if (out.length() >= 20) break
        }
        return if (out.length() == 0) "No notes found" else out.toString()
    }

    @Synchronized
    fun addTodo(list: String, text: String, due: String?): String {
        val o = load()
        val id = nextId(o)
        o.getJSONArray("todos").put(
            JSONObject().put("id", id).put("list", list.lowercase()).put("text", text)
                .put("due", due ?: "").put("done", false)
        )
        save(o)
        return "Task #$id added to '$list'"
    }

    @Synchronized
    fun listTodos(list: String?, includeDone: Boolean): String {
        val todos = load().getJSONArray("todos")
        val out = JSONArray()
        for (i in 0 until todos.length()) {
            val t = todos.getJSONObject(i)
            if (!includeDone && t.getBoolean("done")) continue
            if (!list.isNullOrBlank() && t.getString("list") != list.lowercase()) continue
            out.put(t)
        }
        return if (out.length() == 0) "No pending tasks" else out.toString()
    }

    @Synchronized
    fun pendingCount(): Int {
        val todos = load().getJSONArray("todos"); var n = 0
        for (i in 0 until todos.length()) if (!todos.getJSONObject(i).getBoolean("done")) n++
        return n
    }

    @Synchronized
    fun notesCount(): Int = load().getJSONArray("notes").length()

    @Synchronized
    fun completeTodo(id: Int): String {
        val o = load()
        val todos = o.getJSONArray("todos")
        for (i in 0 until todos.length()) {
            val t = todos.getJSONObject(i)
            if (t.getInt("id") == id) {
                t.put("done", true); save(o); return "Task #$id done: ${t.getString("text")}"
            }
        }
        return "Task #$id not found"
    }
}
