package com.jarvis.glasses.ui

import android.content.Context
import android.content.pm.PackageManager
import com.jarvis.glasses.assist.CalendarEvent
import com.jarvis.glasses.assist.CalendarSource
import com.jarvis.glasses.assist.ReminderAlarms
import com.jarvis.glasses.core.AssistantView
import com.jarvis.glasses.core.CameraDesk
import com.jarvis.glasses.core.CcAction
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.core.Phase
import com.jarvis.glasses.net.LinkState
import com.jarvis.glasses.notify.MonitoredApps
import com.jarvis.glasses.notify.NotificationCenter
import com.jarvis.glasses.store.AlertPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Builds what the Command Center shows. Every value comes from app state, the local database, the Calendar
 * Provider or the PC; when something is unknown the label says so instead of showing a placeholder number.
 * The label/page builders do disk and provider reads: call them off the main thread.
 */
object CcModel {
    val hasNotificationHub = com.jarvis.glasses.BuildConfig.BUILD_TYPE != "staging"
    private val hm = SimpleDateFormat("HH:mm", Locale.UK)
    private val day = SimpleDateFormat("EEE d MMM", Locale.UK)

    fun assistant(v: AssistantView): JSONObject = JSONObject()
        .put("phase", v.phase.js).put("status", v.status).put("hint", v.hint).put("ask", v.ask).put("askLive", v.askLive)
        .put("reply", v.reply).put("speakReveal", v.phase == Phase.SPEAKING).put("target", v.target ?: JSONObject.NULL)
        .put("actions", JSONArray(v.actions.map { JSONObject().put("id", it.id).put("label", it.label).put("danger", it.danger) }))

    private fun label(name: String, meta: String, attention: Boolean = false) =
        JSONObject().put("name", name).put("meta", meta).put("attention", attention)

    fun when_(ms: Long, now: Long = System.currentTimeMillis()): String {
        val d = ms - now
        return when {
            d < -60_000 -> "Started ${hm.format(Date(ms))}"
            d < 60_000 -> "Now"
            d < 3_600_000 -> "In ${d / 60_000} min"
            d < 6 * 3_600_000 && sameDay(ms, now) -> "In ${(d + 1_800_000) / 3_600_000} hours".replace("In 1 hours", "In 1 hour")
            sameDay(ms, now) -> "Today ${hm.format(Date(ms))}"
            sameDay(ms, now + 86_400_000) -> "Tomorrow ${hm.format(Date(ms))}"
            else -> "${day.format(Date(ms))}, ${hm.format(Date(ms))}"
        }
    }

    private fun sameDay(a: Long, b: Long): Boolean {
        val x = Calendar.getInstance().apply { timeInMillis = a }; val y = Calendar.getInstance().apply { timeInMillis = b }
        return x.get(Calendar.YEAR) == y.get(Calendar.YEAR) && x.get(Calendar.DAY_OF_YEAR) == y.get(Calendar.DAY_OF_YEAR)
    }

    fun nextEvent(c: Context): CalendarEvent? {
        val now = System.currentTimeMillis()
        return CalendarSource.events(c, now, now + 36 * 3_600_000L).firstOrNull { !it.allDay && it.end > now }
    }

    fun linkMeta(): Pair<String, Boolean> = when (JarvisCore.linkState) {
        LinkState.CONNECTED -> (JarvisCore.pcName.ifBlank { "Connected" }) to false
        LinkState.CONNECTING -> "Connecting" to false
        LinkState.WAITING_RETRY -> "Reconnecting" to true
        LinkState.AUTH_FAILED -> "Pair again" to true
        LinkState.REPLACED -> "In use elsewhere" to true
        else -> (if (JarvisCore.isPaired) "Offline" else "Not paired") to true
    }

    fun glassesMeta(): Pair<String, Boolean> {
        val g = JarvisCore.glasses
        return if (g != null && g.connected) (JarvisCore.glassesBattery?.let { "סוללה $it%" } ?: "Connected") to false
        else (if (JarvisCore.glassesDetail.isNotBlank()) "Not connected" else "Not connected") to false
    }

    fun labels(c: Context): JSONObject {
        val o = JSONObject()
        val (pc, pcWarn) = linkMeta()
        o.put("desktop", label("Desktop", pc, pcWarn))
        val (gm, _) = glassesMeta()
        o.put("glasses", label("Glasses", gm))

        if (!CalendarSource.granted(c)) o.put("calendar", label("Calendar", "Access needed", true))
        else {
            val e = nextEvent(c)
            o.put("calendar", if (e == null) label("Calendar", "Nothing soon")
            else label("${e.title.take(16)}${if (e.title.length > 16) "…" else ""}, ${hm.format(Date(e.begin))}", when_(e.begin)))
        }

        val g = JarvisCore.glasses
        o.put("vision", label("Vision", when {
            !JarvisCore.prefs.visionAllowed -> "Off"
            g != null && g.connected -> "Glasses camera"
            else -> "Phone camera"
        }))

        val open = JarvisCore.reminders.open()
        val next = open.filter { it.needsAlarm }.minByOrNull { it.due!! }
        o.put("reminders", label(if (next != null) "Reminders" else "Reminders", when {
            next?.fromMessage == true -> "אישי · ${hm.format(Date(next.due!!))}"
            next != null -> "${next.title.take(14)} · ${hm.format(Date(next.due!!))}"
            open.isNotEmpty() -> "${open.size} open"
            else -> "None set"
        }))

        val mem = JarvisCore.memoryItems
        o.put("memory", label("Memory", when (JarvisCore.memoryState) {
            "ok" -> if (mem == null || mem.length() == 0) "Empty" else "${mem.length()} saved"
            "unsupported" -> "Update PC agent"
            "error" -> "Unavailable"
            else -> "PC offline"
        }, JarvisCore.memoryState == "unsupported"))

        val mons = JarvisCore.monitors
        o.put("displays", label("Displays", when {
            mons != null -> "${mons.length()} ${if (mons.length() == 1) "screen" else "screens"}"
            JarvisCore.pcConnected -> "Checking"
            else -> "PC offline"
        }))

        o.put("notifications", when {
            !hasNotificationHub -> label("Notifications", "Unavailable in Test")
            JarvisCore.prefs.notifyApps.isEmpty() -> label("Notifications", "Choose apps", true)
            !NotificationCenter.hasAccess(c) -> label("Notifications", "Access needed", true)
            !JarvisCore.prefs.watchNotifications -> label("Notifications", "Off")
            else -> label("Notifications", JarvisCore.waitingNotifications.let { if (it == 0) "None waiting" else "$it waiting" },
                JarvisCore.waitingNotifications > 0)
        })
        if (!hasNotificationHub) {
            o.put("notifications", label("קניות", "${JarvisCore.prefs.shopping.pending.size} נותרו"))
            o.put("displays", label("זיכרונות בטלפון", "${JarvisCore.daily.memories().size} שמורים"))
        }
        return o
    }

    private fun shutterLine(): String {
        val g = CameraDesk.photoGesture ?: return "עוד לא נבחרה מחווה"
        return when {
            !CameraDesk.keys.active -> "כבוי · ${g.label()}"
            CameraDesk.wantsMediaKeys && JarvisCore.gestureState == "music" -> "נגן המוזיקה קיבל את הלחיצות. עצור אותו והפעל שוב"
            else -> "פועל עוד ${CameraDesk.keys.minutesLeft} דקות · ${g.label()}"
        }
    }

    private fun glassesTalkLine(): String {
        val g = JarvisCore.talkGesture
        return when {
            !JarvisCore.prefs.glassesTalk || g == null -> "כבוי · הלחיצות נשארות לנגן המוזיקה"
            JarvisCore.gestureState == "music" -> "נגן המוזיקה קיבל את הלחיצות. פתח את ג׳רוויס מחדש"
            else -> "${g.label()} מפעילה פקודה קולית"
        }
    }

    // ------------------------------------------------------------------------------------------- pages
    private fun row(id: String, name: String, line: String, detail: String? = null, link: Boolean = false,
                    attention: Boolean = false, acts: List<CcAction> = emptyList()) = JSONObject()
        .put("id", id).put("name", name).put("line", line).put("detail", detail ?: JSONObject.NULL).put("link", link)
        .put("attention", attention)
        .put("acts", JSONArray(acts.map { JSONObject().put("id", it.id).put("label", it.label).put("danger", it.danger) }))

    private fun sw(id: String, name: String, line: String, on: Boolean) =
        JSONObject().put("id", id).put("kind", "switch").put("name", name).put("line", line).put("on", on)

    private fun page(id: String, title: String, rows: List<JSONObject>, back: Boolean = false, note: String? = null,
                     empty: String? = null, tabOf: String? = null) = JSONObject().put("id", id).put("title", title).put("back", back)
        .put("note", note ?: "").put("empty", empty ?: "Nothing here yet.").put("rows", JSONArray(rows)).put("tabOf", tabOf ?: id)

    /** The page for [tab]; tabs other than the five nav tabs are sub-pages (notifications, reminders, apps). */
    fun page(c: Context, tab: String): JSONObject? = when (tab) {
        "command" -> null
        "conversations" -> conversations()
        "memory" -> memory()
        "workspace" -> workspace(c)
        "daily" -> daily()
        "settings" -> settings(c)
        "notifications" -> notifications(c)
        "notifyApps" -> notifyApps(c)
        "reminders" -> remindersPage()
        else -> null
    }

    private fun conversations(): JSONObject {
        val turns = JarvisCore.conversation.recent(80).reversed()
        val rows = mutableListOf<JSONObject>()
        var i = 0
        while (i < turns.size) {
            val t = turns[i]
            if (t.role == "user") {
                val answer = turns.getOrNull(i + 1)?.takeIf { it.role == "jarvis" }
                rows += row("c${t.ts}", t.text.take(80), when_(t.ts).let { if (it.startsWith("Started")) "${day.format(Date(t.ts))}, ${hm.format(Date(t.ts))}" else it },
                    answer?.text ?: "No answer recorded.")
                i += if (answer != null) 2 else 1
            } else { rows += row("c${t.ts}", "JARVIS", hm.format(Date(t.ts)), t.text); i++ }
        }
        return page("conversations", "Conversations", rows.reversed().take(40),
            empty = "Nothing yet. Touch the core and ask me something.")
    }

    private fun memory(): JSONObject {
        val items = JarvisCore.memoryItems
        val note = when (JarvisCore.memoryState) {
            "ok" -> null
            "unsupported" -> "The PC agent is older than this app. Update it to browse the vault here."
            "error" -> "The PC could not read the vault just now."
            else -> "The vault lives on your PC. It appears here while the PC is connected."
        }
        val rows = mutableListOf<JSONObject>()
        if (items != null) for (k in 0 until items.length()) {
            val it = items.optJSONObject(k) ?: continue
            val text = it.optString("text")
            val created = (it.optDouble("created", 0.0) * 1000).toLong()
            rows += row("m${it.optLong("id")}", text.take(40) + if (text.length > 40) "…" else "",
                (if (created > 0) "Saved ${when_(created).lowercase().let { w -> if (w.startsWith("started")) day.format(Date(created)) else w }}" else "Saved") +
                    (it.optString("kind").takeIf { k2 -> k2.isNotBlank() && k2 != "fact" }?.let { k2 -> " · $k2" } ?: ""),
                text, acts = listOf(CcAction("forget", "Forget", true)))
        }
        return page("memory", "Memory", rows, note = note, empty = if (note == null) "The vault is empty. Say \"remember that…\" to add something." else "")
    }

    private fun daily(): JSONObject {
        val core = JarvisCore
        val script = core.daily.cues
        val connected = core.glasses?.connected == true
        val count = core.daily.memories().size
        fun tool(id: String, name: String, line: String) = row(id, name, line, link = true)
        return page("daily", "כלים", listOf(
            tool("daily.follow", "על מה ההודעה?", "דוגמאות, מילים פרטיות והגדרת וואטסאפ"),
            tool("timer.open", "טיימר", "אמור ״טיימר לחמש דקות״ או ״כמה זמן נשאר בטיימר?״"),
            tool("claude.menu", "Claude", if (core.pcConnected) "פתיחת האפליקציה או שאלה דרך המחשב" else "פתיחת האפליקציה · המחשב מנותק"),
            tool("lensConnect", "חיבור המשקפיים", if (connected) "מחוברים · ${core.glassesBattery?.let { "$it%" } ?: "בדוק סוללה"}" else core.glassesDetail.ifBlank { "סגור את LensMoo ובחר את המשקפיים" }),
            tool("daily.still", "צילום תמונה", "אמור ״צלם תמונה״ או ״צלם ותשמור בגלריה״"),
            tool("daily.frame", "בדיקת כיוון", "תמונה חיה לפני צילום, צבע או ברקוד. לא נשמרת"),
            tool("daily.collect", "איסוף תמונות לאירוע", "אמור ״התחל אלבום״ ושם. נשמר בטלפון בלי שאלות"),
            tool("daily.albums", "אלבומים והצגה בטלוויזיה", "סקירה, מחיקה והצגה דרך המחשב באישור"),
            tool("daily.shutter", "צילום בלחיצה במשקפיים", shutterLine()),
            tool("daily.video", "וידאו מהמשקפיים", "צילום עד דקה ללא קול ושמירה בגלריה"),
            tool("daily.battery", "בדיקת סוללה", "אמור ״כמה סוללה נשארה במשקפיים?״"),
            tool("daily.colour", "זיהוי צבע", "כוון למרכז משטח אחד באור אחיד"),
            tool("daily.sample", "השוואה · שמירת צבע ראשון", "כוון לפריט הראשון ואמור ״שמור צבע״"),
            tool("daily.compare", "השוואה · בדיקת הפריט השני", "אמור ״זה אותו צבע?״ באותה תאורה"),
            tool("daily.photo", "שמירת תמונה בשם", "אמור ״שמור תמונה בשם מטען״"),
            tool("daily.note", "זיכרון קולי או כתוב", "אמור ״חניתי בקומה שתיים ליד המעלית״"),
            tool("daily.journal", "הזיכרונות שלי · $count", "אמור ״איפה חניתי?״ או ״הצג זיכרון מטען״"),
            tool("shopping", "רשימת קניות", "נותרו ${core.prefs.shopping.pending.size} מוצרים לסימון"),
            tool("daily.scan", "סריקת ברקוד במשקפיים", "קרב מוצר ישר למצלמה ואמור ״סרוק ברקוד״"),
            tool("daily.phone", "סריקת ברקוד בטלפון", "בחר מוצר מהרשימה לסריקה ראשונה"),
            tool("daily.price", "השוואת מחירים", "כמות ומחיר של שתי אריזות"),
            tool("daily.products", "מוצרים שלמדתי · ${core.daily.products().length()}", "ניהול השיוך בין ברקוד למוצר"),
            tool("daily.edit", "עריכת טלפרומפטר", "שורה לכל רמז · ${script.lines.size} שורות"),
            tool("daily.first", "הקראת התסריט מהתחלה", "אמור ״התחל תסריט״ ואז ״השורה הבאה״"),
            tool("daily.again", "המשך מהמקום שעצרתי", if (script.lines.isEmpty()) "הוסף תסריט תחילה" else "שורה ${script.index+1} מתוך ${script.lines.size}")
        ), back = true, note = "בחר קטגוריה או גלול לכל הכלים", tabOf = "workspace")
    }

    private fun workspace(c: Context): JSONObject {
        val (pc, pcWarn) = linkMeta()
        val mons = JarvisCore.monitors
        val g = JarvisCore.glasses
        val access = NotificationCenter.hasAccess(c)
        val ev = if (CalendarSource.granted(c)) nextEvent(c) else null
        val open = JarvisCore.reminders.open()
        val rows = listOf(
            row("daily", "Daily · כלים ובדיקות", "זיכרון, צבעים, ברקוד וטלפרומפטר", link = true),
            row("shopping", "Shopping list", "${JarvisCore.prefs.shopping.pending.size} remaining · on this phone", link = true),
            row("desktop", "Desktop", pc, link = true, attention = pcWarn),
            row("displays", "Displays", when {
                mons != null -> (0 until mons.length()).joinToString(", ") { k -> mons.optJSONObject(k)?.let { m ->
                    m.optString("name").ifBlank { "Screen ${k + 1}" } + if (m.optBoolean("primary")) " (main)" else "" } ?: "" }
                JarvisCore.pcConnected -> "Checking"
                else -> "Unknown while the PC is offline"
            }, link = true),
            row("glasses", "Glasses and vision", if (g != null && g.connected) "${g.displayName}" + (JarvisCore.glassesBattery?.let { ", battery $it%" } ?: "")
                else "Not connected · phone camera", link = true),
            row("notifications", "Notifications", when {
                !hasNotificationHub -> "Unavailable in Test"
                !access -> "Access needed"
                !JarvisCore.prefs.watchNotifications -> "Off"
                else -> "${JarvisCore.waitingNotifications} waiting"
            }, link = true, attention = hasNotificationHub && !access),
            row("calendar", "Calendar", when {
                !CalendarSource.granted(c) -> "Access needed"
                ev != null -> "${ev.title} · ${when_(ev.begin)}"
                else -> "Nothing in the next day and a half"
            }, link = true, attention = !CalendarSource.granted(c)),
            row("reminders", "Reminders and tasks", if (open.isEmpty()) "None open" else "${open.size} open", link = true),
            row("advanced", "Advanced tools", "Pairing, glasses, hardware check, files", link = true),
        )
        return page("workspace", "Workspace", rows)
    }

    private fun settings(c: Context): JSONObject {
        val p = JarvisCore.prefs
        val rows = listOfNotNull(
            sw("wake", "Listen for my name", "Microphone stays on; a notification shows it", JarvisCore.speech.handsFree),
            row("lensConnect", "LensMoo glasses", JarvisCore.glassesDetail.ifBlank { "Connect paired glasses" } +
                (JarvisCore.glassesBattery?.let { " · $it%" } ?: ""), link = true),
            sw("vision", "Let JARVIS see", "Only when you ask it to look", p.visionAllowed),
            sw("voice", "Speak replies aloud", "Off keeps text only", p.speakReplies),
            sw("george", "George voice from the PC", JarvisCore.voiceDetail, p.pcVoice),
            sw("voiceFallback", "Phone voice when George is unavailable", if (p.phoneVoiceFallback) "Uses the phone's British voice" else "Off: text only, never a different voice", p.phoneVoiceFallback),
            row("voiceTest", "Test the voice", "Says one line with the current settings", acts = listOf(CcAction("voiceTest", "Speak"))),
            sw("glassesTalk", "דיבור בלחיצה במשקפיים", glassesTalkLine(), p.glassesTalk && JarvisCore.talkGesture != null),
            if (!p.glassesTalk || JarvisCore.talkGesture == null) null else row("talkGesture", "Talk gesture",
                JarvisCore.talkGesture!!.label(), acts = listOf(CcAction("learnGesture", "Teach again"))),
            sw("shutter", "צילום בלחיצה במשקפיים", shutterLine(), CameraDesk.keys.active),
            row("photoGesture", "מחווה לצילום", CameraDesk.photoGesture?.label() ?: "לא הוגדרה", acts = listOfNotNull(CcAction("learnPhoto", "למד מחווה"),
                if (CameraDesk.photoGesture == null) null else CcAction("unmapPhoto", "הסר", true))),
            row("keyTest", "בדיקת לחיצות", "מראה מה מגיע מהמשקפיים. לא מצלם", link = true),
            row("aim", "כיול לזיהוי צבע", if (p.aimAt == null) "לא הוגדר · נקבע במסך בדיקת הכיוון" else if (p.aimOn) "פועל" else "כבוי", link = true),
            if (!hasNotificationHub) null else sw("notes", "Watch notifications", if (NotificationCenter.hasAccess(c)) "Only the apps you choose" else "Needs notification access", p.watchNotifications),
            sw("english", "Always answer in English", "Whatever language you speak", p.alwaysEnglish),
            sw("alerts", "Proactive alerts", if (hasNotificationHub) "Announce messages and reminders" else "Announce reminders", p.proactiveAlerts),
            sw("quiet", "Quiet hours", "${AlertPolicy.hhmm(p.quietStart)}–${AlertPolicy.hhmm(p.quietEnd)}", p.quietHoursOn),
            sw("briefing", "Morning briefing", "Every day at ${AlertPolicy.hhmm(p.briefingAt)}", p.briefingOn),
            if (!hasNotificationHub) null else row("notifyApps", "Notification apps", p.notifyApps.mapNotNull { MonitoredApps.byPkg(it)?.name }.joinToString(", ").ifBlank { "None" }, link = true),
            if (!hasNotificationHub) null else row("retention", "Keep notification history", "${p.retentionDays} ${if (p.retentionDays == 1) "day" else "days"}", link = true),
            if (!hasNotificationHub) null else row("priority", "Priority contacts", p.priorityContacts.joinToString(", ").ifBlank { "None yet" }, link = true),
            row("quietTimes", "Quiet hours times", "${AlertPolicy.hhmm(p.quietStart)} to ${AlertPolicy.hhmm(p.quietEnd)}", link = true),
            row("briefingTime", "Briefing time", AlertPolicy.hhmm(p.briefingAt), link = true),
            row("exact", "Exact reminder times", if (ReminderAlarms.exact(c)) "Allowed" else "Not allowed · timing may vary", link = true,
                attention = !ReminderAlarms.exact(c)),
            row("calendarAccess", "Calendar access", if (CalendarSource.granted(c)) "Allowed" else "Not allowed", link = true, attention = !CalendarSource.granted(c)),
            if (!hasNotificationHub) null else row("notifyAccess", "Notification access", if (NotificationCenter.hasAccess(c)) "Allowed" else "Not allowed", link = true, attention = !NotificationCenter.hasAccess(c)),
            row("englishVoice", "Phone English voice", if (JarvisCore.speech.englishReady) (JarvisCore.speech.englishVoiceName ?: "Installed") else "Not installed · replies stay on screen", link = true,
                attention = !JarvisCore.speech.englishReady),
            if (!hasNotificationHub) null else row("history", "Delete notification history", "Removes everything stored on this phone", acts = listOf(CcAction("deleteHistory", "Delete all", true))),
            row("advanced", "Advanced tools", "Pairing, glasses, hardware check, files", link = true),
        )
        return page("settings", "Settings", rows)
    }

    private fun notifications(c: Context): JSONObject {
        if (!hasNotificationHub) return page("notifications", "Notifications", listOf(
            row("info", "No access to other apps", "JARVIS reminders still work."),
            row("full", "Notifications live in JARVIS Full", "Installed from the PC with adb · see docs/NOTIFICATION_ACCESS.md")),
            back = true, tabOf = "command")
        if (JarvisCore.prefs.notifyApps.isEmpty()) return page("notifications", "Notifications", listOf(
            row("notifyApps", "Choose apps", "No apps selected", link = true)), back = true, tabOf = "command")
        if (!NotificationCenter.hasAccess(c)) return page("notifications", "Notifications", listOf(
            row("grant", "Allow notification access", "Step 1 of 2", link = true, attention = true),
            row("restricted", "Blocked? Allow restricted settings", "App info → ⋮ → Allow restricted settings", link = true)),
            back = true, tabOf = "command", note = "JARVIS reads only the apps you choose. Everything stays on this phone.")
        val items = NotificationCenter.repo.recent(60)
        val rows = items.map { n ->
            val acts = buildList {
                if (NotificationCenter.canReply(n)) add(CcAction("reply", "Reply"))
                if (!n.read && !n.dismissed) add(CcAction("read", "Mark read"))
            }
            row(n.id, (n.sender ?: n.app).take(40), "${n.app} · ${hm.format(Date(n.timestamp))}" +
                (if (n.conversation != null && n.conversation != n.sender) " · ${n.conversation}" else "") +
                (if (n.dismissed) " · cleared" else if (!n.read) " · new" else ""),
                if (n.sensitive) "Hidden: looks like a security code. Open ${n.app} to read it." else n.text,
                attention = !n.read && !n.dismissed, acts = acts)
        }
        return page("notifications", "Notifications", rows, back = true, tabOf = "command",
            note = if (!JarvisCore.prefs.watchNotifications) "Watching is off in Settings." else null,
            empty = "Nothing yet from ${JarvisCore.prefs.notifyApps.mapNotNull { MonitoredApps.byPkg(it)?.name }.joinToString(", ")}.")
    }

    private fun notifyApps(c: Context): JSONObject {
        val sel = JarvisCore.prefs.notifyApps
        val rows = MonitoredApps.SUPPORTED.map { a ->
            val installed = runCatching { c.packageManager.getApplicationInfo(a.pkg, 0); true }.getOrElse { it !is PackageManager.NameNotFoundException }
            sw(a.pkg, a.name, if (installed) "Installed" else "Not installed on this phone", a.pkg in sel)
        }
        return page("notifyApps", "Notification apps", rows, back = true, tabOf = "settings",
            note = "Only these apps are read. Sender, title, text and time are stored on this phone for the period you choose.")
    }

    private fun remindersPage(): JSONObject {
        val rows = mutableListOf(row("add", "Add a reminder or task", "Or say \"remind me in 10 minutes to…\"", link = true))
        JarvisCore.reminders.open().forEach { r ->
            rows += row("r${r.id}", r.title.take(60), when {
                    r.posted -> "Alert posted · awaiting Done"
                    r.due == null -> "Task"
                    r.due <= System.currentTimeMillis() -> "Overdue · no alert posted"
                    else -> when_(r.due)
                },
                r.title, attention = r.due != null && r.due < System.currentTimeMillis(),
                acts = buildList {
                    if (r.needsAlarm && r.due!! > System.currentTimeMillis())
                        add(CcAction("retime:${r.due}", "שינוי זמן"))
                    add(CcAction("done", "סיום"))
                    add(CcAction("delete", "מחיקה", true))
                })
        }
        return page("reminders", "Reminders", rows, back = true, tabOf = "command")
    }
}
