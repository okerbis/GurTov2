package com.jarvis.glasses

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.glasses.camera.PhotoAction
import com.jarvis.glasses.camera.StillFlow
import com.jarvis.glasses.core.CameraDesk
import com.jarvis.glasses.core.JarvisCore
import com.jarvis.glasses.glasses.*
import com.jarvis.glasses.camera.FramingPurpose
import com.jarvis.glasses.ui.AlbumActivity
import com.jarvis.glasses.ui.FramingActivity
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** CAM-03 and CAM-05 on real Android storage and threads, with a simulated camera. No glasses are involved. */
@RunWith(AndroidJUnit4::class)
class CameraDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val flow get() = CameraDesk.flow

    private class FakeCamera : GlassesAdapter by MockGlasses({ ByteArray(0) }, 1) {
        @Volatile var shots = 0
        @Volatile var gate = CountDownLatch(0)
        @Volatile var corrupt = false
        override fun capturePhoto(): ByteArray {
            shots++
            check(gate.await(10, TimeUnit.SECONDS))
            if (corrupt) return ByteArray(500) { 7 }
            val b = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40 * shots, 0, 0)) }
            val file = File.createTempFile("gps", ".jpg")
            file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "31/1,0/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N"); saveAttributes()
            }
            return file.readBytes().also { file.delete() }
        }
    }
    private val camera = FakeCamera()

    private fun ui(task: () -> Unit) = inst.runOnMainSync(task)
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { var r = false; ui { r = ok() }; if (r) return; Thread.sleep(30) }
        fail("timeout: $what")
    }
    private fun gallery(): Set<Long> = app.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), null, null, null)!!
        .use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
    private fun shootAndFinish() { ui { assertTrue(flow.shoot()) }; until("done") { flow.current == null } }

    @Before fun start() {
        ui {
            JarvisCore.init(app)
            JarvisCore.prefs.speakReplies = false; JarvisCore.prefs.visionAllowed = true
            flow.stopAll()
            JarvisCore.connectGlasses { camera }
        }
        until("connected") { JarvisCore.glasses?.connected == true && JarvisCore.lens.holder == null }
        CameraDesk.albums.all().filter { it.name.startsWith("בדיקה") }.forEach { CameraDesk.albums.delete(it.id) }
    }
    @After fun end() { ui { CameraDesk.stopAll(); JarvisCore.disconnectGlasses() } }

    @Test fun withoutContextItAsksOnceAndDiscardLeavesNothing() {
        val before = gallery()
        ui { assertTrue(flow.shoot()) }
        until("ask") { flow.phase == StillFlow.Phase.ASK }
        val id = flow.current!!
        ui { CameraDesk.action("photo.save:another"); assertEquals(StillFlow.Phase.ASK, flow.phase) }
        ui { CameraDesk.action("photo.discard:$id"); assertNull(flow.current) }
        assertEquals(1, camera.shots); assertEquals(before, gallery())
    }

    @Test fun instructionDuringTransferSavesThatPictureWithoutLocation() {
        val before = gallery()
        camera.gate = CountDownLatch(1)
        ui { assertTrue(flow.shoot()); assertTrue(CameraDesk.heard("שמור בגלריה")) }
        camera.gate.countDown()
        until("saved") { flow.current == null }
        val id = (gallery() - before).single()
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        app.contentResolver.openInputStream(uri)!!.use { assertNull(ExifInterface(it).getAttribute(ExifInterface.TAG_GPS_LATITUDE)) }
        app.contentResolver.delete(uri, null, null)
    }

    @Test fun corruptPictureAndVisionOffSaveNothing() {
        val before = gallery()
        camera.corrupt = true
        ui { flow.shoot(PhotoAction.Save) }; until("failed") { flow.current == null }
        camera.corrupt = false; camera.gate = CountDownLatch(1)
        ui { flow.shoot(PhotoAction.Save); JarvisCore.prefs.visionAllowed = false; CameraDesk.visionOff() }
        camera.gate.countDown()
        until("released") { JarvisCore.lens.holder == null }
        ui { }
        assertEquals(before, gallery())
        ui { assertFalse(flow.shoot()) }
        assertEquals(2, camera.shots)
    }

    @Test fun collectingKeepsOrderWithoutQuestionsAndTheAlbumScreenOpens() {
        ui { assertTrue(CameraDesk.heard("התחל אלבום בדיקה")) }
        until("collecting") { flow.collection != null }
        repeat(3) { shootAndFinish() }
        assertEquals(3, flow.collection!!.count)
        val album = CameraDesk.albums.get(flow.collection!!.albumId)!!
        val reds = album.photos.map { p -> CameraDesk.albums.bytes(album.id, p.id)!!.let { Color.red(BitmapFactory.decodeByteArray(it, 0, it.size).getPixel(9, 9)) } }
        assertEquals(reds.sorted(), reds); assertEquals(3, reds.toSet().size)
        ui { CameraDesk.heard("מחק את התמונה האחרונה") }
        until("removed") { flow.collection?.count == 2 }
        ui { CameraDesk.finish(); assertNull(flow.collection) }
        val screen = inst.startActivitySync(AlbumActivity.intent(app, album.id, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1_500)
        picture(screen, "album")
        assertEquals(2, CameraDesk.albums.get(album.id)!!.photos.size)
    }

    /** Draws the screen as it is, for a person to look at, and closes it. */
    private fun picture(screen: android.app.Activity, name: String) = ui {
        val v = screen.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(b))
        File(app.cacheDir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        screen.finish()
    }

    @Test fun framingWithoutLiveViewExplainsAndTakesNothing() {
        val screen = inst.startActivitySync(FramingActivity.intent(app, FramingPurpose.PHOTO).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(500)
        ui { assertNull(JarvisCore.lens.holder) }
        picture(screen, "framing")
        assertEquals(0, camera.shots)
    }

    @Test fun aLostLinkEndsTheTransferAndKeepsTheAlbum() {
        ui { CameraDesk.collect("בדיקה ניתוק") }; until("collecting") { flow.collection != null }
        val id = flow.collection!!.albumId
        shootAndFinish()
        camera.gate = CountDownLatch(1)
        ui { flow.shoot(); JarvisCore.disconnectGlasses(); assertNull(flow.current); assertNull(flow.collection) }
        camera.gate.countDown()
        until("released") { JarvisCore.lens.holder == null }
        assertEquals(1, CameraDesk.albums.get(id)!!.photos.size)
    }
}
