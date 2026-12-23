package com.jarvis.glasses.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import com.jarvis.glasses.glasses.Gesture
import com.jarvis.glasses.glasses.MappingWizard
import com.jarvis.glasses.glasses.MediaKeys
import com.jarvis.glasses.glasses.Signal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lens Lab 04 · glasses gestures. 1) Which key each gesture sends, 2) whether taps arrive with the screen locked or
 * the lab in the background, 3) who keeps the keys when music plays, 4) gesture → spoken answer latency,
 * 5) long press → Bluetooth voice command. Only key codes and times are shown; nothing leaves the phone.
 */
class LensGestureActivity : Activity() {
    private lateinit var panel: LinearLayout
    private lateinit var stepView: TextView
    private lateinit var liveView: TextView
    private lateinit var reportView: TextView
    private lateinit var choices: RadioGroup
    private lateinit var wizardButton: Button
    private lateinit var logView: TextView
    private lateinit var stateView: TextView
    private lateinit var talkView: TextView
    private lateinit var audible: CheckBox
    private lateinit var autoReclaim: CheckBox
    private var wizard: MappingWizard? = null
    private val blue = Color.rgb(116, 222, 254)
    private val time = SimpleDateFormat("HH:mm:ss", Locale.UK)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float = 15f, tint: Int = Color.LTGRAY) = TextView(this).apply {
        text = value; textSize = size; setTextColor(tint); setPadding(0, dp(6), 0, dp(6))
        panel.addView(this, -1, -2)
    }
    private fun box(size: Float = 15f) = label("", size, Color.WHITE).apply {
        background = GradientDrawable().apply { setColor(0xff15263b.toInt()); cornerRadius = dp(12).toFloat() }
        setPadding(dp(14), dp(12), dp(14), dp(12)); textDirection = View.TEXT_DIRECTION_LTR; setTextIsSelectable(true)
        (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
    }
    private fun action(title: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; textSize = 16f
        background = GradientDrawable().apply { setColor(if (primary) blue else 0xff243750.toInt()); cornerRadius = dp(14).toFloat() }
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        setOnClickListener { click() }
        panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }
    private fun check(title: String) = CheckBox(this).apply {
        text = title; setTextColor(Color.WHITE); textSize = 15f; panel.addView(this, -1, -2)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = ScrollView(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL; fitsSystemWindows = true; setBackgroundColor(Color.rgb(9, 20, 34))
        }
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(36)) }
        page.addView(panel); setContentView(page)

        label("JARVIS   /   LENS LAB     04", 14f, blue).gravity = Gravity.END
        label("מחוות המשקפיים", 26f, Color.WHITE)
        label("בזמן הבדיקה המעבדה מקבלת את מקשי המדיה של הטלפון. הפעלת מוזיקה באפליקציה אחרת מחזירה אליה את המקשים. " +
            "אין מיקרופון, אין רשת ואין שינוי במשקפיים. הבדיקה נעצרת לבד.")

        label("1 · מיפוי מחוות", 20f, blue)
        label("עצור מוזיקה. לחץ התחלה, בצע כל מחווה פעם אחת ואז לחץ ‹הבא›. אם מחווה לא עושה כלום, לחץ ‹הבא› בכל זאת.")
        audible = check("צליל קצר בזמן התפיסה (לאבחון)")
        wizardButton = action("התחלת מיפוי", true) { wizardStep() }
        stepView = label("", 19f, Color.WHITE)
        liveView = box()
        reportView = box(14f)
        choices = RadioGroup(this).also { panel.addView(it, -1, -2) }
        action("העתקת הדוח (קודי מקשים בלבד)") { copyReport() }

        label("2 · מסך נעול ורקע", 20f, blue)
        label("לחץ ‹האזנה ל־3 דקות›, נעל את הטלפון, המתן 10 שניות ובצע נגיעה. אחר כך פתח את הטלפון וחזור לכאן. " +
            "כל אירוע מסומן: מסך כבוי, נעול, או מעבדה ברקע.")
        action("האזנה ל־3 דקות") { startService(3) }
        logView = box(14f)

        label("3 · מי מקבל את המקשים", 20f, blue)
        label("הפעל מוזיקה באפליקציה אחרת, עצור אותה, ואז נגע במשקפיים. אם האירוע מופיע כאן, JARVIS יכול לקבל את " +
            "המקשים בחזרה אחרי המוזיקה. אם המוזיקה מתחדשת, המקשים נשארו אצל הנגן.")
        autoReclaim = check("לקחת את המקשים בחזרה כשהמוזיקה נעצרת")
        stateView = box(14f)
        action("לקחת את המקשים עכשיו") { startService(3) }

        label("4 · מחווה ← תשובה קולית", 20f, blue)
        label("בחר בסעיף 1 מחווה ל־JARVIS. בכל פעם שהיא מגיעה המעבדה עונה ‹Yes, sir?› ומודדת את הזמן. " +
            "באפליקציה הראשית: Settings ← Glasses gestures.")
        talkView = box(14f)

        label("5 · לחיצה ארוכה ← פקודה קולית", 20f, blue)
        label("חלק מהאוזניות שולחות בלחיצה ארוכה בקשת זיהוי קולי. אנדרואיד עשוי לשאול איזו אפליקציה תטפל בה: " +
            "בחר JARVIS Lens Lab 04 ‹רק הפעם›. אם נפתח Google או Bixby, הבקשה לא הגיעה למעבדה.")

        action("עצירה וסיום") { LensGestureService.stop(this); wizard = null; render() }
    }

    private val entryListener: (LensGestureHub.Entry) -> Unit = { e ->
        wizard?.hit(e.hit)
        render()
    }
    private val stateListener: (String) -> Unit = { render() }

    override fun onResume() {
        super.onResume()
        LensGestureHub.labVisible = true
        LensGestureHub.listen(entryListener); LensGestureHub.onState(stateListener)
        render()
    }

    override fun onPause() {
        LensGestureHub.labVisible = false
        LensGestureHub.unlisten(entryListener); LensGestureHub.offState(stateListener)
        super.onPause()
    }

    private fun startService(minutes: Int) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 21)   // optional: shows the Stop notification
        }
        LensGestureService.start(this, minutes, audible.isChecked, autoReclaim.isChecked)
        render()
    }

    private fun wizardStep() {
        val w = wizard
        if (w == null || w.done) {
            LensGestureHub.clear()
            wizard = MappingWizard()
            startService(10)
        } else {
            w.next()
            if (w.done) finishWizard(w)
        }
        render()
    }

    private fun finishWizard(w: MappingWizard) {
        // One key per tap (several hits in the double-tap step) means taps must be counted by the app.
        val double = w.recorded.firstOrNull { it.step == MappingWizard.Step.DOUBLE_TAP }
        val perTap = double != null && double.hits.size >= 2 && double.hits.map { MediaKeys.signal(it.code) }.distinct().size == 1
        LensGestureHub.setTapWindow(this, if (perTap) 600 else 0)
        choices.removeAllViews()
        val current = LensGestureHub.talkGesture(this)
        val options = w.distinctGestures().map { it.second to it.first.he } +
            (if (LensGestureHub.log.any { it.hit.code == MediaKeys.VOICE_COMMAND }) listOf(Gesture(Signal.VOICE) to "פקודה קולית (לחיצה ארוכה)") else emptyList())
        listOf<Pair<Gesture?, String>>(null to "בלי מחווה ל־JARVIS").plus(options).forEach { (g, title) ->
            choices.addView(RadioButton(this).apply {
                text = if (g == null) title else "$title  ·  ${g.describe()}"; setTextColor(Color.WHITE); textSize = 15f
                isChecked = g == current
                setOnClickListener { LensGestureHub.setTalkGesture(this@LensGestureActivity, g); render() }
            })
        }
    }

    private fun copyReport() {
        val w = wizard
        val text = buildString {
            appendLine(if (w != null && w.done) w.report() else "Gesture map not finished")
            appendLine("Tap counting by app: " + if (LensGestureHub.tapWindow(this@LensGestureActivity) > 0) "yes" else "no")
            LensGestureHub.lastTalkLatencyMs?.let { appendLine("Gesture to voice: $it ms") }
            appendLine("Events (time, key, source, screen):")
            LensGestureHub.log.takeLast(40).forEach { appendLine(line(it)) }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Lens Lab gestures", text))
        Toast.makeText(this, "הדוח הועתק", Toast.LENGTH_SHORT).show()
    }

    private fun line(e: LensGestureHub.Entry): String {
        val where = listOfNotNull(
            if (!e.screenOn) "screen off" else null, if (e.locked) "locked" else null,
            if (!e.labVisible) "lab in background" else null,
        ).ifEmpty { listOf("lab open") }.joinToString(", ")
        val held = if (e.hit.heldMs > 0) " held ${e.hit.heldMs} ms" else ""
        return "${time.format(Date(e.wallMs))}  ${MediaKeys.name(e.hit.code)}$held  [${e.hit.source}]  $where"
    }

    private fun render() {
        val w = wizard
        wizardButton.text = when {
            w == null || w.done -> "התחלת מיפוי"
            w.index == w.steps.size - 1 -> "סיום"
            else -> "הבא"
        }
        stepView.text = when {
            w == null -> ""
            w.done -> "המיפוי הושלם"
            else -> "שלב ${w.index + 1} מתוך ${w.steps.size}  ·  ${w.step?.he}"
        }
        liveView.text = when {
            w == null -> "ממתין"
            w.done -> "—"
            else -> w.live().joinToString("\n") { MediaKeys.name(it.code) + if (it.heldMs > 0) "  held ${it.heldMs} ms" else "" }
                .ifEmpty { "ממתין למחווה…" }
        }
        reportView.text = if (w != null && w.done) w.report("Gesture map") else "הדוח יופיע בסוף המיפוי"
        reportView.visibility = if (w != null && w.done) View.VISIBLE else View.GONE
        val log = LensGestureHub.log
        logView.text = if (log.isEmpty()) "אין אירועים עדיין" else log.takeLast(15).joinToString("\n", transform = ::line)
        stateView.text = "Service: " + (if (LensGestureService.running) "listening" else "off") +
            "\nKeys: " + when (LensGestureHub.state) {
                "claimed" -> "taken by the lab"
                "claim-no-audio" -> "session active, silent clip failed"
                "lost" -> "another app is playing media (it has the keys)"
                "free" -> "media stopped; tap again or take the keys back"
                "released", "stopped" -> "released"
                else -> "not taken"
            }
        val talk = LensGestureHub.talkGesture(this)
        talkView.text = "Talk gesture: " + (talk?.describe() ?: "none") +
            "\nAnswers: ${LensGestureHub.talks}" + (LensGestureHub.lastTalkLatencyMs?.let { "\nGesture to voice: $it ms" } ?: "")
    }
}
