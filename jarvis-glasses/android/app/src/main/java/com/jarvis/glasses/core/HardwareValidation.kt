package com.jarvis.glasses.core

import android.graphics.BitmapFactory
import android.os.Build
import com.jarvis.glasses.glasses.GlassesAdapter
import com.jarvis.glasses.glasses.LensMooGlasses
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Guided on-device validation (mirror of jarvis/glasses/validation.py CHECKS). Runs on a background
 * thread; questions for the user go through [ask], which must answer on any thread.
 * Read-only towards the glasses: info, battery, one photo, button events. No firmware access.
 */
class HardwareValidation(
    private val glasses: GlassesAdapter,
    private val ask: (question: String, options: List<String>, answer: (Int) -> Unit) -> Unit,
    private val say: (String) -> Unit,
) {
    private val results = JSONArray()
    @Volatile var aiButtonLatch: CountDownLatch? = null

    private fun add(check: String, status: String, detail: String, measured: JSONObject? = null) {
        results.put(JSONObject().put("check", check).put("status", status).put("detail", detail)
            .apply { if (measured != null) put("measured", measured) })
    }

    private fun question(q: String, options: List<String>): Int {
        val latch = CountDownLatch(1)
        var choice = -1
        say(q)
        ask(q, options) { choice = it; latch.countDown() }
        latch.await(5, TimeUnit.MINUTES)
        return choice
    }

    fun run(): JSONObject {
        add("identify", "pass", "${glasses.displayName} → ${glasses.family.name}")
        val apps = listOf("LensMoo", "TuneBuds / AB Mate", "HeyCyan", "אחרת / לא יודע")
        val app = question("באיזו אפליקציה רשמית המשקפיים עובדים?", apps)
        add("companion_app", if (app in 0..2) "pass" else "skip", apps.getOrElse(app) { "no answer" })

        var model = ""; var firmware = ""
        val info = (glasses as? LensMooGlasses)?.info
        if (info != null) {
            model = info.model; firmware = info.version
            add("connect", "pass", "handshake ok: $model $firmware", JSONObject().put("model", model).put("firmware", firmware))
        } else add("connect", "skip", "adapter ${glasses.family.name} has no device-info handshake")

        runCatching { glasses.battery() }.fold(
            { pct -> if (pct != null && pct in 0..100) add("battery", "pass", "$pct%", JSONObject().put("percent", pct))
                     else add("battery", "fail", "no value") },
            { add("battery", "fail", it.message ?: it.javaClass.simpleName) })

        runCatching { glasses.capturePhoto() }.fold({ jpeg ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            if (o.outWidth > 0) {
                val m = JSONObject().put("width", o.outWidth).put("height", o.outHeight).put("bytes", jpeg.size)
                add("photo_capture", "pass", "${o.outWidth}x${o.outHeight}, ${jpeg.size / 1024} KB", m)
                add("media_download", "pass", "JPEG downloaded and decoded", m)
            } else add("photo_capture", "fail", "downloaded data is not a decodable image")
        }, { add("photo_capture", "fail", it.message ?: it.javaClass.simpleName) })

        val latch = CountDownLatch(1).also { aiButtonLatch = it }
        say("לחץ עכשיו על כפתור ה-AI במשקפיים.")
        val pressed = latch.await(20, TimeUnit.SECONDS)
        aiButtonLatch = null
        add("ai_button", if (pressed) "pass" else "fail", if (pressed) "event received" else "no event within 20 s")

        val yesNo = listOf("כן", "לא", "לא נבדק")
        fun yn(check: String, q: String) {
            val s = when (question(q, yesNo)) { 0 -> "pass"; 1 -> "fail"; else -> "skip" }
            add(check, s, q)
        }
        yn("hfp_speaker", "האם שמעת את ההודעות שלי בתוך המשקפיים (ולא רק בטלפון)?")
        yn("hfp_microphone", "האם זיהוי הדיבור עבד כשדיברת למיקרופון של המשקפיים, עם הטלפון רחוק?")
        val d = question("האם יש במשקפיים תצוגה כלשהי שאפשר לראות?", listOf("יש תצוגה", "אין תצוגה", "לא בטוח"))
        add("display", when (d) { 0 -> "pass"; 1 -> "absent"; else -> "skip" }, "user answer")
        yn("reconnect", "כבה והדלק את המשקפיים. האם האפליקציה התחברה מחדש לבד תוך דקה?")

        return JSONObject().put("schema", 1).put("family", glasses.family.name).put("device_name", glasses.displayName)
            .put("model", model).put("firmware", firmware).put("phone_model", Build.MODEL ?: "")
            .put("android_version", Build.VERSION.RELEASE ?: "").put("companion_app", apps.getOrElse(app) { "" })
            .put("created_at", System.currentTimeMillis() / 1000.0).put("results", results)
    }
}
