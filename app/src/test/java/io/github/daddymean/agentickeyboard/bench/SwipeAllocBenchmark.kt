package io.github.daddymean.agentickeyboard.bench

import io.github.daddymean.agentickeyboard.util.SwipePoint
import io.github.daddymean.agentickeyboard.util.SwipeToTypeEngine
import org.junit.After
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.random.Random

/**
 * LAB-018 probe: what one swipe decode costs in time and in allocation, with the real
 * 10,000-word dictionary and a 150-word personal vocabulary like the keyboard's.
 *
 * Paths are the key centres of a real word, resampled the way finger moves arrive
 * (a point about every 0.15 key widths) with jitter. Two cases: the live preview, which
 * decodes every fourth point while a swipe is in flight with an unchanged vocabulary,
 * and the first decode after the vocabulary list changed (every committed word can
 * reorder it). Box JVM; allocation from the thread's own counter. Prints, asserts nothing.
 */
class SwipeAllocBenchmark {

    private fun raw(name: String): List<String> {
        val f = listOf(File("src/main/res/raw/$name.txt"), File("app/src/main/res/raw/$name.txt")).first { it.exists() }
        return f.readLines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The live preview's call: only the best word is shown. Edited by the experiment commit. */
    private fun previewWord(path: List<SwipePoint>, vocab: List<String>): String? =
        SwipeToTypeEngine.getBestSwipeWord(path, vocab)

    @After
    fun reset() = SwipeToTypeEngine.loadDictionary(emptyList())

    private fun fingerPath(word: String, rnd: Random): List<SwipePoint> {
        val keys = word.mapNotNull { SwipeToTypeEngine.keyCenters[it] }
        val out = ArrayList<SwipePoint>()
        for (i in 0 until keys.size - 1) {
            val a = keys[i]; val b = keys[i + 1]
            val steps = (kotlin.math.hypot(b.x - a.x, b.y - a.y) / 0.15f).toInt().coerceAtLeast(1)
            for (s in 0 until steps) {
                val t = s / steps.toFloat()
                out += SwipePoint(a.x + (b.x - a.x) * t + (rnd.nextFloat() - 0.5f) * 0.1f, a.y + (b.y - a.y) * t + (rnd.nextFloat() - 0.5f) * 0.1f)
            }
        }
        out += keys.last()
        return out
    }

    @Test
    fun benchmarkSwipeDecode() {
        val words = raw("wordlist")
        SwipeToTypeEngine.loadDictionary(words)
        val rnd = Random(7)
        val sample = words.filter { it.length in 4..9 && it.all { c -> c in 'a'..'z' } }.let { w -> (0 until 40).map { w[(it * 53) % w.size] } }
        val paths = sample.map { fingerPath(it, rnd) }.filter { it.size > 8 }
        val vocab = words.drop(200).take(150)
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val tid = Thread.currentThread().id

        // A growing path, every 4th point, same vocabulary. [preview] = the live preview's call;
        // otherwise the full ranked list, as the final decode on lift-off returns it.
        fun previewRun(measure: Boolean, preview: Boolean): Pair<LongArray, LongArray> {
            val ns = ArrayList<Long>(); val bytes = ArrayList<Long>()
            for (path in paths) {
                var n = 8
                while (n <= path.size) {
                    val prefix = path.subList(0, n).toList()
                    val a0 = mx.getThreadAllocatedBytes(tid); val t0 = System.nanoTime()
                    if (preview) previewWord(prefix, vocab) else SwipeToTypeEngine.getSwipeWordMatches(prefix, vocab)
                    val dt = System.nanoTime() - t0; val da = mx.getThreadAllocatedBytes(tid) - a0
                    if (measure) { ns += dt; bytes += da }
                    n += 4
                }
            }
            return ns.toLongArray() to bytes.toLongArray()
        }
        fun p(a: LongArray, q: Double) = a[((a.size - 1) * q).toInt()]
        fun report(name: String, preview: Boolean): String {
            repeat(2) { previewRun(false, preview) }
            val (ns, bytes) = previewRun(true, preview)
            ns.sort(); bytes.sort()
            return "$name ${ns.size} decodes: p50 ${"%.2f".format(p(ns, .5) / 1e6)} ms, p95 ${"%.2f".format(p(ns, .95) / 1e6)} ms, " +
                "alloc p50 ${p(bytes, .5) / 1024} KiB, p95 ${p(bytes, .95) / 1024} KiB"
        }
        val previewLine = report("live preview", true)
        val listLine = report("ranked list", false)

        // First decode after the vocabulary changed: a different vocabulary list each time.
        val rebuildNs = ArrayList<Long>(); val rebuildBytes = ArrayList<Long>()
        repeat(30) { k ->
            val changed = vocab.shuffled(Random(k))
            val a0 = mx.getThreadAllocatedBytes(tid); val t0 = System.nanoTime()
            SwipeToTypeEngine.getSwipeWordMatches(paths[0], changed)
            rebuildNs += System.nanoTime() - t0; rebuildBytes += mx.getThreadAllocatedBytes(tid) - a0
        }
        rebuildNs.sort(); rebuildBytes.sort()

        println(
            "LAB-018 swipe decode (box JVM, real dictionary, ${vocab.size} personal words): $previewLine; $listLine; " +
                "first decode after the vocabulary list changed: median ${"%.2f".format(rebuildNs[rebuildNs.size / 2] / 1e6)} ms, " +
                "alloc median ${rebuildBytes[rebuildBytes.size / 2] / 1024} KiB"
        )
    }
}
