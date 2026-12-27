package com.jarvis.glasses

import com.jarvis.glasses.store.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AlbumStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private fun jpeg(n: Int) = byteArrayOf(-1, -40, n.toByte(), -1, -39)

    @Test fun orderSurvivesRestart() {
        val s = AlbumStore(temp.root); val a = s.create("נובי גוד")
        for (n in 1..10) assertEquals(n, s.add(a.id, jpeg(n)).photos.size)
        val again = AlbumStore(temp.root).named("נובי גוד")!!
        assertEquals((1..10).toList(), again.photos.map { s.bytes(a.id, it.id)!![2].toInt() })
        assertEquals("opaque names", emptyList<String>(), temp.root.walk().map { it.name }.filter { "נובי" in it }.toList())
    }

    @Test fun duplicateNamesGetANumberAndBadNamesAreRefused() {
        val s = AlbumStore(temp.root)
        assertEquals(listOf("א", "א 2", "א 3"), List(3) { s.create("א").name })
        for (bad in listOf("", "  ", "א".repeat(41), "a\nb")) assertThrows(AlbumException::class.java) { s.create(bad) }
        val path = s.create("../../x"); assertEquals(temp.root, File(temp.root, path.id).parentFile)
        assertNull(s.get("../x"))
    }

    @Test fun nearlyFullStorageChangesNothing() {
        var free = Long.MAX_VALUE
        val s = AlbumStore(temp.root, free = { free }); val a = s.create("א"); s.add(a.id, jpeg(1))
        free = AlbumStore.RESERVE
        val e = assertThrows(AlbumException::class.java) { s.add(a.id, jpeg(2)) }
        assertTrue(e.messageHe.contains("מקום"))
        assertEquals(1, s.get(a.id)!!.photos.size)
    }

    @Test fun failureBetweenPictureAndIndexDoesNotCount() {
        var fail = false
        val s = AlbumStore(temp.root, beforeCommit = { if (fail) throw IOException("disk") }); val a = s.create("א"); s.add(a.id, jpeg(1))
        fail = true
        assertThrows(AlbumException::class.java) { s.add(a.id, jpeg(2)) }
        assertEquals(1, AlbumStore(temp.root).get(a.id)!!.photos.size)
        assertEquals(1, File(temp.root, a.id).listFiles { f -> f.name.endsWith(".jpg") }!!.size)
    }

    @Test fun crashLeftoversAreRemovedAndLostFilesAreNotCounted() {
        val s = AlbumStore(temp.root); val a = s.create("א"); val two = s.add(a.id, jpeg(1)).let { s.add(a.id, jpeg(2)) }
        val dir = File(temp.root, a.id)
        File(dir, "half.jpg.tmp").writeBytes(jpeg(3)); File(dir, "orphan.jpg").writeBytes(jpeg(4))
        File(dir, "${two.photos[0].id}.jpg").delete()
        val again = AlbumStore(temp.root)
        assertEquals(listOf(two.photos[1].id), again.get(a.id)!!.photos.map { it.id })
        assertEquals(setOf("album.json", "${two.photos[1].id}.jpg"), dir.list()!!.toSet())
    }

    @Test fun unreadableIndexNeverDeletesPictures() {
        val s = AlbumStore(temp.root); val a = s.create("א"); s.add(a.id, jpeg(1))
        File(File(temp.root, a.id), "album.json").writeText("{broken")
        assertTrue(AlbumStore(temp.root).all().isEmpty())
        assertEquals(1, File(temp.root, a.id).listFiles { f -> f.name.endsWith(".jpg") }!!.size)
    }

    @Test fun removeIsById() {
        val s = AlbumStore(temp.root); val a = s.create("א"); s.add(a.id, jpeg(1)); val b = s.add(a.id, jpeg(2))
        val last = b.photos.last().id
        assertEquals(1, s.remove(a.id, last)!!.photos.size)
        assertNull("a repeated tap removes nothing else", s.remove(a.id, last))
        assertTrue(s.delete(a.id)); assertTrue(s.all().isEmpty())
    }
}
