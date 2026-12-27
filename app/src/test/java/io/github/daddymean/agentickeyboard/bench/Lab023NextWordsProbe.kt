package io.github.daddymean.agentickeyboard.bench

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.WordBigram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.management.ManagementFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Lab023NextWordsProbe {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private fun allocated(): Long = threads.allThreadIds.sumOf { threads.getThreadAllocatedBytes(it).coerceAtLeast(0) }

    @Test
    fun probe() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val repo = KeyboardRepository(db)
        val firsts = listOf("the", "fox", "dog", "river", "morning", "friends", "quick", "lazy")
        runBlocking {
            for (f in firsts) for ((j, s) in listOf("quick", "brown", "and", "runs", "over").withIndex()) {
                db.wordBigramDao().insert(WordBigram(f, s + if (j == 0) "" else "", count = 10 - j))
            }
        }
        val n = 2000
        fun measure(label: String, block: suspend (Int) -> Any?) {
            runBlocking { repeat(500) { block(it) } }
            val a0 = allocated(); val t0 = System.nanoTime()
            var sink = 0
            runBlocking { repeat(n) { sink += (block(it) as List<*>).size } }
            val a1 = allocated(); val t1 = System.nanoTime()
            println("LAB-023NW $label: ${(a1 - a0) / n} B/call, ${"%.1f".format((t1 - t0) / 1000.0 / n)} us/call (sink $sink)")
        }
        measure("repository.nextWords(hit)") { repo.nextWords(firsts[it % firsts.size], 3) }
        measure("repository.nextWords(miss)") { repo.nextWords("zzq" + (it % 7), 3) }
        measure("dao.nextWords(hit)") { db.wordBigramDao().nextWords(firsts[it % firsts.size], 3) }
        measure("repository.nextWords(hit) from Dispatchers.Default") { withContext(Dispatchers.Default) { repo.nextWords(firsts[it % firsts.size], 3) } }
        db.close()
    }
}
