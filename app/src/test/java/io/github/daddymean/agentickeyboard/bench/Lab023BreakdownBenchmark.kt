package io.github.daddymean.agentickeyboard.bench

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.UserVocabulary
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.ui.KeyboardViewModel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.lang.management.ManagementFactory

/**
 * LAB-021 probe: what one keystroke costs the ViewModel path (setInputText -> predictive
 * suggestions, proofread scheduling), with the suggestion computation included. Types a
 * paragraph letter by letter through KeyboardViewModel.setInputText, the call the IME makes
 * from onUpdateSelection, on a database with 5,000 learned words. The prefixes are built
 * before measuring so the harness itself allocates nothing per key. Also splits the bytes
 * allocated on the calling (main) thread inside setInputText itself from the rest.
 * Box JVM, Robolectric. Prints, asserts nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Lab023BreakdownBenchmark {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private fun allocated(): Long = threads.allThreadIds.sumOf { threads.getThreadAllocatedBytes(it).coerceAtLeast(0) }
    private fun cpuNs(): Long = threads.allThreadIds.sumOf { threads.getThreadCpuTime(it).coerceAtLeast(0) }
    private val mainId = Thread.currentThread().id
    private fun mainAlloc(): Long = threads.getThreadAllocatedBytes(mainId)

    @Test
    fun benchmarkKeystrokePath() {
        val previousOnDeviceAi = GeminiManager.onDeviceAi
        GeminiManager.onDeviceAi = null
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Own in-memory database, for the same reason as VocabularyRecompositionBenchmark.
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val list = File(listOf("src/main/res/raw/wordlist.txt", "app/src/main/res/raw/wordlist.txt").first { File(it).exists() })
            .readLines().map { it.trim() }.filter { it.length in 3..12 && it.all { c -> c in 'a'..'z' } }
        val ranks = 5_000
        val vocab = (0 until ranks).map { if (it < list.size) list[it] else list[it % list.size] + "q$it" }
        runBlocking { db.userVocabularyDao().insertWords(vocab.mapIndexed { i, w -> UserVocabulary(w, count = maxOf(1, 20_000 / (i + 1)), lastUsed = 1L) }) }
        val vm = KeyboardViewModel(KeyboardRepository(db))
        fun pump() { shadowOf(Looper.getMainLooper()).idle() }
        val text = ("the quick brown fox jumps over the lazy dog and then runs toward teh river becuase it wants " +
            "to see waht happens when peolpe type recieve seperate occassion tomorrow morning with friends ").repeat(3)
        val prefixes = Array(text.length + 1) { text.substring(0, it) }
        val perKey = LongArray(prefixes.size)
        try {
            runBlocking { delay(300); pump() }
            fun typeAll(measure: Boolean): Int {
                var keys = 0
                for (n in 1..text.length) {
                    val b0 = if (measure) mainAlloc() else 0L
                    vm.setInputText(prefixes[n])
                    if (measure) perKey[n] = mainAlloc() - b0
                    keys++
                    runBlocking { delay(3) }; pump()
                }
                vm.setInputText(""); runBlocking { delay(50) }; pump()
                return keys
            }
            typeAll(false) // warm
            val ids0 = threads.allThreadIds.associateWith { threads.getThreadAllocatedBytes(it) }
            val a0 = allocated(); val m0 = mainAlloc(); val c0 = cpuNs(); val t0 = System.nanoTime()
            val keys = typeAll(true)
            val a1 = allocated(); val m1 = mainAlloc(); val c1 = cpuNs(); val t1 = System.nanoTime()
            val byThread = HashMap<String, Long>()
            for (id in threads.allThreadIds) {
                val d = threads.getThreadAllocatedBytes(id) - (ids0[id] ?: 0L)
                if (d > 0) byThread[threads.getThreadInfo(id)?.threadName ?: "$id"] = d
            }
            byThread.entries.sortedByDescending { it.value }.take(6).forEach { println("LAB-021THREAD ${it.value * 1 / keys} B/key  ${it.key}") }
            val sorted = perKey.drop(1).sorted()
            println(
                "LAB-021MAIN bytes allocated on the calling thread inside setInputText: " +
                    "p50 ${sorted[sorted.size / 2]} B, p90 ${sorted[sorted.size * 9 / 10]} B, mean ${perKey.sum() / keys} B; " +
                    "calling thread total ${(m1 - m0) / keys} B/key"
            )
            val byEnd = HashMap<String, LongArray>()
            for (n in 1..text.length) {
                val p = prefixes[n]
                val kind = if (p.last().isWhitespace()) "space" else if (p.last().isLetter()) "letter" else "other"
                val arr = byEnd.getOrPut(kind) { LongArray(2) }; arr[0] += perKey[n]; arr[1]++
            }
            byEnd.forEach { (k, v) -> println("LAB-021MAIN inside setInputText, key typed is a $k: ${v[0] / v[1]} B/key over ${v[1]}") }
            println(
                "LAB-021 keystroke path ($keys keystrokes, ViewModel only, Robolectric box JVM): " +
                    "allocated ${"%.2f".format((a1 - a0) / 1024.0 / keys)} KiB/keystroke all threads, " +
                    "CPU all threads ${"%.3f".format((c1 - c0) / 1e6 / keys)} ms/keystroke, " +
                    "wall ${"%.2f".format((t1 - t0) / 1e6 / keys)} ms/keystroke incl. 3 ms wait"
            )
        } finally {
            vm.viewModelScope.cancel(); pump()
            GeminiManager.onDeviceAi = previousOnDeviceAi
        }
    }

    private var ids = LongArray(0); private var names = arrayOfNulls<String>(0)
    private var b0 = LongArray(0); private var b1 = LongArray(0); private var b2 = LongArray(0)
    private fun refreshIds() { ids = threads.allThreadIds; names = Array(ids.size) { group(threads.getThreadInfo(ids[it])?.threadName ?: "x") } }
    private fun snap2(): LongArray { refreshIds(); return LongArray(ids.size) { threads.getThreadAllocatedBytes(ids[it]) } }
    private fun snapInto(dst: LongArray) { for (i in ids.indices) dst[i] = threads.getThreadAllocatedBytes(ids[i]) }
    private fun group(nm: String) = if (nm.startsWith("arch_disk_io")) "arch_disk_io_*" else if (nm.startsWith("DefaultDispatcher")) "DefaultDispatcher-worker" else nm
    private fun addDelta(m: HashMap<String, Long>, from: LongArray, to: LongArray) {
        for (i in ids.indices) { val d = to[i] - from[i]; if (d > 0) { val kk = names[i]!!; m[kk] = (m[kk] ?: 0) + d } }
    }

    @Test
    fun breakdown() {
        val variant = System.getProperty("lab023.variant") ?: "base"
        println("LAB-023VAR variant=$variant")
        val previousOnDeviceAi = GeminiManager.onDeviceAi
        GeminiManager.onDeviceAi = null
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val list = File(listOf("src/main/res/raw/wordlist.txt", "app/src/main/res/raw/wordlist.txt").first { File(it).exists() })
            .readLines().map { it.trim() }.filter { it.length in 3..12 && it.all { c -> c in 'a'..'z' } }
        val vocab = (0 until 5_000).map { if (it < list.size) list[it] else list[it % list.size] + "q$it" }
        runBlocking { db.userVocabularyDao().insertWords(vocab.mapIndexed { i, w -> UserVocabulary(w, count = maxOf(1, 20_000 / (i + 1)), lastUsed = 1L) }) }
        val vm = KeyboardViewModel(KeyboardRepository(db))
        fun pump() { shadowOf(Looper.getMainLooper()).idle() }
        val text = ("the quick brown fox jumps over the lazy dog and then runs toward teh river becuase it wants " +
            "to see waht happens when peolpe type recieve seperate occassion tomorrow morning with friends ").repeat(3)
        val prefixes = Array(text.length + 1) { text.substring(0, it) }
        try {
            runBlocking { delay(300); pump() }
            fun typeAll(measure: Boolean, inside: MutableMap<String, HashMap<String, Long>>, after: MutableMap<String, HashMap<String, Long>>, counts: MutableMap<String, Int>) {
                for (n in 1..text.length) {
                    val k = if (prefixes[n].last().isWhitespace()) "space" else "letter"
                    if (measure) { refreshIds(); if (b0.size < ids.size) { b0 = LongArray(ids.size); b1 = LongArray(ids.size); b2 = LongArray(ids.size) }; snapInto(b0) }
                    vm.setInputText(prefixes[n])
                    if (measure) snapInto(b1)
                    runBlocking { delay(3) }; pump()
                    if (measure) {
                        snapInto(b2)
                        val s0 = b0; val s1 = b1; val s2 = b2
                        counts[k] = (counts[k] ?: 0) + 1
                        addDelta(inside.getOrPut(k) { HashMap() }, s0!!, s1!!)
                        addDelta(after.getOrPut(k) { HashMap() }, s1!!, s2)
                    }
                }
                vm.setInputText(""); runBlocking { delay(50) }; pump()
            }
            val d1 = HashMap<String, HashMap<String, Long>>(); val d2 = HashMap<String, HashMap<String, Long>>(); val d3 = HashMap<String, Int>()
            typeAll(false, d1, d2, d3)
            typeAll(false, d1, d2, d3)
            val ins = HashMap<String, HashMap<String, Long>>(); val aft = HashMap<String, HashMap<String, Long>>(); val cnt = HashMap<String, Int>()
            typeAll(true, ins, aft, cnt)
            val total = cnt.values.sum()
            for (k in ins.keys) {
                val c = cnt[k]!!
                println("LAB-023BD $k keys=$c share=${"%.3f".format(c.toDouble()/total)}")
                for ((t, v) in ins[k]!!.entries.sortedByDescending { it.value }) println("LAB-023BD   $k inside setInputText  $t: ${v / c} B/key")
                for ((t, v) in (aft[k] ?: HashMap()).entries.sortedByDescending { it.value }) println("LAB-023BD   $k after (delay+idle) $t: ${v / c} B/key")
                val sum = ins[k]!!.values.sum() + (aft[k]?.values?.sum() ?: 0)
                println("LAB-023BD   $k total ${sum / c} B/key")
            }
            val grand = ins.values.sumOf { it.values.sum() } + aft.values.sumOf { it.values.sum() }
            println("LAB-023BD all keys ${grand / total} B/key (${"%.2f".format(grand / 1024.0 / total)} KiB)")
            val h0 = allocated(); repeat(200) { runBlocking { delay(3) }; pump() }; val h1 = allocated()
            println("LAB-023BD harness delay(3)+idle with no keystroke: ${(h1 - h0) / 200} B per iteration")
            refreshIds()
            run { val x0 = snap2(); repeat(200) { runBlocking { delay(3) } }; val x1 = snap2(); val m = HashMap<String, Long>(); addDelta(m, x0, x1); println("LAB-023BD harness delay(3) only: " + m.entries.joinToString { it.key + "=" + it.value / 200 }) }
            run { val x0 = snap2(); repeat(200) { pump() }; val x1 = snap2(); val m = HashMap<String, Long>(); addDelta(m, x0, x1); println("LAB-023BD harness idle only: " + m.entries.joinToString { it.key + "=" + it.value / 200 }) }
            run { val x0 = snap2(); repeat(200) { runBlocking { delay(3) }; pump() }; val x1 = snap2(); val m = HashMap<String, Long>(); addDelta(m, x0, x1); println("LAB-023BD harness delay+idle: " + m.entries.joinToString { it.key + "=" + it.value / 200 }) }
        } finally {
            vm.viewModelScope.cancel(); pump()
            GeminiManager.onDeviceAi = previousOnDeviceAi
        }
    }
}
