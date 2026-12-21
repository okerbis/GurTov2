package com.jarvis.glasses.net

import kotlin.math.min
import kotlin.random.Random

/** Exponential backoff with full jitter (same policy as jarvis/server/client.py `backoff_delays`). */
class Backoff(
    private val baseMs: Long = 1_000,
    private val maxMs: Long = 30_000,
    private val minMs: Long = 250,
    private val random: Random = Random.Default,
) {
    var attempt = 0
        private set

    fun next(): Long {
        val cap = min(maxMs, baseMs shl min(attempt, 20))
        attempt++
        return maxOf(minMs, (random.nextDouble() * cap).toLong())
    }

    fun reset() { attempt = 0 }
}
