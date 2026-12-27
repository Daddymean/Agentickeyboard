package io.github.daddymean.agentickeyboard.db

/**
 * LAB-023: remembers the answer of the next-word lookup (`word_bigrams` by first word) so a
 * space key does not run a Room query every time. Every write to `word_bigrams` goes through
 * [KeyboardRepository] (recordBigram, flushWordLearning, clearBigrams) or
 * [io.github.daddymean.agentickeyboard.learned.KeyboardLearnedData] (delete, clear), and each
 * of those calls [invalidate] after the write, which bumps [generation]. An entry is used
 * only while the generation and the database instance it was read under are still current,
 * so a lookup always returns what the query would return now.
 *
 * A lookup reads the generation before it queries and stores its answer under that value:
 * a write that lands in between bumps the generation, so the stored answer is never used.
 */
internal object NextWordCache {
    private const val MAX_ENTRIES = 128

    @Volatile
    var generation: Int = 0
        private set

    private class Entry(val db: AppDatabase, val generation: Int, val words: List<String>)

    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > MAX_ENTRIES
    }

    /** Call after any write to `word_bigrams` has completed. */
    fun invalidate() {
        synchronized(entries) {
            generation++
            entries.clear()
        }
    }

    fun get(db: AppDatabase, word: String, limit: Int, generation: Int): List<String>? = synchronized(entries) {
        val e = entries[key(word, limit)] ?: return null
        if (e.db !== db || e.generation != generation || generation != this.generation) null else e.words
    }

    fun put(db: AppDatabase, word: String, limit: Int, generation: Int, words: List<String>) {
        synchronized(entries) {
            if (generation == this.generation) entries[key(word, limit)] = Entry(db, generation, words)
        }
    }

    private fun key(word: String, limit: Int) = "$limit:$word"
}
