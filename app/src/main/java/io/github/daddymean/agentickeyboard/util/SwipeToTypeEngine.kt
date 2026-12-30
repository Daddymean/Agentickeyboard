package io.github.daddymean.agentickeyboard.util

import kotlin.math.abs
import kotlin.math.sqrt

data class SwipePoint(val x: Float, val y: Float)

object SwipeToTypeEngine {

    val keyCenters = mapOf(
        'q' to SwipePoint(0.5f, 0.5f), 'w' to SwipePoint(1.5f, 0.5f), 'e' to SwipePoint(2.5f, 0.5f), 'r' to SwipePoint(3.5f, 0.5f), 't' to SwipePoint(4.5f, 0.5f),
        'y' to SwipePoint(5.5f, 0.5f), 'u' to SwipePoint(6.5f, 0.5f), 'i' to SwipePoint(7.5f, 0.5f), 'o' to SwipePoint(8.5f, 0.5f), 'p' to SwipePoint(9.5f, 0.5f),
        
        'a' to SwipePoint(1.0f, 1.5f), 's' to SwipePoint(2.0f, 1.5f), 'd' to SwipePoint(3.0f, 1.5f), 'f' to SwipePoint(4.0f, 1.5f), 'g' to SwipePoint(5.0f, 1.5f),
        'h' to SwipePoint(6.0f, 1.5f), 'j' to SwipePoint(7.0f, 1.5f), 'k' to SwipePoint(8.0f, 1.5f), 'l' to SwipePoint(9.0f, 1.5f),
        
        'z' to SwipePoint(1.8f, 2.5f), 'x' to SwipePoint(2.8f, 2.5f), 'c' to SwipePoint(3.8f, 2.5f), 'v' to SwipePoint(4.8f, 2.5f), 'b' to SwipePoint(5.8f, 2.5f),
        'n' to SwipePoint(6.8f, 2.5f), 'm' to SwipePoint(7.8f, 2.5f)
    )

    // Key centres again, indexed by letter, for the decoder's inner loops (it
    // rescans the dictionary several times a second while a swipe is in flight).
    private val keyX = FloatArray(26) { keyCenters.getValue('a' + it).x }
    private val keyY = FloatArray(26) { keyCenters.getValue('a' + it).y }

    /** A frequency-ranked dictionary (most frequent first) and each word's rank. */
    private class Loaded(val words: List<String>) {
        // LAB-017: rank lookups binary-search a sorted copy of the references instead of
        // holding a HashMap<String, Int> (an entry and a boxed Int per word).
        private val index = SortedWordIndex(words)

        /** The word's position in the frequency list, or null when it is not in it. */
        fun rankOf(word: String): Int? = index.indexOf(word).takeIf { it >= 0 }
    }

    /** Position of a word in a list, found by binary search over a sorted array of positions. */
    private class SortedWordIndex(private val words: List<String>) {
        private val sortedIndex: IntArray = words.indices.sortedBy { words[it] }.toIntArray()

        /** The first position holding [word], or -1. */
        fun indexOf(word: String): Int {
            var lo = 0
            var hi = sortedIndex.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val at = sortedIndex[mid]
                val c = words[at].compareTo(word)
                if (c < 0) lo = mid + 1 else if (c > 0) hi = mid - 1 else return at
            }
            return -1
        }
    }

    // Loaded from res/raw/wordlist.txt at app start. The small built-in list
    // below remains as a fallback (and keeps unit tests hermetic when no
    // dictionary has been loaded). Words and ranks are published together so the
    // decoder never pairs a new word list with the old ranks.
    @Volatile
    private var loaded = Loaded(emptyList())

    /**
     * Installs a frequency-ranked dictionary (most frequent first). Passing an
     * empty list reverts to the built-in fallback dictionary.
     */
    fun loadDictionary(words: List<String>) {
        val cleaned = words.asSequence()
            .map { it.trim().lowercase() }
            .filter { it.length in 2..12 && it.all { c -> c in 'a'..'z' } }
            .distinct()
            .take(10_000)
            .toList()
        loaded = Loaded(cleaned)
    }

    private val defaultDictionary = listOf(
        "the", "be", "to", "of", "and", "a", "in", "that", "have", "it",
        "for", "not", "on", "with", "he", "as", "you", "do", "at", "this",
        "but", "his", "by", "from", "they", "we", "say", "her", "she", "or",
        "an", "will", "my", "one", "all", "would", "there", "their", "what", "so",
        "up", "out", "if", "about", "who", "get", "which", "go", "me", "when",
        "make", "can", "like", "time", "no", "just", "him", "know", "take", "people",
        "into", "year", "your", "good", "some", "could", "them", "see", "other", "than",
        "then", "now", "look", "only", "come", "its", "over", "think", "also", "back",
        "after", "use", "two", "how", "our", "work", "first", "well", "way", "even",
        "new", "want", "because", "any", "these", "give", "day", "most", "us", "hello",
        "keyboard", "swipe", "gesture", "type", "kotlin", "agent", "private", "secure",
        "awesome", "simple", "computer", "phone", "chat", "love", "great", "world",
        "happy", "today", "write", "right", "words", "history", "style", "amazing",
        "genius", "privacy"
    )

    private fun distance(p1: SwipePoint, p2: SwipePoint): Float {
        val dx = p1.x - p2.x
        val dy = p1.y - p2.y
        return sqrt(dx * dx + dy * dy)
    }

    // LAB-018: letters in the order keyCenters iterates them (so ties resolve the same way),
    // for loops that must not allocate an iterator and an entry per point.
    private val keyOrder = IntArray(26).also { out ->
        var n = 0
        for (c in keyCenters.keys) out[n++] = c - 'a'
    }

    /** Index (0 = 'a') of the key centre closest to ([x], [y]); the first in [keyOrder] wins a tie. */
    private fun closestKeyIndex(x: Float, y: Float): Int {
        var minDistance = Float.MAX_VALUE
        var closest = 0
        for (k in keyOrder) {
            val dx = x - keyX[k]
            val dy = y - keyY[k]
            val dist = sqrt(dx * dx + dy * dy)
            if (dist < minDistance) {
                minDistance = dist
                closest = k
            }
        }
        return closest
    }

    fun getClosestChar(pt: SwipePoint): Char = 'a' + closestKeyIndex(pt.x, pt.y)

    fun interpolatePath(path: List<SwipePoint>): List<SwipePoint> {
        if (path.size < 2) return path
        val result = mutableListOf<SwipePoint>()
        for (i in 0 until path.size - 1) {
            val p1 = path[i]
            val p2 = path[i + 1]
            val dist = distance(p1, p2)
            val steps = (dist * 12).toInt().coerceAtLeast(1)
            for (step in 0 until steps) {
                val t = step.toFloat() / steps
                result.add(SwipePoint(p1.x + (p2.x - p1.x) * t, p1.y + (p2.y - p1.y) * t))
            }
        }
        result.add(path.last())
        return result
    }

    /**
     * What depends only on the base dictionary, worked out once per [Loaded]: the key
     * centres of each word's first and last letters and its frequency penalty. Words
     * that cannot be swiped (shorter than two letters, or not starting and ending on a
     * letter key) are left out. LAB-018: this used to be rebuilt, with the user's words
     * merged in, every time the vocabulary list changed (any committed word can reorder it).
     */
    private class BaseTables(val base: Loaded) {
        val words: Array<String>
        val firstX: FloatArray
        val firstY: FloatArray
        val lastX: FloatArray
        val lastY: FloatArray
        val rankPenalty: FloatArray
        /** Sorted copy of [words] for "is this user word also a base word, and where". */
        private val index: SortedWordIndex

        init {
            val all = base.words.ifEmpty { defaultDictionary }.distinct().filter(::swipeable)
            words = all.toTypedArray()
            firstX = FloatArray(words.size) { keyX[words[it].first() - 'a'] }
            firstY = FloatArray(words.size) { keyY[words[it].first() - 'a'] }
            lastX = FloatArray(words.size) { keyX[words[it].last() - 'a'] }
            lastY = FloatArray(words.size) { keyY[words[it].last() - 'a'] }
            // Nudge similar-scoring candidates toward more frequent words. The penalty spans
            // ~0.8 units across the full 10k dictionary.
            rankPenalty = FloatArray(words.size) { ((base.rankOf(words[it]) ?: 0) / 10_000f) * 0.8f }
            index = SortedWordIndex(all)
        }

        fun indexOf(word: String): Int = index.indexOf(word)
    }

    /**
     * The user's own words, scanned before the base dictionary. Small (the keyboard
     * passes its top 150), so it is cheap to rebuild whenever the list changes. Any
     * base word the user also has is skipped in the base pass ([skipBase]), so each word
     * is scored once, at the user's position, as when the two lists were merged.
     */
    private class Candidates(
        val userVocabulary: List<String>,
        val tables: BaseTables,
        val userWords: Array<String>,
        val firstX: FloatArray,
        val firstY: FloatArray,
        val lastX: FloatArray,
        val lastY: FloatArray,
        val rankPenalty: FloatArray,
        val skipBase: BooleanArray?
    )

    private fun swipeable(w: String) = w.length >= 2 && w.first() in 'a'..'z' && w.last() in 'a'..'z'

    private val EMPTY_KEYS = LongArray(0)

    @Volatile
    private var cachedTables: BaseTables? = null

    @Volatile
    private var cachedCandidates: Candidates? = null

    private fun candidatesFor(userVocabulary: List<String>): Candidates {
        val base = loaded
        cachedCandidates?.let { if (it.tables.base === base && it.userVocabulary == userVocabulary) return it }
        val tables = cachedTables?.takeIf { it.base === base } ?: BaseTables(base).also { cachedTables = it }
        val user = userVocabulary.map { it.lowercase() }.distinct().filter(::swipeable).toTypedArray()
        var skip: BooleanArray? = null
        for (w in user) {
            val at = tables.indexOf(w)
            if (at >= 0) {
                if (skip == null) skip = BooleanArray(tables.words.size)
                skip[at] = true
            }
        }
        val built = Candidates(
            userVocabulary = userVocabulary,
            tables = tables,
            userWords = user,
            firstX = FloatArray(user.size) { keyX[user[it].first() - 'a'] },
            firstY = FloatArray(user.size) { keyY[user[it].first() - 'a'] },
            lastX = FloatArray(user.size) { keyX[user[it].last() - 'a'] },
            lastY = FloatArray(user.size) { keyY[user[it].last() - 'a'] },
            // The user's words are as frequent as their place in the base list says; unknown ones count as top.
            rankPenalty = FloatArray(user.size) { ((base.rankOf(user[it]) ?: 0) / 10_000f) * 0.8f },
            skipBase = skip
        )
        cachedCandidates = built
        return built
    }

    /**
     * The decode every swipe API shares: [keys] holds one sortable key per candidate that
     * passed the start/end gate (score bits above, position in the scan below), already
     * sorted; [count] says how many are valid. Equal scores keep scan order, as the old
     * stable sort did. Scores are never negative, so their float bits sort like the floats.
     * With [collect] off only [best] (the smallest key, or [NONE] when no word passed) is kept.
     */
    private class Decoded(val dictionary: Candidates, val keys: LongArray, val count: Int, val best: Long) {
        fun wordAt(position: Int): String {
            val users = dictionary.userWords.size
            return if (position < users) dictionary.userWords[position] else dictionary.tables.words[position - users]
        }
    }

    private fun decode(rawPath: List<SwipePoint>, userVocabulary: List<String>, collect: Boolean): Decoded? {
        if (rawPath.isEmpty()) return null

        // The path as flat arrays: interpolated exactly as [interpolatePath] does, without
        // an object per point (a decode used to allocate one SwipePoint for every few
        // hundredths of a key width of finger travel).
        var points = 1
        if (rawPath.size >= 2) {
            points = 1
            for (i in 0 until rawPath.size - 1) points += stepsBetween(rawPath[i], rawPath[i + 1])
        }
        val pathX = FloatArray(points)
        val pathY = FloatArray(points)
        if (rawPath.size >= 2) {
            var n = 0
            for (i in 0 until rawPath.size - 1) {
                val p1 = rawPath[i]
                val p2 = rawPath[i + 1]
                val steps = stepsBetween(p1, p2)
                for (step in 0 until steps) {
                    val t = step.toFloat() / steps
                    pathX[n] = p1.x + (p2.x - p1.x) * t
                    pathY[n] = p1.y + (p2.y - p1.y) * t
                    n++
                }
            }
            pathX[n] = rawPath.last().x
            pathY[n] = rawPath.last().y
        } else {
            pathX[0] = rawPath[0].x
            pathY[0] = rawPath[0].y
        }
        val startX = pathX[0]
        val startY = pathY[0]
        val endX = pathX[points - 1]
        val endY = pathY[points - 1]

        val dictionary = candidatesFor(userVocabulary)

        // The set of keys the gesture passed over depends only on the path, so it is worked
        // out once here rather than per candidate.
        var visited = 0
        for (i in 0 until points) visited = visited or (1 shl closestKeyIndex(pathX[i], pathY[i]))
        val visitedKeyCount = Integer.bitCount(visited)

        val users = dictionary.userWords.size
        val tables = dictionary.tables
        var keys = if (collect) LongArray(256) else EMPTY_KEYS
        var count = 0
        var best = Long.MAX_VALUE

        fun consider(position: Int, word: String, fx: Float, fy: Float, lx: Float, ly: Float, penalty: Float) {
            val startDist = distance(startX, startY, fx, fy)
            val endDist = distance(endX, endY, lx, ly)
            // Max distance threshold to start/end points: 2.2 units (roughly 2 key keys away)
            if (startDist > 2.2f || endDist > 2.2f) return
            val score = scoreWord(word, pathX, pathY, visitedKeyCount) + penalty
            val key = (java.lang.Float.floatToRawIntBits(score).toLong() shl 32) or position.toLong()
            if (key < best) best = key
            if (collect) {
                if (count == keys.size) keys = keys.copyOf(count * 2)
                keys[count] = key
            }
            count++
        }

        for (i in 0 until users) {
            consider(i, dictionary.userWords[i], dictionary.firstX[i], dictionary.firstY[i], dictionary.lastX[i], dictionary.lastY[i], dictionary.rankPenalty[i])
        }
        val skip = dictionary.skipBase
        for (i in tables.words.indices) {
            if (skip != null && skip[i]) continue
            consider(users + i, tables.words[i], tables.firstX[i], tables.firstY[i], tables.lastX[i], tables.lastY[i], tables.rankPenalty[i])
        }
        if (collect) java.util.Arrays.sort(keys, 0, count)
        return Decoded(dictionary, keys, count, best)
    }

    private fun stepsBetween(p1: SwipePoint, p2: SwipePoint): Int = (distance(p1, p2) * 12).toInt().coerceAtLeast(1)

    fun getSwipeWordMatches(rawPath: List<SwipePoint>, userVocabulary: List<String> = emptyList()): List<String> {
        val decoded = decode(rawPath, userVocabulary, collect = true) ?: return emptyList()
        val out = ArrayList<String>(decoded.count)
        for (i in 0 until decoded.count) out.add(decoded.wordAt((decoded.keys[i] and 0xffffffffL).toInt()))
        return out
    }

    /**
     * The first word [getSwipeWordMatches] would return, without sorting or listing the
     * rest. The live preview only ever shows this one.
     */
    fun getBestSwipeWord(rawPath: List<SwipePoint>, userVocabulary: List<String> = emptyList()): String? {
        val decoded = decode(rawPath, userVocabulary, collect = false) ?: return null
        if (decoded.count == 0) return null
        return decoded.wordAt((decoded.best and 0xffffffffL).toInt())
    }

    /**
     * Context- and inflection-aware glide matches: runs the fast geometric decoder
     * first, then blends gesture turning-point corners and offline bigram priors
     * via [predictor]. Returns `emptyList()` in sensitive or terminal editors.
     */
    fun getContextualSwipeMatches(
        rawPath: List<SwipePoint>,
        userVocabulary: List<String> = emptyList(),
        previousWord: String? = null,
        predictor: OfflineNextWordPredictor = OfflineNextWordPredictor.shared,
        gate: OfflineNextWordPredictor.EditorGate = OfflineNextWordPredictor.DEFAULT_PROSE_GATE
    ): List<String> {
        if (gate.isSensitive()) return emptyList()
        val base = getSwipeWordMatches(rawPath, userVocabulary)
        if (base.isEmpty()) return emptyList()
        return predictor.rescoreGlideCandidates(
            rawPath = rawPath,
            baseCandidates = base,
            previousWord = previousWord,
            gate = gate
        )
    }

    /** Best word from [getContextualSwipeMatches], or `null` when blocked or unmatched. */
    fun getBestContextualSwipeWord(
        rawPath: List<SwipePoint>,
        userVocabulary: List<String> = emptyList(),
        previousWord: String? = null,
        predictor: OfflineNextWordPredictor = OfflineNextWordPredictor.shared,
        gate: OfflineNextWordPredictor.EditorGate = OfflineNextWordPredictor.DEFAULT_PROSE_GATE
    ): String? = getContextualSwipeMatches(rawPath, userVocabulary, previousWord, predictor, gate).firstOrNull()

    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x1 - x2
        val dy = y1 - y2
        return sqrt(dx * dx + dy * dy)
    }

    private fun scoreWord(word: String, pathX: FloatArray, pathY: FloatArray, visitedKeyCount: Int): Float {
        var score = 0f
        var pathIdx = 0

        for (char in word) {
            if (char !in 'a'..'z') continue
            val targetX = keyX[char - 'a']
            val targetY = keyY[char - 'a']
            var minDistance = Float.MAX_VALUE
            var minSquared = Float.MAX_VALUE
            var bestIdx = pathIdx

            // Most of the decoder's time goes here. Square roots keep their
            // order, so a point that is not closer in squared distance cannot be
            // closer; the root is taken only for the few that might be.
            for (i in pathIdx until pathX.size) {
                val dx = pathX[i] - targetX
                val dy = pathY[i] - targetY
                val squared = dx * dx + dy * dy
                if (squared < minSquared) {
                    val dist = sqrt(squared)
                    if (dist < minDistance) {
                        minDistance = dist
                        minSquared = squared
                        bestIdx = i
                    }
                }
            }

            if (minDistance == Float.MAX_VALUE) {
                score += 5.0f
            } else {
                score += minDistance
                pathIdx = bestIdx
            }
        }

        val lengthDiff = abs(visitedKeyCount - word.length)
        score += lengthDiff * 0.25f

        return score
    }
}
