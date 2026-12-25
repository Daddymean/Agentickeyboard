package io.github.daddymean.agentickeyboard.bench

import io.github.daddymean.agentickeyboard.util.QuickAnswers
import org.junit.Test
import java.lang.management.ManagementFactory
import java.time.LocalDate

/** LAB-021 probe: allocation of QuickAnswers.answer per call on ordinary words, split by step. Prints, asserts nothing. */
class QuickAnswersAllocProbe {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val tid = Thread.currentThread().id
    private fun allocated(): Long = threads.getThreadAllocatedBytes(tid)
    private var sink = 0
    private val n = 50_000
    private fun measure(label: String, body: () -> Int) {
        repeat(20_000) { sink += body() }
        val a0 = allocated()
        for (i in 0 until n) sink += body()
        val a1 = allocated()
        println("LAB-021QA $label: ${"%.0f".format((a1 - a0).toDouble() / n)} B/call")
    }

    @Test
    fun probe() {
        val t = "see you at the gam"
        val today = LocalDate.of(2026, 12, 19)
        measure("answer(text)") { QuickAnswers.answer(t, today)?.label?.length ?: 0 }
        measure("LocalDate.now()") { LocalDate.now().dayOfMonth }
        measure("takeLastWhile word") { t.takeLastWhile { !it.isWhitespace() }.length }
        measure("word.lowercase") { t.takeLastWhile { !it.isWhitespace() }.lowercase().length }
        val re = Regex("""^(-?\d+(?:[.,]\d+)?)([a-zA-Z°/]+)$""")
        measure("regex find on word") { re.find("gam")?.value?.length ?: 0 }
        measure("dropLast+trimEnd") { t.dropLast(3).trimEnd().length }
        val ch = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)
        measure("conflated trySend String") { ch.trySend(t); 0 }
        class Req(val text: String, val gen: Int)
        val ch2 = kotlinx.coroutines.channels.Channel<Req>(kotlinx.coroutines.channels.Channel.CONFLATED)
        measure("conflated trySend Req") { ch2.trySend(Req(t, 1)); 0 }
    }
}
