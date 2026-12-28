package com.jarvis.glasses.core

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.provider.MediaStore
import com.jarvis.glasses.camera.*
import com.jarvis.glasses.glasses.*
import com.jarvis.glasses.protocol.Incoming
import com.jarvis.glasses.protocol.Messages
import com.jarvis.glasses.store.Album
import com.jarvis.glasses.store.AlbumException
import com.jarvis.glasses.store.AlbumStore
import com.jarvis.glasses.vision.GlassesColour
import com.jarvis.glasses.vision.ImageUtil
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Connects the still camera, albums, shutter key and TV show to Android. Decisions live in the tested classes
 * [StillFlow], [ShutterKeys], [AlbumStore] and [TvShow]. Main thread, except where noted.
 *
 * A picture is only in memory, under its id, until the user saves it. Nothing is sent or stored by default.
 */
internal object CameraDesk {
    private lateinit var app: Context
    private val core get() = JarvisCore
    private val disk = Executors.newSingleThreadExecutor()
    private val shots = HashMap<String, ByteArray>()
    /** Lets a running live-picture request see that nobody wants it any more. */
    @Volatile private var wanted: String? = null
    private var live = false
    private var liveOffered = false

    val albums by lazy { AlbumStore(File(app.filesDir, "albums")) }      // off the main thread only
    val keys = ShutterKeys(SystemClock::elapsedRealtime)
    private lateinit var source: KeySource
    private var modeEnd: Any? = null
    private var pressAskedUntil = 0L

    fun init(context: Context) { app = context.applicationContext; source = KeySource(app) }

    // ------------------------------------------------------------------------------------------ stills
    val flow: StillFlow = StillFlow(SystemClock::elapsedRealtime, JarvisCore.MainScheduler, { java.util.UUID.randomUUID().toString() }, object : StillFlow.Io {
        override fun shoot(id: String): String? {
            val g = core.glasses
            val lens = g as? LensMooGlasses
            val fromLive = live && lens != null
            live = false; liveOffered = false
            if (g == null || core.cameraBlocked()) return core.cameraRefusal()
            val ticket = core.lens.acquire(CameraLease.Use.STILL) ?: return core.cameraRefusal()
            pressAskedUntil = 0
            wanted = id
            core.glassesWork {
                var why = "הצילום נכשל."
                val bytes = try {
                    when {
                        fromLive -> GlassesColour.sample(lens!!, GlassesColour.Mode.PHOTO) { wanted == id && core.prefs.visionAllowed && lens.connected }
                            ?.jpeg?.also { core.onMain { flow.taken(id) } }
                        lens != null -> lens.capturePhoto { core.onMain { flow.taken(id) } }
                        else -> g.capturePhoto().also { core.onMain { flow.taken(id) } }
                    }
                } catch (e: GlassesException) { why = e.messageHe.trimEnd('.') + "."; null } catch (_: Exception) { null } finally { ticket.release() }
                val good = bytes?.takeIf(::valid)
                if (bytes != null && good == null) why = "התמונה הגיעה פגומה."
                core.onMain {
                    if (good != null) { shots[id] = good; flow.captured(id) }
                    else {
                        liveOffered = !fromLive && lens?.connected == true && flow.current == id
                        flow.failed(id, why)
                    }
                }
            }
            return null
        }

        override fun perform(id: String, action: PhotoAction, albumId: String?) {
            val jpeg = shots[id] ?: return flow.done(id, false, "התמונה כבר לא זמינה.")
            when (action) {
                PhotoAction.Save -> work(id, "השמירה בגלריה נכשלה.") { saveToGallery(jpeg); Done("נשמר בגלריה, בתיקיית JARVIS.", true) }
                is PhotoAction.Album -> work(id, "השמירה באלבום נכשלה.") {
                    val album = if (albumId != null) albums.get(albumId) ?: throw AlbumException("האלבום לא נמצא.")
                        else albums.named(action.name) ?: albums.create(action.name)
                    val next = albums.add(album.id, jpeg)
                    // While collecting, the sound, the vibration and the count on the screen are enough.
                    Done(if (albumId != null) "" else "נוסף לאלבום ${next.name}. יש בו ${next.photos.size} תמונות.", true, next)
                }
                PhotoAction.Colour -> work(id, "לא הצלחתי לבדוק צבע.") {
                    Done("הצבע במרכז התמונה הוא ${ImageUtil.centerColor(ImageUtil.prepareJpeg(jpeg, 640, 95)).he}.")
                }
                PhotoAction.Show -> work(id, "לא הצלחתי להציג.") {
                    val small = ImageUtil.prepareJpeg(jpeg, 1600)
                    core.onMain { core.ui?.onImage(small) }
                    Done(if (core.ui == null) "פתח את ג׳רוויס בטלפון כדי לראות." else "")
                }
                PhotoAction.Describe -> work(id, "התמונה לא נשלחה.") {
                    val small = ImageUtil.prepareJpeg(jpeg)
                    val sent = if (core.prefs.visionAllowed) core.sendPictureOnce(Messages.image(small, "vision.describe", "מה רואים בתמונה?")) else null
                    if (sent == null) throw AlbumException("אין חיבור למחשב. התמונה לא נשלחה.")
                    core.onMain { core.assistant.working("vision", "תיאור התמונה", sent) }
                    Done("")
                }
                PhotoAction.Retake, PhotoAction.Discard -> Unit
            }
        }

        override fun ask(id: String) = question("צילמתי. מה לעשות עם התמונה?")
        override fun askSend(id: String) = question("המחשב עשוי לשלוח את התמונה לשירות חיצוני לתיאור. לשלוח? כן או לא?")
        override fun discard(id: String) { shots.remove(id); if (wanted == id) wanted = null }
        override fun signal(s: StillFlow.Signal) = when (s) {
            StillFlow.Signal.ACCEPTED -> Haptic.ACCEPTED; StillFlow.Signal.READY -> Haptic.READY
            StillFlow.Signal.SAVED -> Haptic.SAVED; StillFlow.Signal.FAILED -> Haptic.FAILED
        }.play(app, sound = true)
        override fun tell(text: String) = core.sayHebrew(text)
        override fun changed() {
            // The key was switched on for collecting, so it ends with it, however the collecting ended.
            if (collectKey && flow.collection == null) { collectKey = false; stopShutter() }
            core.dataChanged()
        }
    })
    private var collectKey = false

    private class Done(val text: String, val kept: Boolean = false, val album: Album? = null)

    /** Runs on the disk thread and reports exactly once for picture [id]. */
    private fun work(id: String, failure: String, task: () -> Done) = disk.execute {
        val r = runCatching(task)
        core.onMain {
            r.onSuccess { flow.done(id, true, it.text, it.kept, it.album?.id, it.album?.photos?.size ?: 0) }
                .onFailure { flow.done(id, false, (it as? AlbumException)?.messageHe ?: failure) }
        }
    }

    private fun question(text: String) {
        val mic = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        core.sayHebrew(text, listen = mic && core.prefs.speakReplies)
    }

    private fun valid(b: ByteArray): Boolean {
        if (b.size !in 4..32 * 1024 * 1024) return false
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        return o.outMimeType == "image/jpeg" && o.outWidth in 16..12_000 && o.outHeight in 16..12_000
    }

    /** Re-encoded, so location and device details of the original are not exported. */
    private fun saveToGallery(jpeg: ByteArray) {
        val clean = ImageUtil.prepareJpeg(jpeg, 4608, 95)
        val r = app.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "JARVIS_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/JARVIS")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v))
        try {
            checkNotNull(r.openOutputStream(uri)).use { it.write(clean) }
            v.clear(); v.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(r.update(uri, v, null, null) == 1)
        } catch (e: Exception) { runCatching { r.delete(uri, null, null) }; throw e }
    }

    /** The user asked for a lower quality picture from the live view after the camera refused a still. */
    private fun shootLive() { live = true; if (!flow.shoot()) live = false }

    // ------------------------------------------------------------------------------------------ albums
    fun defaultName(): String = "אירוע " + java.text.SimpleDateFormat("d.M.yyyy", java.util.Locale.UK).format(java.util.Date())

    fun collect(name: String?) {
        if (core.cameraBlocked()) return core.sayHebrew(core.cameraRefusal() + " לא התחלתי איסוף.")
        val label = name ?: defaultName()
        disk.execute {
            val r = runCatching { albums.named(label)?.let { it to true } ?: (albums.create(label) to false) }
            core.onMain {
                val (album, old) = r.getOrElse { return@onMain core.sayHebrew((it as? AlbumException)?.messageHe ?: "לא הצלחתי לפתוח אלבום.") }
                if (core.cameraBlocked()) return@onMain core.sayHebrew(core.cameraRefusal() + " לא התחלתי איסוף.")
                flow.collect(album.id, album.name, album.photos.size)
                val wasOn = keys.active
                val key = photoGesture != null && startShutter(false)
                collectKey = key && !wasOn
                core.sayHebrew((if (old) "ממשיך את אלבום ${album.name}, שיש בו ${album.photos.size} תמונות." else "התחלתי אלבום ${album.name}.") +
                    (if (key) " כל לחיצה מצלמת ושומרת" else " כל צילום נשמר") + " בטלפון, בלי שאלות.")
            }
        }
    }

    fun finish() {
        val c = flow.finish() ?: return core.sayHebrew("אין איסוף פעיל.")
        core.sayHebrew("סיימתי לאסוף. באלבום ${c.name} יש ${c.count} תמונות, והוא שמור בטלפון.")
    }

    private fun removeLast() {
        val c = flow.collection ?: return
        if (flow.current != null) return core.sayHebrew("התמונה האחרונה עדיין בטיפול. נסה שוב אחרי הסימן.")
        disk.execute {
            val next = runCatching { albums.get(c.albumId)?.let { a -> a.photos.lastOrNull()?.let { albums.remove(a.id, it.id) } } }.getOrNull()
            core.onMain {
                if (next == null) return@onMain core.sayHebrew("אין תמונה להסרה.")
                flow.recount(next.id, next.photos.size)
                core.sayHebrew("הסרתי את התמונה האחרונה. נשארו ${next.photos.size}.")
            }
        }
    }

    private fun openAlbum(name: String?, present: Boolean) = disk.execute {
        val album = if (name != null) albums.named(name) else flow.collection?.let { albums.get(it.albumId) } ?: albums.all().firstOrNull()
        core.onMain {
            when {
                album == null && (name != null || present) -> core.sayHebrew(if (name != null) "לא מצאתי אלבום בשם $name." else "אין עדיין אלבומים.")
                core.ui?.openAlbum(if (name == null && !present) null else album?.id, present) != true -> core.sayHebrew("פתח את ג׳רוויס בטלפון כדי לבחור תמונות.")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------- TV
    val tv: TvShow = TvShow(JarvisCore.MainScheduler, object : TvShow.Io {
        override fun send(name: String, args: JSONObject, answer: (Incoming) -> Unit) = core.askOnce(name, args, answer)
        override fun tell(text: String) = core.sayHebrew(text)
        override fun changed() = core.dataChanged()
    })

    /** Reads and freezes exactly the chosen pictures, then lets the PC ask for approval. */
    fun present(album: Album, ids: List<String>, screen: TvShow.Screen, done: (String?) -> Unit) = disk.execute {
        val limits = core.pcSlideshow
        val frozen = runCatching {
            ids.map { id ->
                val b = checkNotNull(albums.bytes(album.id, id))
                var out = ImageUtil.prepareJpeg(b, 1920, 85)
                if (limits != null && out.size > limits.maxImageBytes) out = ImageUtil.prepareJpeg(b, 1280, 75)
                TvShow.Picture(id, out)
            }
        }.getOrNull()
        core.onMain {
            done(if (frozen == null) "האלבום השתנה. בחר שוב את התמונות."
                else if (core.pendingConfirm != null) "יש בקשת אישור פתוחה מהמחשב. ענה עליה קודם."
                else tv.begin(album.name, frozen, screen, limits))
        }
    }

    // ----------------------------------------------------------------------------------------- shutter key
    var bindings: GestureBindings
        get() = GestureBindings(core.talkGesture, photoGesture)
        set(b) { core.prefs.talkGesture = b.talk?.encode(); core.prefs.photoGesture = b.photo?.encode(); if (b.photo == null) stopShutter(); core.applyGesturePrefs() }
    val photoGesture: Gesture? get() = core.prefs.photoGesture?.let(Gesture::decode)
    /** The phone's media keys are needed only for a gesture that arrives as a media key. */
    val wantsMediaKeys get() = keys.active && photoGesture.let { it != null && it.signal != Signal.SPP }

    fun startShutter(say: Boolean = true): Boolean {
        if (photoGesture == null) { if (say) core.sayHebrew("קודם למד מחווה לצילום."); return false }
        if (core.cameraBlocked()) { if (say) core.sayHebrew(core.cameraRefusal()); return false }
        keys.start(); source.start()
        modeEnd?.let(JarvisCore.MainScheduler::cancel)
        modeEnd = JarvisCore.MainScheduler.after(ShutterKeys.MODE_MS) { stopShutter(); core.sayHebrew("הצילום בלחיצה כבה אחרי 30 דקות.") }
        core.applyGesturePrefs(reclaim = true)
        runCatching { com.jarvis.glasses.service.JarvisService.start(app) }
        if (say) core.sayHebrew("צילום בלחיצה פועל ל־30 דקות.")
        core.dataChanged()
        return true
    }

    fun stopShutter() {
        if (modeEnd == null) return
        modeEnd?.let(JarvisCore.MainScheduler::cancel); modeEnd = null
        pressAskedUntil = 0
        keys.stop(); source.stop()
        core.applyGesturePrefs(); core.dataChanged()
    }

    /** One key. [spp] when it came from the glasses' own channel. True when it was used here. */
    fun key(g: Gesture, spp: Boolean, transport: Boolean = false): Boolean {
        val lens = core.glasses as? LensMooGlasses
        // Never let an ambiguous key take ownership of another pending yes/no.
        if (g == photoGesture && (core.pendingConfirm != null || core.localAnswers != null ||
                flow.phase != null && flow.phase != StillFlow.Phase.HOLD)) return true
        val from = when { spp -> ShutterKeys.Source.GLASSES; transport -> ShutterKeys.Source.UNKNOWN; else -> source.current(lens?.address) }
        val c = ShutterKeys.Context(core.glasses?.connected == true, core.prefs.visionAllowed, core.musicPlaying, core.prefs.glassesTalk)
        when (keys.decide(g, from, bindings, c)) {
            ShutterKeys.Decision.TALK -> core.pushToTalk()
            ShutterKeys.Decision.PHOTO -> flow.shoot()
            ShutterKeys.Decision.ASK_PHOTO -> {
                pressAskedUntil = SystemClock.elapsedRealtime() + PRESS_ASK_MS
                JarvisCore.MainScheduler.after(PRESS_ASK_MS) { core.dataChanged() }
                core.dataChanged()
                question("הלחיצה אולי לא מהמשקפיים. לצלם עכשיו?")
            }
            ShutterKeys.Decision.IGNORE -> return false
        }
        return true
    }
    private fun pressAsked() = SystemClock.elapsedRealtime() < pressAskedUntil

    /** For the key test: where Android lets us place this key. */
    fun describeSource(spp: Boolean, transport: Boolean): String = when {
        spp -> "ערוץ המשקפיים"
        !transport && source.current((core.glasses as? LensMooGlasses)?.address) == ShutterKeys.Source.ONLY_GLASSES -> "כנראה המשקפיים, אין התקן אחר מחובר"
        else -> "מקור לא ודאי, ייתכן התקן אחר"
    }
    fun testSource(on: Boolean) { if (on) source.start() else if (!keys.active) source.stop() }

    // ------------------------------------------------------------------------------------- voice and touch
    /** Camera phrases that make sense in the current state. Everything else is left for the other skills. */
    fun heard(text: String): Boolean {
        val c = PhotoCommand.parse(text) ?: return false
        val phase = flow.phase
        when (c) {
            is PhotoCommand.Shoot -> flow.shoot(c.action)
            is PhotoCommand.Arm -> flow.arm(c.action)
            is PhotoCommand.Act -> {
                val cancel = c.action == PhotoAction.Discard
                if (cancel && pressAsked()) { pressAskedUntil = 0; core.dataChanged(); return true }
                if (cancel && phase == null && flow.disarm()) { core.sayHebrew("ביטלתי את ההוראה לתמונה הבאה."); core.dataChanged(); return true }
                // "Cancel" long after the picture was dealt with is about something else.
                if (phase == null || phase == StillFlow.Phase.HOLD && cancel && "תמונה" !in text) return false
                return flow.instruct(c.action)
            }
            PhotoCommand.Yes, PhotoCommand.No -> {
                val yes = c == PhotoCommand.Yes
                when {
                    pressAsked() -> { pressAskedUntil = 0; core.dataChanged(); if (yes) flow.shoot() }
                    phase == StillFlow.Phase.SEND -> flow.send(flow.current!!, yes)
                    phase == StillFlow.Phase.ASK -> core.sayHebrew("אפשר לומר שמור בגלריה, שמור באלבום ושם, תאר, מה הצבע או מחק.")
                    else -> return false
                }
            }
            is PhotoCommand.Collect -> collect(c.name)
            PhotoCommand.Pause -> if (!flow.pause()) return false else core.sayHebrew("האיסוף מושהה.")
            PhotoCommand.Resume -> if (!flow.resume()) return false else core.sayHebrew("ממשיך לאסוף.")
            PhotoCommand.Finish -> finish()
            PhotoCommand.Count -> flow.collection?.let { core.sayHebrew("באלבום ${it.name} יש ${it.count} תמונות.") } ?: return false
            PhotoCommand.RemoveLast -> if (flow.collection == null) return false else removeLast()
            is PhotoCommand.Review -> openAlbum(c.name, false)
            is PhotoCommand.Present -> openAlbum(c.name, true)
            is PhotoCommand.Slide -> return tv.control(c.op)
            is PhotoCommand.Frame -> if (core.ui?.openFraming(c.purpose) != true) core.sayHebrew("פתח את ג׳רוויס בטלפון לבדיקת כיוון.")
        }
        return true
    }

    /** Buttons. An id that names a picture works only for that picture. */
    fun action(id: String) {
        val name = id.substringBefore(':'); val shot = id.substringAfter(':', "")
        val act = when (name) {
            "photo.save" -> PhotoAction.Save; "photo.describe" -> PhotoAction.Describe; "photo.colour" -> PhotoAction.Colour
            "photo.show" -> PhotoAction.Show; "photo.retake" -> PhotoAction.Retake; "photo.discard" -> PhotoAction.Discard
            else -> null
        }
        if (act != null) { if (shot.isEmpty() || !flow.instruct(act, shot)) core.sayHebrew("התמונה הזו כבר לא זמינה."); return }
        when (name) {
            "photo.shoot" -> flow.shoot()
            "photo.live" -> if (liveOffered) shootLive()
            "photo.nolive" -> { liveOffered = false; core.dataChanged() }
            "photo.disarm" -> { flow.disarm(); core.dataChanged() }
            "photo.send" -> flow.send(shot, true)
            "photo.keep" -> flow.send(shot, false)
            "photo.press" -> if (pressAsked()) { pressAskedUntil = 0; flow.shoot() }
            "photo.nopress" -> { pressAskedUntil = 0; core.dataChanged() }
            "album.pause" -> flow.pause()
            "album.resume" -> flow.resume()
            "album.finish" -> finish()
            "album.last" -> removeLast()
            "album.review" -> openAlbum(null, true)
            "shutter.off" -> stopShutter()
            "tv.next" -> tv.control(PhotoCommand.Slide.Op.NEXT)
            "tv.previous" -> tv.control(PhotoCommand.Slide.Op.PREVIOUS)
            "tv.pause" -> tv.control(PhotoCommand.Slide.Op.PAUSE)
            "tv.resume" -> tv.control(PhotoCommand.Slide.Op.RESUME)
            "tv.stop" -> tv.control(PhotoCommand.Slide.Op.STOP)
        }
    }

    /** The strip on the home screen. Words carry every state. */
    fun view(): StillFlow.View? {
        val stopTv = CcAction("tv.stop", "עצור מצגת", true)
        if (pressAsked()) return StillFlow.View("הלחיצה אולי לא מהמשקפיים. לצלם?", ((pressAskedUntil - SystemClock.elapsedRealtime()) / 1000).toInt() + 1,
            listOf(CcAction("photo.press", "צלם"), CcAction("photo.nopress", "לא")))
        // Album controls must not hide the fallback when a native still fails.
        if (liveOffered && flow.current == null) return StillFlow.View(
            "הצילום נכשל. אפשר לצלם מחדש מהשידור החי באיכות נמוכה יותר." +
                if (flow.collection?.paused == false) " הצילום יתווסף לאלבום הפעיל." else "", null,
            listOf(CcAction("photo.live", "תמונה מהשידור"), CcAction("photo.shoot", "צלם שוב"), CcAction("photo.nolive", "סגור")) +
                if (tv.active) listOf(stopTv) else emptyList())
        flow.view()?.let { v ->
            val key = if (keys.active && flow.current == null) " · לחיצה מצלמת" else ""
            return v.copy(text = v.text + key, actions = if (tv.active) v.actions + stopTv else v.actions)
        }
        when (tv.state) {
            TvShow.State.PLAYING, TvShow.State.PAUSED -> return StillFlow.View(tv.line, null, listOf(CcAction("tv.previous", "הקודמת"),
                CcAction("tv.next", "הבאה"), if (tv.state == TvShow.State.PAUSED) CcAction("tv.resume", "המשך") else CcAction("tv.pause", "השהה"), stopTv))
            null -> Unit
            else -> return StillFlow.View(tv.line, null, listOf(CcAction("tv.stop", "בטל", true)))
        }
        if (keys.active) return StillFlow.View("צילום בלחיצה פועל, עוד ${keys.minutesLeft} דקות" +
            if (wantsMediaKeys && core.gestureState == "music") ". נגן המוזיקה קיבל את הלחיצות" else "", null,
            listOf(CcAction("photo.shoot", "צלם"), CcAction("shutter.off", "כבה", true)))
        return null
    }

    // ------------------------------------------------------------------------------------------- stops
    fun disconnected() { liveOffered = false; pressAskedUntil = 0; stopShutter(); flow.disconnected() }
    fun visionOff() { liveOffered = false; pressAskedUntil = 0; stopShutter(); flow.stopAll() }
    fun stopAll() { visionOff(); tv.stop(say = false) }
    /** The PC's question owns the next yes or no. True when a camera question has to stop talking. */
    fun pcApprovalArrived(): Boolean {
        val asking = pressAsked() || flow.phase == StillFlow.Phase.ASK || flow.phase == StillFlow.Phase.SEND
        pressAskedUntil = 0
        flow.pcApprovalArrived()
        return asking
    }

    private const val PRESS_ASK_MS = 10_000L
}
