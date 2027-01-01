package io.github.daddymean.agentickeyboard.util

import kotlin.math.acos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Offline next-word prediction (sentence openers + static and bounded personal
 * bigrams) and contextual glide-typing rescoring (turning-point inflection
 * geometry + bigram language-model blend).
 *
 * Clean-room Kotlin/JVM adaptation of architectural ideas from
 * `wasi-master/wmkeyboard` (MIT, pinned at `27134bd877074e843522bd6e678c75bf05fda596`;
 * see `NOTICE`): sentence-opener tables, lightweight bigram next-word ranking,
 * and blending a local bigram prior + gesture inflection corners into a fast
 * shortlist glide rescorer. Strictly excludes any `futo-swipe` weights or code.
 *
 * Privacy contract:
 * - Every prediction, glide-context rescore, and bigram observation re-checks
 *   [EditorPrivacy.isSensitiveEditor]. Sensitive, password, OTP/card, incognito
 *   (`IME_FLAG_NO_PERSONALIZED_LEARNING` or `privateImeOptions` ending in
 *   `noPersonalizedLearning`), and terminal (`TYPE_NULL` / known terminal app)
 *   editors never learn and never emit predictions.
 * - [observePair] additionally honours `learningPaused` and accepts only pure
 *   alphabetic words (or standard contractions like `don't`) of length 1..20 —
 *   never digits, mixed tokens, identifiers, URLs, or secrets.
 * - Pure JVM: no Android Context, network, disk, or raw `android.util.Log`.
 */
class OfflineNextWordPredictor(
    private val maxLearnedContexts: Int = DEFAULT_MAX_CONTEXTS,
    private val maxFollowersPerContext: Int = DEFAULT_MAX_FOLLOWERS
) {
    /**
     * Editor metadata snapshot evaluated by [EditorPrivacy.isSensitiveEditor] on
     * every call so callers cannot forget a privacy signal.
     */
    data class EditorGate(
        val inputType: Int = 0x00000001, // InputType.TYPE_CLASS_TEXT
        val imeOptions: Int = 0,
        val hints: List<String?> = emptyList(),
        val privateImeOptions: String? = null,
        val packageName: String? = null,
        val learningPaused: Boolean = false,
        /**
         * Extra block decided by the caller, e.g. the twin privacy block for banking or
         * secure apps, which is not visible in the editor metadata itself.
         */
        val privacyBlocked: Boolean = false
    ) {
        fun isSensitive(): Boolean = privacyBlocked || EditorPrivacy.isSensitiveEditor(
            inputType = inputType,
            imeOptions = imeOptions,
            hints = hints,
            privateImeOptions = privateImeOptions,
            packageName = packageName
        )
    }

    private val lock = Any()

    // Access-ordered LRU of lower-case context word -> (follower -> count).
    private val learnedBigrams = object : LinkedHashMap<String, MutableMap<String, Int>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableMap<String, Int>>?): Boolean =
            size > maxLearnedContexts
    }

    /**
     * Records a committed `(previousWord -> nextWord)` transition in memory when
     * every privacy and token hygiene gate passes. Returns `true` iff recorded.
     */
    fun observePair(
        previousWord: String?,
        nextWord: String?,
        gate: EditorGate = DENY_GATE
    ): Boolean {
        if (gate.learningPaused || gate.isSensitive()) return false
        val prev = sanitizeLearnableWord(previousWord) ?: return false
        val next = sanitizeLearnableWord(nextWord) ?: return false
        if (prev == next) return false

        synchronized(lock) {
            val followers = learnedBigrams.getOrPut(prev) { LinkedHashMap() }
            val updated = (followers[next] ?: 0) + 1
            followers[next] = updated.coerceAtMost(MAX_PAIR_COUNT)
            if (followers.size > maxFollowersPerContext) {
                val victim = followers.entries
                    .filter { it.key != next }
                    .minByOrNull { it.value }
                    ?.key
                if (victim != null) followers.remove(victim)
            }
        }
        return true
    }

    /** Immediately drops all in-memory learned bigrams. */
    fun clearLearnedBigrams() {
        synchronized(lock) {
            for (followers in learnedBigrams.values) followers.clear()
            learnedBigrams.clear()
        }
    }

    /** Number of distinct context words currently held in memory (for tests/diagnostics, no text). */
    fun learnedContextCount(): Int = synchronized(lock) { learnedBigrams.size }

    /**
     * Predicts up to [limit] next-word suggestions given [textBeforeCursor] (or
     * an explicit [previousWord] + [currentPrefix]).
     *
     * - Returns `emptyList()` in any sensitive or terminal editor.
     * - At start of input or after sentence-ending punctuation (`.`, `!`, `?`, `\n`),
     *   returns capitalized sentence openers matching [currentPrefix].
     * - Otherwise blends personal learned bigrams (higher weight) with static
     *   offline English bigrams.
     */
    fun predictNextWords(
        previousWord: String?,
        currentPrefix: String = "",
        atSentenceStart: Boolean = previousWord.isNullOrBlank(),
        limit: Int = 3,
        gate: EditorGate = DENY_GATE
    ): List<String> {
        if (limit <= 0 || gate.isSensitive()) return emptyList()
        val prefixLower = currentPrefix.trim().replace('\u2019', '\'').lowercase()
        if (prefixLower.isNotEmpty() && !isValidPrefix(prefixLower)) return emptyList()

        if (atSentenceStart || previousWord.isNullOrBlank()) {
            return SENTENCE_OPENERS
                .asSequence()
                .filter { prefixLower.isEmpty() || it.lowercase().startsWith(prefixLower) }
                .filter { it.lowercase() != prefixLower }
                .take(limit)
                .toList()
        }

        val prevNorm = normalizeLookupWord(previousWord)
        if (prevNorm.isEmpty()) return emptyList()

        val scored = LinkedHashMap<String, Float>()
        synchronized(lock) {
            learnedBigrams[prevNorm]?.forEach { (word, count) ->
                if (matchesPrefix(word, prefixLower)) {
                    scored[word] = (scored[word] ?: 0f) + 10f + ln(1f + count.toFloat()) * 4f
                }
            }
        }

        STATIC_BIGRAMS[prevNorm]?.forEachIndexed { idx, follower ->
            if (matchesPrefix(follower, prefixLower)) {
                val baseWeight = (STATIC_MAX_RANK - idx).coerceAtLeast(1).toFloat()
                scored[follower] = (scored[follower] ?: 0f) + baseWeight
            }
        }

        if (scored.isEmpty() && prefixLower.isNotEmpty()) {
            FALLBACK_COMMON_WORDS.forEachIndexed { idx, word ->
                if (matchesPrefix(word, prefixLower)) {
                    scored[word] = (FALLBACK_COMMON_WORDS.size - idx).toFloat() * 0.5f
                }
            }
        }

        val capitalizeOutput = currentPrefix.firstOrNull()?.isUpperCase() == true
        return scored.entries
            .sortedWith(compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key })
            .asSequence()
            .take(limit)
            .map { entry -> formatCasing(entry.key, capitalizeOutput) }
            .toList()
    }

    /**
     * Convenience wrapper that parses [textBeforeCursor] into `(previousWord,
     * currentPrefix, atSentenceStart)` without persisting or logging any text.
     */
    fun predictFromContextBeforeCursor(
        textBeforeCursor: CharSequence?,
        limit: Int = 3,
        gate: EditorGate = DENY_GATE
    ): List<String> {
        if (gate.isSensitive()) return emptyList()
        if (textBeforeCursor.isNullOrEmpty()) {
            return predictNextWords(
                previousWord = null,
                currentPrefix = "",
                atSentenceStart = true,
                limit = limit,
                gate = gate
            )
        }
        val window = textBeforeCursor.let {
            if (it.length > MAX_CURSOR_LOOKBACK) it.subSequence(it.length - MAX_CURSOR_LOOKBACK, it.length).toString()
            else it.toString()
        }
        val endsWithWhitespace = window.last().isWhitespace()
        val trimmedRight = window.trimEnd()
        if (trimmedRight.isEmpty()) {
            return predictNextWords(null, "", atSentenceStart = true, limit = limit, gate = gate)
        }
        if (endsWithWhitespace && trimmedRight.last() in SENTENCE_ENDERS) {
            return predictNextWords(null, "", atSentenceStart = true, limit = limit, gate = gate)
        }

        val tokens = trimmedRight.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            return predictNextWords(null, "", atSentenceStart = true, limit = limit, gate = gate)
        }

        return if (endsWithWhitespace) {
            val prev = tokens.last()
            predictNextWords(
                previousWord = prev,
                currentPrefix = "",
                atSentenceStart = false,
                limit = limit,
                gate = gate
            )
        } else {
            val currentPrefix = tokens.last()
            val prevRaw = tokens.getOrNull(tokens.size - 2)
            val atStart = prevRaw == null || (prevRaw.isNotEmpty() && prevRaw.last() in SENTENCE_ENDERS)
            predictNextWords(
                previousWord = if (atStart) null else prevRaw,
                currentPrefix = currentPrefix,
                atSentenceStart = atStart,
                limit = limit,
                gate = gate
            )
        }
    }

    /**
     * Language-model bonus (non-negative, in swipe-score units where *lower*
     * total swipe score wins, so callers subtract this bonus) for [candidate]
     * following [previousWord].
     */
    fun bigramGlideBonus(previousWord: String?, candidate: String, gate: EditorGate = DENY_GATE): Float {
        if (gate.isSensitive()) return 0f
        val cand = candidate.lowercase()
        if (previousWord.isNullOrBlank()) {
            val openerIdx = SENTENCE_OPENERS_LOWER.indexOf(cand)
            return if (openerIdx >= 0) 0.18f * (1f - openerIdx.toFloat() / SENTENCE_OPENERS_LOWER.size) else 0f
        }
        val prev = normalizeLookupWord(previousWord)
        if (prev.isEmpty()) return 0f

        var bonus = 0f
        synchronized(lock) {
            val learnedCount = learnedBigrams[prev]?.get(cand) ?: 0
            if (learnedCount > 0) {
                bonus += (0.35f + 0.12f * ln(1f + learnedCount.toFloat())).coerceAtMost(0.75f)
            }
        }
        val staticFollowers = STATIC_BIGRAMS[prev]
        if (staticFollowers != null) {
            val idx = staticFollowers.indexOf(cand)
            if (idx >= 0) {
                val rankFactor = (STATIC_MAX_RANK - idx).coerceAtLeast(1).toFloat() / STATIC_MAX_RANK.toFloat()
                bonus += 0.15f + 0.30f * rankFactor
            }
        }
        return bonus.coerceAtMost(0.85f)
    }

    /**
     * Rescores a swipe shortlist from [SwipeToTypeEngine] by combining:
     * 1. Rank-decay preservation of the base geometric decoder (`baseRank * 0.14f`),
     * 2. Gesture turning-point (inflection corner) alignment penalty so deliberate
     *    corners on intermediate letters outweigh straight pass-through keys, and
     * 3. Bigram language-model bonus given [previousWord].
     *
     * Returns `emptyList()` if [gate] reports a sensitive or terminal editor.
     */
    fun rescoreGlideCandidates(
        rawPath: List<SwipePoint>,
        baseCandidates: List<String>,
        previousWord: String? = null,
        shortlistSize: Int = DEFAULT_GLIDE_SHORTLIST,
        gate: EditorGate = DENY_GATE
    ): List<String> {
        if (gate.isSensitive() || rawPath.isEmpty() || baseCandidates.isEmpty()) return emptyList()
        val limit = shortlistSize.coerceIn(1, MAX_GLIDE_SHORTLIST)
        val head = baseCandidates.take(limit)
        val tail = if (baseCandidates.size > limit) baseCandidates.subList(limit, baseCandidates.size) else emptyList()

        val corners = extractInflectionPoints(rawPath)
        val rescoredHead = head
            .mapIndexed { rank, word ->
                val baseCost = rank * 0.14f
                val cornerCost = cornerAlignmentPenalty(word, corners)
                val lmBonus = bigramGlideBonus(previousWord, word, gate)
                Triple(word, baseCost + cornerCost - lmBonus, rank)
            }
            .sortedWith(compareBy<Triple<String, Float, Int>> { it.second }.thenBy { it.third })
            .map { it.first }

        return if (tail.isEmpty()) rescoredHead else rescoredHead + tail
    }

    companion object {
        private const val TAG = "OfflineNextWord"
        const val DEFAULT_MAX_CONTEXTS = 256
        const val DEFAULT_MAX_FOLLOWERS = 8
        const val DEFAULT_GLIDE_SHORTLIST = 12
        private const val MAX_GLIDE_SHORTLIST = 32
        private const val MAX_PAIR_COUNT = 1_000
        private const val MAX_CURSOR_LOOKBACK = 96
        private const val MIN_SEGMENT_DIST = 0.35f
        private const val CORNER_ANGLE_RAD = 0.66f // ~38 degrees heading deflection

        /**
         * Explicit gate for a known plain-prose editor (tests and the Playground sandbox).
         * There is deliberately no default: every caller must pass the real editor state.
         */
        val PROSE_GATE = EditorGate()

        /**
         * Fail-closed gate: treated as a password field, so prediction, glide rescoring
         * and learning are all refused. Useful when the editor state is unknown.
         */
        val DENY_GATE = EditorGate(inputType = 0x00000081) // TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_PASSWORD

        private val WHITESPACE_REGEX = "\\s+".toRegex()
        private val SENTENCE_ENDERS = charArrayOf('.', '!', '?', '\n')
        private val PURE_ALPHA_WORD = "^[a-z]{1,20}$".toRegex()

        /** Shared default instance for stateless callers and [SwipeToTypeEngine] integration. */
        val shared = OfflineNextWordPredictor()

        /**
         * Extracts gesture anchor points: start, significant directional turning
         * points (corners >= ~38 degrees after coarse noise decimation), and end.
         */
        fun extractInflectionPoints(rawPath: List<SwipePoint>): List<SwipePoint> {
            if (rawPath.size <= 2) return rawPath
            val decimated = ArrayList<SwipePoint>(rawPath.size)
            decimated.add(rawPath.first())
            for (i in 1 until rawPath.size - 1) {
                val prev = decimated.last()
                val cur = rawPath[i]
                val dx = cur.x - prev.x
                val dy = cur.y - prev.y
                if (sqrt(dx * dx + dy * dy) >= MIN_SEGMENT_DIST) {
                    decimated.add(cur)
                }
            }
            val last = rawPath.last()
            if (decimated.last() != last) decimated.add(last)
            if (decimated.size <= 2) return decimated

            val corners = ArrayList<SwipePoint>(decimated.size)
            corners.add(decimated.first())
            for (i in 1 until decimated.size - 1) {
                val a = decimated[i - 1]
                val b = decimated[i]
                val c = decimated[i + 1]
                val v1x = b.x - a.x
                val v1y = b.y - a.y
                val v2x = c.x - b.x
                val v2y = c.y - b.y
                val len1 = sqrt(v1x * v1x + v1y * v1y)
                val len2 = sqrt(v2x * v2x + v2y * v2y)
                if (len1 < 1e-4f || len2 < 1e-4f) continue
                val cosTheta = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1f, 1f)
                val angle = acos(cosTheta)
                if (angle >= CORNER_ANGLE_RAD) {
                    corners.add(b)
                }
            }
            corners.add(decimated.last())
            return corners
        }

        /**
         * Measures how well every interior inflection corner of a swipe matches
         * an ordered letter in [word]. Deliberate sharp turns far from any letter
         * of [word] add penalty; words whose interior letters sit directly on the
         * gesture's corners receive the lowest cost.
         */
        internal fun cornerAlignmentPenalty(word: String, corners: List<SwipePoint>): Float {
            if (corners.size <= 2 || word.length < 2) return 0f
            var letterStart = 0
            var totalPenalty = 0f
            val interiorCount = corners.size - 2
            for (cIdx in 1 until corners.size - 1) {
                val corner = corners[cIdx]
                var bestDist = Float.MAX_VALUE
                var bestLetterIdx = letterStart
                for (lIdx in letterStart until word.length) {
                    val ch = word[lIdx]
                    val center = SwipeToTypeEngine.keyCenters[ch] ?: continue
                    val dx = corner.x - center.x
                    val dy = corner.y - center.y
                    val dist = sqrt(dx * dx + dy * dy)
                    if (dist < bestDist) {
                        bestDist = dist
                        bestLetterIdx = lIdx
                    }
                }
                if (bestDist < Float.MAX_VALUE) {
                    totalPenalty += bestDist
                    letterStart = bestLetterIdx
                } else {
                    totalPenalty += 2.0f
                }
            }
            return (totalPenalty / interiorCount.coerceAtLeast(1)) * 0.28f
        }

        /** Safe static error logging helper routed strictly through [SafeLog]. */
        internal fun logPredictorError(error: Throwable) {
            SafeLog.w(TAG, "Offline predictor fallback engaged", error)
        }

        internal fun sanitizeLearnableWord(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (trimmed.any { it.isDigit() || it == '@' || it == '/' || it == ':' }) return null
            val norm = LearnedRuleFilter.normalizeToken(trimmed)
            if (norm.length !in 1..20) return null
            if (norm == "i" || PURE_ALPHA_WORD.matches(norm) || LearnedRuleFilter.isContractionLike(norm)) {
                return norm
            }
            return null
        }

        private fun normalizeLookupWord(raw: String): String =
            LearnedRuleFilter.normalizeToken(raw)

        private fun isValidPrefix(prefixLower: String): Boolean =
            prefixLower.length <= 20 && prefixLower.all { it in 'a'..'z' || it == '\'' }

        private fun matchesPrefix(candidateLower: String, prefixLower: String): Boolean =
            prefixLower.isEmpty() || (candidateLower.startsWith(prefixLower) && candidateLower != prefixLower)

        private fun formatCasing(word: String, capitalizeFirst: Boolean): String {
            if (word == "i" || word.startsWith("i'")) {
                return "I" + word.substring(1)
            }
            if (!capitalizeFirst || word.isEmpty()) return word
            return word[0].uppercaseChar() + word.substring(1)
        }

        private val SENTENCE_OPENERS = listOf(
            "I", "The", "We", "It", "Can", "Thanks", "Let", "Please",
            "What", "How", "Just", "Are", "That", "If", "Do", "Hey"
        )

        private val SENTENCE_OPENERS_LOWER = SENTENCE_OPENERS.map { it.lowercase() }

        private val FALLBACK_COMMON_WORDS = listOf(
            "the", "and", "that", "have", "for", "not", "with", "you",
            "this", "but", "from", "they", "would", "there", "their", "what",
            "about", "which", "when", "make", "time", "just", "know", "take",
            "people", "into", "your", "good", "some", "could", "them", "other",
            "then", "now", "only", "come", "think", "also", "back", "after",
            "work", "first", "well", "even", "want", "because", "these", "give"
        )

        private const val STATIC_MAX_RANK = 6

        // Compact, license-clean offline English bigram followers (most likely first).
        private val STATIC_BIGRAMS: Map<String, List<String>> = mapOf(
            "i" to listOf("am", "have", "will", "want", "think", "can"),
            "i'm" to listOf("going", "not", "on", "in", "happy", "sorry"),
            "you" to listOf("are", "can", "have", "want", "know", "need"),
            "we" to listOf("can", "are", "will", "have", "need", "should"),
            "they" to listOf("are", "were", "have", "will", "can", "said"),
            "he" to listOf("was", "is", "went", "had", "said", "will"),
            "she" to listOf("was", "is", "went", "had", "said", "will"),
            "it" to listOf("is", "was", "will", "works", "looks", "can"),
            "thank" to listOf("you", "goodness"),
            "thanks" to listOf("for", "again", "so"),
            "going" to listOf("to", "on", "home", "well", "out"),
            "want" to listOf("to", "it", "the", "a", "you"),
            "need" to listOf("to", "a", "more", "some", "help"),
            "have" to listOf("a", "to", "been", "the", "time"),
            "let" to listOf("me", "us", "it", "them"),
            "let's" to listOf("go", "do", "make", "see", "get"),
            "looking" to listOf("forward", "for", "at", "good", "into"),
            "forward" to listOf("to", "it"),
            "can" to listOf("you", "we", "i", "be", "make", "get"),
            "could" to listOf("you", "be", "have", "we", "not"),
            "would" to listOf("be", "like", "you", "have", "love"),
            "should" to listOf("be", "have", "we", "go"),
            "please" to listOf("let", "send", "check", "take", "share"),
            "on" to listOf("the", "my", "it", "time", "device"),
            "in" to listOf("the", "a", "my", "this", "memory"),
            "at" to listOf("the", "least", "all", "home", "first"),
            "for" to listOf("the", "your", "a", "me", "this"),
            "with" to listOf("the", "you", "a", "my", "this"),
            "from" to listOf("the", "my", "a", "here"),
            "to" to listOf("the", "be", "do", "make", "get", "see"),
            "of" to listOf("the", "course", "this", "my", "all"),
            "is" to listOf("a", "the", "not", "on", "ready", "working"),
            "are" to listOf("you", "we", "not", "the", "ready"),
            "was" to listOf("a", "the", "not", "going", "good"),
            "do" to listOf("you", "not", "it", "this", "we"),
            "don't" to listOf("have", "know", "want", "think", "worry"),
            "not" to listOf("sure", "yet", "working", "going", "only"),
            "see" to listOf("you", "if", "the", "what", "how"),
            "talk" to listOf("to", "soon", "about", "later"),
            "good" to listOf("morning", "night", "to", "idea", "job"),
            "sounds" to listOf("good", "great", "like", "right"),
            "make" to listOf("sure", "sense", "it", "a", "the"),
            "right" to listOf("now", "away", "here", "after"),
            "as" to listOf("well", "soon", "a", "the"),
            "soon" to listOf("as", "after"),
            "yesterday" to listOf("and", "went", "was", "morning")
        )
    }
}
