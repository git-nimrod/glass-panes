package com.nimrod.mirrorkiosk

/**
 * A reading that is dear to take, kept for [forMs]: whoever asks meanwhile gets the same one, and callers that come together wait for
 * one reading instead of each taking their own. When [key] changes (another set of processes, presence switched off to measure what it
 * costs) the number is still on its way to its new level, so for [settleMs] (longer than [forMs]) every caller gets
 * a fresh one.
 */
class KeptReading<K, V>(private val forMs: Long, private val settleMs: Long) {
    private var key: K? = null
    private var value: V? = null
    private var takenAt = 0L
    private var changedAt = 0L

    @Synchronized fun get(key: K, now: Long, take: () -> V?): V? {
        if (key != this.key) { this.key = key; changedAt = now; value = null }
        if (value == null || now - takenAt >= forMs || now - changedAt < settleMs) { value = take(); takenAt = now }
        return value
    }
}
