package com.jarvis.glasses.glasses

/**
 * Glasses hardware abstraction (mirror of jarvis/glasses/hal.py).
 *
 * Nothing here is VERIFIED on the user's own glasses yet: evidence levels are promoted only by the
 * hardware validation suite (HARDWARE_VALIDATION.md). A display is never assumed.
 */
enum class Evidence { VERIFIED, DOCUMENTED, SIMULATED, UNTESTED, UNSUPPORTED }

enum class Family { LENSMOO, TUNEBUDS, HEYCYAN, AMBIGUOUS_XK, MOCK, UNKNOWN }

data class Capability(val name: String, val evidence: Evidence, val note: String = "")

sealed class GlassesEvent {
    object AiButton : GlassesEvent()
    object PhotoButton : GlassesEvent()
    data class Disconnected(val reason: String) : GlassesEvent()
    data class Status(val text: String) : GlassesEvent()
}

open class GlassesException(val messageHe: String, cause: Throwable? = null) : Exception(messageHe, cause)

interface GlassesAdapter {
    val family: Family
    val displayName: String
    val connected: Boolean
    var onEvent: (GlassesEvent) -> Unit

    /** Blocking; call from a background thread. */
    fun connect()
    fun disconnect()
    /** Blocking; returns a JPEG. */
    fun capturePhoto(): ByteArray
    /** Blocking; percent or null when unknown. */
    fun battery(): Int?
    fun capabilities(): List<Capability>
}

object GlassesProfiles {
    val NAMES = listOf(
        "device_info", "battery", "photo_capture", "live_preview", "physical_ai_button", "photo_button",
        "hfp_microphone", "hfp_speaker", "media_download", "wifi_transfer", "on_device_wake_word", "display",
    )
    private const val PR32 = "CyanBridge PR #32 (LensMoo, unmerged)"
    private const val CB = "CyanBridge main (TuneBuds / AB Mate)"

    fun forFamily(family: Family): List<Capability> = when (family) {
        Family.LENSMOO -> listOf(
            Capability("device_info", Evidence.DOCUMENTED, "$PR32: URN 1001"),
            Capability("battery", Evidence.DOCUMENTED, "$PR32: URN 1003"),
            Capability("photo_capture", Evidence.DOCUMENTED, "$PR32: 57B0 + media download 7200/7310/7300"),
            Capability("live_preview", Evidence.DOCUMENTED, "$PR32: 5720=1, H.264 320x240 (Lens Lab experiment)"),
            Capability("physical_ai_button", Evidence.DOCUMENTED, "$PR32: C001 event"),
            Capability("photo_button", Evidence.DOCUMENTED, "$PR32: only observed while preview streams; not used"),
            Capability("hfp_microphone", Evidence.DOCUMENTED, "$PR32: Android 12+ SCO"),
            Capability("hfp_speaker", Evidence.DOCUMENTED, "$PR32: SCO playback"),
            Capability("media_download", Evidence.DOCUMENTED, "$PR32: JPEG only"),
            Capability("wifi_transfer", Evidence.UNSUPPORTED, PR32),
            Capability("on_device_wake_word", Evidence.UNSUPPORTED, "$PR32: none upstream"),
            Capability("display", Evidence.UNTESTED, "no evidence of a display; not assumed"),
        )
        Family.TUNEBUDS -> listOf(
            Capability("device_info", Evidence.DOCUMENTED, "$CB: cmd 0x27"),
            Capability("battery", Evidence.DOCUMENTED, CB),
            Capability("photo_capture", Evidence.DOCUMENTED, "$CB: 0xE1 → 0xE3 (not implemented in this app yet)"),
            Capability("live_preview", Evidence.DOCUMENTED, "$CB: RTSP over P2P Wi-Fi (not implemented)"),
            Capability("physical_ai_button", Evidence.UNTESTED, CB),
            Capability("photo_button", Evidence.UNTESTED),
            Capability("hfp_microphone", Evidence.DOCUMENTED, CB),
            Capability("hfp_speaker", Evidence.UNTESTED),
            Capability("media_download", Evidence.DOCUMENTED, "$CB: Wi-Fi sync (not implemented)"),
            Capability("wifi_transfer", Evidence.DOCUMENTED, CB),
            Capability("on_device_wake_word", Evidence.UNTESTED),
            Capability("display", Evidence.UNTESTED, "no evidence of a display; not assumed"),
        )
        Family.MOCK -> NAMES.map {
            if (it == "display") Capability(it, Evidence.UNSUPPORTED, "MockGlasses")
            else Capability(it, Evidence.SIMULATED, "MockGlasses")
        }
        else -> NAMES.map { Capability(it, Evidence.UNTESTED) }
    }

    /**
     * Bluetooth-name rules from CyanBridge (Apache-2.0). Name is a hint only; Android allows
     * manual LensMoo selection for xk one; XK-like names that match neither rule are AMBIGUOUS_XK.
     */
    fun classifyName(name: String?): Family {
        if (name.isNullOrBlank()) return Family.UNKNOWN
        val lower = name.lowercase().trim()
        return when {
            "lensmoo" in lower || lower.startsWith("xkoenpro") -> Family.LENSMOO
            "xk one" in lower || "tunebuds" in lower || "ab mate" in lower -> Family.TUNEBUDS
            "heycyan" in lower || name.startsWith("O_") || name.startsWith("Q_") -> Family.HEYCYAN
            Regex("\\bxk|xk[\\s_-]?o").containsMatchIn(lower) -> Family.AMBIGUOUS_XK
            else -> Family.UNKNOWN
        }
    }
}

internal class LinkTimeout(command: String) : GlassesException("המשקפיים לא ענו לפקודה $command")
