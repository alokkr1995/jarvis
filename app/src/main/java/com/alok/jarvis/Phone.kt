package com.alok.jarvis

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.content.ClipData
import android.content.ClipboardManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import android.provider.Settings as AndroidSettings
import android.telephony.SmsManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Phone control: apps, calls, SMS, WhatsApp, alarms, torch. */
class Phone(private val context: Context) {

    private fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun launch(i: Intent): String? = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i); null
    } catch (e: Exception) { e.message ?: "could not open" }

    /** Background app-launch needs "Display over other apps"; warn the brain if it is missing. */
    private fun bgNote() = if (!AndroidSettings.canDrawOverlays(context))
        " (If nothing opened, Alok must enable Settings → 'Allow app control' in Tejas.)" else ""

    // ---------- Contacts ----------
    data class Contact(val name: String, val number: String)

    fun findContacts(query: String): List<Contact> {
        val q = query.trim()
        if (q.any { it.isDigit() } && q.count { it.isDigit() } >= 6) return listOf(Contact(q, q))
        if (!has(Manifest.permission.READ_CONTACTS)) return emptyList()
        val all = mutableListOf<Contact>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                all += Contact(n, num)
            }
        }
        val ql = q.lowercase()
        val exact = all.filter { it.name.lowercase() == ql }
        val pick = exact.ifEmpty {
            all.filter { it.name.lowercase().contains(ql) }.ifEmpty {
                val words = ql.split(" ").filter { it.length > 1 }
                all.filter { c -> words.isNotEmpty() && words.all { c.name.lowercase().contains(it) } }
            }
        }
        return pick.distinctBy { digits(it.number).takeLast(10) }
    }

    private fun digits(n: String) = n.filter { it.isDigit() }

    /** Indian numbers → 91XXXXXXXXXX for WhatsApp */
    private fun intl(n: String): String {
        var d = digits(n)
        if (d.startsWith("00")) d = d.drop(2)
        if (d.length == 11 && d.startsWith("0")) d = d.drop(1)
        if (d.length == 10) d = "91$d"
        return d
    }

    /** Returns either a single contact or an explanation for the brain. */
    private fun resolve(who: String): Pair<Contact?, String?> {
        if (!has(Manifest.permission.READ_CONTACTS) && who.count { it.isDigit() } < 6)
            return null to "Contacts permission is off. Ask Alok to open Tejas once and allow Contacts."
        val list = findContacts(who)
        return when {
            list.isEmpty() -> null to "No contact found for '$who'. Ask Alok for the exact saved name or the number."
            list.size == 1 -> list[0] to null
            else -> null to "Several matches: " + list.take(6).joinToString("; ") { "${it.name} (${it.number})" } +
                ". Ask Alok which one."
        }
    }

    // ---------- Tools ----------
    fun openApp(name: String): String {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val n = name.lowercase().trim()
        val hit = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == n }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(n) }
            ?: apps.firstOrNull { it.activityInfo.packageName.lowercase().contains(n.replace(" ", "")) }
            ?: return "No app called '$name' is installed."
        val i = pm.getLaunchIntentForPackage(hit.activityInfo.packageName) ?: return "Can't open ${hit.loadLabel(pm)}"
        return launch(i)?.let { "Failed: $it" } ?: "Opened ${hit.loadLabel(pm)}${bgNote()}"
    }

    fun call(who: String): String {
        val (c, err) = resolve(who); if (c == null) return err!!
        if (!has(Manifest.permission.CALL_PHONE)) {
            launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(c.number))))
            return "Call permission is off, so the dialer was opened with ${c.name}'s number."
        }
        return launch(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(c.number))))
            ?.let { "Failed: $it" } ?: "Calling ${c.name}${bgNote()}"
    }

    fun sms(who: String, message: String): String {
        val (c, err) = resolve(who); if (c == null) return err!!
        if (!has(Manifest.permission.SEND_SMS)) return "SMS permission is off. Ask Alok to allow SMS for Tejas."
        return try {
            @Suppress("DEPRECATION")
            val sm = context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
            sm.sendMultipartTextMessage(c.number, null, sm.divideMessage(message), null, null)
            "SMS sent to ${c.name}"
        } catch (e: Exception) { "SMS failed: ${e.message}" }
    }

    fun whatsapp(who: String, message: String): String {
        val (c, err) = resolve(who); if (c == null) return err!!
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=${intl(c.number)}&text=${Uri.encode(message)}")
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
            try { context.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
        } ?: return "WhatsApp is not installed."
        val auto = AutoSend.isEnabled(context)
        if (auto) AutoSend.arm(pkg)
        val e = launch(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
        if (e != null) return "Failed to open WhatsApp: $e"
        return if (auto) "WhatsApp message to ${c.name} is being sent automatically."
        else "Opened WhatsApp chat with ${c.name} with the message typed. Auto-send is off, so Alok needs to tap send " +
            "(he can turn on auto-send in Tejas Settings)." + bgNote()
    }

    fun alarm(hour: Int, minute: Int, label: String): String =
        launch(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Tejas" })
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            ?.let { "Failed: $it" } ?: "Alarm set for %02d:%02d".format(hour, minute)

    fun torch(on: Boolean): String = try {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.first()
        cm.setTorchMode(id, on); if (on) "Torch on" else "Torch off"
    } catch (e: Exception) { "Torch failed: ${e.message}" }

    fun youtube(query: String): String {
        val app = launch(Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", query))
        if (app == null) return "Opened YouTube search for $query"
        val web = launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))))
        return if (web == null) "Opened YouTube search for $query" else "Failed: $web"
    }

    // ---------- Calls ----------
    private fun stamp(ms: Long) = SimpleDateFormat("dd MMM HH:mm", Locale.ENGLISH).format(Date(ms))

    private data class Call(val name: String, val number: String, val type: Int, val date: Long, val dur: Long)

    private fun calls(limit: Int, sinceMs: Long): List<Call> {
        val out = ArrayList<Call>()
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
            "${CallLog.Calls.DATE} >= ?", arrayOf(sinceMs.toString()), "${CallLog.Calls.DATE} DESC"
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) out += Call(c.getString(0) ?: "", c.getString(1) ?: "", c.getInt(2), c.getLong(3), c.getLong(4))
        }
        return out
    }

    private fun typeName(t: Int) = when (t) {
        CallLog.Calls.INCOMING_TYPE -> "incoming"; CallLog.Calls.OUTGOING_TYPE -> "outgoing"
        CallLog.Calls.MISSED_TYPE -> "missed"; CallLog.Calls.REJECTED_TYPE -> "rejected"; else -> "other"
    }

    fun recentCalls(missedOnly: Boolean, limit: Int): String {
        if (!has(Manifest.permission.READ_CALL_LOG)) return "Call history permission is off. Ask Alok to open Tejas and allow Call logs."
        val list = calls(200, System.currentTimeMillis() - 14 * 86_400_000L)
            .filter { !missedOnly || it.type == CallLog.Calls.MISSED_TYPE || it.type == CallLog.Calls.REJECTED_TYPE }
            .take(limit.coerceIn(1, 50))
        if (list.isEmpty()) return if (missedOnly) "No missed calls in the last 2 weeks" else "No calls in the last 2 weeks"
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("name", it.name.ifBlank { "Unknown" }).put("number", it.number)
            .put("type", typeName(it.type)).put("time", stamp(it.date)).put("seconds", it.dur)) }
        return a.toString()
    }

    fun missedToday(): Int {
        if (!has(Manifest.permission.READ_CALL_LOG)) return 0
        val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return try { calls(100, start).count { it.type == CallLog.Calls.MISSED_TYPE } } catch (_: Exception) { 0 }
    }

    /** Who should Alok call? Missed calls he hasn't returned + people who called often lately. */
    fun callSuggestions(): String {
        if (!has(Manifest.permission.READ_CALL_LOG)) return "Call history permission is off. Ask Alok to open Tejas and allow Call logs."
        val list = calls(300, System.currentTimeMillis() - 7 * 86_400_000L)
        fun key(n: String) = digits(n).takeLast(10)
        val out = JSONArray(); val seen = HashSet<String>()
        for (c in list) {
            if (c.type != CallLog.Calls.MISSED_TYPE && c.type != CallLog.Calls.REJECTED_TYPE) continue
            val k = key(c.number); if (k.isBlank() || !seen.add(k)) continue
            val returned = list.any { it.date > c.date && key(it.number) == k &&
                (it.type == CallLog.Calls.OUTGOING_TYPE || (it.type == CallLog.Calls.INCOMING_TYPE && it.dur > 0)) }
            if (returned) continue
            val times = list.count { key(it.number) == k && (it.type == CallLog.Calls.MISSED_TYPE || it.type == CallLog.Calls.REJECTED_TYPE) }
            out.put(JSONObject().put("name", c.name.ifBlank { "Unknown" }).put("number", c.number)
                .put("reason", "missed call${if (times > 1) " ($times times)" else ""}, not called back")
                .put("last", stamp(c.date)))
        }
        return if (out.length() == 0) "Nothing pending — every missed call from the last 7 days has been returned." else out.toString()
    }

    // ---------- Calendar (phone's own calendar, synced with Google Calendar) ----------
    fun events(startDay: String, days: Int): String {
        if (!has(Manifest.permission.READ_CALENDAR)) return "Calendar permission is off. Ask Alok to open Tejas and allow Calendar."
        val d = when (startDay.lowercase().trim()) {
            "", "today", "aaj", "आज" -> LocalDate.now()
            "tomorrow", "kal", "कल" -> LocalDate.now().plusDays(1)
            else -> try { LocalDate.parse(startDay.take(10)) } catch (_: Exception) { LocalDate.now() }
        }
        val begin = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val end = d.plusDays(days.coerceIn(1, 31).toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().let {
            android.content.ContentUris.appendId(it, begin); android.content.ContentUris.appendId(it, end); it.build()
        }
        val a = JSONArray()
        context.contentResolver.query(uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DESCRIPTION),
            null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext() && a.length() < 60) {
                val desc = c.getString(5) ?: ""
                val link = Regex("https://meet\\.google\\.com/[a-z\\-]+|https://[\\w.]*zoom\\.us/\\S+|https://teams\\.microsoft\\.com/\\S+").find(desc)?.value
                a.put(JSONObject().put("title", c.getString(0) ?: "(no title)")
                    .put("start", if (c.getInt(4) == 1) "all day" else stamp(c.getLong(1)))
                    .put("end", stamp(c.getLong(2))).put("location", c.getString(3) ?: "").put("link", link ?: ""))
            }
        }
        return if (a.length() == 0) "No events from $d for $days day(s)" else a.toString()
    }

    fun eventsToday(): Int = try {
        val r = events("today", 1); if (r.startsWith("[")) JSONArray(r).length() else 0
    } catch (_: Exception) { 0 }

    fun addEvent(title: String, startIso: String, minutes: Int, notes: String): String {
        if (!has(Manifest.permission.WRITE_CALENDAR)) return "Calendar permission is off. Ask Alok to open Tejas and allow Calendar."
        val start = LocalDateTime.parse(startIso.take(16)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var calId = -1L
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.ACCOUNT_TYPE),
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${CalendarContract.Calendars.VISIBLE} = 1",
            null, null)?.use { c ->
            var fallback = -1L
            while (c.moveToNext()) {
                if (c.getInt(1) == 1 && c.getString(2) == "com.google") { calId = c.getLong(0); break }
                if (fallback < 0) fallback = c.getLong(0)
            }
            if (calId < 0) calId = fallback
        }
        if (calId < 0) return "No calendar found on the phone"
        val v = android.content.ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DESCRIPTION, notes)
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, start + minutes.coerceIn(5, 24 * 60) * 60_000L)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: return "Could not add the event"
        val id = uri.lastPathSegment?.toLongOrNull()
        if (id != null) context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, android.content.ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, id); put(CalendarContract.Reminders.MINUTES, 10)
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        })
        return "Added to calendar: '$title' at ${stamp(start)} for $minutes min"
    }

    // ---------- Claude / ChatGPT apps ----------
    fun askApp(which: String, prompt: String): String {
        val (pkg, name) = when {
            which.contains("gpt", true) || which.contains("chat", true) || which.contains("openai", true) -> "com.openai.chatgpt" to "ChatGPT"
            else -> "com.anthropic.claude" to "Claude"
        }
        val installed = try { context.packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
        if (!installed) return "$name app is not installed on the phone."
        val auto = AutoSend.isEnabled(context)
        if (auto) AutoSend.arm(pkg)
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, prompt).setPackage(pkg)
        if (launch(share) == null)
            return if (auto) "Sent to $name: it is working on it in the $name app." else
                "Opened $name with the request typed in — Alok just taps send (or turns on auto-send in Settings)." + bgNote()
        // app doesn't accept shared text → copy and open it
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Tejas", prompt))
        val open = context.packageManager.getLaunchIntentForPackage(pkg) ?: return "Can't open $name"
        launch(open)
        return "Opened $name and copied the request — Alok can paste it."
    }

    fun maps(place: String): String =
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(place))))
            ?.let { "Failed: $it" } ?: "Started navigation to $place"
}

/**
 * Optional accessibility helper: taps WhatsApp's Send button right after Tejas opens a chat.
 * Only acts for ~15 seconds after Tejas asks it to — it never reads or touches anything else.
 */
class AutoSend : AccessibilityService() {
    companion object {
        @Volatile private var armedUntil = 0L
        @Volatile private var armedPkg = ""
        fun arm(pkg: String = "com.whatsapp") { armedPkg = pkg; armedUntil = System.currentTimeMillis() + 20000 }
        fun isEnabled(c: Context): Boolean {
            val list = AndroidSettings.Secure.getString(c.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(c, AutoSend::class.java).flattenToString()
            return list.split(':').any { it.equals(me, true) }
        }
        private val SEND_IDS = listOf("com.whatsapp:id/send", "com.whatsapp.w4b:id/send")
        private val SEND_WORDS = listOf("send", "send message", "send prompt", "submit")
    }

    private val main = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (System.currentTimeMillis() > armedUntil) return
        val pkg = event?.packageName?.toString() ?: return
        val wa = pkg.startsWith("com.whatsapp")
        if (!(pkg == armedPkg || (wa && armedPkg.startsWith("com.whatsapp")))) return
        val root = rootInActiveWindow ?: return
        var node: AccessibilityNodeInfo? = null
        if (wa) for (id in SEND_IDS) { node = root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull(); if (node != null) break }
        if (node == null) node = root.findAccessibilityNodeInfosByText("Send")?.firstOrNull {
            it.isClickable && it.isEnabled && SEND_WORDS.any { w -> it.contentDescription?.toString()?.trim()?.equals(w, true) == true }
        }
        val target = node
        if (target != null && target.isEnabled) {
            armedUntil = 0L
            main.postDelayed({ target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }, 500)
            JarvisService.log("Auto-send: sent in $pkg")
        }
    }

    override fun onInterrupt() {}
}
package com.alok.jarvis

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings as AndroidSettings
import android.telephony.SmsManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Phone control: apps, calls, SMS, WhatsApp, alarms, torch. */
class Phone(private val context: Context) {

    private fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun launch(i: Intent): String? = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i); null
    } catch (e: Exception) { e.message ?: "could not open" }

    /** Background app-launch needs "Display over other apps"; warn the brain if it is missing. */
    private fun bgNote() = if (!AndroidSettings.canDrawOverlays(context))
        " (If nothing opened, Alok must enable Settings → 'Allow app control' in Tejas.)" else ""

    // ---------- Contacts ----------
    data class Contact(val name: String, val number: String)

    fun findContacts(query: String): List<Contact> {
        val q = query.trim()
        if (q.any { it.isDigit() } && q.count { it.isDigit() } >= 6) return listOf(Contact(q, q))
        if (!has(Manifest.permission.READ_CONTACTS)) return emptyList()
        val all = mutableListOf<Contact>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                all += Contact(n, num)
            }
        }
        val ql = q.lowercase()
        val exact = all.filter { it.name.lowercase() == ql }
        val pick = exact.ifEmpty {
            all.filter { it.name.lowercase().contains(ql) }.ifEmpty {
                val words = ql.split(" ").filter { it.length > 1 }
                all.filter { c -> words.isNotEmpty() && words.all { c.name.lowercase().contains(it) } }
            }
        }
        return pick.distinctBy { digits(it.number).takeLast(10) }
    }

    private fun digits(n: String) = n.filter { it.isDigit() }

    /** Indian numbers → 91XXXXXXXXXX for WhatsApp */
    private fun intl(n: String): String {
        var d = digits(n)
        if (d.startsWith("00")) d = d.drop(2)
        if (d.length == 11 && d.startsWith("0")) d = d.drop(1)
        if (d.length == 10) d = "91$d"
        return d
    }

    /** Returns either a single contact or an explanation for the brain. */
    private fun resolve(who: String): Pair<Contact?, String?> {
        if (!has(Manifest.permission.READ_CONTACTS) && who.count { it.isDigit() } < 6)
            return null to "Contacts permission is off. Ask Alok to open Tejas once and allow Contacts."
        val list = findContacts(who)
        return when {
            list.isEmpty() -> null to "No contact found for '$who'. Ask Alok for the exact saved name or the number."
            list.size == 1 -> list[0] to null
            else -> null to "Several matches: " + list.take(6).joinToString("; ") { "${it.name} (${it.number})" } +
                ". Ask Alok which one."
        }
    }

    // ---------- Tools ----------
    fun openApp(name: String): String {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val n = name.lowercase().trim()
        val hit = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == n }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(n) }
            ?: apps.firstOrNull { it.activityInfo.packageName.lowercase().contains(n.replace(" ", "")) }
            ?: return "No app called '$name' is installed."
        val i = pm.getLaunchIntentForPackage(hit.activityInfo.packageName) ?: return "Can't open ${hit.loadLabel(pm)}"
        return launch(i)?.let { "Failed: $it" } ?: "Opened ${hit.loadLabel(pm)}${bgNote()}"
    }

    fun call(who: String): String {
        val (c, err) = resolve(who); if (c == null) return err!!
        if (!has(Manifest.permission.CALL_PHONE)) {
            launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(c.number))))
            return "Call permission is off, so the dialer was opened with ${c.name}'s number."
        }
        return launch(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(c.number))))
            ?.let { "Failed: $it" } ?: "Calling ${c.name}${bgNote()}"
    }

    fun sms(who: String, message: String): String {
        val (c, err) = resolve(who); if (c == null) return err!!
        if (!has(Manifest.permission.SEND_SMS)) return "SMS permission is off. Ask Alok to allow SMS for Tejas."
        return try {
            @Suppress("DEPRECATION")
            val sm = context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
            sm.sendMultipartTextMessage(c.number, null, sm.divideMessage(message), null, null)
            "SMS sent to ${c.name}"
        } catch (e: Exception) { "SMS failed: ${e.message}" }
    }

    fun whatsapp(who: String, message: String): String {
        val (c, err) = resolve(who); if (c == null) return err!!
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=${intl(c.number)}&text=${Uri.encode(message)}")
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
            try { context.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
        } ?: return "WhatsApp is not installed."
        val auto = AutoSend.isEnabled(context)
        if (auto) AutoSend.arm()
        val e = launch(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
        if (e != null) return "Failed to open WhatsApp: $e"
        return if (auto) "WhatsApp message to ${c.name} is being sent automatically."
        else "Opened WhatsApp chat with ${c.name} with the message typed. Auto-send is off, so Alok needs to tap send " +
            "(he can turn on auto-send in Tejas Settings)." + bgNote()
    }

    fun alarm(hour: Int, minute: Int, label: String): String =
        launch(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { "Tejas" })
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            ?.let { "Failed: $it" } ?: "Alarm set for %02d:%02d".format(hour, minute)

    fun torch(on: Boolean): String = try {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.first()
        cm.setTorchMode(id, on); if (on) "Torch on" else "Torch off"
    } catch (e: Exception) { "Torch failed: ${e.message}" }

    fun youtube(query: String): String {
        val app = launch(Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", query))
        if (app == null) return "Opened YouTube search for $query"
        val web = launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))))
        return if (web == null) "Opened YouTube search for $query" else "Failed: $web"
    }

    fun maps(place: String): String =
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(place))))
            ?.let { "Failed: $it" } ?: "Started navigation to $place"
}

/**
 * Optional accessibility helper: taps WhatsApp's Send button right after Tejas opens a chat.
 * Only acts for ~15 seconds after Tejas asks it to — it never reads or touches anything else.
 */
class AutoSend : AccessibilityService() {
    companion object {
        @Volatile private var armedUntil = 0L
        fun arm() { armedUntil = System.currentTimeMillis() + 15000 }
        fun isEnabled(c: Context): Boolean {
            val list = AndroidSettings.Secure.getString(c.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(c, AutoSend::class.java).flattenToString()
            return list.split(':').any { it.equals(me, true) }
        }
        private val SEND_IDS = listOf("com.whatsapp:id/send", "com.whatsapp.w4b:id/send")
    }

    private val main = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (System.currentTimeMillis() > armedUntil) return
        val root = rootInActiveWindow ?: return
        var node: AccessibilityNodeInfo? = null
        for (id in SEND_IDS) { node = root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull(); if (node != null) break }
        if (node == null) node = root.findAccessibilityNodeInfosByText("Send")?.firstOrNull {
            it.isClickable && (it.contentDescription?.toString()?.equals("Send", true) == true)
        }
        val target = node
        if (target != null && target.isEnabled) {
            armedUntil = 0L
            main.postDelayed({ target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }, 300)
            JarvisService.log("WhatsApp: sent")
        }
    }

    override fun onInterrupt() {}
}
