package io.github.daddymean.agentickeyboard.util

/**
 * Immutable frequency-ranked index. Lookups never scan the whole dictionary.
 *
 * KEYBOARD-020: [words] is the frequency list followed by the extra SCOWL words
 * (ranked after it). [knownOnly] words are recognised, so they are never
 * corrected, but never offered as a suggestion (vulgar and offensive words).
 */
class LocalSpelling(
    words: List<String>,
    knownOnly: Collection<String> = emptyList(),
    extraWords: List<String> = emptyList()
) {
    private val core = clean(words)
    private val ranked = (core + clean(extraWords)).distinct()
    private val coreSize = core.size
    // LAB-017: word -> rank was a HashMap<String, Int> (an entry and a boxed Int per word,
    // about 2 MB for 41,000 words). The sorted list below already carries the same
    // information, so a lookup is a binary search over it and the map is gone.
    // Extra words rank well below the frequency list, so a frequent word wins a
    // close call ("speelng" → "spelling", not "speeding").
    private val alphabetical: List<String>
    private val alphabeticalRanks: IntArray
    init {
        val order = ranked.indices.sortedBy { ranked[it] } // temporary: not kept
        alphabetical = order.map { ranked[it] }
        alphabeticalRanks = IntArray(order.size) { rankAt(order[it]) }
    }
    private val ranks = WordRanks { word ->
        val at = alphabetical.binarySearch(word)
        if (at >= 0) alphabeticalRanks[at] else -1
    }
    private val knownOnly: Set<String> = knownOnly.map { it.lowercase() }.filterNot { it in ranks }.toSet()
    // The one-edit index (used where keyboard-aware correction is off) covers the
    // most frequent words only, to keep memory small with the extra words loaded.
    // LAB-005: packed (two IntArrays), same lookups as the old String -> List map.
    private val deletions = DeletionIndex(ranked.take(DELETION_INDEX_SIZE))
    /** True once the real dictionary has replaced the tiny built-in fallback. */
    val isLoaded: Boolean get() = ranked.size >= MIN_LOADED_WORDS

    /**
     * Whether [word] is a real dictionary word (case-insensitive). Contractions
     * typed without the apostrophe ("dont") do not count, even though the bundled
     * list contains some of them.
     */
    fun isKnownWord(word: String): Boolean {
        val lower = word.lowercase()
        return (lower in ranks || lower in knownOnly) && lower !in Contractions.UNAMBIGUOUS
    }

    fun suggestions(word: String, limit: Int = 3): List<String> {
        val token = word.lowercase()
        if (token.length !in 2..24 || token.any { it !in 'a'..'z' }) return emptyList()
        val prefixes = prefixCompletions(token, limit)
        // As in predictiveSuggestions, only a frequency-list completion stops the correction.
        val corePrefix = prefixes.any { (ranks[it].let { r -> if (r >= 0) r else Int.MAX_VALUE }) < coreSize }
        if (token in ranks || token in knownOnly || corePrefix) return prefixes.map { preserveCase(word, it) }
        val candidates = linkedSetOf<String>()
        if (token !in ranks) {
            deletions.addTo(token, candidates)
            for (i in token.indices) {
                val deleted = token.removeRange(i, i + 1)
                if (deleted in ranks) candidates.add(deleted)
                deletions.addTo(deleted, candidates)
                if (i < token.lastIndex) {
                    val swapped = token.substring(0, i) + token[i + 1] + token[i] + token.substring(i + 2)
                    if (swapped in ranks) candidates.add(swapped)
                }
            }
        }
        return (candidates.filter { oneEditAway(token, it) }.sortedBy { ranks[it].let { r -> if (r >= 0) r else Int.MAX_VALUE } } + prefixes)
            .distinct().take(limit).map { preserveCase(word, it) }
    }
    private val proximity = ProximitySpelling(ranked, ranks)

    /**
     * Personal prefix completion keeps its original priority in the three-slot strip.
     *
     * KEYBOARD-019: with [proximity] on (the keyboard turns it off in sensitive
     * fields), a word that is not in the dictionary, has no completion, is not one
     * of the user's own words and is not common slang gets keyboard-aware
     * corrections ([ProximitySpelling]), using [taps] when they are known.
     */
    fun predictiveSuggestions(
        word: String,
        personal: List<String>,
        learned: String?,
        limit: Int = 3,
        proximity: Boolean = false,
        taps: List<TapOffset>? = null
    ): List<String> {
        val token = word.lowercase()
        // LAB-022: the same candidates in the same order as the list pipeline this
        // replaces, gathered into one list instead of a new list per step
        // (filter, plus, listOfNotNull, distinctBy and its set, map, take).
        var hasPersonalCompletion = false
        for (i in personal.indices) {
            val it = personal[i]
            if (it.startsWith(token, ignoreCase = true) && !it.equals(token, ignoreCase = true)) {
                hasPersonalCompletion = true
                break
            }
        }
        val dictionaryPrefixes = prefixCompletions(token, limit)
        // A completion from the extra words ("thw" → "thwart") does not stop the
        // correction ("the"); it is still offered after it.
        var hasCorePrefix = false
        for (i in dictionaryPrefixes.indices) {
            val r = ranks[dictionaryPrefixes[i]]
            if ((if (r >= 0) r else Int.MAX_VALUE) < coreSize) {
                hasCorePrefix = true
                break
            }
        }
        val needsCorrection = !hasPersonalCompletion && !hasCorePrefix && token !in ranks && token !in knownOnly
        val edit: List<String> = when {
            !needsCorrection -> emptyList()
            !proximity -> suggestions(word, 1)
            token.length !in 2..24 || !allAsciiLetters(token) -> emptyList()
            token in COMMON_SLANG || personalContains(personal, token) -> emptyList()
            else -> this.proximity.corrections(token, taps, limit)
        }
        val candidates = ArrayList<String>(8 + edit.size + dictionaryPrefixes.size)
        if (hasPersonalCompletion) {
            for (i in personal.indices) {
                val it = personal[i]
                if (it.startsWith(token, ignoreCase = true) && !it.equals(token, ignoreCase = true)) addDistinct(candidates, it)
            }
        }
        if (learned != null) addDistinct(candidates, learned)
        for (i in edit.indices) addDistinct(candidates, edit[i])
        for (i in dictionaryPrefixes.indices) addDistinct(candidates, dictionaryPrefixes[i])
        for (i in candidates.indices) candidates[i] = preserveCase(word, candidates[i])
        // KEYBOARD-010: the contraction ("dont" → "don't", "i" → "I") leads the strip.
        // Ambiguous forms that are usually real words ("its", "were") come second.
        val contraction = Contractions.suggestion(word) ?: return firstOf(candidates, limit)
        val others = ArrayList<String>(candidates.size)
        for (i in candidates.indices) {
            if (!candidates[i].equals(contraction.first, ignoreCase = true)) others.add(candidates[i])
        }
        if (contraction.second) {
            val out = ArrayList<String>(others.size + 1)
            out.add(contraction.first)
            out.addAll(others)
            return firstOf(out, limit)
        }
        // With nothing else to show first, the word as typed leads, so tapping the
        // first chip never turns "were" into "we're".
        val out = ArrayList<String>(others.size + 2)
        out.add(if (others.isEmpty()) word else others[0])
        out.add(contraction.first)
        for (i in 1 until others.size) out.add(others[i])
        return firstOf(out, limit)
    }

    private fun allAsciiLetters(token: String): Boolean {
        for (i in token.indices) if (token[i] !in 'a'..'z') return false
        return true
    }

    private fun personalContains(personal: List<String>, token: String): Boolean {
        for (i in personal.indices) if (personal[i].equals(token, ignoreCase = true)) return true
        return false
    }

    /** Adds [candidate] unless an earlier one is the same word ignoring case, as distinctBy { it.lowercase() } did. */
    private fun addDistinct(candidates: ArrayList<String>, candidate: String) {
        for (i in candidates.indices) if (sameWordIgnoringCase(candidates[i], candidate)) return
        candidates.add(candidate)
    }

    private fun sameWordIgnoringCase(a: String, b: String): Boolean =
        a == b || a.lowercase() == b.lowercase()

    /** The first [limit] elements, as take(limit): a new list, or the same exception for a negative limit. */
    private fun firstOf(list: List<String>, limit: Int): List<String> {
        if (limit < 0) return list.take(limit)
        val n = minOf(limit, list.size)
        val out = ArrayList<String>(n)
        for (i in 0 until n) out.add(list[i])
        return out
    }

    /**
     * KEYBOARD-011: the word to put in place of [token] on space, or null. Only a
     * lower-case a–z token that is not a known word or common slang qualifies, and
     * only when the best keyboard-aware candidate beats the runner-up by [margin]
     * in score. The caller applies the remaining guards ([AutoFix]).
     */
    fun autoFixCandidate(token: String, taps: List<TapOffset>? = null, margin: Double = AutoFix.MARGIN): String? {
        if (!isLoaded) return null
        if (token.length !in 2..24 || token.any { it !in 'a'..'z' }) return null
        if (token in ranks || token in knownOnly || token in COMMON_SLANG) return null
        val candidates = proximity.scored(token, taps, 2)
        val best = candidates.firstOrNull() ?: return null
        if (best.cost > AutoFix.maxCost(token.length)) return null
        // A word built from known parts ("backyard", "repainted") is fixed only on
        // the strongest evidence: one dropped double, dropped vowel, neighbour key
        // or swap ("occured", "untill", "thier").
        if (best.cost > AutoFix.BUILT_WORD_MAX_COST && looksLikeRealWord(token)) return null
        val runnerUp = candidates.getOrNull(1) ?: return best.word
        return best.word.takeIf { runnerUp.score - best.score >= margin }
    }

    /**
     * A word the dictionary lacks but English builds from known parts: a compound
     * of two known words ("backyard"), a common prefix on a known word
     * ("repainted"), or a common ending on a known stem ("texted", "baking").
     * Auto-fix leaves these alone; the strip still offers corrections.
     */
    internal fun looksLikeRealWord(token: String): Boolean {
        fun known(w: String) = w.length >= 3 && (w in ranks || w in knownOnly)
        for (i in 3..token.length - 3) {
            if (known(token.substring(0, i)) && known(token.substring(i))) return true
        }
        for (prefix in WORD_PREFIXES) {
            if (token.length - prefix.length >= 4 && token.startsWith(prefix) && known(token.substring(prefix.length))) return true
        }
        for (suffix in WORD_SUFFIXES) {
            if (!token.endsWith(suffix)) continue
            val stem = token.dropLast(suffix.length)
            if (stem.length < 3) continue
            if (known(stem) || known(stem + "e") ||
                (stem.length > 3 && stem.last() == stem[stem.length - 2] && known(stem.dropLast(1))) ||
                (stem.endsWith("i") && known(stem.dropLast(1) + "y"))
            ) return true
        }
        return false
    }

    internal fun scoredCandidates(token: String, limit: Int, taps: List<TapOffset>? = null) =
        proximity.scored(token, taps, limit)

    private fun rankAt(index: Int): Int = if (index < coreSize) index else index + EXTRA_RANK_OFFSET

    private fun prefixCompletions(token: String, limit: Int): List<String> {
        if (limit <= 0 || token.length !in 2..24 || token.any { it !in 'a'..'z' }) return emptyList()
        val found = alphabetical.binarySearch(token)
        // Runs on every keystroke: walk the matching block by index and keep only
        // the [limit] most frequent, instead of sorting the whole block (a
        // two-letter prefix matches hundreds of words).
        val best = ArrayList<String>(limit)
        val bestRanks = IntArray(limit)
        var i = if (found >= 0) found + 1 else -found - 1
        while (i < alphabetical.size && alphabetical[i].startsWith(token)) {
            val rank = alphabeticalRanks[i]
            if (best.size < limit || rank < bestRanks[best.size - 1]) {
                if (best.size == limit) best.removeAt(limit - 1)
                var at = best.size
                while (at > 0 && bestRanks[at - 1] > rank) at--
                for (k in best.size downTo at + 1) bestRanks[k] = bestRanks[k - 1]
                bestRanks[at] = rank
                best.add(at, alphabetical[i])
            }
            i++
        }
        return best
    }

    private fun preserveCase(source: String, candidate: String): String = when {
        source.all { it.isUpperCase() } -> candidate.uppercase()
        source.firstOrNull()?.isUpperCase() == true && source.drop(1).all { it.isLowerCase() } ->
            candidate.replaceFirstChar { it.titlecase() }
        else -> candidate
    }

    private fun oneEditAway(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        if (a.length == b.length) {
            val different = a.indices.filter { a[it] != b[it] }
            return different.size == 1 || (different.size == 2 && different[1] == different[0] + 1 &&
                a[different[0]] == b[different[1]] && a[different[1]] == b[different[0]])
        }
        val shorter = if (a.length < b.length) a else b
        val longer = if (a.length < b.length) b else a
        val first = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: shorter.length
        return longer.removeRange(first, first + 1) == shorter
    }
    companion object {
        private const val MIN_LOADED_WORDS = 1_000
        private const val DELETION_INDEX_SIZE = 10_000
        private const val EXTRA_RANK_OFFSET = 50_000
        private val WORD_PREFIXES = listOf("re", "un", "pre", "dis", "mis", "non", "over", "under", "out", "co", "sub", "super", "inter")
        private val WORD_SUFFIXES = listOf("s", "es", "ed", "ing", "er", "ers", "est", "ly", "ness", "ful", "less", "able", "ment", "ments")

        private fun clean(words: List<String>): List<String> =
            words.map { it.lowercase() }.filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }.distinct()

        /**
         * Common slang and texting words that are meant as typed. They are never
         * offered a correction (Keith, 2026-10-08 22:11 PT: "Just the most common slang").
         */
        val COMMON_SLANG: Set<String> = setOf(
            "lol", "lmao", "lmk", "btw", "thx", "ty", "pls", "plz", "idk", "omg", "brb", "tbh", "imo", "imho",
            "ngl", "fr", "rn", "smh", "tho", "ya", "yall", "gonna", "wanna", "gotta", "kinda", "sorta", "nah",
            "yep", "yup", "ok", "okay", "haha", "hahaha", "bday", "dm", "ur", "u", "k", "np", "gg", "irl", "fyi",
            "asap", "ttyl", "jk", "omw", "bc", "cuz"
        )

        @Volatile var shared = LocalSpelling(listOf("the", "and", "you", "this", "keyboard", "hello"))
    }
}
