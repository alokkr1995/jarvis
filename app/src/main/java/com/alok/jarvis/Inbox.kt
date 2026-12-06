package com.alok.jarvis

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Reads new messages / mails / missed calls as they arrive (WhatsApp, SMS, Gmail, Instagram, Telegram…)
 * from the phone's notifications. Nothing leaves the phone; the log is encrypted.
 */
class InboxListener : NotificationListenerService() {
    override fun onListenerConnected() { Inbox.listener = this }
    override fun onListenerDisconnected() { if (Inbox.listener === this) Inbox.listener = null }
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) try { Inbox.add(this, sbn) } catch (_: Exception) {}
    }
}

object Inbox {
    @Volatile var listener: InboxListener? = null

    private val APPS = mapOf(
        "com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp Business",
        "com.google.android.apps.messaging" to "SMS", "com.samsung.android.messaging" to "SMS",
        "com.google.android.gm" to "Gmail", "com.microsoft.office.outlook" to "Outlook",
        "com.instagram.android" to "Instagram", "org.telegram.messenger" to "Telegram",
        "com.facebook.orca" to "Messenger", "com.linkedin.android" to "LinkedIn",
        "com.Slack" to "Slack", "com.microsoft.teams" to "Teams",
        "com.samsung.android.dialer" to "Phone", "com.google.android.dialer" to "Phone",
        "com.truecaller" to "Truecaller", "com.google.android.youtube" to "YouTube",
    )
    private const val MAX = 500
    private var cache: JSONArray? = null
    private val replyActions = LinkedHashMap<String, Notification.Action>()   // "pkg|chat" → reply action (memory only)

    fun enabled(c: Context): Boolean {
        val list = AndroidSettings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(c, InboxListener::class.java).flattenToString()
        return list.split(':').any { it.equals(me, true) }
    }

    private fun file(c: Context) = File(c.filesDir, "inbox.bin")

    private fun load(c: Context): JSONArray {
        cache?.let { return it }
        val f = file(c)
        val a = (if (f.exists()) Crypto.readFile(f) else null)?.let { try { JSONArray(it) } catch (_: Exception) { null } } ?: JSONArray()
        cache = a
        return a
    }

    private fun cs(b: Bundle, k: String) = b.getCharSequence(k)?.toString()?.trim().orEmpty()

    @Synchronized
    fun add(c: Context, sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg == c.packageName) return
        val n = sbn.notification ?: return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val app = APPS[pkg] ?: when (n.category) {
            Notification.CATEGORY_MESSAGE, Notification.CATEGORY_EMAIL, Notification.CATEGORY_MISSED_CALL ->
                try { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
            else -> return
        }
        if (sbn.isOngoing && app != "Phone") return
        val e = n.extras ?: return

        var title = cs(e, Notification.EXTRA_CONVERSATION_TITLE).ifBlank { cs(e, Notification.EXTRA_TITLE) }
        var from = title
        var text = cs(e, Notification.EXTRA_BIG_TEXT).ifBlank { cs(e, Notification.EXTRA_TEXT) }
        @Suppress("DEPRECATION")
        val msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (msgs != null && msgs.isNotEmpty()) {
            val last = msgs.last() as? Bundle
            if (last != null) {
                text = last.getCharSequence("text")?.toString() ?: text
                val s = last.getCharSequence("sender")?.toString()
                if (!s.isNullOrBlank()) from = s
            }
        }
        if (title.isBlank() || text.isBlank()) return
        if (Regex("^\\d+ new messages?( from \\d+ chats)?$", RegexOption.IGNORE_CASE).matches(text)) return
        if (title.equals(app, true) && text.contains("message", true) && text.length < 40) return

        // remember the reply button (WhatsApp, SMS, Telegram… let you reply from the notification)
        n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }?.let { act ->
            val k = "$pkg|${title.lowercase()}"
            replyActions.remove(k); replyActions[k] = act
            while (replyActions.size > 150) replyActions.remove(replyActions.keys.first())
        }

        val a = load(c)
        val t = System.currentTimeMillis()
        for (i in a.length() - 1 downTo maxOf(0, a.length() - 40)) {
            val o = a.getJSONObject(i)
            if (o.optString("pkg") == pkg && o.optString("chat") == title && o.optString("text") == text) return
        }
        a.put(JSONObject().put("t", t).put("app", app).put("pkg", pkg).put("chat", title).put("from", from)
            .put("text", text.take(600)))
        while (a.length() > MAX) a.remove(0)
        scheduleSave(c.applicationContext)
    }

    // save at most every few seconds (busy WhatsApp groups can post many notifications)
    private val saver = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var savePending = false
    private fun scheduleSave(c: Context) {
        if (savePending) return
        savePending = true
        saver.postDelayed({
            Thread {
                val snapshot = synchronized(this) { savePending = false; cache?.toString() }
                if (snapshot != null) try { Crypto.writeFile(file(c), snapshot) } catch (_: Exception) {}
            }.start()
        }, 4000)
    }

    private fun stamp(ms: Long) = SimpleDateFormat("dd MMM HH:mm", Locale.ENGLISH).format(Date(ms))

    private fun matchesApp(o: JSONObject, app: String?) =
        app.isNullOrBlank() || o.optString("app").contains(app, true) ||
            (app.equals("mail", true) && (o.optString("app") == "Gmail" || o.optString("app") == "Outlook")) ||
            (app.equals("calls", true) && o.optString("app") == "Phone")

    /** Recent messages, newest first */
    @Synchronized
    fun recent(c: Context, app: String?, who: String?, hours: Int, limit: Int): String {
        if (!enabled(c)) return "Message reading is off. Ask Alok to turn on Settings → 'Read messages & mail' in Tejas."
        val a = load(c); val since = System.currentTimeMillis() - hours.coerceIn(1, 24 * 14) * 3_600_000L
        val out = JSONArray()
        for (i in a.length() - 1 downTo 0) {
            val o = a.getJSONObject(i)
            if (o.getLong("t") < since) break
            if (!matchesApp(o, app)) continue
            if (!who.isNullOrBlank() && !o.optString("chat").contains(who, true) && !o.optString("from").contains(who, true)) continue
            out.put(JSONObject().put("time", stamp(o.getLong("t"))).put("app", o.optString("app"))
                .put("chat", o.optString("chat")).put("from", o.optString("from")).put("text", o.optString("text")))
            if (out.length() >= limit.coerceIn(1, 60)) break
        }
        return if (out.length() == 0) "No new messages found for that filter in the last $hours hours" else out.toString()
    }

    /** Counts per app since some hours ago (for the home screen and briefing) */
    @Synchronized
    fun counts(c: Context, hours: Int): Map<String, Int> {
        val a = load(c); val since = System.currentTimeMillis() - hours * 3_600_000L
        val m = LinkedHashMap<String, Int>()
        for (i in a.length() - 1 downTo 0) {
            val o = a.getJSONObject(i)
            if (o.getLong("t") < since) break
            m[o.optString("app")] = (m[o.optString("app")] ?: 0) + 1
        }
        return m
    }

    /** Reply straight from the notification (no need to open the app) */
    @Synchronized
    fun reply(c: Context, who: String, message: String, app: String?): String {
        val w = who.lowercase().trim()
        val hit = replyActions.entries.reversed().firstOrNull { (k, _) ->
            val parts = k.split("|", limit = 2)
            val label = APPS[parts[0]] ?: parts[0]
            parts.size == 2 && parts[1].contains(w) && (app.isNullOrBlank() || label.contains(app, true))
        } ?: return "No recent message from '$who' that can be replied to directly. " +
            "Use send_whatsapp or send_sms instead (that opens the chat)."
        val act = hit.value
        return try {
            val intent = Intent(); val b = Bundle()
            act.remoteInputs.forEach { b.putCharSequence(it.resultKey, message) }
            RemoteInput.addResultsToIntent(act.remoteInputs, intent, b)
            act.actionIntent.send(c, 0, intent)
            replyActions.remove(hit.key)
            "Replied to ${hit.key.substringAfter('|')} (${APPS[hit.key.substringBefore('|')] ?: "app"})"
        } catch (e: Exception) {
            replyActions.remove(hit.key)
            "Reply failed (${e.message}). The notification may have been cleared — use send_whatsapp instead."
        }
    }

    fun wipe(c: Context) { synchronized(this) { cache = JSONArray(); replyActions.clear(); file(c).delete() } }
}
