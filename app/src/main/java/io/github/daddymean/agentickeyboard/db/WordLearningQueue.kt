package io.github.daddymean.agentickeyboard.db

import java.util.concurrent.atomic.AtomicLong

/**
 * LAB-016: word and word-pair counts the keyboard has learned but not yet written.
 *
 * Each committed word used to be two write transactions (the word, then the pair
 * with the word before it), and each of those made Room re-run the hot vocabulary
 * Flows and its own invalidation bookkeeping. Counts are held here, in memory, for
 * a couple of seconds and written together by [KeyboardRepository.flushWordLearning]
 * in one transaction.
 *
 * Privacy rules this class exists to keep:
 * - Only words that already passed the learning gate are queued, and nothing here
 *   is persisted by itself. A process death loses at most the last few seconds.
 * - [discard] drops everything queued and invalidates any batch already taken, so a
 *   delete or erase-all can never be followed by a late write of the words it
 *   erased. It takes no lock a writer could be holding, so it is safe to call
 *   inside a database transaction (see KeyboardPassportTransfer.apply).
 */
object WordLearningQueue {
    /** A batch taken for writing; [generation] is checked again inside the write transaction. */
    class Batch(
        val words: Map<String, Int>,
        val pairs: Map<Pair<String, String>, Int>,
        val generation: Long,
        val queuedAtMs: Long,
    )

    private val lock = Any()
    private var words = LinkedHashMap<String, Int>()
    private var pairs = LinkedHashMap<Pair<String, String>, Int>()
    private var lastQueuedMs = 0L
    private val generationCounter = AtomicLong()

    /** Bumped by every [discard]. A batch taken at an older generation must not be written. */
    val generation: Long get() = generationCounter.get()

    /** Counts a learned word and/or the pair it formed with the word before it. Returns how many entries are pending. */
    fun add(word: String?, pair: Pair<String, String>?, nowMs: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        if (word != null) words.merge(word, 1, Int::plus)
        if (pair != null) pairs.merge(pair, 1, Int::plus)
        lastQueuedMs = nowMs
        words.size + pairs.size
    }

    val pendingCount: Int get() = synchronized(lock) { words.size + pairs.size }

    /** Hands over everything queued, or null when nothing is. */
    fun take(): Batch? = synchronized(lock) {
        if (words.isEmpty() && pairs.isEmpty()) return null
        val batch = Batch(words, pairs, generationCounter.get(), lastQueuedMs)
        words = LinkedHashMap()
        pairs = LinkedHashMap()
        batch
    }

    /** Forgets everything queued and voids any batch already taken. */
    fun discard() {
        synchronized(lock) {
            generationCounter.incrementAndGet()
            words = LinkedHashMap()
            pairs = LinkedHashMap()
        }
    }

    /** Test hook: back to an empty queue. */
    internal fun resetForTests() = discard()
}
