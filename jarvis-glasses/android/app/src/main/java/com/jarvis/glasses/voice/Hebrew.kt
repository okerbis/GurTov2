package com.jarvis.glasses.voice

import java.text.Normalizer

/** Port of jarvis/voice/hebrew.py (normalisation, transliteration, fuzzy similarity). Keep both in sync. */
object Hebrew {
    private val NIQQUD = Regex("[\\u0591-\\u05BD\\u05BF-\\u05C2\\u05C4-\\u05C7]")
    private val FINALS = mapOf('ך' to 'כ', 'ם' to 'מ', 'ן' to 'נ', 'ף' to 'פ', 'ץ' to 'צ')
    private val APOSTROPHES = mapOf(
        '׳' to '\'', '’' to '\'', '‘' to '\'', '`' to '\'', '´' to '\'',
        '״' to '"', '“' to '"', '”' to '"',
    )
    private val PUNCT = Regex("[^\\p{L}\\p{N}_\\s'\"]")
    private val TRANSLIT = mapOf(
        'א' to "a", 'ב' to "v", 'ג' to "g", 'ד' to "d", 'ה' to "h", 'ו' to "v", 'ז' to "z", 'ח' to "h",
        'ט' to "t", 'י' to "i", 'כ' to "k", 'ך' to "k", 'ל' to "l", 'מ' to "m", 'ם' to "m", 'נ' to "n",
        'ן' to "n", 'ס' to "s", 'ע' to "a", 'פ' to "p", 'ף' to "f", 'צ' to "ts", 'ץ' to "ts", 'ק' to "k",
        'ר' to "r", 'ש' to "sh", 'ת' to "t",
    )
    private val GERESH = listOf("ג'" to "j", "ז'" to "zh", "צ'" to "ch", "ת'" to "th", "ו'" to "w")

    fun stripNiqqud(text: String): String = NIQQUD.replace(text, "")

    fun normalize(text: String?, finals: Boolean = false): String {
        var t = Normalizer.normalize(text ?: "", Normalizer.Form.NFC)
        t = stripNiqqud(t).map { APOSTROPHES[it] ?: it }.joinToString("")
        t = t.replace('\u05BE', ' ')
        t = PUNCT.replace(t, " ").lowercase()
        if (finals) t = t.map { FINALS[it] ?: it }.joinToString("")
        return t.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun isHebrew(text: String?): Boolean = text?.any { it in '\u05D0'..'\u05EA' } == true

    fun transliterate(text: String): String {
        var t = normalize(text)
        for ((k, v) in GERESH) t = t.replace(k, v)
        t = t.replace("וו", "v")
        return t.map { TRANSLIT[it] ?: it.toString() }.joinToString("").replace("'", "")
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty() || b.isEmpty()) return maxOf(a.length, b.length)
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] != b[j - 1]) 1 else 0)
            }
            prev = cur
        }
        return prev[b.length]
    }

    private fun vowelFree(s: String) = s.replace(Regex("[aeiouy]"), "")

    private fun ratio(x: String, y: String): Double =
        if (x.isEmpty() || y.isEmpty()) 0.0 else 1.0 - levenshtein(x, y).toDouble() / maxOf(x.length, y.length)

    fun similarity(a: String, b: String): Double {
        val na = normalize(a, true).replace("'", "")
        val nb = normalize(b, true).replace("'", "")
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        val ta = transliterate(a)
        val tb = transliterate(b)
        return maxOf(ratio(na, nb), ratio(ta, tb), ratio(vowelFree(ta), vowelFree(tb)) * 0.95)
    }
}
