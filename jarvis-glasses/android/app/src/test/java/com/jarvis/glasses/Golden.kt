package com.jarvis.glasses

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Shared vectors in jarvis-glasses/testdata, generated from the Python implementation (tools/gen_golden.py). */
object Golden {
    private fun dir(): File {
        var d: File? = File("").absoluteFile
        while (d != null) {
            val candidate = File(d, "testdata")
            if (File(candidate, "color_names.json").exists()) return candidate
            d = d.parentFile
        }
        error("testdata/ not found above ${File("").absolutePath}")
    }

    fun array(name: String) = JSONArray(File(dir(), name).readText())
    fun obj(name: String) = JSONObject(File(dir(), name).readText())
}
