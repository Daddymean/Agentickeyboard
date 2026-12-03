package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.LearnedCorrection
import io.github.daddymean.agentickeyboard.db.ShortcutTemplate
import io.github.daddymean.agentickeyboard.util.KeystrokeTrail
import io.github.daddymean.agentickeyboard.util.ProsodyCommitSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Terminal key row, slice 1 (privacy-relevant): a terminal editor (TYPE_NULL, or Termux
 * and similar by package) is handled as a sensitive field. With rhythm capture on and
 * real seeded rules, nothing is learned, nothing is rewritten and no timing is kept;
 * the row shows; sticky Ctrl never leaks into the next editor; and the next ordinary
 * editor behaves normally again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TerminalFieldLearningTest {

    private val text = InputType.TYPE_CLASS_TEXT
    private lateinit var db: AppDatabase
    private lateinit var vm: KeyboardViewModel
    private var clock = 10_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val repository = KeyboardRepository(db)
        runBlocking {
            repository.insertCorrection(LearnedCorrection(typo = "teh", correction = "the"))
            repository.insertShortcut(ShortcutTemplate(shortcut = "brb", template = "be right back"))
        }
        vm = KeyboardViewModel(repository)
        vm.prosodyClock = { clock }
        val deadline = System.currentTimeMillis() + 5_000
        while (vm.learnedCorrections.value.isEmpty() || vm.shortcuts.value.isEmpty()) {
            check(System.currentTimeMillis() < deadline) { "seeded rules never reached the view model" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        vm.setProsodyCaptureEnabled(true)
    }

    @After
    fun tearDown() {
        KeystrokeTrail.clear()
        db.close()
    }

    private fun typeWord(word: String) {
        word.forEach { _ -> clock += 140; vm.onProsodyTap() }
        clock += 120
        vm.onWordCommitted(word)
        vm.onProsodyWordCommitted(word, ProsodyCommitSource.TYPED)
    }

    private fun settle() = repeat(20) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }

    private fun rhythmRows(): Int = runBlocking { db.wordProsodyDao().count() }

    private fun assertTerminalBlocked() {
        assertTrue(vm.isSensitiveField.value)
        assertTrue(vm.isTerminalField.value)
        assertTrue(vm.terminalRowVisible.value)
        // No autocorrect, shortcut expansion or smart-space rewrite.
        assertNull(vm.resolveWordCommit("teh"))
        assertNull(vm.resolveWordCommit("brb"))
        assertFalse(vm.allowsSmartSpaceRewrites())
        // No typing-rhythm capture, no per-key timing kept.
        typeWord("kubectl")
        assertEquals(0, KeystrokeTrail.size())
        settle()
        assertEquals(0, rhythmRows())
    }

    @Test
    fun `ordinary editor still learns and rewrites (control)`() {
        vm.onEditorStarted("com.example.chat", "Chat", text)
        assertFalse(vm.isSensitiveField.value)
        assertFalse(vm.isTerminalField.value)
        assertFalse(vm.terminalRowVisible.value)
        assertEquals("the", vm.resolveWordCommit("teh")?.replacement)
        typeWord("hello")
        settle()
        assertEquals(1, rhythmRows())
    }

    @Test
    fun `TYPE_NULL editor blocks all learning and shows the row`() {
        vm.onEditorStarted("com.example.shell", "Shell", InputType.TYPE_NULL)
        assertTerminalBlocked()
    }

    @Test
    fun `Termux is blocked even with a text input type`() {
        vm.onEditorStarted("com.termux", "Termux", text)
        assertTerminalBlocked()
    }

    @Test
    fun `the next ordinary editor restores normal behaviour`() {
        vm.onEditorStarted("com.termux", "Termux", InputType.TYPE_NULL)
        assertTerminalBlocked()

        vm.onNewInputSession()
        vm.onEditorStarted("com.example.chat", "Chat", text)
        assertFalse(vm.isSensitiveField.value)
        assertFalse(vm.isTerminalField.value)
        assertFalse(vm.terminalRowVisible.value)
        assertEquals("the", vm.resolveWordCommit("teh")?.replacement)
    }

    @Test
    fun `the manual setting shows the row without making a field sensitive`() {
        vm.onEditorStarted("com.example.chat", "Chat", text)
        assertFalse(vm.terminalRowVisible.value)

        vm.setTerminalRowEnabled(true)
        assertTrue(vm.terminalRowVisible.value)
        assertFalse(vm.isSensitiveField.value)
        assertFalse(vm.isTerminalField.value)

        vm.setTerminalRowEnabled(false)
        assertFalse(vm.terminalRowVisible.value)
    }

    @Test
    fun `turning the row setting off cannot weaken the terminal block`() {
        vm.setTerminalRowEnabled(false)
        vm.onEditorStarted("com.termux", "Termux", InputType.TYPE_NULL)
        assertTerminalBlocked() // row still shows: a terminal always shows it
    }

    @Test
    fun `sticky Ctrl is one-shot and never carries to another editor`() {
        vm.onEditorStarted("com.termux", "Termux", InputType.TYPE_NULL)
        assertFalse(vm.terminalCtrlArmed.value)

        vm.toggleTerminalCtrl()
        assertTrue(vm.terminalCtrlArmed.value)
        assertTrue(vm.consumeTerminalCtrl())
        assertFalse(vm.terminalCtrlArmed.value)
        assertFalse(vm.consumeTerminalCtrl())

        vm.toggleTerminalCtrl()
        vm.onEditorStarted("com.termux", "Termux", InputType.TYPE_NULL)
        assertFalse(vm.terminalCtrlArmed.value)
        assertFalse(vm.consumeTerminalCtrl())
    }

    @Test
    fun `Ctrl is dropped when the row is hidden`() {
        vm.onEditorStarted("com.example.chat", "Chat", text)
        vm.setTerminalRowEnabled(true)
        vm.toggleTerminalCtrl()
        assertTrue(vm.terminalCtrlArmed.value)
        vm.setTerminalRowEnabled(false)
        assertFalse(vm.terminalCtrlArmed.value)
    }
}
