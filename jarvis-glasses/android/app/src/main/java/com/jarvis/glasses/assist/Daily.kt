package com.jarvis.glasses.assist

import com.jarvis.glasses.voice.Hebrew
import org.json.JSONArray
import org.json.JSONObject

/** Deliberately narrow local grammar. A recall or note never starts the camera. */
internal data class Daily(val op: Op, val key: String = "", val detail: String = "") {
    enum class Op { PARK, NOTE, PHOTO, RECALL, SAMPLE, COMPARE, SCAN, BATTERY, FIRST, NEXT, BACK, AGAIN }

    companion object {
        private val wake = Regex("""^(?:ג'?א?רוויס|jarvis) """)
        private val verbs = mapOf(
            Op.PARK to listOf("זכור חניה", "תזכור חניה", "תזכור שחניתי", "חניתי"),
            Op.PHOTO to listOf("שמור תמונה בשם", "תשמור תמונה בשם", "צלם זיכרון בשם", "צלם זיכרון"),
            Op.RECALL to listOf("איפה שמתי את", "איפה שמתי", "תראה לי את הזיכרון", "מה שמרת על", "הצג זיכרון", "איפה")
        )
        private val commands = mapOf(
            "איפה חניתי" to Op.RECALL, "איפה הרכב" to Op.RECALL, "איפה האוטו" to Op.RECALL,
            "תזכור את הצבע" to Op.SAMPLE, "שמור צבע" to Op.SAMPLE, "שמור את הצבע" to Op.SAMPLE,
            "השווה צבע" to Op.COMPARE, "תשווה צבעים" to Op.COMPARE, "זה אותו צבע" to Op.COMPARE,
            "סרוק ברקוד" to Op.SCAN, "תסרוק ברקוד" to Op.SCAN, "סרוק מוצר" to Op.SCAN,
            "כמה סוללה נשארה במשקפיים" to Op.BATTERY, "סוללת משקפיים" to Op.BATTERY,
            "התחל תסריט" to Op.FIRST, "תתחיל תסריט" to Op.FIRST,
            "השורה הבאה" to Op.NEXT, "שורה הבאה" to Op.NEXT, "השורה הקודמת" to Op.BACK,
            "שורה קודמת" to Op.BACK, "חזור על השורה" to Op.AGAIN, "תחזור על השורה" to Op.AGAIN
        )
        fun parse(input: String): Daily? {
            val text = Hebrew.normalize(input.replace(Regex("[-−](?=[0-9])"), " מינוס ")).replaceFirst(wake, "")
            commands[text]?.let { return Daily(it, if (it == Op.RECALL) "חניה" else "") }
            val note = Regex("""(?:תזכור|זכור) (?:ששמתי|ש?הנחתי|שמתי) (?:את )?(.+?) (ב\S+|על|ליד|מול|מתחת|בתוך)( .*|$)""").matchEntire(text)
            if (note != null) return Daily(Op.NOTE, note.groupValues[1], note.groupValues[2] + note.groupValues[3])
            for ((op, options) in verbs) for (verb in options) {
                if (!text.startsWith("$verb ")) continue
                val arg = text.removePrefix("$verb ")
                if (op == Op.PARK) return Daily(op, "חניה", arg)
                if (op == Op.RECALL && verb == "איפה" && arg !in setOf("חניה")) continue
                return Daily(op, arg)
            }
            return null
        }
    }
}

internal data class CueSheet(val lines: List<String>, val index: Int = 0) {
    fun move(op: Daily.Op): Pair<CueSheet, String> {
        if (lines.isEmpty()) return this to "קודם הוסף תסריט במסך הכלים."
        val next = when (op) {
            Daily.Op.FIRST -> 0
            Daily.Op.NEXT -> index + 1
            Daily.Op.BACK -> index - 1
            else -> index
        }
        if (next !in lines.indices) return this to if (next < 0) "זו השורה הראשונה." else "הגעת לסוף התסריט."
        return copy(index = next) to lines[next]
    }
    fun encode() = JSONObject().put("lines", JSONArray(lines)).put("index", index).toString()
    companion object {
        fun from(text: String): CueSheet? {
            val rows = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            return if (rows.size <= 100 && rows.all { it.length <= 300 }) CueSheet(rows) else null
        }
        fun decode(raw: String): CueSheet {
            val obj = JSONObject(raw)
            val rows = obj.optJSONArray("lines") ?: return CueSheet(emptyList())
            return CueSheet(List(rows.length()) { rows.getString(it) },
                obj.optInt("index").coerceIn(0, maxOf(0, rows.length() - 1)))
        }
    }
}

/** The name is user supplied. A different package size gets its own code. */
internal object Products {
    fun valid(code: String): Boolean {
        if (code.length !in setOf(8, 12, 13) || !code.all { it in '0'..'9' }) return false
        return code.reversed().mapIndexed { i, c -> (c - '0') * if (i % 2 == 0) 1 else 3 }.sum() % 10 == 0
    }
    fun canonical(code: String): String {
        require(valid(code))
        return if (code.length == 12) "0$code" else code
    }
    fun confirm(list: ShoppingList, name: String): ShoppingList? =
        if (name in list.pending) list.mark(name, true) else null
}

internal data class Memory(val key: String, val detail: String, val at: Long, val photo: String?) {
    fun encode() = JSONObject().put("key", key).put("detail", detail).put("at", at).put("photo", photo)
    companion object {
        fun decode(obj: JSONObject) = Memory(obj.getString("key"), obj.getString("detail"),
            obj.getLong("at"), obj.optString("photo").takeIf { it.matches(Regex("""[a-f0-9-]{36}\.jpg""")) })
    }
}

/** Compare two labels from explicitly supplied quantities, using the same unit. */
internal object UnitPrice {
    private val label = Regex("""(\d{1,6}(?:[.,]\d{1,3})?)\s*(גרם|קילו|ק"ג|מ"ל|ליטר|יחידות)\s+ב[־ -]*[₪]?(\d{1,5}(?:[.,]\d{1,2})?)(?:\s*(?:שקלים|שקל|₪))?""")
    private data class Label(val unit: String, val amount: java.math.BigDecimal, val price: java.math.BigDecimal) {
        fun rate() = price.divide(amount, 3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
    private fun parse(value: String): Label? {
        val (amount, unit, price) = label.matchEntire(value.trim())?.destructured ?: return null
        val count = amount.replace(',', '.').toBigDecimal()
        val cost = price.replace(',', '.').toBigDecimal()
        if (count.signum() <= 0 || cost.signum() <= 0) return null
        val base = when (unit) {
            "ליטר", "מ\"ל" -> "100 מ״ל"
            "יחידות" -> "יחידה"
            else -> "100 גרם"
        }
        val scale = when (unit) {
            "קילו", "ק\"ג", "ליטר" -> "10"
            "יחידות" -> "1"
            else -> "0.01"
        }
        if (unit == "יחידות" && count.stripTrailingZeros().scale() > 0) return null
        return Label(base, count * scale.toBigDecimal(), cost)
    }
    fun compare(text: String): String? {
        val parts = text.replace('״','"').trim().trimEnd('?', '.').split(Regex("""\s+מול\s+"""))
        if (parts.size != 2) return null
        val a = parse(parts[0]) ?: return null
        val b = parse(parts[1]) ?: return null
        if (a.unit != b.unit) return "אי אפשר להשוות יחידות שונות."
        val difference = (a.price * b.amount).compareTo(b.price * a.amount)
        val verdict = when {
            difference < 0 -> "הראשון זול יותר."
            difference > 0 -> "השני זול יותר."
            else -> "המחיר ליחידה זהה."
        }
        return "$verdict לכל ${a.unit}, הראשון ${a.rate()} שקלים והשני ${b.rate()} שקלים."
    }
}
