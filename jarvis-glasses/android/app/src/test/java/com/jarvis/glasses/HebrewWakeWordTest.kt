package com.jarvis.glasses

import com.jarvis.glasses.voice.Hebrew
import com.jarvis.glasses.voice.WakeWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HebrewWakeWordTest {
    private val g = Golden.obj("wake_words.json")

    @Test fun normalizeMatchesPython() {
        val rows = g.getJSONArray("normalize")
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            assertEquals(o.getString("in"), o.getString("out"), Hebrew.normalize(o.getString("in")))
            assertEquals(o.getString("in"), o.getString("finals"), Hebrew.normalize(o.getString("in"), finals = true))
        }
    }

    @Test fun transliterateMatchesPython() {
        val rows = g.getJSONArray("transliterate")
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            assertEquals(o.getString("out"), Hebrew.transliterate(o.getString("in")))
        }
    }

    @Test fun similarityMatchesPython() {
        val rows = g.getJSONArray("similarity")
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            assertEquals("${o.getString("a")} ~ ${o.getString("b")}", o.getDouble("score"),
                Hebrew.similarity(o.getString("a"), o.getString("b")), 1e-3)
        }
    }

    @Test fun wakeWordMatchesPython() {
        val phrases = g.getJSONArray("phrases").let { a -> (0 until a.length()).map { a.getString(it) } }
        val ww = WakeWord(phrases, g.getDouble("threshold"))
        val cases = g.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val r = ww.detect(c.getString("transcript"))
            assertEquals(c.getString("transcript"), c.getBoolean("detected"), r.detected)
            assertEquals(c.getString("transcript"), c.getString("remainder"), r.remainder)
            assertEquals(c.getString("transcript"), c.getDouble("score"), r.score, 1e-3)
        }
    }

    @Test fun customWakeWord() {
        val ww = WakeWord(listOf("עוזר"))
        val cases = g.getJSONArray("custom_cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val r = ww.detect(c.getString("transcript"))
            assertEquals(c.getString("transcript"), c.getBoolean("detected"), r.detected)
            assertEquals(c.getString("remainder"), r.remainder)
        }
        assertTrue(ww.detect("עוזר תפתח כרום").detected)
        assertFalse(ww.detect("ג'רוויס תפתח כרום").detected)
    }

    @Test(expected = IllegalArgumentException::class) fun emptyPhrasesRejected() { WakeWord(listOf(" ")) }
}
