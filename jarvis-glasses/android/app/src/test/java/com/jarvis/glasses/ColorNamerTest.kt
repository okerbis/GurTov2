package com.jarvis.glasses

import com.jarvis.glasses.vision.ColorNamer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorNamerTest {
    @Test fun matchesPythonGoldenVectors() {
        val rows = Golden.array("color_names.json")
        assertTrue(rows.length() > 300)
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            val rgb = o.getJSONArray("rgb")
            val n = ColorNamer.name(rgb.getInt(0), rgb.getInt(1), rgb.getInt(2))
            assertEquals("rgb=$rgb", o.getString("he"), n.he)
            assertEquals("rgb=$rgb", o.getString("en"), n.en)
        }
    }

    @Test fun simpleVocabularyOnly() {
        val allowed = setOf("שחור", "לבן", "אפור", "בז'", "חום", "אדום", "כתום", "צהוב", "ירוק", "טורקיז", "כחול", "סגול", "ורוד", "כהה", "בהיר")
        for (r in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            ColorNamer.name(r, g, b).he.split(" ").forEach { assertTrue(it, it in allowed) }
        }
    }

    @Test fun medianIgnoresOutliers() {
        val px = IntArray(25) { 0xFF0000FF.toInt() }.also { it[0] = 0xFFFFFFFF.toInt(); it[1] = 0xFF000000.toInt() }
        assertEquals(Triple(0, 0, 255), ColorNamer.medianRgb(px))
    }
}
