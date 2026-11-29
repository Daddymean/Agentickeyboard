package io.github.daddymean.agentickeyboard.util

/**
 * LAB-015 keystroke prosody: in-memory timing of the word being typed. Same lifetime
 * as [TapTrail]: cleared on every word commit, editor start and new input session.
 *
 * An event is a timestamp and a kind. There is no character field: the trail cannot
 * hold what was typed or what a backspace removed. It never leaves RAM and is never
 * written as a list; only [ProsodyFeatures] computed from it are stored.
 */
object KeystrokeTrail {
    enum class Kind { TAP, BACKSPACE }

    data class Event(val tElapsedMs: Long, val kind: Kind)

    const val MAX_EVENTS = 48

    // Pre-sized ring: the key path only writes a long and an enum.
    private val times = LongArray(MAX_EVENTS)
    private val kinds = arrayOfNulls<Kind>(MAX_EVENTS)
    private var start = 0
    private var size = 0

    @Synchronized
    fun record(kind: Kind, tElapsedMs: Long) {
        val slot = (start + size) % MAX_EVENTS
        times[slot] = tElapsedMs
        kinds[slot] = kind
        if (size < MAX_EVENTS) size++ else start = (start + 1) % MAX_EVENTS // drop from the front
    }

    @Synchronized
    fun snapshot(): List<Event> = List(size) { i ->
        val slot = (start + i) % MAX_EVENTS
        Event(times[slot], kinds[slot]!!)
    }

    @Synchronized
    fun size(): Int = size

    @Synchronized
    fun clear() {
        start = 0
        size = 0
    }
}

/** Where a committed word came from. Only [TYPED] has real key timing. */
enum class ProsodyCommitSource { TYPED, SWIPE, SUGGESTION }
