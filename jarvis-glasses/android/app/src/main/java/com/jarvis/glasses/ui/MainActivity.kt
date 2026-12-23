package com.jarvis.glasses.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.glasses.Family
import com.jarvis.glasses.glasses.GlassesProfiles
import com.jarvis.glasses.glasses.LensMooGlasses
import com.jarvis.glasses.glasses.MockGlasses
import com.jarvis.glasses.net.LinkState
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.service.JarvisService
import com.jarvis.glasses.vision.ImageUtil
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity(), JarvisCore.Ui {
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var input: EditText
    private lateinit var handsFree: CheckBox
    private lateinit var micButton: Button
    private lateinit var preview: android.widget.ImageView
    private var pendingCapture: Incoming.CaptureRequest? = null
    private var photoUri: Uri? = null
    private var afterPermission: (() -> Unit)? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val action = afterPermission
        afterPermission = null
        if (result.values.all { it }) action?.invoke() else toast("ההרשאה נדרשת לפעולה הזו")
    }

    private val scanQr = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let { pairWith(it) }
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photoUri
        val req = pendingCapture
        if (ok && uri != null && req != null) useImage(uri, req) else pendingCapture = null
    }

    private val pickFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) sendFile(uri)
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val req = pendingCapture
        if (uri != null && req != null) useImage(uri, req) else pendingCapture = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JarvisCore.init(this)
        setContentView(buildUi())
        ensure(listOf(Manifest.permission.RECORD_AUDIO) +
            if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()) {}
    }

    override fun onStart() {
        super.onStart()
        JarvisCore.ui = this
        logView.text = JarvisCore.log.joinToString("\n")
        onStateChanged()
    }

    override fun onStop() {
        if (JarvisCore.ui === this) JarvisCore.ui = null
        super.onStop()
    }

    // ------------------------------------------------------------------------------------------ UI
    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        root.addView(TextView(this).apply { text = "ג'רוויס"; textSize = 26f; setTypeface(null, Typeface.BOLD) })
        status = TextView(this).apply { textSize = 14f; setPadding(0, dp(4), 0, dp(8)) }
        root.addView(status)

        root.addView(row(
            button("סריקת קוד צימוד") { ensure(listOf(Manifest.permission.CAMERA)) { startScan() } },
            button("הדבקת קוד") { pastePairing() },
            button("התחבר מחדש") { JarvisCore.reconnectNow() },
        ))

        input = EditText(this).apply { hint = "כתוב בקשה (למשל: פתח כרום)"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
        root.addView(row(input, button("שלח") { JarvisCore.sendText(input.text.toString()); input.setText("") }), )
        (input.layoutParams as LinearLayout.LayoutParams).weight = 3f

        micButton = button("🎤 דבר") { ensure(listOf(Manifest.permission.RECORD_AUDIO)) { JarvisCore.pushToTalk() } }
        handsFree = CheckBox(this).apply {
            text = "ידיים חופשיות (מילת הפעלה)"
            setOnCheckedChangeListener { _, on -> setHandsFree(on) }
        }
        root.addView(row(micButton, handsFree))

        root.addView(label("צילום וצבעים"))
        root.addView(row(
            button("מה הצבע?") { JarvisCore.requestCapture("color.identify") },
            button("השווה שניים") { JarvisCore.requestCapture("color.compare") },
            button("תאר") { JarvisCore.requestCapture("vision.describe") },
        ))
        root.addView(row(
            button("שמור פריט") { askLabel { JarvisCore.requestCapture("outfit.save", it) } },
            button("מתאים?") { JarvisCore.requestCapture("color.match") },
            button("מהגלריה") { pendingCapture = Incoming.CaptureRequest("color.identify", null, null, null, "", null); pickImage.launch("image/*") },
        ))

        root.addView(label("מחשב"))
        root.addView(row(
            button("צילום מסך") { JarvisCore.command("desktop.screenshot") },
            button("שלח קובץ למחשב") { pickFile.launch("*/*") },
            button("מסכים") { JarvisCore.command("desktop.list_monitors") },
        ))
        preview = android.widget.ImageView(this).apply { adjustViewBounds = true; visibility = View.GONE; setOnClickListener { visibility = View.GONE } }
        root.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, dp(180)))

        root.addView(label("משקפיים"))
        root.addView(button("Lens Lab • בדיקת LensMoo ותצוגה חיה") {
            if (JarvisCore.glasses?.connected == true) toast("נתק קודם את חיבור המשקפיים במסך זה")
            else startActivity(Intent(this, LensLabActivity::class.java))
        })
        root.addView(row(
            button("חבר משקפיים") { ensureBluetooth { chooseGlasses() } },
            button("משקפיים מדומים") { JarvisCore.connectGlasses { MockGlasses(JarvisCore::mockFrame) } },
            button("נתק") { JarvisCore.disconnectGlasses() },
        ))
        root.addView(row(
            button("בדיקת חומרה") { JarvisCore.runHardwareValidation { q, options, answer ->
                AlertDialog.Builder(this).setTitle(q).setCancelable(false)
                    .setItems(options.toTypedArray()) { _, i -> answer(i) }.show()
            } },
        ))
        root.addView(row(
            button("הגדרות") { settings() },
            button("קול עברי") { installHebrewVoice() },
            button("ביטול צימוד") { confirmForget() },
        ))

        logView = TextView(this).apply { textSize = 14f; setTextIsSelectable(true) }
        logScroll = ScrollView(this).apply { addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return root
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(t: String) = TextView(this).apply { text = t; setTypeface(null, Typeface.BOLD); setPadding(0, dp(10), 0, dp(2)) }
    private fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } }
    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
    }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // --------------------------------------------------------------------------------- JarvisCore.Ui
    override fun onStateChanged() {
        val pc = when (JarvisCore.linkState) {
            LinkState.CONNECTED -> "מחובר ל-${JarvisCore.pcName}"
            LinkState.CONNECTING -> "מתחבר…"
            LinkState.IDLE -> if (JarvisCore.isPaired) "לא מחובר" else "לא מצומד — סרוק קוד צימוד מהמחשב"
            else -> JarvisCore.linkDetail
        }
        val g = JarvisCore.glasses
        val glasses = if (g != null && g.connected) "${g.displayName} (${g.family.name})" +
            (JarvisCore.glassesBattery?.let { ", סוללה $it%" } ?: "") else JarvisCore.glassesDetail.ifBlank { "לא מחוברים" }
        status.text = "מחשב: $pc\nמשקפיים: $glasses\nדיבור: ${JarvisCore.ttsDetail}" +
            if (JarvisCore.listening) "\n🎤 מקשיב…" else ""
        handsFree.setOnCheckedChangeListener(null)
        handsFree.isChecked = JarvisCore.speech.handsFree
        handsFree.setOnCheckedChangeListener { _, on -> setHandsFree(on) }
    }

    override fun onLog(line: String) {
        logView.append(if (logView.text.isEmpty()) line else "\n$line")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onConfirmRequest(req: Incoming.ConfirmRequest) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("לאשר פעולה? (${req.risk})")
            .setMessage(req.summaryHe)
            .setPositiveButton("אשר") { _, _ -> JarvisCore.confirm(req.confirmationId, true) }
            .setNegativeButton("בטל") { _, _ -> JarvisCore.confirm(req.confirmationId, false) }
            .setCancelable(false)
            .show()
        // The PC treats an unanswered confirmation as "no" when it expires; close the dialog too.
        val remainingMs = (req.expiresAt * 1000 - System.currentTimeMillis()).toLong().coerceIn(1_000, 300_000)
        main.postDelayed({ if (dialog.isShowing) dialog.dismiss() }, remainingMs)
    }

    override fun onImage(jpeg: ByteArray) {
        val bmp = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        preview.setImageBitmap(bmp)
        preview.visibility = View.VISIBLE
    }

    override fun requestPhoneCamera(req: Incoming.CaptureRequest): Boolean {
        pendingCapture = req
        ensure(listOf(Manifest.permission.CAMERA)) {
            val file = File(cacheDir, "captures").apply { mkdirs() }.resolve("capture.jpg")
            photoUri = FileProvider.getUriForFile(this, "$packageName.files", file)
            takePicture.launch(photoUri!!)
        }
        return true
    }

    // ------------------------------------------------------------------------------------- actions
    private fun useImage(uri: Uri, req: Incoming.CaptureRequest) {
        pendingCapture = null
        bg.execute {
            try {
                val raw = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val jpeg = ImageUtil.prepareJpeg(raw)
                main.post { JarvisCore.deliverImage(jpeg, req) }
            } catch (e: Exception) {
                main.post { toast("לא הצלחתי לקרוא את התמונה: ${e.message}") }
            }
        }
    }

    private fun sendFile(uri: Uri) {
        bg.execute {
            try {
                val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file.bin"
                val data = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                if (data.size > 8 * 1024 * 1024) { main.post { toast("הקובץ גדול מ-8MB; העבר אותו בדרך אחרת") }; return@execute }
                main.post {
                    JarvisCore.command("transfer.receive", org.json.JSONObject().put("filename", name)
                        .put("data_b64", java.util.Base64.getEncoder().encodeToString(data)))
                    toast("נשלח: $name (המחשב יבקש אישור)")
                }
            } catch (e: Exception) {
                main.post { toast("לא הצלחתי לקרוא את הקובץ: ${e.message}") }
            }
        }
    }

    private fun setHandsFree(on: Boolean) {
        if (!on) { JarvisCore.setHandsFree(false); return }
        ensure(listOf(Manifest.permission.RECORD_AUDIO)) {
            JarvisCore.setHandsFree(true)
            JarvisService.start(this)
        }
    }

    private fun startScan() {
        scanQr.launch(ScanOptions().setPrompt("סרוק את קוד הצימוד שמוצג במחשב").setBeepEnabled(false)
            .setOrientationLocked(false).setDesiredBarcodeFormats(ScanOptions.QR_CODE))
    }

    private fun pastePairing() {
        val field = EditText(this).apply { hint = "{\"v\":1,…}" }
        AlertDialog.Builder(this).setTitle("הדבק את קוד הצימוד מהמחשב").setView(field)
            .setPositiveButton("צמד") { _, _ -> pairWith(field.text.toString()) }
            .setNegativeButton("ביטול", null).show()
    }

    private fun pairWith(raw: String) {
        toast("מצמד…")
        JarvisCore.pair(raw, Build.MODEL ?: "Android") { ok, msg -> toast(if (ok) "צומד עם $msg" else "הצימוד נכשל: $msg") }
    }

    private fun confirmForget() {
        AlertDialog.Builder(this).setMessage("לבטל את הצימוד עם המחשב? יהיה צריך לסרוק קוד חדש.")
            .setPositiveButton("בטל צימוד") { _, _ -> JarvisCore.forgetPairing() }
            .setNegativeButton("השאר", null).show()
    }

    private fun askLabel(then: (String?) -> Unit) {
        val field = EditText(this).apply { hint = "למשל: החולצה הכחולה" }
        AlertDialog.Builder(this).setTitle("איך לקרוא לפריט?").setView(field)
            .setPositiveButton("צלם") { _, _ -> then(field.text.toString().trim().ifEmpty { null }) }
            .setNegativeButton("ביטול", null).show()
    }

    private fun installHebrewVoice() {
        runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }
            .onFailure { toast("פתח הגדרות ← המרת טקסט לדיבור והתקן עברית") }
    }

    private fun settings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val wake = EditText(this).apply { setText(JarvisCore.store.wakeWords.joinToString(", ")); hint = "מילות הפעלה, מופרדות בפסיק" }
        val owner = EditText(this).apply {
            setText(JarvisCore.store.lensMooOwnerId ?: ""); hint = "Owner ID של LensMoo (אם נדרש)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val offline = CheckBox(this).apply { text = "העדף זיהוי דיבור לא מקוון"; isChecked = JarvisCore.store.preferOfflineSpeech }
        val sco = CheckBox(this).apply { text = "נתב שמע דרך המשקפיים (ניסיוני)"; isChecked = JarvisCore.speech.useBluetoothHeadset }
        box.addView(TextView(this).apply { text = "מילות הפעלה" }); box.addView(wake)
        box.addView(TextView(this).apply { text = "מזהה בעלים למשקפי LensMoo" }); box.addView(owner)
        box.addView(offline); box.addView(sco)
        AlertDialog.Builder(this).setTitle("הגדרות").setView(box)
            .setPositiveButton("שמור") { _, _ ->
                JarvisCore.setWakeWords(wake.text.split(',', '،'))
                JarvisCore.store.lensMooOwnerId = owner.text.toString().trim().ifEmpty { null }
                JarvisCore.store.preferOfflineSpeech = offline.isChecked
                JarvisCore.speech.preferOffline = offline.isChecked
                if (sco.isChecked != JarvisCore.speech.useBluetoothHeadset) {
                    ensureBluetooth { JarvisCore.speech.useBluetoothHeadset = sco.isChecked }
                }
            }
            .setNegativeButton("ביטול", null).show()
    }

    private fun ensureBluetooth(then: () -> Unit) =
        if (Build.VERSION.SDK_INT >= 31) ensure(listOf(Manifest.permission.BLUETOOTH_CONNECT), then) else then()

    @SuppressLint("MissingPermission")
    private fun chooseGlasses() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) { toast("הבלוטות' כבוי"); return }
        val devices = adapter.bondedDevices.orEmpty().sortedBy { GlassesProfiles.classifyName(it.name).ordinal }
        if (devices.isEmpty()) { toast("אין מכשירים מצומדים. צמד את המשקפיים בהגדרות הבלוטות' של הטלפון."); return }
        val labels = devices.map {
            val family = GlassesProfiles.classifyName(it.name)
            val hint = if (family == Family.TUNEBUDS) "LensMoo / TuneBuds" else family.name
            "${it.name ?: it.address} — $hint"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("בחר את המשקפיים").setItems(labels) { _, i ->
            val d = devices[i]
            when (GlassesProfiles.classifyName(d.name)) {
                Family.LENSMOO -> connectLensMoo(d.address)
                Family.TUNEBUDS -> AlertDialog.Builder(this)
                    .setTitle("באיזו אפליקציה המשקפיים עובדים?")
                    .setMessage("השם לבדו לא מספיק לזיהוי. לחיבור מלא דרך LensMoo נדרש Owner ID. אפשר להתחיל בבדיקה ב־Lens Lab.")
                    .setPositiveButton("LensMoo") { _, _ -> connectLensMoo(d.address) }
                    .setNeutralButton("בדיקה בלבד") { _, _ -> startActivity(Intent(this, LensLabActivity::class.java)) }
                    .setNegativeButton("ביטול", null).show()
                Family.HEYCYAN -> AlertDialog.Builder(this)
                    .setMessage("משפחת המשקפיים הזו (${GlassesProfiles.classifyName(d.name).name}) עדיין לא נתמכת באפליקציה. " +
                        "בינתיים אפשר לצלם בטלפון. פרטים ב-HARDWARE_VALIDATION.md.")
                    .setPositiveButton("הבנתי", null).show()
                else -> AlertDialog.Builder(this)
                    .setMessage("לא זיהיתי את סוג המשקפיים לפי השם. לנסות את פרוטוקול LensMoo? (קריאה וצילום בלבד; לא משנה קושחה)")
                    .setPositiveButton("נסה") { _, _ -> connectLensMoo(d.address) }
                    .setNegativeButton("ביטול", null).show()
            }
        }.show()
    }

    private fun connectLensMoo(address: String) {
        val owner = JarvisCore.store.lensMooOwnerId
        if (owner.isNullOrBlank()) { toast("הזן קודם מזהה בעלים (Owner ID) בהגדרות"); settings(); return }
        JarvisCore.store.lastGlassesAddress = address
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        JarvisCore.connectGlasses { LensMooGlasses.bluetooth(adapter.getRemoteDevice(address), owner) }
        JarvisService.start(this)
    }

    private fun ensure(perms: List<String>, then: () -> Unit) {
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) then() else { afterPermission = then; permissions.launch(missing.toTypedArray()) }
    }
}
