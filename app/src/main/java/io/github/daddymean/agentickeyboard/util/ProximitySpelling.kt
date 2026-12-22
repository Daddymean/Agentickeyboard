package io.github.daddymean.agentickeyboard.util

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10

/**
 * KEYBOARD-019: spelling correction that knows the keyboard.
 *
 * Mistyped letters are usually the key next door, and where the finger landed
 * says which neighbour was meant. Candidates are scored by a weighted edit
 * distance in which:
 * - a substitution by a neighbouring key costs less than one by a distant key;
 * - it costs less again when the intended key is the one nearer the middle of
 *   the keyboard, because two thumbs tend to land outward (Keith's sample: 12 of
 *   13 substitutions);
 * - when the tap position is known, a tap that landed on the edge facing the
 *   intended key makes that substitution cheap, and one on the far edge makes it
 *   dear;
 * - a dropped vowel costs less than a dropped consonant, and a doubled key costs
 *   half.
 *
 * Nothing here is stored. Tap offsets are held in memory for the word being typed
 * and are never collected in sensitive fields or while learning is paused (see
 * [TapTrail]).
 */
data class TapOffset(
    /** Horizontal offset from the key centre, in key widths (-0.5 = left edge). */
    val dx: Float,
    /** Vertical offset from the key centre, in key heights (-0.5 = top edge). */
    val dy: Float
)

internal class ProximitySpelling(private val ranked: List<String>, private val ranks: WordRanks) {

    fun corrections(token: String, taps: List<TapOffset?>?, limit: Int): List<String> {
        val scored = scored(token, taps, limit)
        val words = ArrayList<String>(scored.size)
        for (i in scored.indices) words.add(scored[i].word)
        return words
    }

    /** A candidate with its edit [cost] and ranking [score] (lower is better). */
    data class Scored(val word: String, val cost: Double, val score: Double)

    /** The dictionary as a letter tree, so words that start alike share their work. */
    private val trie = Trie(ranked)

    /**
     * Runs on every keystroke of an unknown word and, through auto-fix, at each
     * space, so it does not score the dictionary word by word. It walks the
     * letter tree instead: one row of the weighted Damerau-Levenshtein matrix
     * per letter, shared by every word below that letter, and a branch is
     * dropped as soon as its row shows that nothing beneath it can come in under
     * the cost limit. Each cell is the same minimum over the same sums as in the
     * plain word-by-word distance, so the costs, scores and ranking are exactly
     * what that gives (see ProximityScoringEquivalenceTest).
     */
    fun scored(token: String, taps: List<TapOffset?>?, limit: Int): List<Scored> {
        val n = token.length
        if (n == 0) return emptyList()
        val search = Search(token, taps?.takeIf { it.size == n }, maxCost(n), limit)
        val first = token[0]
        val firstKey = keyIndex(first) * KEYS
        var node = trie.firstChild[0]
        while (node != NONE) {
            val letter = trie.letter[node]
            // The first letter is right, a neighbour, or swapped with the second.
            if (letter == first || NEIGHBOURS[firstKey + keyIndex(letter)]) {
                search.visit(node, 1, swappedStart = false)
            } else if (n > 1 && letter == token[1]) {
                search.visit(node, 1, swappedStart = true)
            }
            node = trie.nextSibling[node]
        }
        // The trie deliberately narrows the first letter. Recover exact leading
        // insertions/deletions with at most 27 dictionary lookups, rather than
        // widening every trie branch on each keystroke. Short fragments keep
        // their existing behaviour; all normal auto-fix confidence guards apply.
        if (n >= 5) {
            for (letter in 'a'..'z') {
                search.addInitialEdit(trie.child(0, letter), 0, if (letter in "aeiou") DROPPED_VOWEL else 1.0)
            }
            search.addInitialEdit(0, 1, 1.0)
        }
        if (limit < 0) throw IllegalArgumentException("Requested element count $limit is less than zero.")
        if (limit <= 0) return emptyList()
        // Ties keep dictionary order, as a stable sort of the word-by-word scan did.
        val count = minOf(limit, search.topSize)
        val result = ArrayList<Scored>(count)
        for (k in 0 until count) {
            result.add(Scored(ranked[search.topWord[k]], search.topCost[k], search.topScore[k]))
        }
        return result
    }

    /** Rank of the word at [index] in the ranked list, or -1 when it is not ranked. */
    private fun rankOfIndex(index: Int): Int = ranks[ranked[index]]

    /**
     * LAB-022: the working memory of one lookup, kept per thread and reused by the
     * next lookup on that thread instead of being allocated again: the typed-key
     * and deletion-cost arrays, the matrix rows, the branch letters, and the best
     * candidates. Nothing survives from one lookup to the next except the arrays.
     */
    private class Scratch {
        var typedKeys = IntArray(0)
        var deletion = DoubleArray(0)
        var rows = DoubleArray(0)
        var branch = CharArray(0)
        var topWord = IntArray(4)
        var topTie = IntArray(4)
        var topCost = DoubleArray(4)
        var topScore = DoubleArray(4)
        var seen = IntArray(16)
    }

    private val scratches = ThreadLocal.withInitial { Scratch() }

    /** One lookup: the typed token and the matrix rows for the branch being walked. */
    private inner class Search(val token: String, val taps: List<TapOffset?>?, val maxCost: Double, val limit: Int) {
        private val n = token.length
        private val scratch = scratches.get()!!
        private val typedKeys: IntArray
        private val deletion: DoubleArray
        private val width = n + 1
        // Row r holds the cost of turning each prefix of the token into the first
        // r letters of the branch. Candidates are at most two letters longer.
        private val rows: DoubleArray
        private val branch: CharArray
        // Every word accepted so far, by its position in the ranked list, so an
        // initial edit can tell whether the trie walk already found it.
        private var seen: IntArray
        private var seenSize = 0
        // The best [limit] candidates, sorted by score and then tie key. When the
        // caller wants every candidate (limit above what was found) this holds all.
        var topWord: IntArray
        private var topTie: IntArray
        var topCost: DoubleArray
        var topScore: DoubleArray
        var topSize = 0

        init {
            val sc = scratch
            if (sc.typedKeys.size < n) {
                sc.typedKeys = IntArray(n)
                sc.deletion = DoubleArray(n)
            }
            if (sc.rows.size < (n + 3) * width) sc.rows = DoubleArray((n + 3) * width)
            if (sc.branch.size < n + 3) sc.branch = CharArray(n + 3)
            typedKeys = sc.typedKeys
            deletion = sc.deletion
            rows = sc.rows
            branch = sc.branch
            seen = sc.seen
            for (i in 0 until n) {
                typedKeys[i] = keyIndex(token[i]) * KEYS
                deletion[i] = deletionCost(token, i)
            }
            for (i in 1..n) rows[i] = rows[i - 1] + deletion[i - 1]
            topWord = sc.topWord
            topTie = sc.topTie
            topCost = sc.topCost
            topScore = sc.topScore
        }

        /**
         * Records candidate [word] (its position in the ranked list) with [tie] as
         * its tie-break key, and keeps it if it belongs among the best [limit].
         */
        private fun offer(word: Int, tie: Int, cost: Double, score: Double) {
            if (seenSize == seen.size) {
                seen = seen.copyOf(seen.size * 2)
                scratch.seen = seen
            }
            seen[seenSize++] = word
            // Grow the kept-candidate arrays only as far as needed, never past [limit].
            if (topWord.size < limit && topSize == topWord.size) {
                val size = minOf(limit, maxOf(4, topWord.size * 2))
                topWord = topWord.copyOf(size); topTie = topTie.copyOf(size)
                topCost = topCost.copyOf(size); topScore = topScore.copyOf(size)
                scratch.topWord = topWord; scratch.topTie = topTie
                scratch.topCost = topCost; scratch.topScore = topScore
            }
            if (topSize >= limit) {
                if (limit <= 0) return
                val last = topSize - 1
                // Not better than the worst kept candidate: skip it.
                val c = java.lang.Double.compare(score, topScore[last])
                if (c > 0 || (c == 0 && tie >= topTie[last])) return
            }
            // Position among the kept candidates; equal scores keep the lower tie key first.
            var at = minOf(topSize, limit - 1)
            while (at > 0) {
                val c = java.lang.Double.compare(topScore[at - 1], score)
                if (c > 0 || (c == 0 && topTie[at - 1] > tie)) at-- else break
            }
            val end = minOf(topSize, limit - 1)
            for (k in end downTo at + 1) {
                topWord[k] = topWord[k - 1]
                topTie[k] = topTie[k - 1]
                topCost[k] = topCost[k - 1]
                topScore[k] = topScore[k - 1]
            }
            topWord[at] = word
            topTie[at] = tie
            topCost[at] = cost
            topScore[at] = score
            if (topSize < limit) topSize++
        }

        /**
         * The word reached by following the typed token from its [from]-th letter
         * down from trie node [start]: letter + token for a leading insertion, or
         * token.drop(1). Same candidate as the old string lookup found.
         */
        fun addInitialEdit(start: Int, from: Int, cost: Double) {
            if (start == NONE) return
            var node = start
            for (i in from until n) {
                node = trie.child(node, token[i])
                if (node == NONE) return
            }
            val word = trie.word[node]
            if (word == NONE) return
            val rank = rankOfIndex(word)
            if (rank < 0) return
            for (k in 0 until seenSize) if (seen[k] == word) return
            offer(word, rank, cost, cost * COST_WEIGHT + log10(rank + 10.0))
        }

        fun visit(node: Int, depth: Int, swappedStart: Boolean) {
            val letter = trie.letter[node]
            branch[depth - 1] = letter
            val previousLetter = if (depth > 1) branch[depth - 2] else NO_LETTER
            // The cost of a letter the user left out. A dropped vowel ("probly") is
            // cheap, and so is one half of a double letter ("helo", KEYBOARD-011).
            val insertion = when {
                depth > 1 && letter == previousLetter -> DROPPED_DOUBLE
                letter == 'a' || letter == 'e' || letter == 'i' || letter == 'o' || letter == 'u' -> DROPPED_VOWEL
                else -> 1.0
            }
            val letterKey = keyIndex(letter)
            val row = depth * width
            val above = row - width
            var rowMin = rows[above] + insertion
            rows[row] = rowMin
            for (i in 1..n) {
                val typedChar = token[i - 1]
                val substitution = if (typedChar == letter) {
                    0.0
                } else {
                    val base = SUBSTITUTION[typedKeys[i - 1] + letterKey]
                    val tap = taps?.get(i - 1)
                    if (tap == null || base == 1.0) base else leanedSubstitution(typedChar, letter, base, tap)
                }
                var v = minOf(
                    rows[row + i - 1] + deletion[i - 1],
                    rows[above + i] + insertion,
                    rows[above + i - 1] + substitution
                )
                if (i > 1 && depth > 1 && typedChar == previousLetter && token[i - 2] == letter) {
                    v = minOf(v, rows[above - width + i - 2] + TRANSPOSITION)
                }
                rows[row + i] = v
                if (v < rowMin) rowMin = v
            }
            // Every way of finishing a word below this letter passes through this
            // row and only adds cost, so once the whole row is over the limit the
            // branch holds no candidates.
            if (rowMin > maxCost) return

            val word = trie.word[node]
            if (word != NONE && depth >= n - 2 && !(swappedStart && depth == 1)) {
                val cost = rows[row + n]
                if (cost <= maxCost) {
                    val text = ranked[word]
                    val rank = ranks[text]
                    val score = cost * COST_WEIGHT + log10((if (rank >= 0) rank else ranked.size) + 10.0) -
                        PREFIX_BONUS * minOf(sharedPrefix(token, text), 4)
                    offer(word, word, cost, score)
                }
            }
            if (depth == n + 2) return
            var child = trie.firstChild[node]
            while (child != NONE) {
                // A swapped start ("ht" for "th") needs the token's first letter second.
                if (!(swappedStart && depth == 1) || trie.letter[child] == token[0]) {
                    visit(child, depth + 1, swappedStart)
                }
                child = trie.nextSibling[child]
            }
        }
    }

    /**
     * The words as a letter tree in flat arrays: node 0 is the root, [word] is the
     * word's position in the list where a word ends at that node. Built once per
     * dictionary.
     */
    private class Trie(words: List<String>) {
        val letter: CharArray
        val firstChild: IntArray
        val nextSibling: IntArray
        val word: IntArray

        init {
            val capacity = words.sumOf { it.length } + 1
            val letters = CharArray(capacity)
            val children = IntArray(capacity) { NONE }
            val siblings = IntArray(capacity) { NONE }
            val ends = IntArray(capacity) { NONE }
            val lastChild = IntArray(capacity) { NONE }
            var size = 1
            for ((index, text) in words.withIndex()) {
                if (text.isEmpty()) continue
                var node = 0
                for (c in text) {
                    var child = children[node]
                    while (child != NONE && letters[child] != c) child = siblings[child]
                    if (child == NONE) {
                        child = size++
                        letters[child] = c
                        if (lastChild[node] == NONE) children[node] = child else siblings[lastChild[node]] = child
                        lastChild[node] = child
                    }
                    node = child
                }
                if (ends[node] == NONE) ends[node] = index
            }
            letter = letters.copyOf(size)
            firstChild = children.copyOf(size)
            nextSibling = siblings.copyOf(size)
            word = ends.copyOf(size)
        }

        /** The child of [node] reached by [c], or [NONE]. */
        fun child(node: Int, c: Char): Int {
            var child = firstChild[node]
            while (child != NONE && letter[child] != c) child = nextSibling[child]
            return child
        }
    }

    private fun maxCost(length: Int): Double = when {
        length <= 3 -> 1.0
        length == 4 -> 1.2
        length == 5 -> 1.5
        else -> 2.0
    }

    private fun deletionCost(typed: String, index: Int): Double =
        if (index > 0 && typed[index] == typed[index - 1]) DOUBLED_KEY else 1.0

    /**
     * A neighbouring-key substitution ([base] below 1.0) when the tap position is
     * known: a tap that leaned towards the intended key makes it cheaper, one
     * that leaned away makes it dearer.
     */
    private fun leanedSubstitution(typed: Char, intended: Char, base: Double, tap: TapOffset): Double {
        val from = keyIndex(typed)
        val to = keyIndex(intended)
        val dx = KEY_COLUMN[to] - KEY_COLUMN[from]
        val dy = KEY_ROW[to] - KEY_ROW[from]
        val distance = hypot(dx, dy)
        // How far the tap leaned towards the intended key: +1 at the facing edge, -1 at the far edge.
        val lean = ((tap.dx.coerceIn(-MAX_LEAN, MAX_LEAN) * dx + tap.dy.coerceIn(-MAX_LEAN, MAX_LEAN) * dy) / distance) / 0.5
        return (base - TAP_WEIGHT * lean).coerceIn(MIN_NEIGHBOUR, 1.0)
    }

    private fun sharedPrefix(a: String, b: String): Int {
        var k = 0
        while (k < a.length && k < b.length && a[k] == b[k]) k++
        return k
    }

    companion object {
        private const val COST_WEIGHT = 4.0
        private const val PREFIX_BONUS = 0.3
        private const val NEIGHBOUR = 0.6
        private const val NEIGHBOUR_INWARD = 0.4
        private const val MIN_NEIGHBOUR = 0.15
        private const val TAP_WEIGHT = 0.4
        private const val MAX_LEAN = 0.75f
        private const val TRANSPOSITION = 0.6
        private const val DOUBLED_KEY = 0.5
        private const val DROPPED_DOUBLE = 0.2
        private const val DROPPED_VOWEL = 0.5
        private const val NEIGHBOUR_DISTANCE = 1.2
        private const val CENTRE_COLUMN = 4.5

        /** Key centres in key units: column (with the row stagger) and row. */
        private val KEY_POSITIONS: Map<Char, Pair<Double, Double>> = buildMap {
            listOf("qwertyuiop" to 0.0, "asdfghjkl" to 0.5, "zxcvbnm" to 1.5).forEachIndexed { row, (keys, indent) ->
                keys.forEachIndexed { column, key -> put(key, (column + indent) to row.toDouble()) }
            }
        }

        fun areNeighbours(a: Char, b: Char): Boolean {
            val p = KEY_POSITIONS[a] ?: return false
            val q = KEY_POSITIONS[b] ?: return false
            return a != b && hypot(p.first - q.first, p.second - q.second) < NEIGHBOUR_DISTANCE
        }

        // The same geometry as flat tables indexed by letter (a-z, then one slot
        // for anything else), for the per-keystroke scan in [scored].
        private const val KEYS = 27
        private const val NONE = -1
        private const val NO_LETTER = '\u0000'
        private fun keyIndex(c: Char): Int = if (c in 'a'..'z') c - 'a' else KEYS - 1
        private val KEY_COLUMN = DoubleArray(KEYS).also { for ((key, at) in KEY_POSITIONS) it[keyIndex(key)] = at.first }
        private val KEY_ROW = DoubleArray(KEYS).also { for ((key, at) in KEY_POSITIONS) it[keyIndex(key)] = at.second }
        private val NEIGHBOURS = BooleanArray(KEYS * KEYS).also {
            for (a in 'a'..'z') for (b in 'a'..'z') it[keyIndex(a) * KEYS + keyIndex(b)] = areNeighbours(a, b)
        }

        /** Substitution cost of two different letters when the tap position is unknown. */
        private val SUBSTITUTION = DoubleArray(KEYS * KEYS) { 1.0 }.also {
            for (typed in 'a'..'z') for (intended in 'a'..'z') {
                if (typed == intended) continue
                val from = KEY_POSITIONS.getValue(typed)
                val to = KEY_POSITIONS.getValue(intended)
                val dy = to.second - from.second
                if (hypot(to.first - from.first, dy) >= NEIGHBOUR_DISTANCE) continue
                it[keyIndex(typed) * KEYS + keyIndex(intended)] =
                    if (dy == 0.0 && abs(to.first - CENTRE_COLUMN) < abs(from.first - CENTRE_COLUMN)) NEIGHBOUR_INWARD else NEIGHBOUR
            }
        }
    }
}

/**
 * Where each letter of the word being typed was tapped, in memory only.
 * The keyboard records a tap only outside sensitive fields and while learning is
 * not paused; the trail is never written anywhere and holds at most one word's
 * worth of recent letters.
 */
object TapTrail {
    private const val MAX_LETTERS = 32
    private val letters = StringBuilder()
    private val offsets = ArrayList<TapOffset>()

    @Synchronized
    fun record(letter: Char, offset: TapOffset) {
        letters.append(letter.lowercaseChar())
        offsets.add(offset)
        if (letters.length > MAX_LETTERS) {
            letters.deleteCharAt(0)
            offsets.removeAt(0)
        }
    }

    @Synchronized
    fun clear() {
        letters.setLength(0)
        offsets.clear()
    }

    /** The taps behind [word], if its letters are exactly the most recent taps; otherwise null. */
    @Synchronized
    fun offsetsFor(word: String): List<TapOffset>? {
        val lower = word.lowercase()
        if (lower.isEmpty() || !letters.endsWith(lower)) return null
        return offsets.subList(offsets.size - lower.length, offsets.size).toList()
    }
}

/**
 * LAB-017: word → frequency rank (lower is more frequent), or -1 for a word the
 * dictionary lacks. LAB-022: an Int instead of Int?, so a lookup on the
 * per-keystroke path does not box the rank.
 */
internal fun interface WordRanks {
    operator fun get(word: String): Int
}

internal operator fun WordRanks.contains(word: String): Boolean = get(word) >= 0
