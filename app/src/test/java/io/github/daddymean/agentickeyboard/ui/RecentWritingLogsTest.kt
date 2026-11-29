package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.WritingLog
import io.github.daddymean.agentickeyboard.network.GeminiManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The IME used to share the unbounded writing_logs table Eagerly, so every
 * retained row (default 30 days) lived in the keyboard process heap. The
 * persona and VoiceMatch paths only read a short recent window.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecentWritingLogsTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: KeyboardRepository
    private lateinit var vm: KeyboardViewModel
    private val previousOnDeviceAi = GeminiManager.onDeviceAi

    @Before
    fun setUp() {
        GeminiManager.onDeviceAi = null
        AppDatabase.resetForTests()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = KeyboardRepository(db)
        vm = KeyboardViewModel(repository)
    }

    @After
    fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        GeminiManager.onDeviceAi = previousOnDeviceAi
        db.close()
        AppDatabase.resetForTests()
    }

    @Test
    fun repositoryRecentLogs_isBoundedAndKeepsNewest() = runBlocking {
        val limit = KeyboardViewModel.RECENT_LOG_LIMIT
        val total = limit + 20
        repository.insertLogs((1..total).map { i ->
            WritingLog(
                originalText = "row $i",
                sentiment = "Casual",
                toneScore = 0.5f,
                wordCount = 2,
                timestamp = i.toLong()
            )
        })

        val recent = repository.recentLogs(limit).first()
        val all = repository.allLogs.first()
        assertEquals(total, all.size)
        assertEquals(limit, recent.size)
        assertEquals(
            (total downTo (total - limit + 1)).map { "row $it" },
            recent.map { it.originalText }
        )
        assertEquals("row $total", all.first().originalText)
        assertEquals("row 1", all.last().originalText)
    }

    @Test
    fun viewModelRecentLogs_eagerWindowDropsOlderRows() = runBlocking {
        val limit = KeyboardViewModel.RECENT_LOG_LIMIT
        val total = limit + 10
        repository.insertLogs((1..total).map { i ->
            WritingLog(
                originalText = "row $i",
                sentiment = "Casual",
                toneScore = 0.5f,
                wordCount = 2,
                timestamp = i.toLong()
            )
        })
        awaitRecentSize(limit)
        assertEquals("row $total", vm.recentLogs.value.first().originalText)
        assertFalse(vm.recentLogs.value.any { it.originalText == "row 1" })
        // The full history flow is WhileSubscribed, so .value stays empty
        // unless the Style Hub collects it.
        assertTrue(vm.logs.value.isEmpty())
    }

    @Test
    fun effectivePersona_usesRecentWindowNotOlderMajority() = runBlocking {
        val limit = KeyboardViewModel.RECENT_LOG_LIMIT
        // 100 older Professional rows would dominate an unbounded history.
        // 40 newer Casual rows make the recent window majority Casual.
        repository.insertLogs((1..100).map { i ->
            WritingLog(
                originalText = "old $i",
                sentiment = "Professional",
                toneScore = 0.5f,
                wordCount = 2,
                timestamp = i.toLong()
            )
        } + (101..140).map { i ->
            WritingLog(
                originalText = "new $i",
                sentiment = "Casual",
                toneScore = 0.5f,
                wordCount = 2,
                timestamp = i.toLong()
            )
        })
        awaitRecentSize(limit)
        assertEquals("Casual", vm.effectivePersona())
        val recent = vm.recentLogs.value
        assertEquals(40, recent.count { it.sentiment == "Casual" })
        assertEquals(limit - 40, recent.count { it.sentiment == "Professional" })
    }

    private fun awaitRecentSize(expected: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (vm.recentLogs.value.size != expected) {
            check(System.currentTimeMillis() < deadline) {
                "recentLogs stayed at ${vm.recentLogs.value.size} instead of $expected"
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
