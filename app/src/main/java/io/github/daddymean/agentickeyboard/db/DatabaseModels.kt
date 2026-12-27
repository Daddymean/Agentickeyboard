package io.github.daddymean.agentickeyboard.db

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.withTransaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.daddymean.agentickeyboard.util.ClipboardHistoryLimits
import io.github.daddymean.agentickeyboard.util.ClipboardHistoryPruner
import io.github.daddymean.agentickeyboard.util.ClipboardRetentionRecord
import io.github.daddymean.agentickeyboard.util.ProsodyExtractor
import io.github.daddymean.agentickeyboard.util.ProsodyFeatures
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

@Entity(tableName = "shortcut_templates")
data class ShortcutTemplate(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val shortcut: String,
    val template: String
)

@Entity(tableName = "writing_logs", indices = [Index("timestamp")])
data class WritingLog(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val originalText: String,
    val sentiment: String,
    val toneScore: Float,
    val wordCount: Int,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "learned_corrections", indices = [Index("typo")])
data class LearnedCorrection(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val typo: String,
    val correction: String,
    val count: Int = 1
)

@Entity(tableName = "user_vocabulary", indices = [Index("count")])
data class UserVocabulary(
    @PrimaryKey val word: String,
    val count: Int = 1,
    val lastUsed: Long = System.currentTimeMillis()
)

/** Word-pair frequencies powering on-device next-word prediction. */
@Entity(tableName = "word_bigrams", primaryKeys = ["firstWord", "secondWord"])
data class WordBigram(
    val firstWord: String,
    val secondWord: String,
    val count: Int = 1
)

/** Remembers which style persona the user prefers in each target app. */
@Entity(tableName = "app_personas")
data class AppPersona(
    @PrimaryKey val packageName: String,
    val persona: String,
    // Human-readable app name, resolved by the IME (which has visibility to the
    // app it serves) and stored so the companion app can show "Slack" rather
    // than "com.Slack" without needing package-query permissions.
    val appLabel: String = ""
)

/** User-defined slash command: typing its token opens a custom AI rewrite. */
@Entity(tableName = "custom_commands")
data class CustomCommand(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val token: String,      // normalized: leading slash, lowercase, no spaces
    val instruction: String // rewrite style instruction forwarded to the AI
)

/**
 * User-owned reusable text in the Snippet Vault. Aliases and tags are stored as
 * newline-delimited strings so the Room contract stays simple and portable;
 * SnippetListCodec owns normalization at the UI/repository boundary.
 */
@Entity(
    tableName = "saved_snippets",
    indices = [Index("title"), Index("usageCount"), Index("lastUsedAt")]
)
data class SavedSnippet(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val content: String,
    val aliases: String = "",
    val tags: String = "",
    val usageCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val lastUsedAt: Long = 0L
)

/**
 * A privacy-filtered clipboard item retained locally after explicit opt-in.
 * contentHash is an opaque duplicate key; raw text never appears in lookup keys.
 */
@Entity(
    tableName = "clipboard_history",
    indices = [
        Index(value = ["contentHash"], unique = true),
        Index("pinned"),
        Index("lastSeenAt")
    ]
)
data class ClipboardHistoryItem(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val content: String,
    val contentHash: String,
    val pinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long = createdAt,
    val lastUsedAt: Long = 0L
)

/**
 * LAB-015 keystroke prosody: running typing-rhythm stats for one learned word
 * (same key as `user_vocabulary.word`). Timing and counts only: no keystream, no key
 * identities, no deleted letters. Deleting the learned word deletes this row.
 * `pauseBeforeEmaMs` and `lastCorrectionEmaMs` are -1 until a value is known.
 */
@Entity(tableName = "word_prosody", indices = [Index("updatedAt")])
data class WordProsody(
    @PrimaryKey val word: String,
    val sampleCount: Int,
    val ikiMeanMs: Double,
    val ikiM2: Double,
    val ikiMedianEmaMs: Double,
    val pauseBeforeEmaMs: Double,
    val burstShareEma: Double,
    val hesitateShareEma: Double,
    val backspacesPerWordEma: Double,
    val lastCorrectionEmaMs: Double,
    val updatedAt: Long,
) {
    companion object {
        /** Folds one committed word's [f] into [existing] (Welford for the mean, EMA for the rest). */
        fun merge(existing: WordProsody?, word: String, f: ProsodyFeatures, now: Long): WordProsody {
            val first = existing == null
            val count = (existing?.sampleCount ?: 0) + 1
            val (mean, m2) = if (first) f.ikiMeanMs to f.ikiM2.coerceAtLeast(0.0)
            else ProsodyExtractor.welford(existing!!.ikiMeanMs, existing.ikiM2, count.toLong(), f.ikiMeanMs)
            val pause = when {
                f.pauseBeforeMs < 0 -> existing?.pauseBeforeEmaMs ?: -1.0
                existing == null || existing.pauseBeforeEmaMs < 0 -> f.pauseBeforeMs.toDouble()
                else -> ProsodyExtractor.ema(existing.pauseBeforeEmaMs, f.pauseBeforeMs.toDouble(), false)
            }
            val lastCorrection = when {
                f.lastCorrectionMs < 0 -> existing?.lastCorrectionEmaMs ?: -1.0
                existing == null || existing.lastCorrectionEmaMs < 0 -> f.lastCorrectionMs.toDouble()
                else -> ProsodyExtractor.ema(existing.lastCorrectionEmaMs, f.lastCorrectionMs.toDouble(), false)
            }
            return WordProsody(
                word = word,
                sampleCount = count,
                ikiMeanMs = mean,
                ikiM2 = m2,
                ikiMedianEmaMs = ProsodyExtractor.ema(existing?.ikiMedianEmaMs ?: 0.0, f.ikiMedianMs, first),
                pauseBeforeEmaMs = pause,
                burstShareEma = ProsodyExtractor.ema(existing?.burstShareEma ?: 0.0, f.burstShare, first),
                hesitateShareEma = ProsodyExtractor.ema(existing?.hesitateShareEma ?: 0.0, f.hesitateShare, first),
                backspacesPerWordEma = ProsodyExtractor.ema(existing?.backspacesPerWordEma ?: 0.0, f.backspaces.toDouble(), first),
                lastCorrectionEmaMs = lastCorrection,
                updatedAt = now,
            )
        }
    }
}

/**
 * LAB-015: the single-row (`id = 0`) personal typing baseline: Welford stats over per-word
 * mean IKI and pause, EMAs of the shares, and two 16-bin histograms used for playback
 * sampling. The pause Welford count is the sum of [pauseHistogram] (one bin per known pause).
 */
@Entity(tableName = "prosody_profile")
data class ProsodyProfile(
    @PrimaryKey val id: Int = 0,
    val wordCount: Int = 0,
    val ikiHistogram: String = ProsodyExtractor.emptyHistogram(),
    val pauseHistogram: String = ProsodyExtractor.emptyHistogram(),
    val ikiMeanMs: Double = 0.0,
    val ikiM2: Double = 0.0,
    val pauseMeanMs: Double = 0.0,
    val pauseM2: Double = 0.0,
    val burstShare: Double = 0.0,
    val hesitateShare: Double = 0.0,
    val backspacesPerWord: Double = 0.0,
    val updatedAt: Long = 0L,
) {
    /** Number of words whose pause-before was known (sum of the pause histogram). */
    val pauseCount: Long get() = ProsodyExtractor.decodeHistogram(pauseHistogram).sumOf { it.toLong() }

    companion object {
        fun merge(existing: ProsodyProfile?, f: ProsodyFeatures, now: Long): ProsodyProfile {
            val base = existing ?: ProsodyProfile()
            val first = base.wordCount == 0
            val count = base.wordCount + 1
            val (ikiMean, ikiM2) = ProsodyExtractor.welford(base.ikiMeanMs, base.ikiM2, count.toLong(), f.ikiMeanMs)
            val iki = ProsodyExtractor.decodeHistogram(base.ikiHistogram)
            f.ikiBinCounts.forEachIndexed { i, c -> if (i < ProsodyExtractor.BINS && c > 0) ProsodyExtractor.addSaturating(iki, i, c) }
            val pauses = ProsodyExtractor.decodeHistogram(base.pauseHistogram)
            var pauseMean = base.pauseMeanMs
            var pauseM2 = base.pauseM2
            if (f.pauseBeforeMs >= 0) {
                val pauseCount = pauses.sumOf { it.toLong() } + 1
                val (m, v) = ProsodyExtractor.welford(pauseMean, pauseM2, pauseCount, f.pauseBeforeMs.toDouble())
                pauseMean = m; pauseM2 = v
                ProsodyExtractor.addSaturating(pauses, ProsodyExtractor.pauseBin(f.pauseBeforeMs.toDouble()))
            }
            return base.copy(
                id = 0,
                wordCount = count,
                ikiHistogram = ProsodyExtractor.encodeHistogram(iki),
                pauseHistogram = ProsodyExtractor.encodeHistogram(pauses),
                ikiMeanMs = ikiMean,
                ikiM2 = ikiM2,
                pauseMeanMs = pauseMean,
                pauseM2 = pauseM2,
                burstShare = ProsodyExtractor.ema(base.burstShare, f.burstShare, first),
                hesitateShare = ProsodyExtractor.ema(base.hesitateShare, f.hesitateShare, first),
                backspacesPerWord = ProsodyExtractor.ema(base.backspacesPerWord, f.backspaces.toDouble(), first),
                updatedAt = now,
            )
        }

        /**
         * Rebuilds the baseline from the per-word rows that still exist, so a
         * word delete or cap eviction cannot leave dropped samples in the aggregate. Histograms
         * are approximated by placing each word's [WordProsody.sampleCount] into the
         * bin of its stored mean (interval-level bins are not kept on the row).
         * Returns null when nothing remains.
         */
        fun rebuild(rows: List<WordProsody>, now: Long): ProsodyProfile? {
            if (rows.isEmpty()) return null
            var ikiMean = 0.0; var ikiM2 = 0.0; var ikiN = 0L
            var pauseMean = 0.0; var pauseM2 = 0.0; var pauseN = 0L
            val iki = IntArray(ProsodyExtractor.BINS)
            val pauses = IntArray(ProsodyExtractor.BINS)
            var burst = 0.0; var hesitate = 0.0; var backspaces = 0.0
            var samples = 0L
            for (row in rows) {
                val n = row.sampleCount.toLong().coerceAtLeast(0)
                if (n > 0) {
                    val combined = ProsodyExtractor.combineWelford(
                        ikiMean, ikiM2, ikiN, row.ikiMeanMs, row.ikiM2.coerceAtLeast(0.0), n,
                    )
                    ikiMean = combined.first; ikiM2 = combined.second; ikiN = combined.third
                    val add = n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    ProsodyExtractor.addSaturating(iki, ProsodyExtractor.ikiBin(row.ikiMeanMs), add)
                    burst += row.burstShareEma * n
                    hesitate += row.hesitateShareEma * n
                    backspaces += row.backspacesPerWordEma * n
                    samples += n
                }
                if (row.pauseBeforeEmaMs >= 0 && n > 0) {
                    val combined = ProsodyExtractor.combineWelford(
                        pauseMean, pauseM2, pauseN, row.pauseBeforeEmaMs, 0.0, n,
                    )
                    pauseMean = combined.first; pauseM2 = combined.second; pauseN = combined.third
                    val add = n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    ProsodyExtractor.addSaturating(pauses, ProsodyExtractor.pauseBin(row.pauseBeforeEmaMs), add)
                }
            }
            if (samples <= 0) return null
            return ProsodyProfile(
                id = 0,
                wordCount = samples.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                ikiHistogram = ProsodyExtractor.encodeHistogram(iki),
                pauseHistogram = ProsodyExtractor.encodeHistogram(pauses),
                ikiMeanMs = ikiMean,
                ikiM2 = ikiM2,
                pauseMeanMs = pauseMean,
                pauseM2 = pauseM2,
                burstShare = burst / samples,
                hesitateShare = hesitate / samples,
                backspacesPerWord = backspaces / samples,
                updatedAt = now,
            )
        }
    }
}

@Dao
interface ShortcutDao {
    @Query("SELECT * FROM shortcut_templates ORDER BY shortcut ASC")
    fun getAllShortcuts(): Flow<List<ShortcutTemplate>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShortcut(shortcut: ShortcutTemplate)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(shortcuts: List<ShortcutTemplate>)

    @Delete
    suspend fun deleteShortcut(shortcut: ShortcutTemplate)

    @Query("DELETE FROM shortcut_templates WHERE id = :id")
    suspend fun deleteById(id: Int)

    @Query("DELETE FROM shortcut_templates WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Int>)
}

@Dao
interface WritingLogDao {
    @Query("SELECT * FROM writing_logs ORDER BY timestamp DESC")
    fun getAllLogs(): Flow<List<WritingLog>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: WritingLog)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(logs: List<WritingLog>)

    @Query("DELETE FROM writing_logs WHERE timestamp < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)

    @Query("DELETE FROM writing_logs")
    suspend fun clearAll()

    // --- Keyboard learned-data screen (KEYBOARD-047) ---
    @Query("SELECT COUNT(*) FROM writing_logs")
    suspend fun count(): Int

    @Query("SELECT * FROM writing_logs ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<WritingLog>

    /** Bounded window for in-memory IME use (persona + VoiceMatch). Export still uses [getAllLogs]. */
    @Query("SELECT * FROM writing_logs ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun getRecentLogs(limit: Int): Flow<List<WritingLog>>

    @Query("DELETE FROM writing_logs WHERE id = :id")
    suspend fun deleteById(id: Int): Int
}

@Dao
interface WordBigramDao {
    @Query("SELECT * FROM word_bigrams WHERE firstWord = :word ORDER BY count DESC LIMIT :limit")
    suspend fun nextWords(word: String, limit: Int): List<WordBigram>

    @Query("UPDATE word_bigrams SET count = count + 1 WHERE firstWord = :first AND secondWord = :second")
    suspend fun increment(first: String, second: String): Int

    /** LAB-016: adds a queued [delta] to a pair's count; 0 rows means the pair is new. */
    @Query("UPDATE word_bigrams SET count = count + :delta WHERE firstWord = :first AND secondWord = :second")
    suspend fun addCount(first: String, second: String, delta: Int): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bigram: WordBigram)

    /** Atomically bumps a word-pair count, inserting it on first use. */
    @Transaction
    suspend fun upsert(first: String, second: String) {
        if (increment(first, second) == 0) {
            insert(WordBigram(firstWord = first, secondWord = second))
        }
    }

    @Query("DELETE FROM word_bigrams")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM word_bigrams")
    suspend fun count(): Int

    @Query("SELECT * FROM word_bigrams ORDER BY count DESC, firstWord ASC, secondWord ASC LIMIT :limit")
    suspend fun top(limit: Int): List<WordBigram>

    @Query("DELETE FROM word_bigrams WHERE firstWord = :first AND secondWord = :second")
    suspend fun delete(first: String, second: String): Int

    /** Every pair a forgotten word is part of, so it is never predicted again. */
    @Query("DELETE FROM word_bigrams WHERE firstWord = :word OR secondWord = :word")
    suspend fun deleteWithWord(word: String): Int
}

@Dao
interface AppPersonaDao {
    @Query("SELECT * FROM app_personas WHERE packageName = :packageName LIMIT 1")
    suspend fun getForApp(packageName: String): AppPersona?

    @Query("SELECT * FROM app_personas ORDER BY appLabel COLLATE NOCASE ASC, packageName ASC")
    fun getAllFlow(): Flow<List<AppPersona>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(persona: AppPersona)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(personas: List<AppPersona>)

    @Query("DELETE FROM app_personas WHERE packageName = :packageName")
    suspend fun delete(packageName: String)

    @Query("DELETE FROM app_personas WHERE packageName IN (:packageNames)")
    suspend fun deleteAll(packageNames: List<String>)

    @Query("SELECT COUNT(*) FROM app_personas")
    suspend fun count(): Int

    @Query("SELECT * FROM app_personas ORDER BY appLabel COLLATE NOCASE ASC, packageName ASC")
    suspend fun getAllOnce(): List<AppPersona>

    @Query("DELETE FROM app_personas")
    suspend fun clearAll(): Int
}

@Dao
interface CustomCommandDao {
    @Query("SELECT * FROM custom_commands ORDER BY token ASC")
    fun getAll(): Flow<List<CustomCommand>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(command: CustomCommand)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(commands: List<CustomCommand>)

    @Query("DELETE FROM custom_commands WHERE id = :id")
    suspend fun deleteById(id: Int)

    @Query("DELETE FROM custom_commands WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Int>)
}

@Dao
interface SavedSnippetDao {
    @Query("SELECT * FROM saved_snippets ORDER BY title COLLATE NOCASE ASC, id ASC")
    fun getAll(): Flow<List<SavedSnippet>>

    @Query("SELECT * FROM saved_snippets WHERE id = :id LIMIT 1")
    suspend fun getById(id: Int): SavedSnippet?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(snippet: SavedSnippet): Long

    @Query("UPDATE saved_snippets SET usageCount = usageCount + 1, lastUsedAt = :usedAt WHERE id = :id")
    suspend fun recordUse(id: Int, usedAt: Long): Int

    @Query("DELETE FROM saved_snippets WHERE id = :id")
    suspend fun deleteById(id: Int)

    @Query("DELETE FROM saved_snippets")
    suspend fun clearAll()
}

@Dao
interface ClipboardHistoryDao {
    @Query("SELECT * FROM clipboard_history ORDER BY pinned DESC, lastSeenAt DESC, id DESC")
    fun getAll(): Flow<List<ClipboardHistoryItem>>

    @Query("SELECT * FROM clipboard_history ORDER BY pinned DESC, lastSeenAt DESC, id DESC")
    suspend fun getAllNow(): List<ClipboardHistoryItem>

    @Query("SELECT * FROM clipboard_history WHERE id = :id LIMIT 1")
    suspend fun getById(id: Int): ClipboardHistoryItem?

    @Query("SELECT COUNT(*) FROM clipboard_history WHERE pinned = 1")
    suspend fun countPinned(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: ClipboardHistoryItem): Long

    @Query("UPDATE clipboard_history SET content = :content, lastSeenAt = :seenAt WHERE contentHash = :contentHash")
    suspend fun touchDuplicate(contentHash: String, content: String, seenAt: Long): Int

    @Query("UPDATE clipboard_history SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Int, pinned: Boolean): Int

    @Query("UPDATE clipboard_history SET lastUsedAt = :usedAt WHERE id = :id")
    suspend fun recordUse(id: Int, usedAt: Long): Int

    @Query("DELETE FROM clipboard_history WHERE id = :id")
    suspend fun deleteById(id: Int)

    @Query("DELETE FROM clipboard_history WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Int>)

    @Query("DELETE FROM clipboard_history")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM clipboard_history")
    suspend fun count(): Int
}

@Dao
interface LearnedCorrectionDao {
    @Query("SELECT * FROM learned_corrections ORDER BY count DESC")
    fun getAllCorrections(): Flow<List<LearnedCorrection>>

    @Query("SELECT * FROM learned_corrections")
    suspend fun getAllCorrectionsOnce(): List<LearnedCorrection>

    @Query("SELECT * FROM learned_corrections WHERE typo = :typo LIMIT 1")
    suspend fun getCorrectionForTypo(typo: String): LearnedCorrection?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCorrection(correction: LearnedCorrection)

    @Query("SELECT * FROM learned_corrections WHERE typo IN (:typos)")
    suspend fun getCorrectionsForTypos(typos: List<String>): List<LearnedCorrection>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCorrections(corrections: List<LearnedCorrection>)

    @Query("DELETE FROM learned_corrections WHERE id = :id")
    suspend fun deleteById(id: Int)

    @Query("DELETE FROM learned_corrections")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM learned_corrections")
    suspend fun count(): Int
}

/** See [UserVocabularyDao.getWordSetSignature]. */
data class WordSetSignature(val n: Int, val rowSum: Long, val lengthSum: Long, val firstSum: Long, val lastSum: Long)

@Dao
interface UserVocabularyDao {
    @Query("SELECT * FROM user_vocabulary ORDER BY count DESC LIMIT 150")
    fun getTopVocabulary(): Flow<List<UserVocabulary>>

    @Query("SELECT word FROM user_vocabulary WHERE count >= :minimumCount")
    fun getWordsWithMinimumCount(minimumCount: Int): Flow<List<String>>

    @Query("SELECT word FROM user_vocabulary WHERE count >= :minimumCount")
    suspend fun getWordsWithMinimumCountOnce(minimumCount: Int): List<String>

    /**
     * LAB-019: a few sums over the same rows as [getWordsWithMinimumCount], a fraction of a
     * kilobyte instead of every word. Room re-runs any observed query after every write to
     * the table, and a typed word writes to it; the word list only changes when a word enters
     * or leaves the set, so the list is re-read only when this signature changes.
     */
    @Query(
        "SELECT COUNT(*) AS n, COALESCE(SUM(rowid), 0) AS rowSum, COALESCE(SUM(length(word)), 0) AS lengthSum, " +
            "COALESCE(SUM(unicode(word)), 0) AS firstSum, COALESCE(SUM(unicode(substr(word, -1))), 0) AS lastSum " +
            "FROM user_vocabulary WHERE count >= :minimumCount"
    )
    fun getWordSetSignature(minimumCount: Int): Flow<WordSetSignature>

    @Query("SELECT * FROM user_vocabulary WHERE word = :word LIMIT 1")
    suspend fun getWord(word: String): UserVocabulary?

    @Query("SELECT * FROM user_vocabulary WHERE word IN (:words)")
    suspend fun getWords(words: List<String>): List<UserVocabulary>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWord(word: UserVocabulary)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWords(words: List<UserVocabulary>)

    @Query("UPDATE user_vocabulary SET count = count + 1, lastUsed = :now WHERE word = :word")
    suspend fun incrementWordCount(word: String, now: Long): Int

    /** LAB-016: adds a queued [delta] to a word's count; 0 rows means the word is new. */
    @Query("UPDATE user_vocabulary SET count = count + :delta, lastUsed = :now WHERE word = :word")
    suspend fun addWordCount(word: String, delta: Int, now: Long): Int

    /** Atomically bumps a word's usage count, inserting it on first use. */
    @Transaction
    suspend fun upsert(word: String, now: Long) {
        if (incrementWordCount(word, now) == 0) {
            insertWord(UserVocabulary(word = word, count = 1, lastUsed = now))
        }
    }

    @Query("DELETE FROM user_vocabulary")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM user_vocabulary")
    suspend fun count(): Int

    @Query("SELECT * FROM user_vocabulary ORDER BY count DESC, word ASC LIMIT :limit")
    suspend fun top(limit: Int): List<UserVocabulary>

    @Query("DELETE FROM user_vocabulary WHERE word = :word")
    suspend fun deleteWord(word: String): Int

    /** Same rows, order and columns as [getTopVocabulary], read once. */
    @Query("SELECT * FROM user_vocabulary ORDER BY count DESC LIMIT 150")
    suspend fun getTopVocabularyOnce(): List<UserVocabulary>

    /**
     * LAB-020: sums over the rows [getTopVocabulary] returns (the same subquery, so the same
     * rows), a fraction of a kilobyte instead of 150 words. A typed word writes to the table and
     * Room re-runs every observed query, but most words typed are not in the top 150, and those
     * writes leave the list as it was.
     */
    @Query(
        "SELECT COUNT(*) AS n, COALESCE(SUM(rowid), 0) AS rowSum, COALESCE(SUM(count), 0) AS countSum, " +
            "COALESCE(SUM(lastUsed), 0) AS usedSum, COALESCE(SUM(count * rowid), 0) AS countRowSum " +
            "FROM (SELECT rowid AS rowid, count, lastUsed FROM user_vocabulary ORDER BY count DESC LIMIT 150)"
    )
    fun getTopVocabularySignature(): Flow<TopVocabularySignature>
}

/** See [UserVocabularyDao.getTopVocabularySignature]. */
data class TopVocabularySignature(val n: Int, val rowSum: Long, val countSum: Long, val usedSum: Long, val countRowSum: Long)

@Dao
interface WordProsodyDao {
    @Query("SELECT * FROM word_prosody WHERE word = :word LIMIT 1")
    suspend fun get(word: String): WordProsody?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: WordProsody)

    @Query("DELETE FROM word_prosody WHERE word = :word")
    suspend fun delete(word: String): Int

    @Query("DELETE FROM word_prosody")
    suspend fun clearAll()

    @Query("SELECT * FROM word_prosody ORDER BY sampleCount DESC, word ASC LIMIT :limit")
    suspend fun top(limit: Int): List<WordProsody>

    @Query("SELECT * FROM word_prosody")
    suspend fun getAll(): List<WordProsody>

    @Query("SELECT COUNT(*) FROM word_prosody")
    suspend fun count(): Int

    /** Drops the [n] least recently updated rows (keeps the table under its cap). */
    @Query("DELETE FROM word_prosody WHERE word IN (SELECT word FROM word_prosody ORDER BY updatedAt ASC, word ASC LIMIT :n)")
    suspend fun deleteOldest(n: Int): Int
}

@Dao
interface ProsodyProfileDao {
    @Query("SELECT * FROM prosody_profile WHERE id = 0 LIMIT 1")
    suspend fun get(): ProsodyProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ProsodyProfile)

    @Query("DELETE FROM prosody_profile")
    suspend fun clearAll()
}

@Database(
    entities = [
        ShortcutTemplate::class,
        WritingLog::class,
        LearnedCorrection::class,
        UserVocabulary::class,
        WordBigram::class,
        AppPersona::class,
        CustomCommand::class,
        SavedSnippet::class,
        ClipboardHistoryItem::class,
        WordProsody::class,
        ProsodyProfile::class
    ],
    version = 9,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun shortcutDao(): ShortcutDao
    abstract fun writingLogDao(): WritingLogDao
    abstract fun learnedCorrectionDao(): LearnedCorrectionDao
    abstract fun userVocabularyDao(): UserVocabularyDao
    abstract fun wordBigramDao(): WordBigramDao
    abstract fun appPersonaDao(): AppPersonaDao
    abstract fun customCommandDao(): CustomCommandDao
    abstract fun savedSnippetDao(): SavedSnippetDao
    abstract fun clipboardHistoryDao(): ClipboardHistoryDao
    abstract fun wordProsodyDao(): WordProsodyDao
    abstract fun prosodyProfileDao(): ProsodyProfileDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null
        private val instanceGeneration = MutableStateFlow(0)
        internal val instanceChanges: Flow<Int> get() = instanceGeneration

        /** v5 adds indices for the per-keystroke lookups; no data changes. */
        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_writing_logs_timestamp` ON `writing_logs` (`timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_learned_corrections_typo` ON `learned_corrections` (`typo`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_vocabulary_count` ON `user_vocabulary` (`count`)")
            }
        }

        /** v6 stores a human-readable app label alongside each per-app persona. */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `app_personas` ADD COLUMN `appLabel` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v7 adds the user-owned Snippet Vault without copying or deleting legacy stores. */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_snippets` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `aliases` TEXT NOT NULL,
                        `tags` TEXT NOT NULL,
                        `usageCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `lastUsedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_snippets_title` ON `saved_snippets` (`title`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_snippets_usageCount` ON `saved_snippets` (`usageCount`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_snippets_lastUsedAt` ON `saved_snippets` (`lastUsedAt`)")
            }
        }

        /** v8 adds opt-in, privacy-filtered clipboard history. Existing data is untouched. */
        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `clipboard_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `content` TEXT NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `pinned` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL,
                        `lastUsedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_clipboard_history_contentHash` ON `clipboard_history` (`contentHash`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_clipboard_history_pinned` ON `clipboard_history` (`pinned`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_clipboard_history_lastSeenAt` ON `clipboard_history` (`lastSeenAt`)")
            }
        }

        /**
         * v9 (LAB-015) adds keystroke-prosody tables: per-word rhythm stats and a one-row
         * baseline. It only creates tables and an index; no existing row is copied,
         * rewritten or dropped.
         */
        internal val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `word_prosody` (
                        `word` TEXT NOT NULL,
                        `sampleCount` INTEGER NOT NULL,
                        `ikiMeanMs` REAL NOT NULL,
                        `ikiM2` REAL NOT NULL,
                        `ikiMedianEmaMs` REAL NOT NULL,
                        `pauseBeforeEmaMs` REAL NOT NULL,
                        `burstShareEma` REAL NOT NULL,
                        `hesitateShareEma` REAL NOT NULL,
                        `backspacesPerWordEma` REAL NOT NULL,
                        `lastCorrectionEmaMs` REAL NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`word`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_word_prosody_updatedAt` ON `word_prosody` (`updatedAt`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `prosody_profile` (
                        `id` INTEGER NOT NULL,
                        `wordCount` INTEGER NOT NULL,
                        `ikiHistogram` TEXT NOT NULL,
                        `pauseHistogram` TEXT NOT NULL,
                        `ikiMeanMs` REAL NOT NULL,
                        `ikiM2` REAL NOT NULL,
                        `pauseMeanMs` REAL NOT NULL,
                        `pauseM2` REAL NOT NULL,
                        `burstShare` REAL NOT NULL,
                        `hesitateShare` REAL NOT NULL,
                        `backspacesPerWord` REAL NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * KEYBOARD-047: deleted rows (learned words, writing log, clipboard clips) are
         * overwritten with zeros instead of left in free pages. `secure_delete` is per
         * connection; it is set inside a transaction so it lands on the primary (writer)
         * connection, the only one Android uses for writes. See [KeyboardLearnedData] for
         * the WAL checkpoint and the residue that remains.
         */
        val SECURE_DELETE = object : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                enableSecureDelete(db)
            }
        }

        /** Turns `secure_delete` on for the writer connection; true when SQLite reports it on. */
        fun enableSecureDelete(db: SupportSQLiteDatabase): Boolean {
            var on = false
            db.beginTransaction()
            try {
                db.query("PRAGMA secure_delete = ON").use { if (it.moveToFirst()) on = it.getInt(0) == 1 }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            return on
        }

        const val NAME = "agentic_keyboard_database"

        /** Where the last open of the keyboard database landed (encrypted, plaintext fallback, in memory). */
        internal val statusLock = Any()
        @Volatile
        private var lastStatusField: KeyboardDbStatus? = null
        var lastStatus: KeyboardDbStatus?
            get() = lastStatusField
            internal set(value) {
                synchronized(statusLock) { lastStatusField = value }
            }

        internal fun encryptedFactory(
            app: Context,
            engine: KeyboardDbEngine = SqlCipherEngine(),
            wrapper: DbKeyWrapper = KeystoreDbKeyWrapper(),
            now: () -> Long = System::currentTimeMillis,
            health: KeyboardDbHealth = KeyboardDbHealth(KeyboardDbHealth.file(KeyboardDbKey.keyFile(app.noBackupFilesDir).parentFile!!), now),
            statusGeneration: Int? = null,
            statusOrdinal: Int? = null,
        ) = KeyboardDbOpenHelperFactory(
            migrator = { KeyboardDbMigrator(KeyboardDbKey(KeyboardDbKey.keyFile(app.noBackupFilesDir), wrapper), engine, now, health) },
            engine = engine,
            onStatus = { status ->
                // In tests, only the most recent build may write lastStatus, so a late
                // prepare from an earlier open cannot clobber it (same generation, stale instance).
                val stale = testIsolation && statusOrdinal != null && statusOrdinal != openOrdinal.get()
                if (!stale && (statusGeneration == null || statusGeneration == openGeneration.get())) {
                    lastStatus = status
                }
            }
        )

        /**
         * Retry a mid-process open only while the last instance was the in-memory fallback,
         * so a recovered Keystore is picked up without a process restart. The previous
         * instance is never closed: in-flight readers keep that handle, and holders go
         * through [KeyboardRepository]'s provider to see the new one.
         */
        internal fun shouldRecycle(status: KeyboardDbStatus?): Boolean = status?.ephemeral == true

        @Volatile
        internal var lastFallbackRetryElapsed: Long = 0L
        internal const val FALLBACK_RETRY_INTERVAL_MS = 15_000L
        internal var nowElapsed: () -> Long = { SystemClock.elapsedRealtime() }
        internal var isCallingThreadMain: () -> Boolean = {
            val main = Looper.getMainLooper()
            main != null && main.thread == Thread.currentThread()
        }
        internal var fallbackRetryDelay: (Long) -> Unit = { ms -> if (ms > 0) Thread.sleep(ms) }
        @Volatile private var fallbackRetryThread: Thread? = null
        internal var fallbackRetryExecutor: Executor = Executor { r ->
            Thread(r, "kb-db-fallback").apply {
                isDaemon = true
                fallbackRetryThread = this
                start()
            }
        }
        @Volatile private var fallbackRetryScheduled = false
        @Volatile private var fallbackApp: Context? = null
        @Volatile internal var databaseBuildCount: Int = 0
        /** Shared by [getDatabase] and [resetBrokenDatabase]. Main-thread callers use tryLock. */
        internal val databaseLock = ReentrantLock()

        fun getDatabase(context: Context): AppDatabase {
            val app = context.applicationContext
            val onMain = isCallingThreadMain()
            if (onMain) {
                // Never wait for a background retry's Keystore unwrap / integrity check.
                if (!databaseLock.tryLock()) {
                    INSTANCE?.let { return it }
                    databaseLock.lock()
                }
            } else {
                databaseLock.lock()
            }
            try {
                return getDatabaseUnderLock(app)
            } finally {
                if (databaseLock.isHeldByCurrentThread) databaseLock.unlock()
            }
        }

        private fun getDatabaseUnderLock(app: Context): AppDatabase {
            val existing = INSTANCE
            if (existing != null && !shouldRecycle(lastStatus)) return existing
            if (existing != null && shouldRecycle(lastStatus)) {
                val now = nowElapsed()
                val onMain = isCallingThreadMain()
                if (!shouldAttemptFallbackRetry(now, lastFallbackRetryElapsed, onMain)) {
                    scheduleFallbackRetryLocked(app)
                    return existing
                }
                lastFallbackRetryElapsed = now
                val instance = buildDatabase(app)
                // Force prepare so lastStatus is current before we decide.
                runCatching { instance.openHelper.writableDatabase }
                if (lastStatus?.ephemeral == true) {
                    runCatching { instance.close() }
                    scheduleFallbackRetryLocked(app)
                    return existing
                }
                // Key came back: install the recovered instance. Do not close [existing].
                INSTANCE = instance
                instanceGeneration.value = instanceGeneration.value + 1
                return instance
            }
            val instance = buildDatabase(app)
            INSTANCE = instance
            instanceGeneration.value = instanceGeneration.value + 1
            return instance
        }

        private fun scheduleFallbackRetryLocked(app: Context) {
            fallbackApp = app.applicationContext
            if (fallbackRetryScheduled) return
            fallbackRetryScheduled = true
            val generation = openGeneration.get()
            fallbackRetryExecutor.execute {
                try {
                    val last = lastFallbackRetryElapsed
                    val wait = if (last == 0L) FALLBACK_RETRY_INTERVAL_MS
                    else (FALLBACK_RETRY_INTERVAL_MS - (nowElapsed() - last)).coerceAtLeast(0L)
                    if (wait > 0) fallbackRetryDelay(wait)
                    if (generation != openGeneration.get()) return@execute
                    fallbackApp?.let { getDatabase(it) }
                } finally {
                    fallbackRetryScheduled = false
                }
            }
        }

        private fun buildDatabase(app: Context): AppDatabase {
            databaseBuildCount++
            // During unit-test isolation, an uninstrumented open (no test engine) must
            // still succeed for later UI tests in the same JVM, but must not overwrite
            // lastStatus (Robolectric Application cleanup used to flake the db suite).
            val generation = if (testIsolation && engineForTests == null) -1 else openGeneration.get()
            val ordinal = if (testIsolation) openOrdinal.incrementAndGet() else null
            return Room.databaseBuilder(
                app,
                AppDatabase::class.java,
                NAME
            )
            // Learned vocabulary/corrections ARE the product: real migrations
            // from v4 on. Destructive fallback stays only for the pre-v4
            // schemas that shipped before migrations existed.
            .addMigrations(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
            .fallbackToDestructiveMigrationFrom(true, 1, 2, 3)
            .addCallback(SECURE_DELETE)
            // KEYBOARD-048: SQLCipher, with a one-time in-place migration of the old
            // plaintext file. secure_delete and the post-delete WAL checkpoint work as before.
            .openHelperFactory(encryptedFactory(app, engineForTests ?: SqlCipherEngine(), wrapperForTests ?: KeystoreDbKeyWrapper(), statusGeneration = generation, statusOrdinal = ordinal))
            .build()
        }

        @Volatile
        internal var engineForTests: KeyboardDbEngine? = null
        @Volatile
        internal var wrapperForTests: DbKeyWrapper? = null
        @Volatile
        internal var testIsolation: Boolean = false
        private val openGeneration = AtomicInteger(0)
        private val openOrdinal = AtomicInteger(0)

        /**
         * Test-only: drop cached instances and statics, join or disable background retry /
         * integrity work, and install a deterministic clock and no-op executors so one
         * test cannot leak state into the next.
         *
         * Holds [databaseLock] so a concurrent [getDatabase] (Robolectric Application
         * cleanup) cannot install an uninstrumented INSTANCE between the reset and the
         * caller's [engine]/[wrapper] assignment. Pass the test engine here, then open.
         */
        internal fun resetForTests(
            engine: KeyboardDbEngine? = null,
            wrapper: DbKeyWrapper? = null,
        ) {
            databaseLock.lock()
            try {
                testIsolation = true
                engineForTests = engine
                wrapperForTests = wrapper
                openGeneration.incrementAndGet()
                fallbackApp = null
                fallbackRetryDelay = { }
                fallbackRetryExecutor = Executor { }
                fallbackRetryThread?.let { t ->
                    t.interrupt()
                    runCatching { t.join(2_000) }
                }
                fallbackRetryThread = null
                Thread.getAllStackTraces().keys
                    .filter { it.name.startsWith("kb-db-") && it != Thread.currentThread() }
                    .forEach { t ->
                        t.interrupt()
                        runCatching { t.join(2_000) }
                    }
                KeyboardDbMigrator.scheduleFullIntegrity = false
                KeyboardDbMigrator.fullIntegrityScheduledThisProcess = false
                KeyboardDbMigrator.fullIntegrityExecutor = Executor { }
                INSTANCE?.let { runCatching { it.close() } }
                INSTANCE = null
                lastStatus = null
                lastFallbackRetryElapsed = 0L
                fallbackRetryScheduled = false
                databaseBuildCount = 0
                nowElapsed = { 0L }
                isCallingThreadMain = { false }
                fallbackRetryExecutor = Executor { }
                fallbackRetryDelay = { }
                KeyboardDbHealth.resetPersistedForTests()
            } finally {
                if (databaseLock.isHeldByCurrentThread) databaseLock.unlock()
            }
        }

        internal fun clearInstanceForTests() = resetForTests()

        private fun migratorFor(app: Context): KeyboardDbMigrator {
            val keyFile = KeyboardDbKey.keyFile(app.noBackupFilesDir)
            return KeyboardDbMigrator(
                KeyboardDbKey(keyFile, wrapperForTests ?: KeystoreDbKeyWrapper()),
                engineForTests ?: SqlCipherEngine(),
            )
        }

        fun hasKeptOlderCopies(context: Context): Boolean = keptOlderCopyCount(context) > 0

        fun keptOlderCopyCount(context: Context): Int {
            val app = context.applicationContext
            return migratorFor(app).listKeptCopies(app.getDatabasePath(NAME)).size
        }

        /** Securely deletes set-aside copies and leftover plaintext. Never touches the live database. */
        fun deleteKeptOlderCopies(context: Context): Boolean {
            databaseLock.lock()
            try {
                val app = context.applicationContext
                val removed = migratorFor(app).shredKeptAsides(app.getDatabasePath(NAME))
                refreshKeptCopyStatus(app)
                return removed
            } finally {
                if (databaseLock.isHeldByCurrentThread) databaseLock.unlock()
            }
        }

        /** Updates the learned-data banner after a delete; does not reopen the database. */
        fun refreshKeptCopyStatus(context: Context) {
            val app = context.applicationContext
            val main = app.getDatabasePath(NAME)
            val migrator = migratorFor(app)
            val kept = migrator.listKeptCopies(main).size
            val leftover = migrator.leftoverPlaintextExists(main)
            val flagged = KeyboardDbMigrator.corruptionFlagged(main)
            synchronized(statusLock) {
                val current = lastStatus ?: return
                lastStatus = current.copy(
                    keptOlderCount = kept,
                    plaintextLeftover = leftover,
                    corruptionFlagged = flagged,
                )
            }
        }

        /**
         * One-tap recovery after several failed key opens. Re-checks the key first so a
         * stale "unavailable" status cannot move a healthy database aside. The previous
         * Room instance is not closed; holders pick up the new one through the provider.
         */
        fun resetBrokenDatabase(context: Context): KeyboardDbResetResult {
            databaseLock.lock()
            try {
            val app = context.applicationContext
            val engine = engineForTests ?: SqlCipherEngine()
            val wrapper = wrapperForTests ?: KeystoreDbKeyWrapper()
            val keyFile = KeyboardDbKey.keyFile(app.noBackupFilesDir)
            val now = System::currentTimeMillis
            val health = KeyboardDbHealth(KeyboardDbHealth.file(keyFile.parentFile!!), now)
            val key = KeyboardDbKey(keyFile, wrapper)
            val main = app.getDatabasePath(NAME)
            val migrator = KeyboardDbMigrator(key, engine, now, health)
            when (val read = key.read()) {
                is KeyboardDbKey.Read.Ok -> {
                    val probe = if (!main.isFile) OpenProbe.Ok else engine.canOpen(main, read.sqlKey)
                    when (probe) {
                        OpenProbe.Ok -> {
                            health.recordSuccess()
                            lastStatus = copiesStatus("encrypted", health, main, keyFile, migrator)
                            INSTANCE = null
                            instanceGeneration.value = instanceGeneration.value + 1
                            return KeyboardDbResetResult.KeyWorksAgain
                        }
                        // A transient I/O error is not enough to move a probably-fine file (L1).
                        OpenProbe.Transient -> return KeyboardDbResetResult.Failed
                        OpenProbe.Unopenable -> Unit
                    }
                }
                KeyboardDbKey.Read.Lost -> Unit
                KeyboardDbKey.Read.Unavailable -> Unit
            }
            val outcome = migrator.resetBroken(main)
            lastStatus = copiesStatus(
                if (outcome is KeyboardDbMigrator.Outcome.Encrypted) "encrypted" else "memory:key",
                health, main, keyFile, migrator,
            )
            INSTANCE = null
            instanceGeneration.value = instanceGeneration.value + 1
            return if (outcome is KeyboardDbMigrator.Outcome.Encrypted) KeyboardDbResetResult.CreatedNew else KeyboardDbResetResult.Failed
            } finally {
                if (databaseLock.isHeldByCurrentThread) databaseLock.unlock()
            }
        }
    }
}

/** Outcome of a user-confirmed reset offer on the learned-data screen. */
enum class KeyboardDbResetResult { CreatedNew, KeyWorksAgain, Failed }

private fun copiesStatus(
    state: String,
    health: KeyboardDbHealth,
    main: java.io.File,
    keyFile: java.io.File,
    migrator: KeyboardDbMigrator,
) = status(
    state, false, 0, health,
    keptOlderCount = migrator.listKeptCopies(main).size,
    plaintextLeftover = migrator.leftoverPlaintextExists(main),
    corruptionFlagged = KeyboardDbMigrator.corruptionFlagged(main),
)

/**
 * Fallback reopen policy: never retry on the caller's main thread, and at most once per
 * [intervalMs]. Callers cache the existing in-memory instance when this is false.
 */
internal fun shouldAttemptFallbackRetry(
    nowElapsed: Long,
    lastAttemptElapsed: Long,
    onMainThread: Boolean,
    intervalMs: Long = AppDatabase.FALLBACK_RETRY_INTERVAL_MS,
): Boolean {
    if (onMainThread) return false
    if (lastAttemptElapsed != 0L && nowElapsed - lastAttemptElapsed < intervalMs) return false
    return true
}

/**
 * Rebuilds [prosody_profile] from the `word_prosody` rows that still exist, or
 * clears it when none remain. Call inside a transaction after a per-word delete
 * or cap eviction so dropped samples cannot linger in the baseline.
 */
internal suspend fun refreshProsodyBaseline(db: AppDatabase, now: Long = System.currentTimeMillis()) {
    val remaining = db.wordProsodyDao().getAll()
    val rebuilt = ProsodyProfile.rebuild(remaining, now)
    if (rebuilt == null) db.prosodyProfileDao().clearAll()
    else db.prosodyProfileDao().upsert(rebuilt)
}

class KeyboardRepository(private val database: () -> AppDatabase) {
    constructor(db: AppDatabase) : this({ db })

    private val db get() = database()

    private fun <T> switching(flow: (AppDatabase) -> Flow<T>): Flow<T> =
        AppDatabase.instanceChanges.flatMapLatest { flow(db) }

    val allShortcuts: Flow<List<ShortcutTemplate>> get() = switching { it.shortcutDao().getAllShortcuts() }
    val allLogs: Flow<List<WritingLog>> get() = switching { it.writingLogDao().getAllLogs() }
    fun recentLogs(limit: Int): Flow<List<WritingLog>> =
        switching { it.writingLogDao().getRecentLogs(limit) }
    val allCorrections: Flow<List<LearnedCorrection>> get() = switching { it.learnedCorrectionDao().getAllCorrections() }
    val topVocabulary: Flow<List<UserVocabulary>> get() = switching { it.userVocabularyDao().getTopVocabulary() }
    /**
     * Words typed at least [minimumCount] times. LAB-019: the list is re-read only when the set
     * of such words changes (see [UserVocabularyDao.getWordSetSignature]), not on every write
     * to the table; the emitted lists are the same as before.
     *
     * The signature cannot tell apart one word leaving and a different word of the same length,
     * first letter and last letter entering the set at the same row id inside one invalidation
     * window (a delete of the newest row plus an import in one transaction). So the list is also
     * re-read when [safetyRefreshMs] has passed since the last read, which bounds that to
     * [safetyRefreshMs] of typing instead of until the next change.
     */
    fun vocabularyWordsWithMinimumCount(
        minimumCount: Int,
        safetyRefreshMs: Long = WORD_SET_SAFETY_REFRESH_MS
    ): Flow<List<String>> = switching { db ->
        val dao = db.userVocabularyDao()
        flow {
            var last: WordSetSignature? = null
            var readAt = 0L
            dao.getWordSetSignature(minimumCount).collect { signature ->
                val now = System.nanoTime()
                if (last == null || signature != last || (now - readAt) / 1_000_000 >= safetyRefreshMs) {
                    last = signature
                    emit(dao.getWordsWithMinimumCountOnce(minimumCount))
                    readAt = now
                }
            }
        }
    }

    val allCustomCommands: Flow<List<CustomCommand>> get() = switching { it.customCommandDao().getAll() }
    val allSavedSnippets: Flow<List<SavedSnippet>> get() = switching { it.savedSnippetDao().getAll() }
    val allClipboardHistory: Flow<List<ClipboardHistoryItem>> get() = switching { it.clipboardHistoryDao().getAll() }

    /**
     * Emits the same lists as [topVocabulary], but re-reads the 150 rows only when a signature of
     * them changes (see [UserVocabularyDao.getTopVocabularySignature]), not after every write to
     * the table. A write to a word outside the top 150 that stays outside leaves it unchanged.
     *
     * The signature is sums, so two simultaneous changes that cancel in every sum would be missed
     * (for example two top words swapping counts and last-used times between invalidations);
     * the list is therefore also re-read when [safetyRefreshMs] has passed since the last read.
     */
    fun topVocabularyOnChange(safetyRefreshMs: Long = TOP_VOCABULARY_SAFETY_REFRESH_MS): Flow<List<UserVocabulary>> =
        switching { db ->
            val dao = db.userVocabularyDao()
            flow {
                var last: TopVocabularySignature? = null
                var readAt = 0L
                dao.getTopVocabularySignature().collect { signature ->
                    val now = System.nanoTime()
                    if (last == null || signature != last || (now - readAt) / 1_000_000 >= safetyRefreshMs) {
                        last = signature
                        emit(dao.getTopVocabularyOnce())
                        readAt = now
                    }
                }
            }
        }

    suspend fun insertShortcut(shortcut: ShortcutTemplate) {
        db.shortcutDao().insertShortcut(shortcut)
    }

    suspend fun deleteShortcut(shortcut: ShortcutTemplate) {
        db.shortcutDao().deleteShortcut(shortcut)
    }

    suspend fun deleteShortcutById(id: Int) {
        db.shortcutDao().deleteById(id)
    }

    suspend fun insertLog(log: WritingLog) {
        db.writingLogDao().insertLog(log)
    }

    suspend fun deleteLogsOlderThan(cutoff: Long) {
        db.writingLogDao().deleteOlderThan(cutoff)
    }

    suspend fun clearLogs() {
        db.writingLogDao().clearAll()
    }

    // --- Snippet Vault ---

    suspend fun getSavedSnippet(id: Int): SavedSnippet? = db.savedSnippetDao().getById(id)

    suspend fun upsertSavedSnippet(snippet: SavedSnippet): Long = db.savedSnippetDao().upsert(snippet)

    suspend fun recordSavedSnippetUse(id: Int, usedAt: Long = System.currentTimeMillis()): Boolean {
        return db.savedSnippetDao().recordUse(id, usedAt) > 0
    }

    suspend fun deleteSavedSnippetById(id: Int) {
        db.savedSnippetDao().deleteById(id)
    }

    suspend fun clearSavedSnippets() {
        db.savedSnippetDao().clearAll()
    }

    // --- Optional local clipboard history ---

    suspend fun captureClipboard(
        content: String,
        contentHash: String,
        seenAt: Long = System.currentTimeMillis(),
        retentionDays: Int = ClipboardHistoryLimits.DEFAULT_RETENTION_DAYS
    ) {
        val dao = db.clipboardHistoryDao()
        val inserted = dao.insert(
            ClipboardHistoryItem(
                content = content,
                contentHash = contentHash,
                createdAt = seenAt,
                lastSeenAt = seenAt
            )
        )
        if (inserted == -1L) {
            dao.touchDuplicate(contentHash, content, seenAt)
        }
        pruneClipboardHistory(seenAt, retentionDays)
    }

    suspend fun setClipboardPinned(id: Int, pinned: Boolean): Boolean {
        val dao = db.clipboardHistoryDao()
        val existing = dao.getById(id) ?: return false
        if (pinned && !existing.pinned && dao.countPinned() >= ClipboardHistoryLimits.MAX_PINNED_ITEMS) {
            return false
        }
        return dao.setPinned(id, pinned) > 0
    }

    suspend fun recordClipboardUse(id: Int, usedAt: Long = System.currentTimeMillis()): Boolean {
        return db.clipboardHistoryDao().recordUse(id, usedAt) > 0
    }

    suspend fun deleteClipboardItem(id: Int) {
        db.clipboardHistoryDao().deleteById(id)
    }

    suspend fun clearClipboardHistory() {
        db.clipboardHistoryDao().clearAll()
    }

    suspend fun pruneClipboardHistory(
        now: Long = System.currentTimeMillis(),
        retentionDays: Int = ClipboardHistoryLimits.DEFAULT_RETENTION_DAYS
    ) {
        val dao = db.clipboardHistoryDao()
        val records = dao.getAllNow().map { item ->
            ClipboardRetentionRecord(
                id = item.id,
                pinned = item.pinned,
                lastSeenAt = item.lastSeenAt
            )
        }
        val ids = ClipboardHistoryPruner.plan(records, now, retentionDays).idsToDelete
        if (ids.isNotEmpty()) dao.deleteByIds(ids.toList())
    }

    // --- Next-word prediction (bigrams) ---

    /** Atomically bumps a word-pair count, inserting it on first use. */
    suspend fun recordBigram(first: String, second: String) {
        try {
            db.wordBigramDao().upsert(first, second)
        } finally {
            NextWordCache.invalidate()
        }
    }

    /**
     * LAB-023: answered from [NextWordCache] when the same lookup was made since the last
     * write to `word_bigrams`; otherwise the same query and mapping as before.
     */
    suspend fun nextWords(word: String, limit: Int = 3): List<String> {
        val d = db
        val generation = NextWordCache.generation
        NextWordCache.get(d, word, limit, generation)?.let { return it }
        val words = d.wordBigramDao().nextWords(word, limit).map { it.secondWord }
        NextWordCache.put(d, word, limit, generation, words)
        return words
    }

    suspend fun clearBigrams() {
        WordLearningQueue.discard()
        try {
            db.wordBigramDao().clearAll()
        } finally {
            NextWordCache.invalidate()
        }
    }

    // --- User-defined slash commands ---

    suspend fun insertCustomCommand(command: CustomCommand) {
        db.customCommandDao().insert(command)
    }

    suspend fun deleteCustomCommandById(id: Int) {
        db.customCommandDao().deleteById(id)
    }

    // --- Per-app persona memory ---

    val allAppPersonas: Flow<List<AppPersona>> get() = switching { it.appPersonaDao().getAllFlow() }

    suspend fun getAppPersona(packageName: String): String? {
        return db.appPersonaDao().getForApp(packageName)?.persona
    }

    suspend fun setAppPersona(packageName: String, persona: String, appLabel: String = "") {
        db.appPersonaDao().upsert(
            AppPersona(packageName = packageName, persona = persona, appLabel = appLabel)
        )
    }

    suspend fun deleteAppPersona(packageName: String) {
        db.appPersonaDao().delete(packageName)
    }

    // New on-device personalization repository functions
    suspend fun insertCorrection(correction: LearnedCorrection) {
        db.learnedCorrectionDao().insertCorrection(correction)
    }

    suspend fun getCorrectionForTypo(typo: String): LearnedCorrection? {
        return db.learnedCorrectionDao().getCorrectionForTypo(typo)
    }

    suspend fun getAllCorrectionsOnce(): List<LearnedCorrection> =
        db.learnedCorrectionDao().getAllCorrectionsOnce()

    suspend fun getCorrectionsForTypos(typos: List<String>): List<LearnedCorrection> {
        return db.learnedCorrectionDao().getCorrectionsForTypos(typos)
    }

    suspend fun insertCorrections(corrections: List<LearnedCorrection>) {
        db.learnedCorrectionDao().insertCorrections(corrections)
    }

    /**
     * Learns typo → correction pairs: bumps the count of an existing rule or adds a new one.
     * The read and the write share one transaction, so a rule deleted meanwhile can't be
     * written back from a stale read (#231 review 2, note 2).
     */
    suspend fun learnCorrections(pairs: List<Pair<String, String>>) {
        if (pairs.isEmpty()) return
        db.withTransaction {
            val dao = db.learnedCorrectionDao()
            val existing = dao.getCorrectionsForTypos(pairs.map { it.first }).associateBy { it.typo }
            dao.insertCorrections(pairs.map { (typo, correction) ->
                existing[typo]?.copy(correction = correction, count = existing.getValue(typo).count + 1)
                    ?: LearnedCorrection(typo = typo, correction = correction)
            })
        }
    }

    suspend fun deleteCorrectionById(id: Int) {
        db.learnedCorrectionDao().deleteById(id)
    }

    suspend fun clearCorrections() {
        db.learnedCorrectionDao().clearAll()
    }

    suspend fun insertWord(word: UserVocabulary) {
        db.userVocabularyDao().insertWord(word)
    }

    /**
     * LAB-016: queues what one committed word taught the keyboard (the word, unless it is a
     * stop word or too short, and the pair it formed with the word before it). Nothing is
     * written until [flushWordLearning]. Returns how many entries are pending.
     */
    fun queueWordLearning(word: String?, pair: Pair<String, String>?): Int =
        WordLearningQueue.add(word, pair)

    /**
     * LAB-016: writes everything queued by [queueWordLearning] in one transaction. The
     * queue generation is re-checked inside the transaction, so a [WordLearningQueue.discard]
     * (delete, erase-all, passport import) that ran after the batch was taken wins and
     * nothing it erased is written back.
     */
    suspend fun flushWordLearning() {
        val batch = WordLearningQueue.take() ?: return
        val d = db
        // LAB-023: invalidate in finally. If the caller is cancelled after Room commits the
        // transaction but before it resumes, withTransaction throws, and the invalidation
        // must still run so the cache does not keep serving the pre-flush answers.
        try {
            d.withTransaction {
                if (WordLearningQueue.generation != batch.generation) return@withTransaction
                val vocab = d.userVocabularyDao()
                for ((word, delta) in batch.words) {
                    if (vocab.addWordCount(word, delta, batch.queuedAtMs) == 0) {
                        vocab.insertWord(UserVocabulary(word = word, count = delta, lastUsed = batch.queuedAtMs))
                    }
                }
                val bigrams = d.wordBigramDao()
                for ((pair, delta) in batch.pairs) {
                    if (bigrams.addCount(pair.first, pair.second, delta) == 0) {
                        bigrams.insert(WordBigram(firstWord = pair.first, secondWord = pair.second, count = delta))
                    }
                }
            }
        } finally {
            // LAB-023: pairs may have changed; runs after the transaction committed (or failed).
            if (batch.pairs.isNotEmpty()) NextWordCache.invalidate()
        }
    }

    /** Atomically bumps a word's usage count, inserting it on first use. */
    suspend fun recordWordUsage(word: String) {
        db.userVocabularyDao().upsert(word, System.currentTimeMillis())
    }

    /** Atomically bumps usage counts for multiple words in a single transaction. */
    suspend fun recordWordsUsage(words: Collection<String>) {
        if (words.isEmpty()) return
        val now = System.currentTimeMillis()
        // Capture once: the db getter can return a different instance mid-call
        // if #234 recovery or reset swaps AppDatabase.INSTANCE.
        val d = db
        d.withTransaction {
            val dao = d.userVocabularyDao()
            for (word in words) {
                dao.upsert(word, now)
            }
        }
    }

    // --- LAB-015 keystroke prosody (timing only; see WordProsody) ---

    /**
     * Folds one typed word's rhythm into its `word_prosody` row and the baseline, in one
     * transaction. Callers gate on the learning toggle and sensitive fields first.
     * [captureAllowed] and [expectedWipeGeneration] are re-checked inside the
     * transaction so a wipe that won the mutex cannot be undone by a stale write.
     */
    suspend fun recordWordProsody(
        word: String,
        features: ProsodyFeatures,
        now: Long = System.currentTimeMillis(),
        captureAllowed: () -> Boolean = { true },
        expectedWipeGeneration: Int = prosodyWipeGeneration,
    ) {
        val d = db
        prosodyMutex.withLock {
            d.withTransaction {
                if (!captureAllowed() || expectedWipeGeneration != wipeGeneration.get()) return@withTransaction
                val words = d.wordProsodyDao()
                words.upsert(WordProsody.merge(words.get(word), word, features, now))
                val over = words.count() - WORD_PROSODY_CAP
                val evicted = if (over > 0) words.deleteOldest(over) else 0
                if (evicted > 0) {
                    refreshProsodyBaseline(d, now)
                } else {
                    d.prosodyProfileDao().upsert(ProsodyProfile.merge(d.prosodyProfileDao().get(), features, now))
                }
            }
        }
    }

    suspend fun getProsodyProfile(): ProsodyProfile? = db.prosodyProfileDao().get()

    suspend fun getWordProsody(word: String): WordProsody? = db.wordProsodyDao().get(word)

    /** Forgets all typing rhythm: every per-word row and the baseline, with secure_delete. */
    suspend fun clearProsody() {
        val d = db
        // Mutex first, then the transaction. Never take the mutex while a
        // transaction is already open (that inverts this order and deadlocks
        // against [recordWordProsody]).
        prosodyMutex.withLock {
            d.withTransaction {
                clearProsodyInTransaction()
            }
            runCatching {
                d.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            }
        }
    }

    /**
     * Mutex-free wipe for a caller already inside a Room transaction (passport
     * import, learned-data [secureTx]). Bumps the wipe generation first so an
     * in-flight [recordWordProsody] fails its in-transaction check and writes
     * nothing, without taking [prosodyMutex] (which would deadlock: mutex then
     * transaction vs transaction then mutex).
     */
    suspend fun clearProsodyInTransaction() {
        Companion.clearProsodyInTransaction(db)
    }

    suspend fun deleteProsodyForWord(word: String) {
        val d = db
        d.withTransaction {
            d.wordProsodyDao().delete(word)
            refreshProsodyBaseline(d)
        }
    }

    suspend fun getWord(word: String): UserVocabulary? {
        return db.userVocabularyDao().getWord(word)
    }

    /**
     * Forgets every learned word. Rhythm lives only as long as the word, so this
     * also wipes `word_prosody` and `prosody_profile` in the same transaction.
     * Mutex-free: may already be running inside the passport import transaction.
     */
    suspend fun clearVocabulary() {
        WordLearningQueue.discard() // LAB-016: nothing queued may be written back after the erase
        val d = db
        d.withTransaction {
            d.userVocabularyDao().clearAll()
            clearProsodyInTransaction()
        }
    }

    // --- Batch writes for imports ---
    //
    // Passport and personal-model imports used to issue one DAO call per record
    // (and the personal-model import ran outside any transaction, so one commit
    // per record). These helpers move a whole category in a few statements.
    // Lists that become SQL bind arguments are chunked: the SQLite shipped on
    // API 26-29 caps a statement at 999 host parameters.

    suspend fun insertWords(words: List<UserVocabulary>) {
        if (words.isNotEmpty()) db.userVocabularyDao().insertWords(words)
    }

    suspend fun insertShortcuts(shortcuts: List<ShortcutTemplate>) {
        if (shortcuts.isNotEmpty()) db.shortcutDao().insertAll(shortcuts)
    }

    suspend fun deleteShortcutsByIds(ids: List<Int>) {
        ids.chunked(MAX_BIND_ARGS).forEach { db.shortcutDao().deleteByIds(it) }
    }

    suspend fun insertCustomCommands(commands: List<CustomCommand>) {
        if (commands.isNotEmpty()) db.customCommandDao().insertAll(commands)
    }

    suspend fun deleteCustomCommandsByIds(ids: List<Int>) {
        ids.chunked(MAX_BIND_ARGS).forEach { db.customCommandDao().deleteByIds(it) }
    }

    suspend fun upsertAppPersonas(personas: List<AppPersona>) {
        if (personas.isNotEmpty()) db.appPersonaDao().upsertAll(personas)
    }

    suspend fun deleteAppPersonas(packageNames: List<String>) {
        packageNames.chunked(MAX_BIND_ARGS).forEach { db.appPersonaDao().deleteAll(it) }
    }

    suspend fun insertLogs(logs: List<WritingLog>) {
        if (logs.isNotEmpty()) db.writingLogDao().insertAll(logs)
    }

    /**
     * Merges a personal-model export into the local model in one transaction:
     * the import lands whole or not at all.
     *
     * The result matches the former record-at-a-time loop: vocabulary counts
     * add up and keep the newest lastUsed; a correction adds its count to the
     * stored row for its typo and takes the incoming correction text (the last
     * one wins when a typo repeats); logs are appended. [corrections] must
     * already carry normalized (lowercase, trimmed) typos.
     */
    suspend fun importPersonalModel(
        vocabulary: List<UserVocabulary>,
        corrections: List<LearnedCorrection>,
        logs: List<WritingLog>
    ) {
        db.withTransaction {
            mergeVocabulary(vocabulary)
            mergeCorrections(corrections)
            insertLogs(logs)
        }
    }

    private suspend fun mergeVocabulary(incoming: List<UserVocabulary>) {
        // Fold repeats first so a word listed twice adds both counts, as it did
        // when each row read back the one written before it.
        val folded = LinkedHashMap<String, UserVocabulary>()
        incoming.forEach { item ->
            folded.merge(item.word, item) { a, b ->
                a.copy(count = a.count + b.count, lastUsed = maxOf(a.lastUsed, b.lastUsed))
            }
        }
        val dao = db.userVocabularyDao()
        folded.values.chunked(MAX_BIND_ARGS).forEach { chunk ->
            val existing = dao.getWords(chunk.map { it.word }).associateBy { it.word }
            dao.insertWords(chunk.map { item ->
                val stored = existing[item.word]
                UserVocabulary(
                    word = item.word,
                    count = (stored?.count ?: 0) + item.count,
                    lastUsed = maxOf(stored?.lastUsed ?: 0L, item.lastUsed, 1L)
                )
            })
        }
    }

    private suspend fun mergeCorrections(incoming: List<LearnedCorrection>) {
        val folded = LinkedHashMap<String, LearnedCorrection>()
        incoming.forEach { item ->
            folded.merge(item.typo, item) { a, b -> b.copy(count = a.count + b.count) }
        }
        val dao = db.learnedCorrectionDao()
        folded.values.chunked(MAX_BIND_ARGS).forEach { chunk ->
            // getCorrectionForTypo (LIMIT 1) returned the oldest row if a typo
            // was ever stored twice; keep updating that one.
            val existing = dao.getCorrectionsForTypos(chunk.map { it.typo })
                .groupBy { it.typo }
                .mapValues { (_, rows) -> rows.minBy { it.id } }
            dao.insertCorrections(chunk.map { item ->
                existing[item.typo]
                    ?.let { it.copy(correction = item.correction, count = it.count + item.count) }
                    ?: item
            })
        }
    }

    companion object {
        /** LAB-020: longest the top-vocabulary list may go without being re-read while the user types. */
        const val TOP_VOCABULARY_SAFETY_REFRESH_MS = 30_000L

        /** Headroom under SQLITE_MAX_VARIABLE_NUMBER (999 before SQLite 3.32 / API 30). */
        private const val MAX_BIND_ARGS = 900

        /** LAB-015: at most this many words keep a rhythm row; the oldest are dropped. */
        const val WORD_PROSODY_CAP = 2_000

        /** LAB-019: longest the auto-fix word list may go without being re-read while the user types. */
        const val WORD_SET_SAFETY_REFRESH_MS = 30_000L

        /** Shared by every repository in this process so a wipe cannot lose a race to a stale write. */
        private val prosodyMutex = Mutex()
        private val wipeGeneration = AtomicInteger(0)

        /**
         * Mutex-free wipe. The caller must already be inside a Room transaction
         * and must not hold or take [prosodyMutex].
         */
        internal suspend fun clearProsodyInTransaction(db: AppDatabase) {
            wipeGeneration.incrementAndGet()
            db.openHelper.writableDatabase.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }
            db.wordProsodyDao().clearAll()
            db.prosodyProfileDao().clearAll()
        }
    }

    /** Bumped at the start of each [clearProsody]; in-flight writes with an older value are dropped. */
    val prosodyWipeGeneration: Int get() = wipeGeneration.get()
}
