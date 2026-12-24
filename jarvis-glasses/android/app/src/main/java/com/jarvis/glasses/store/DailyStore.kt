package com.jarvis.glasses.store

import android.content.Context
import com.jarvis.glasses.assist.*
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** App-private journal, newest first. Labels never become file paths. Writes run on the IO worker. */
internal class DailyStore(context: Context) {
    private val state = context.getSharedPreferences("daily_v1", Context.MODE_PRIVATE)
    private val directory = File(context.noBackupFilesDir, "daily")
    var cues: CueSheet
        get() = CueSheet.decode(state.getString("script", "{}")!!)
        set(value) = state.edit().putString("script", value.encode()).apply()

    fun memories(): List<Memory> {
        val rows = JSONArray(state.getString("journal", "[]"))
        return List(rows.length()) { Memory.decode(rows.getJSONObject(it)) }
    }

    fun photo(item: Memory) = item.photo?.let { File(directory, it).takeIf(File::isFile)?.readBytes() }

    private fun write(rows: List<Memory>) {
        val encoded = JSONArray(rows.map { it.encode() }).toString()
        check(state.edit().putString("journal", encoded).commit())
    }

    @Synchronized fun save(key: String, detail: String, jpeg: ByteArray?): Memory {
        require(key.isNotBlank() && key.length <= 64 && detail.length <= 220)
        val old = memories()
        check(old.size < 60)
        val file = if (jpeg == null) null else File(directory, "${UUID.randomUUID()}.jpg")
        val item = Memory(key, detail, System.currentTimeMillis(), file?.name)
        try {
            if (file != null) {
                directory.mkdirs()
                file.writeBytes(requireNotNull(jpeg))
            }
            write(listOf(item) + old)
        } catch (e: Exception) {
            file?.delete()
            throw e
        }
        return item
    }

    @Synchronized fun remove(item: Memory) {
        val old = memories()
        if (item !in old) return
        item.photo?.let { name ->
            val file = File(directory, name)
            check(!file.exists() || file.delete())
        }
        write(old - item)
    }

    fun products() = JSONObject(state.getString("products", "{}")!!)
    fun product(code: String): String? = products().optString(Products.canonical(code)).takeIf { it.isNotBlank() }
    fun link(code: String, name: String?) {
        val all = products()
        val id = Products.canonical(code)
        if (name == null) all.remove(id) else all.put(id, name)
        state.edit().putString("products", all.toString()).apply()
    }
}
