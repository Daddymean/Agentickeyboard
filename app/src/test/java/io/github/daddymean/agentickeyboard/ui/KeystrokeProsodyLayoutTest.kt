package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.LearnedCorrection
import io.github.daddymean.agentickeyboard.ui.theme.MyApplicationTheme
import io.github.daddymean.agentickeyboard.util.KeystrokeTrail
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * LAB-015 slice 2, real keyboard: letter taps and the final backspace branch feed the
 * rhythm trail; the auto-correction undo backspace does not; space commits.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
class KeystrokeProsodyLayoutTest {

    @get:Rule val composeTestRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val viewModelStore = ViewModelStore()
    private var viewModelJob: Job? = null
    private var draft by mutableStateOf("")
    private var clock = 50_000L
    private lateinit var vm: KeyboardViewModel

    @After
    fun tearDown() {
        KeystrokeTrail.clear()
        composeTestRule.runOnIdle { viewModelStore.clear() }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            viewModelJob?.isCompleted != false
        }
        db.close()
    }

    private fun showKeyboard() {
        runBlocking { KeyboardRepository(db).insertCorrection(LearnedCorrection(typo = "teh", correction = "the")) }
        vm = KeyboardViewModel(KeyboardRepository(db))
        viewModelStore.put("keyboard", vm)
        viewModelJob = vm.viewModelScope.coroutineContext[Job]
        vm.prosodyClock = { clock += 150; clock }
        vm.onEditorStarted("com.example.app", "App", InputType.TYPE_CLASS_TEXT, 0)
        vm.setProsodyCaptureEnabled(true)
        composeTestRule.setContent {
            MyApplicationTheme {
                ProvideKeyboardMetrics(keyHeightScale = 1.15f) {
                    AgenticKeyboardLayout(
                        viewModel = vm,
                        inPlaygroundMode = true,
                        playgroundTextState = draft,
                        onPlaygroundTextChange = { draft = it },
                        onKeyPress = { draft += it },
                        onDelete = { draft = draft.dropLast(1) },
                    )
                }
            }
        }
        composeTestRule.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
            vm.learnedCorrections.value.isNotEmpty()
        }
    }

    private fun tap(c: Char) {
        composeTestRule.onNodeWithTag("key_$c").performTouchInput { down(center); advanceEventTime(40); up() }
        composeTestRule.waitForIdle()
    }

    private fun space() { composeTestRule.onNodeWithTag("key_space").performClick(); composeTestRule.waitForIdle() }
    private fun backspace() { composeTestRule.onNodeWithTag("key_backspace").performClick(); composeTestRule.waitForIdle() }

    private fun kinds() = KeystrokeTrail.snapshot().map { it.kind }

    @Test
    fun `letters record taps, a real backspace records one event, space commits a row`() {
        showKeyboard()
        "helo".forEach(::tap)
        assertEquals(List(4) { KeystrokeTrail.Kind.TAP }, kinds())
        backspace()
        assertEquals(KeystrokeTrail.Kind.BACKSPACE, kinds().last())
        "lo".forEach(::tap)
        assertEquals("hello", draft.lowercase())
        space()
        assertEquals(0, KeystrokeTrail.size())
        composeTestRule.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
            runBlocking { db.wordProsodyDao().get("hello") } != null
        }
        val row = runBlocking { db.wordProsodyDao().get("hello") }!!
        assertEquals(1.0, row.backspacesPerWordEma, 0.0)
    }

    @Test
    fun `the auto-correction undo backspace is not a rhythm event`() {
        showKeyboard()
        "teh".forEach(::tap)
        space() // learned rule: teh → the, undoable with one backspace
        assertEquals("the ", draft.lowercase())
        assertEquals(0, KeystrokeTrail.size())
        backspace() // undo restore, not a user correction
        assertEquals("teh ", draft.lowercase())
        assertEquals(0, KeystrokeTrail.size())
        backspace() // a real delete now
        assertEquals(listOf(KeystrokeTrail.Kind.BACKSPACE), kinds())
    }

    @Test
    fun `letter taps do not record rhythm while the StealthInk passphrase is focused`() {
        showKeyboard()
        composeTestRule.onNodeWithTag("toggle_ai_tools").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("action_stealth_ink").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        "abc".forEach(::tap)
        assertEquals(
            "passphrase capture must not feed the rhythm trail",
            0,
            KeystrokeTrail.size(),
        )
        assertEquals(
            "letters must stay in the passphrase buffer, not the editor",
            "",
            draft,
        )
        // Closing the panel restores rhythm capture on the next editor tap.
        composeTestRule.onNodeWithTag("action_stealth_ink").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        tap('h')
        assertEquals(listOf(KeystrokeTrail.Kind.TAP), kinds())
        assertTrue(draft.lowercase().endsWith("h"))
    }
}
