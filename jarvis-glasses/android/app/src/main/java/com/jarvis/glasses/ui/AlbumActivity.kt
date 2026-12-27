package com.jarvis.glasses.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.*
import android.widget.*
import com.jarvis.glasses.core.CameraDesk
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.core.TvShow
import com.jarvis.glasses.store.Album
import com.jarvis.glasses.store.AlbumPhoto
import com.jarvis.glasses.vision.ImageUtil
import java.util.concurrent.Executors

/**
 * Albums on this phone: review, remove, delete, and choose exactly which pictures go to which screen. The PC then
 * asks for approval of that choice. A chosen picture has a tick, a number and a thick frame, not only a colour.
 */
class AlbumActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val disk = Executors.newSingleThreadExecutor()
    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024) { override fun sizeOf(k: String, b: Bitmap) = b.byteCount / 1024 + 1 }
    private lateinit var box: LinearLayout
    private var album: Album? = null
    private val chosen = LinkedHashSet<String>()
    private var present = false
    private var grid: BaseAdapter? = null
    private var tvButton: Button? = null
    private var openButton: Button? = null
    private var removeButton: Button? = null
    private var count: TextView? = null
    private var waiting = false
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        JarvisCore.init(this)
        present = saved == null && intent.getBooleanExtra(PRESENT, false)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.rgb(4, 13, 25))
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnApplyWindowInsetsListener { v, w ->
                @Suppress("DEPRECATION") v.setPadding(dp(14), w.systemWindowInsetTop + dp(6), dp(14), w.systemWindowInsetBottom + dp(6)); w
            }
        }
        setContentView(box)
        load(saved?.getString(ID) ?: intent.getStringExtra(ID))
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString(ID, album?.id) }
    override fun onDestroy() { disk.shutdown(); main.removeCallbacksAndMessages(null); super.onDestroy() }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (album != null && intent.getStringExtra(ID) == null) load(null) else @Suppress("DEPRECATION") super.onBackPressed() }

    private fun onUi(task: () -> Unit) { main.post { if (!isDestroyed && !isFinishing) task() } }
    private fun say(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    private fun label(t: String, size: Float) = TextView(this).apply { text = t; textSize = size; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)) }
    private fun button(t: String, action: () -> Unit) = Button(this).apply { text = t; textSize = 16f; isAllCaps = false; minHeight = dp(50); setOnClickListener { action() } }
    private fun row(vararg b: Button) = LinearLayout(this).apply { b.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) } }

    private fun load(id: String?) = disk.execute {
        val one = id?.let { CameraDesk.albums.get(it) }
        val all = if (one == null) CameraDesk.albums.all() else emptyList()
        onUi { if (one != null) showAlbum(one) else showList(all) }
    }

    private fun showList(all: List<Album>) {
        album = null; chosen.clear(); grid = null
        box.removeAllViews()
        box.addView(label("האלבומים שלי", 22f))
        box.addView(label(if (all.isEmpty()) "אין עדיין אלבומים. אמור ״התחל אלבום״ ושם, או בחר איסוף תמונות בכלים." else "נשמרים רק בטלפון הזה", 15f))
        val day = java.text.SimpleDateFormat("d.M.yyyy", java.util.Locale.UK)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        all.forEach { a -> list.addView(button("${a.name}\n${amount(a.photos.size)} · ${day.format(java.util.Date(a.created))}") { load(a.id) }) }
        box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        box.addView(button("חזרה") { finish() })
    }

    private fun amount(n: Int) = if (n == 1) "תמונה אחת" else "$n תמונות"

    private fun showAlbum(a: Album) {
        album = a
        chosen.retainAll(a.photos.map { it.id }.toSet())
        if (present) { present = false; a.photos.take(MAX_SHOW).forEach { chosen += it.id } }
        box.removeAllViews()
        box.addView(label(a.name, 22f))
        count = label("", 15f); box.addView(count)
        val adapter = object : BaseAdapter() {
            override fun getCount() = a.photos.size
            override fun getItem(i: Int) = a.photos[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup?): View =
                ((old as? Cell) ?: Cell(this@AlbumActivity)).also { bind(it, a, a.photos[i], i) }
        }
        grid = adapter
        box.addView(GridView(this).apply {
            numColumns = GridView.AUTO_FIT; columnWidth = dp(108); horizontalSpacing = dp(6); verticalSpacing = dp(6); this.adapter = adapter
            setOnItemClickListener { _, _, i, _ -> val id = a.photos[i].id; if (!chosen.add(id)) chosen.remove(id); changed() }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        openButton = button("פתח") { chosen.singleOrNull()?.let { open(a, it) } }
        removeButton = button("הסר") { remove(a) }
        box.addView(row(button("בחר הכול / נקה") { if (chosen.isEmpty()) a.photos.forEach { chosen += it.id } else chosen.clear(); changed() }, openButton!!, removeButton!!))
        tvButton = button("") { chooseScreen(a) }
        box.addView(tvButton)
        box.addView(row(button("מחק אלבום") { deleteAlbum(a) }, button("חזרה") { @Suppress("DEPRECATION") onBackPressed() }))
        changed()
    }

    private fun changed() {
        val a = album ?: return
        count?.text = "${amount(a.photos.size)}, נבחרו ${chosen.size}"
        openButton?.isEnabled = chosen.size == 1
        removeButton?.isEnabled = chosen.isNotEmpty()
        tvButton?.apply { text = if (chosen.isEmpty()) "בחר תמונות להצגה בטלוויזיה" else "הצג ${amount(chosen.size)} בטלוויזיה"; isEnabled = chosen.isNotEmpty() && !waiting }
        grid?.notifyDataSetChanged()
    }

    private fun bind(cell: Cell, a: Album, p: AlbumPhoto, i: Int) {
        val on = p.id in chosen
        cell.photo = p.id; cell.number = i + 1; cell.on = on
        cell.contentDescription = "תמונה ${i + 1} מתוך ${a.photos.size}, ${if (on) "נבחרה" else "לא נבחרה"}"
        cell.bitmap = thumbs.get(p.id)
        cell.invalidate()
        if (cell.bitmap == null) disk.execute {
            if (cell.photo != p.id) return@execute       // scrolled away already
            val b = runCatching { decode(a.id, p.id, 320) }.getOrNull() ?: return@execute
            onUi { thumbs.put(p.id, b); if (cell.photo == p.id) { cell.bitmap = b; cell.invalidate() } }
        }
    }

    private fun decode(albumId: String, id: String, side: Int): Bitmap? =
        CameraDesk.albums.bytes(albumId, id)?.let { ImageUtil.prepareJpeg(it, side) }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    private fun open(a: Album, id: String) = disk.execute {
        val b = runCatching { decode(a.id, id, 1600) }.getOrNull()
        onUi {
            if (b == null) say("לא הצלחתי לפתוח את התמונה.")
            else AlertDialog.Builder(this, DIALOG).setView(ImageView(this).apply { setImageBitmap(b); adjustViewBounds = true; contentDescription = "התמונה שנבחרה" })
                .setPositiveButton("סגור", null).show()
        }
    }

    private fun remove(a: Album) {
        val ids = chosen.toList()
        AlertDialog.Builder(this, DIALOG).setTitle("להסיר ${amount(ids.size)} מהאלבום?").setMessage("התמונות יימחקו מהאלבום בטלפון. עותקים בגלריה לא יושפעו.")
            .setPositiveButton("הסר") { _, _ ->
                disk.execute {
                    val ok = runCatching { ids.forEach { CameraDesk.albums.remove(a.id, it) } }.isSuccess
                    val next = CameraDesk.albums.get(a.id)
                    onUi {
                        if (next != null) { CameraDesk.flow.recount(next.id, next.photos.size); showAlbum(next) } else load(null)
                        if (!ok) say("חלק מהתמונות לא הוסרו.")
                    }
                }
            }.setNegativeButton("ביטול", null).show()
    }

    private fun deleteAlbum(a: Album) {
        if (CameraDesk.flow.collection?.albumId == a.id) return say("האלבום באיסוף. סיים את האיסוף לפני המחיקה.")
        AlertDialog.Builder(this, DIALOG).setTitle("למחוק את ${a.name}?").setMessage("${amount(a.photos.size)} יימחקו מהטלפון. אי אפשר לשחזר.")
            .setPositiveButton("מחק") { _, _ -> disk.execute { val ok = CameraDesk.albums.delete(a.id); onUi { if (!ok) say("המחיקה נכשלה."); load(null) } } }
            .setNegativeButton("ביטול", null).show()
    }

    // ---------------------------------------------------------------------------------------------- TV
    private fun chooseScreen(a: Album) {
        val limits = JarvisCore.pcSlideshow
        // In album order, whatever the order of the taps. The PC repeats the number and the screen before approval.
        val ids = a.photos.map { it.id }.filter { it in chosen }
        when {
            !JarvisCore.pcConnected -> return say("ההצגה בטלוויזיה עוברת דרך המחשב, והוא לא מחובר. האלבום שמור בטלפון.")
            limits == null -> return say("ההצגה בטלוויזיה לא זמינה. עדכן את ג׳רוויס במחשב.")
            ids.size > limits.maxImages -> return say("אפשר להציג עד ${limits.maxImages} תמונות בפעם אחת.")
        }
        waiting = true; changed()
        val late = Runnable { if (waiting) { waiting = false; changed(); say("המחשב לא ענה. נסה שוב.") } }
        main.postDelayed(late, 10_000)
        val sent = JarvisCore.listScreens { screens ->
            onUi {
                if (!waiting) return@onUi
                waiting = false; main.removeCallbacks(late); changed()
                if (screens.isEmpty()) say("לא נמצא מסך מחובר למחשב.") else pick(a, ids, screens)
            }
        }
        if (!sent) { waiting = false; main.removeCallbacks(late); changed(); say("אין חיבור למחשב.") }
    }

    private fun pick(a: Album, ids: List<String>, screens: List<TvShow.Screen>) {
        AlertDialog.Builder(this, DIALOG).setTitle("באיזה מסך להציג ${amount(ids.size)}?")
            .setItems(screens.map { "${it.index} · ${it.name}" + if (it.primary) " (המסך הראשי)" else "" }.toTypedArray()) { _, i ->
                waiting = true; changed()
                CameraDesk.present(a, ids, screens[i]) { problem ->
                    // The main screen shows the PC's question, so this one closes.
                    onUi { waiting = false; if (problem == null) finish() else { changed(); say(problem) } }
                }
            }.setNegativeButton("ביטול", null).show()
    }

    private class Cell(c: Context) : View(c) {
        @Volatile var photo = ""
        var number = 0; var on = false; var bitmap: Bitmap? = null
        private val d = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 15 * d; typeface = Typeface.DEFAULT_BOLD }
        override fun onMeasure(w: Int, h: Int) = MeasureSpec.getSize(w).let { setMeasuredDimension(it, it) }
        override fun onDraw(c: Canvas) {
            fill.color = Color.rgb(20, 36, 54); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
            bitmap?.let { b ->
                val side = minOf(b.width, b.height); val l = (b.width - side) / 2; val t = (b.height - side) / 2
                c.drawBitmap(b, Rect(l, t, l + side, t + side), Rect(0, 0, width, height), null)
            }
            fill.color = Color.argb(190, 0, 0, 0)
            c.drawRect(0f, height - 24 * d, width.toFloat(), height.toFloat(), fill)
            c.drawText(if (on) "✓ $number" else "$number", width / 2f, height - 7 * d, text)
            if (on) { line.strokeWidth = 6 * d; c.drawRect(3 * d, 3 * d, width - 3 * d, height - 3 * d, line) }
        }
    }

    companion object {
        private const val ID = "album"
        private const val PRESENT = "present"
        private const val MAX_SHOW = 60
        private val DIALOG = android.R.style.Theme_DeviceDefault_Dialog_Alert
        internal fun intent(c: Context, id: String?, present: Boolean) = Intent(c, AlbumActivity::class.java).putExtra(ID, id).putExtra(PRESENT, present)
    }
}
