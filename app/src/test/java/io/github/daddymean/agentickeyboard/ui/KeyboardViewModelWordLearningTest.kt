package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.WordLearningQueue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** LAB-016: committed words are queued, written together after a short wait, and gated as before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardViewModelWordLearningTest {
    private lateinit var db: AppDatabase
    private lateinit var vm: KeyboardViewModel

    @Before
    fun setUp() {
        WordLearningQueue.resetForTests()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        vm = KeyboardViewModel(KeyboardRepository(db))
    }

    @After
    fun tearDown() {
        db.close()
        WordLearningQueue.resetForTests()
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun waitFor(what: String, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!cond()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what" }
            idle(); Thread.sleep(10)
        }
    }

    @Test
    fun `words wait in memory, then one timer writes them with their pairs`() {
        vm.onEditorStarted("com.example.chat", "Chat", InputType.TYPE_CLASS_TEXT)
        vm.onWordCommitted("hello"); vm.onWordCommitted("world"); vm.onWordCommitted("hello")
        idle(1_000)
        assertEquals("nothing is written inside the wait", 0, runBlocking { db.userVocabularyDao().count() })
        assertEquals(4, WordLearningQueue.pendingCount) // words hello and world, pairs hello>world and world>hello
        idle(KeyboardViewModel.LEARNING_FLUSH_DELAY_MS)
        waitFor("the flush") { runBlocking { db.userVocabularyDao().getWord("hello") } != null }
        assertEquals(2, runBlocking { db.userVocabularyDao().getWord("hello")!!.count })
        assertNotNull(runBlocking { db.userVocabularyDao().getWord("world") })
        assertEquals(2, runBlocking { db.wordBigramDao().count() }) // hello>world, world>hello
        assertEquals(0, WordLearningQueue.pendingCount)
    }

    @Test
    fun `hiding the keyboard writes at once`() {
        vm.onEditorStarted("com.example.chat", "Chat", InputType.TYPE_CLASS_TEXT)
        vm.onWordCommitted("hello")
        vm.flushLearningNow()
        waitFor("the flush") { runBlocking { db.userVocabularyDao().getWord("hello") } != null }
    }

    @Test
    fun `a sensitive field queues and writes nothing`() {
        vm.onEditorStarted("com.example.login", "Login", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        vm.onWordCommitted("hunter"); vm.onWordCommitted("hunter")
        assertEquals(0, WordLearningQueue.pendingCount)
        vm.flushLearningNow()
        idle(KeyboardViewModel.LEARNING_FLUSH_DELAY_MS + 1_000)
        Thread.sleep(100); idle()
        assertNull(runBlocking { db.userVocabularyDao().getWord("hunter") })
        assertEquals(0, runBlocking { db.wordBigramDao().count() })
    }

    @Test
    fun `many waiting words are written without waiting for the timer`() {
        vm.onEditorStarted("com.example.chat", "Chat", InputType.TYPE_CLASS_TEXT)
        repeat(KeyboardViewModel.LEARNING_FLUSH_MAX_PENDING) { vm.onWordCommitted("word" + "abcdefghijklmnopqrstuvwxyzabcdefghij"[it].toString().repeat(3)) }
        waitFor("the size-triggered flush") { runBlocking { db.userVocabularyDao().count() } > 0 }
    }

    @Test
    fun `pausing learning drops what is waiting and nothing is written later`() {
        vm.onEditorStarted("com.example.chat", "Chat", InputType.TYPE_CLASS_TEXT)
        vm.onWordCommitted("quokka"); vm.onWordCommitted("wombat")
        vm.setLearningPaused(true)
        assertEquals(0, WordLearningQueue.pendingCount)
        vm.flushLearningNow()
        idle(KeyboardViewModel.LEARNING_FLUSH_DELAY_MS + 1_000)
        Thread.sleep(100); idle()
        assertNull(runBlocking { db.userVocabularyDao().getWord("quokka") })
        assertEquals(0, runBlocking { db.wordBigramDao().count() })
    }

    @Test
    fun `entering a sensitive field before the write drops what is waiting`() {
        vm.onEditorStarted("com.example.chat", "Chat", InputType.TYPE_CLASS_TEXT)
        vm.onWordCommitted("quokka")
        // The timer fires after the field changed (no onFinishInput flush in between).
        vm.onEditorStarted("com.example.login", "Login", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        idle(KeyboardViewModel.LEARNING_FLUSH_DELAY_MS + 1_000)
        Thread.sleep(100); idle()
        assertNull(runBlocking { db.userVocabularyDao().getWord("quokka") })
        assertEquals(0, WordLearningQueue.pendingCount)
    }
}
