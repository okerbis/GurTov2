package com.jarvis.glasses.assist

import com.jarvis.glasses.voice.Hebrew
import org.json.JSONArray

/** Only user actions change checks. No inference from a missing item in a photo. */
internal data class ShoppingList(val items: Map<String, Boolean> = emptyMap()) {
    val pending get() = items.filterValues { !it }.keys
    fun encode(): String = JSONArray().apply {
        items.forEach { (name, checked) -> put(JSONArray().put(name).put(checked)) }
    }.toString()

    fun mark(name: String, checked: Boolean): ShoppingList {
        if (name !in items) return this
        return ShoppingList(items + (name to checked))
    }

    fun edit(text: String): ShoppingList? {
        val names = text.split(',', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (names.size > 80 || names.any { it.length > 64 }) return null
        return ShoppingList(names.associateWith { items[it] == true })
    }

    fun command(input: String): Pair<ShoppingList, String>? {
        val text = input.trim().trimEnd('.','?','!').replaceFirst(prefix, "").trim()
        val add = addFirst.matchEntire(text) ?: addLast.matchEntire(text)
        if (add != null) {
            val name = add.groupValues[1].trim()
            if (name.length !in 1..64 || name.any { it in ",;\n" }) return this to "אפשר להוסיף מוצר אחד בכל פעם, או לערוך את הרשימה בטלפון."
            val existing = find(name)
            if (existing == null && items.size >= 80) return this to "רשימת הקניות מלאה."
            val key = existing ?: name
            return markOrAdd(key) to "$key ברשימת הקניות."
        }
        collected.matchEntire(text)?.let {
            val name = find(it.groupValues[1]) ?: return this to "לא מצאתי את המוצר ברשימת הקניות."
            return mark(name, true) to "סימנתי שלקחת $name."
        }
        if (!read.matches(text)) return null
        return this to when {
            items.isEmpty() -> "רשימת הקניות ריקה."
            pending.isEmpty() -> "כל המוצרים ברשימה סומנו."
            else -> "נשאר לקנות " + pending.joinToString(", ") + "."
        }
    }

    private fun markOrAdd(name: String) = ShoppingList(items + (name to false))
    private fun find(name: String) = items.keys.firstOrNull { it == name.trim() }
        ?: items.keys.singleOrNull { Hebrew.normalize(it) == Hebrew.normalize(name) }

    companion object {
        private val prefix = Regex("""^(?:ג['׳]?א?רוויס|jarvis)[, ]+""", RegexOption.IGNORE_CASE)
        private val addFirst = Regex("""(?:תוסיף|הוסף)(?: לי)? לרשימת ה?קניות[ :,]+(.+)""")
        private val addLast = Regex("""(?:תוסיף|הוסף)(?: לי)? (.+) לרשימת ה?קניות""")
        private val collected = Regex("""(?:שמתי בעגלה|הוספתי לעגלה|לקחתי מה?רשימה) (.+)""")
        private val read = Regex("""מה (?:עוד )?(?:חסר (?:לי )?ב(?:רשימת ה?קניות|עגלה)|נשאר (?:לי )?לקנות|יש ברשימת ה?קניות|ברשימת ה?קניות)""")

        fun decode(value: String): ShoppingList {
            val array = JSONArray(value)
            return ShoppingList((0 until array.length()).associate {
                val pair = array.getJSONArray(it)
                pair.getString(0) to pair.getBoolean(1)
            })
        }
    }
}
