package com.jarvis.glasses.store

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal data class AlbumPhoto(val id: String, val at: Long, val size: Long)
internal data class Album(val id: String, val name: String, val created: Long, val photos: List<AlbumPhoto>) {
    val bytes get() = photos.sumOf { it.size }
}

/** A reason the user can act on. */
internal class AlbumException(val messageHe: String) : IOException(messageHe)

/**
 * Private event albums: one folder per album, an ordered index written as a whole, and pictures with opaque names.
 * A picture counts only after both its file and the index are on disk. Plain Java files so tests use real storage.
 */
internal class AlbumStore(private val root: File, private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
                          private val clock: () -> Long = System::currentTimeMillis,
                          private val free: () -> Long = { root.apply { mkdirs() }.usableSpace },
                          private val beforeCommit: () -> Unit = {}) {
    init { recover() }

    @Synchronized fun all(): List<Album> = folders().mapNotNull(::read).sortedByDescending { it.created }
    @Synchronized fun get(id: String): Album? = folder(id)?.let(::read)
    fun named(name: String): Album? = all().firstOrNull { it.name == name.trim() }

    @Synchronized fun create(name: String): Album {
        val label = name.trim()
        if (label.isEmpty() || label.length > 40 || label.any { it.isISOControl() }) throw AlbumException("בחר שם אלבום של עד 40 תווים.")
        val old = all()
        if (old.size >= MAX_ALBUMS) throw AlbumException("יש כבר $MAX_ALBUMS אלבומים. מחק אלבום ישן ונסה שוב.")
        val used = old.map { it.name }.toSet()
        // Two albums never share a name, so a spoken name means one album.
        val unique = if (label !in used) label else (2..MAX_ALBUMS + 1).map { "${label.take(36)} $it" }.first { it !in used }
        val album = Album(newId(), unique, maxOf(clock(), (old.maxOfOrNull { it.created } ?: 0) + 1), emptyList())
        val dir = File(root, album.id)
        if (!dir.mkdirs()) throw AlbumException("לא הצלחתי ליצור אלבום. בדוק מקום פנוי.")
        try { write(album) } catch (e: IOException) { dir.deleteRecursively(); throw AlbumException("לא הצלחתי ליצור אלבום. בדוק מקום פנוי.") }
        return album
    }

    /** Adds one picture at the end and returns the album as it is on disk. On any failure the album is unchanged. */
    @Synchronized fun add(albumId: String, jpeg: ByteArray): Album {
        val album = get(albumId) ?: throw AlbumException("האלבום לא נמצא.")
        if (album.photos.size >= MAX_PHOTOS) throw AlbumException("האלבום מלא, $MAX_PHOTOS תמונות.")
        if (free() < jpeg.size + RESERVE) throw AlbumException("אין מספיק מקום פנוי בטלפון. התמונה לא נשמרה באלבום.")
        val photo = AlbumPhoto(newId(), clock(), jpeg.size.toLong())
        val dir = File(root, albumId)
        val file = File(dir, "${photo.id}.jpg")
        try {
            replace(file, jpeg)
            beforeCommit()
            return album.copy(photos = album.photos + photo).also(::write)
        } catch (e: IOException) {
            file.delete()
            throw AlbumException("השמירה באלבום נכשלה.")
        }
    }

    @Synchronized fun bytes(albumId: String, photoId: String): ByteArray? =
        get(albumId)?.photos?.firstOrNull { it.id == photoId }?.let { File(File(root, albumId), "${it.id}.jpg").takeIf(File::isFile)?.readBytes() }

    /** Removes by id, never by position, so a changed list cannot remove another picture. */
    @Synchronized fun remove(albumId: String, photoId: String): Album? {
        val album = get(albumId) ?: return null
        if (album.photos.none { it.id == photoId }) return null
        val next = album.copy(photos = album.photos.filterNot { it.id == photoId })
        write(next)
        File(File(root, albumId), "$photoId.jpg").delete()
        return next
    }

    @Synchronized fun delete(albumId: String): Boolean = folder(albumId)?.deleteRecursively() == true

    // -------------------------------------------------------------------------------------------- disk
    private fun folders() = root.listFiles { f -> f.isDirectory && f.name.matches(ID) }.orEmpty().toList()
    private fun folder(id: String) = if (id.matches(ID)) File(root, id).takeIf(File::isDirectory) else null

    private fun read(dir: File): Album? = runCatching {
        val o = JSONObject(File(dir, INDEX).readText())
        val rows = o.getJSONArray("photos")
        val photos = (0 until rows.length()).map { rows.getJSONObject(it) }
            .map { AlbumPhoto(it.getString("id").also { id -> require(id.matches(ID)) }, it.getLong("at"), it.getLong("size")) }
            .filter { File(dir, "${it.id}.jpg").length() == it.size && it.size > 0 }
        Album(dir.name, o.getString("name"), o.getLong("created"), photos)
    }.getOrNull()

    private fun write(a: Album) {
        val rows = JSONArray(a.photos.map { JSONObject().put("id", it.id).put("at", it.at).put("size", it.size) })
        val text = JSONObject().put("v", 1).put("name", a.name).put("created", a.created).put("photos", rows).toString()
        replace(File(File(root, a.id), INDEX), text.toByteArray())
    }

    private fun replace(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            if (!temp.renameTo(target)) throw IOException("rename")
        } catch (e: IOException) { temp.delete(); throw e }
    }

    /** After a crash: unfinished files are removed, finished pictures stay. */
    private fun recover() {
        for (dir in folders()) {
            dir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
            if (!File(dir, INDEX).isFile) { if (dir.listFiles().isNullOrEmpty()) dir.delete(); continue }
            val known = read(dir)?.photos?.map { "${it.id}.jpg" }?.toSet() ?: continue    // unreadable index: keep the files
            dir.listFiles { f -> f.name.endsWith(".jpg") && f.name !in known }?.forEach { it.delete() }
        }
    }

    companion object {
        const val MAX_ALBUMS = 50
        const val MAX_PHOTOS = 300
        const val RESERVE = 100L * 1024 * 1024
        private const val INDEX = "album.json"
        private val ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}
