package com.jarvis.glasses.voice

/** Numbers and punctuation stay with their surrounding language. Never transliterate a name. */
internal object SpeechRuns {
    fun split(text: String): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        var hebrew: Boolean? = null
        text.forEachIndexed { index, c ->
            val lang = when (c) {
                in 'א'..'ת' -> true
                in 'a'..'z', in 'A'..'Z' -> false
                else -> return@forEachIndexed
            }
            if (hebrew != null && hebrew != lang) {
                result.add(text.substring(start,index).trim())
                start = index
            }
            hebrew = lang
        }
        text.substring(start).trim().takeIf(String::isNotEmpty)?.let(result::add)
        return result
    }
}
