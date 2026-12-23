package com.jarvis.glasses.vision

/**
 * Offline colour naming on the phone, used when the PC is unreachable.
 * Port of `name_color` in jarvis/vision/color.py (itself a port of the user's Ma-hatzeva app rules
 * plus a beige rule). Shared golden vectors: testdata/color_names.json.
 */
object ColorNamer {
    private val BASE = mapOf(
        "black" to ("שחור" to "black"), "white" to ("לבן" to "white"), "gray" to ("אפור" to "gray"),
        "beige" to ("בז'" to "beige"), "brown" to ("חום" to "brown"), "red" to ("אדום" to "red"),
        "orange" to ("כתום" to "orange"), "yellow" to ("צהוב" to "yellow"), "green" to ("ירוק" to "green"),
        "turquoise" to ("טורקיז" to "turquoise"), "blue" to ("כחול" to "blue"), "purple" to ("סגול" to "purple"),
        "pink" to ("ורוד" to "pink"),
    )
    private val MOD = mapOf("dark" to ("כהה" to "dark"), "light" to ("בהיר" to "light"))

    data class Name(val base: String, val modifier: String? = null) {
        val he: String get() = BASE.getValue(base).first + (modifier?.let { " " + MOD.getValue(it).first } ?: "")
        val en: String get() = (modifier?.let { MOD.getValue(it).second + " " } ?: "") + BASE.getValue(base).second
    }

    /** (hue in degrees, saturation 0..1, lightness 0..1) — same maths as Ma-hatzeva `rgbToHsl`. */
    fun rgbToHsl(r: Int, g: Int, b: Int): Triple<Double, Double, Double> {
        val rf = r / 255.0; val gf = g / 255.0; val bf = b / 255.0
        val mx = maxOf(rf, gf, bf); val mn = minOf(rf, gf, bf)
        var h = 0.0; var s = 0.0
        val l = (mx + mn) / 2
        if (mx != mn) {
            val d = mx - mn
            s = if (l > 0.5) d / (2 - mx - mn) else d / (mx + mn)
            h = when (mx) {
                rf -> (gf - bf) / d + (if (gf < bf) 6 else 0)
                gf -> (bf - rf) / d + 2
                else -> (rf - gf) / d + 4
            }
            h /= 6
        }
        return Triple(h * 360, s, l)
    }

    fun name(r: Int, g: Int, b: Int): Name {
        val (hue, s, l) = rgbToHsl(r, g, b)
        if (l < 0.10) return Name("black")
        if (l > 0.93 && s < 0.18) return Name("white")
        if (s < 0.13) return when {
            l > 0.75 -> Name("gray", "light")
            l < 0.28 -> Name("gray", "dark")
            else -> Name("gray")
        }
        if (hue >= 20 && hue < 60 && s < 0.45 && l >= 0.62) return Name("beige")
        var base = when {
            hue < 15 || hue >= 345 -> "red"
            hue < 42 -> if (l < 0.42) "brown" else "orange"
            hue < 68 -> if (l < 0.32) "brown" else "yellow"
            hue < 165 -> "green"
            hue < 200 -> "turquoise"
            hue < 255 -> "blue"
            hue < 292 -> "purple"
            else -> "pink"
        }
        if (base == "red" && l > 0.72) return Name("pink", if (l > 0.9) "light" else null)
        if (base == "pink" && hue < 320 && l < 0.35) base = "purple"
        if (base == "brown") return Name("brown", if (l < 0.22) "dark" else null)
        if (l < 0.28) return Name(base, "dark")
        if (l > 0.72) return Name(base, "light")
        return Name(base)
    }

    /** Median of each channel over a centred square: robust to a few stray pixels. */
    fun medianRgb(pixels: IntArray): Triple<Int, Int, Int> {
        require(pixels.isNotEmpty())
        fun med(shift: Int): Int {
            val v = pixels.map { (it shr shift) and 0xFF }.sorted()
            return v[v.size / 2]
        }
        return Triple(med(16), med(8), med(0))
    }
}
