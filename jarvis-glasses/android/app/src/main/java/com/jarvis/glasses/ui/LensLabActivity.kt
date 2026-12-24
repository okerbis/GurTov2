package com.jarvis.glasses.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.*
import android.widget.*
import com.jarvis.glasses.glasses.*
import java.util.concurrent.ArrayBlockingQueue
import kotlin.concurrent.thread

/** Also built independently without Internet, phone camera, microphone or notification listener access. */
class LensLabActivity : Activity() {
    private lateinit var panel: LinearLayout
    private lateinit var status: TextView
    private lateinit var owner: EditText
    private lateinit var root: FrameLayout
    private lateinit var page: ScrollView
    private val actions = mutableListOf<Button>()
    private var selected: BluetoothDevice? = null
    private val gate = LabOwnerGate()
    private var busy = false
    private var waitingForSurface = false
    @Volatile private var running = false
    private val blue = Color.rgb(116, 222, 254)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun card(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(15).toFloat() }
    private fun label(value: String, size: Float, tint: Int) = TextView(this).apply {
        text = value; textSize = size; setTextColor(tint); setPadding(0, dp(7), 0, dp(7))
        panel.addView(this, -1, -2)
    }
    private fun action(title: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; textSize = 17f
        background = card(if (primary) blue else 0xff243750.toInt())
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        setOnClickListener { if (!busy) click() }
        actions.add(this)
        panel.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        root = FrameLayout(this).apply {
            setBackgroundColor(0xff091422.toInt())
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true
        }
        page = ScrollView(this)
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(36))
        }
        page.addView(panel); root.addView(page); setContentView(root)
        label("JARVIS   /   LENS LAB     06", 14f, blue).gravity = Gravity.END
        label("בדיקת המשקפיים", 28f, Color.WHITE)
        val preview = android.content.Intent().setClassName(this, "com.jarvis.glasses.ui.LensFrameActivity")
        if (packageManager.queryIntentActivities(preview, 0).isNotEmpty()) {
            action("הגדלה וזיהוי צבעים מ־LensMoo", true) { startActivity(preview) }
            label("בדיקה מקומית עם LensMoo פתוחה. אין צורך במזהה או בחיבור ישיר.", 15f, Color.LTGRAY)
        }
        val gestures = android.content.Intent(this, LensGestureActivity::class.java)
        if (packageManager.queryIntentActivities(gestures, 0).isNotEmpty()) {
            action("מחוות: מיפוי, מסך נעול ותשובה קולית", true) { startActivity(gestures) }
        }
        action("צבע מתמונה  /  בדיקת לחצנים") {
            startActivity(android.content.Intent(this, LensToolsActivity::class.java))
        }
        label("חיבור ישיר בלבד  ·  SPP", 19f, blue)
        label("לבדיקות הבאות בלבד, סגור את LensMoo והשאר את המשקפיים מחוברים בבלוטות׳. בחר אותם מהרשימה כדי לבדוק התאמה ל־LensMoo.", 16f, Color.LTGRAY)
        action("בחירת משקפיים ובדיקת LensMoo", true) { choose() }
        status = label("ממתין לבחירה • הבדיקה אינה מפעילה מצלמה", 16f, Color.WHITE).apply {
            background = card(0xff15263b.toInt())
            setPadding(dp(15), dp(16), dp(15), dp(16))
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(16)
            setTextIsSelectable(true)
        }
        label("האזנה לאירועי מגע  ·  SPP", 19f, blue)
        label("אחרי בדיקת ההתאמה: החיבור נשאר פתוח 60 שניות בלי אימות בעלים ובלי פקודות חדשות. נגע, החלק ולחץ על " +
            "המשקפיים. יוצגו רק שמות הצמתים שהמשקפיים שולחים (כמו C001, C101, C107) ואורך הנתונים. אם לא מגיע דבר, אין מסקנה.", 15f, Color.LTGRAY)
        action("האזנה ל־60 שניות") {
            val d = selected ?: return@action message("קודם בחר את המשקפיים והשלם בדיקת התאמה.")
            runListen(d)
        }
        label("בדיקת מזהה", 19f, blue)
        label("רק אם כבר יש לך מזהה בעלים מאומת של חשבון LensMoo. לפי דגמים דומים הוא כולל 32 תווים (0–9, A–F). אין להזין Device ID, סיסמה או דוא״ל. הבדיקה לא מפעילה מצלמה ולא מסנכרנת שעון.", 15f, Color.LTGRAY)
        owner = EditText(this).apply {
            hint = "LensMoo Owner ID"; textDirection = View.TEXT_DIRECTION_LTR; isSingleLine = true; isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { gate.reset() }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
        }
        panel.addView(owner, -1, -2)
        action("בדיקת מזהה בלבד", true) {
            val d = selected ?: return@action message("קודם בחר את המשקפיים והשלם בדיקת התאמה.")
            val id = owner.text.toString().trim()
            val ticket = gate.begin(id) ?: return@action message("הפורמט אינו תואם למזהה החשבון המתועד. לא נשלח דבר. אפשר לדלג על הבדיקה.")
            runCheck(d, id, null, ticket = ticket)
        }
        label("חיבור מלא  ·  אחרי אישור המזהה", 18f, blue)
        label("בדיקת הסוללה והשידור מבצעים חיבור מלא שכולל סנכרון שעון.", 14f, Color.LTGRAY)
        action("בדיקת סוללה") { full(false) }
        action("תצוגה חיה במסך מלא • ניסיוני") { full(true) }
        label("ללא הקלטה. התצוגה נעצרת ביציאה או אחרי דקה.", 14f, Color.LTGRAY)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code == 12 && grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) choose()
        else status.text = "נדרשת הרשאת מכשירים בקרבת מקום."
    }

    @SuppressLint("MissingPermission")
    private fun choose() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 12); return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter?.isEnabled != true) { status.text = "הפעל Bluetooth ונסה שוב."; return }
        val list = adapter.bondedDevices.sortedBy { it.name.orEmpty() }
        if (list.isEmpty()) { status.text = "אין מכשירים מצומדים. יש לצמד את המשקפיים בהגדרות הטלפון."; return }
        AlertDialog.Builder(this).setTitle("בחר משקפי LensMoo")
            .setItems(list.map { it.name ?: "מכשיר • " + it.address.takeLast(5) }.toTypedArray()) { _, i ->
                gate.reset()
                selected = null
                owner.text.clear()
                runCheck(list[i], null, null)
            }.setNegativeButton("ביטול", null).show()
    }

    private fun full(video: Boolean) {
        val d = selected ?: return message("יש להשלים בדיקת התאמה קודם.")
        val id = owner.text.toString().trim()
        if (!gate.allowsFull(id)) return message("יש להשלים בהצלחה בדיקת מזהה בלבד לפני חיבור מלא.")
        if (!video) { runCheck(d, id, null); return }
        waitingForSurface = true
        val surface = SurfaceView(this)
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        frame.addOnLayoutChangeListener { _, l,t,r,b,_,_,_,_ ->
            val w = minOf(r-l, (b-t)*4/3)
            if (surface.layoutParams.width != w) surface.layoutParams = FrameLayout.LayoutParams(w,w*3/4,Gravity.CENTER)
        }
        val stop = Button(this).apply {
            text = "מתחבר…  •  עצירה"
            setOnClickListener {
                running = false; text = "עוצר…"
                if (waitingForSurface) { waitingForSurface = false; root.removeView(frame) }
            }
        }
        frame.addView(stop, FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(22) })
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                if (!busy && waitingForSurface && frame.parent != null) {
                    waitingForSurface = false
                    runCheck(d, id, h.surface, stop)
                }
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, height: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { running = false }
        })
        root.addView(frame)
    }

    private fun message(value: String) { status.text = value; page.smoothScrollTo(0,0) }
    private fun runCheck(device: BluetoothDevice, id: String?, surface: Surface?, stop: Button? = null, ticket: Long? = null) {
        if (busy) return
        busy = true; running = true
        owner.isEnabled = false
        actions.forEach { it.isEnabled = false }
        val lines = mutableListOf<String>()
        fun report(line: String) {
            lines.add(line)
            val snapshot = lines.joinToString("\n")
            runOnUiThread { if (!isDestroyed) message(snapshot) }
        }
        thread(name = "LensLab") {
            var step = "SPP"
            try {
                report("פתיחת חיבור Bluetooth • SPP")
                LensMooSession(LensMooGlasses.openTransport(device)).use { s ->
                    if (!running) return@use
                    s.startReader()
                    if (id == null) {
                        s.probe {
                            step = it
                            report(when (it) {
                                "0001" -> "✓ חיבור פתוח  ·  בודק 0001"
                                "0002" -> "✓ תגובה ראשונה  ·  בודק 0002"
                                else -> "✓ אימות מכשיר  ·  בודק 7100"
                            })
                        }
                        runOnUiThread { selected = device }
                        report("✓ בדיקת LensMoo עברה. החיבור נסגר לפני אימות בעלים. המצלמה טרם נבדקה.")
                    } else if (ticket != null) {
                        val result = s.checkOwner(id) { current ->
                            step = current
                            if (current == "102E") report("✓ המכשיר זוהה. ממתין לאישור המזהה.")
                        }
                        runOnUiThread { gate.finish(ticket, result) }
                        when (result) {
                            LensMooSession.OwnerResult.ACCEPTED -> report("✓ המזהה התקבל ב־102E. אפשר להמשיך לבדיקת סוללה.")
                            LensMooSession.OwnerResult.NOT_ACCEPTED -> {
                                report("המזהה לא אושר ב־102E. אין לנסות וריאציות.")
                            }
                            LensMooSession.OwnerResult.UNKNOWN -> report("תשובה לא מוכרת ב־102E. אין מסקנה לגבי המזהה.")
                        }
                    } else {
                        step = "אימות וחיבור"
                        val info = s.handshake(id)
                        report("✓ חיבור מלא  ·  סוללה " + (info.battery?.let { "$it%" } ?: "לא זמינה"))
                        if (surface != null && running) {
                            step = "וידאו"
                            val frames = showVideo(s, surface) { runOnUiThread { stop?.text = "שידור חי  •  עצירה" } }
                            report("התצוגה נעצרה. מספר תמונות שפוענחו: $frames")
                        }
                    }
                }
            } catch (e: Exception) {
                val detail = (e as? GlassesException)?.messageHe ?: "בדוק שהמשקפיים פנויים ונסה שוב."
                if (ticket != null) report("אין תוצאת אימות. לא ניתן לקבוע שהמזהה שגוי.")
                report("נעצר בשלב $step • $detail" + if (step == "וידאו") "\nודא שמצלמת המשקפיים כבויה." else "")
            } finally {
                runOnUiThread {
                    if (root.childCount > 1) root.removeViewAt(1)
                    owner.isEnabled = true
                    actions.forEach { it.isEnabled = true }
                    running = false; busy = false
                }
            }
        }
    }

    /** Prefix, then listen only; unsolicited node names and payload lengths are shown (never their values). */
    private fun runListen(device: BluetoothDevice) {
        if (busy) return
        busy = true; running = true
        actions.forEach { it.isEnabled = false }
        val lines = mutableListOf<String>()
        val start = SystemClock.elapsedRealtime()
        val listening = java.util.concurrent.atomic.AtomicBoolean(false)
        fun report(line: String) {
            synchronized(lines) { lines.add(line); while (lines.size > 40) lines.removeAt(1) }
            val snapshot = synchronized(lines) { lines.joinToString("\n") }
            runOnUiThread { if (!isDestroyed) message(snapshot) }
        }
        thread(name = "LensLab-listen") {
            var step = "SPP"
            var count = 0
            try {
                report("פתיחת חיבור Bluetooth • SPP")
                LensMooSession(LensMooGlasses.openTransport(device), onNode = { urn, format, length ->
                    if (listening.get() && count < 60) {
                        count++
                        val sec = (SystemClock.elapsedRealtime() - start) / 1000
                        report("+${sec}s  ·  $urn  ·  format $format  ·  $length bytes")
                    }
                }).use { s ->
                    s.startReader()
                    s.listen({ stage ->
                        step = stage
                        if (stage == "listen") { listening.set(true); report("✓ מאזין 60 שניות. נגע, החלק ולחץ על המשקפיים.") }
                    }, 60_000) { running }
                }
                report(if (count == 0) "לא התקבלו אירועים. ייתכן שהמשקפיים שולחים אותם רק אחרי אימות בעלים." else "הסתיים: $count אירועים.")
            } catch (e: Exception) {
                val detail = (e as? GlassesException)?.messageHe ?: "בדוק שהמשקפיים פנויים ושאפליקציית LensMoo סגורה."
                report("נעצר בשלב $step • $detail")
            } finally {
                runOnUiThread { actions.forEach { it.isEnabled = true }; running = false; busy = false }
            }
        }
    }

    private fun showVideo(s: LensMooSession, surface: Surface, ready: () -> Unit): Int {
        val decoder = MediaCodec.createDecoderByType("video/avc")
        var rendered = 0
        try {
            decoder.configure(MediaFormat.createVideoFormat("video/avc", 320, 240), surface, null, 0)
            decoder.start()
            val packets = ArrayBlockingQueue<ByteArray>(12)
            val info = MediaCodec.BufferInfo()
            val start = SystemClock.elapsedRealtime()
            var last = start
            s.preview({ packets.offer(it) }) {
                val now = SystemClock.elapsedRealtime()
                if (!running || !surface.isValid || now - start > 60000) false
                else {
                    if (now - last > 8000) throw GlassesException("לא התקבלה תמונה ניתנת להצגה במשך 8 שניות.")
                    val slot = if (packets.isEmpty()) -1 else decoder.dequeueInputBuffer(5000)
                    if (slot >= 0) {
                        val bytes = packets.remove()
                        decoder.getInputBuffer(slot)!!.put(bytes)
                        decoder.queueInputBuffer(slot,0,bytes.size,now*1000,0)
                    }
                    while (true) {
                        val output = decoder.dequeueOutputBuffer(info, 0)
                        if (output < 0) break
                        decoder.releaseOutputBuffer(output, info.size > 0)
                        if (info.size == 0) continue
                        last = now
                        if (++rendered == 1) ready()
                    }
                    true
                }
            }
        } finally { decoder.release() }
        return rendered
    }

    override fun onPause() {
        running = false
        gate.reset()
        owner.text.clear()
        if (waitingForSurface) { waitingForSurface = false; root.removeViewAt(1) }
        super.onPause()
    }
}
