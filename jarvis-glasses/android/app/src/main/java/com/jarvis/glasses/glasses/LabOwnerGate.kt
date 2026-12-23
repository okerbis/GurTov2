package com.jarvis.glasses.glasses

/** Lab-only input policy for the documented account format. Never keeps the ID.
 * A matching shape is not authorization. Discard stale completions after edits or device changes.
 * All calls are on the UI thread. Full sessions still perform their own reconnect on the wire.
 */
class LabOwnerGate {
    private var revision = 0L
    private var accepted = false
    fun reset() { revision++; accepted = false }
    fun begin(text: String): Long? {
        reset()
        return revision.takeIf { LensMooProtocol.looksLikeAccountId(text) }
    }
    fun finish(ticket: Long, result: LensMooSession.OwnerResult) {
        if (ticket == revision) {
            revision++
            accepted = result == LensMooSession.OwnerResult.ACCEPTED
        }
    }
    fun allowsFull(text: String) = accepted && LensMooProtocol.looksLikeAccountId(text)
}
