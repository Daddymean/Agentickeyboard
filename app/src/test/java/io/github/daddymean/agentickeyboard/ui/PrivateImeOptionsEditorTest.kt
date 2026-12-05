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
 * A field that only sets the pre-Oreo privateImeOptions noPersonalizedLearning
 * token (no IME flag) is treated as sensitive: no rewrites, no vocabulary or
 * typo learning, no keystroke-prosody capture. The next ordinary editor, and a
 * field that only asks to hide the microphone (`nm`), behave normally.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrivateImeOptionsEditorTest {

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

    @Test
    fun `privateImeOptions noPersonalizedLearning blocks learning and rewrites`() {
        vm.onEditorStarted(
            "com.android.chrome",
            "Chrome",
            text,
            0,
            emptyList(),
            "com.google.android.inputmethod.latin.noPersonalizedLearning"
        )
        assertTrue(vm.isSensitiveField.value)
        assertNull(vm.resolveWordCommit("teh"))
        assertNull(vm.resolveWordCommit("brb"))
        assertFalse(vm.allowsSmartSpaceRewrites())
        typeWord("secret")
        assertEquals(0, KeystrokeTrail.size())
        settle()
        assertEquals(0, rhythmRows())
    }

    @Test
    fun `the next ordinary editor restores learning`() {
        vm.onEditorStarted("com.android.chrome", "Chrome", text, 0, emptyList(), "noPersonalizedLearning")
        assertTrue(vm.isSensitiveField.value)

        vm.onNewInputSession()
        vm.onEditorStarted("com.example.chat", "Chat", text)
        assertFalse(vm.isSensitiveField.value)
        assertEquals("the", vm.resolveWordCommit("teh")?.replacement)
        typeWord("hello")
        settle()
        assertEquals(1, rhythmRows())
    }

    @Test
    fun `nm alone does not block learning`() {
        vm.onEditorStarted("com.example.search", "Search", text, 0, emptyList(), "nm")
        assertFalse(vm.isSensitiveField.value)
        assertEquals("the", vm.resolveWordCommit("teh")?.replacement)
        typeWord("query")
        settle()
        assertEquals(1, rhythmRows())
    }
}
