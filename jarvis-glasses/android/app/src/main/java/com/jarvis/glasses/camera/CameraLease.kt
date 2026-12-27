package com.jarvis.glasses.camera

/**
 * The one reservation for the glasses camera. Video, framing, still, colour and scan all go through it, so two
 * features can never drive the camera together. A ticket is released once, by its owner, on every exit.
 */
internal class CameraLease(private val onChange: () -> Unit = {}) {
    enum class Use(val he: String) {
        VIDEO("המצלמה מצלמת וידאו"), FRAMING("בדיקת כיוון פעילה"), STILL("צילום תמונה עדיין מתבצע"),
        COLOUR("בדיקת צבע פעילה"), SCAN("סריקה פעילה"), REMOTE("המחשב ביקש צילום שעדיין מתבצע"),
    }

    inner class Ticket internal constructor(val use: Use) {
        val held: Boolean get() = synchronized(this@CameraLease) { current === this }
        fun release() {
            synchronized(this@CameraLease) { if (current !== this) return; current = null }
            onChange()
        }
    }

    private var current: Ticket? = null
    val holder: Use? get() = synchronized(this) { current?.use }

    /** Null when the camera is taken. Never waits and never queues. */
    fun acquire(use: Use): Ticket? {
        val t = synchronized(this) { if (current != null) return null; Ticket(use).also { current = it } }
        onChange()
        return t
    }
}
