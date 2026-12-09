package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.util.KeyboardSettings
import io.github.daddymean.agentickeyboard.util.KeystrokeTrail
import io.github.daddymean.agentickeyboard.util.ProsodyFeatures
import io.github.daddymean.agentickeyboard.util.ProsodyCommitSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * LAB-015 slice 2: typing rhythm is written only where every other learning write is
 * allowed, only when the user turned capture on, and only for typed words.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeystrokeProsodyPrivacyTest {

    private val text = InputType.TYPE_CLASS_TEXT
    private lateinit var db: AppDatabase
    private lateinit var vm: KeyboardViewModel
    private var clock = 10_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        vm = KeyboardViewModel(KeyboardRepository(db))
        vm.prosodyClock = { clock }
        vm.onEditorStarted("com.example.chat", "Chat", text)
        vm.setProsodyCaptureEnabled(true)
    }

    @After
    fun tearDown() {
        KeystrokeTrail.clear()
        db.close()
    }

    private fun typeAndCommit(word: String, source: ProsodyCommitSource = ProsodyCommitSource.TYPED) {
        word.forEach { _ -> clock += 140; vm.onProsodyTap() }
        clock += 120
        vm.onWordCommitted(word)
        vm.onProsodyWordCommitted(word, source)
    }

    private fun rows(): Int = runBlocking { db.wordProsodyDao().count() }

    /** Lets launched writes land (Room runs them off the main thread). */
    private fun settle() {
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun assertNothingWritten() {
        settle()
        assertEquals(0, rows())
        assertNull(runBlocking { db.prosodyProfileDao().get() })
    }

    @Test
    fun `capture is off by default`() {
        val fresh = KeyboardViewModel(KeyboardRepository(db))
        assertFalse(fresh.isProsodyCaptureEnabled.value)
        fresh.prosodyClock = { clock }
        fresh.onEditorStarted("com.example.chat", "Chat", text)
        "hello".forEach { _ -> clock += 140; fresh.onProsodyTap() }
        fresh.onProsodyWordCommitted("hello", ProsodyCommitSource.TYPED)
        assertEquals(0, KeystrokeTrail.size())
        assertNothingWritten()
    }

    @Test
    fun `a typed word in a normal editor writes one rhythm row`() {
        typeAndCommit("hello")
        settle()
        assertEquals(1, rows())
        val row = runBlocking { db.wordProsodyDao().get("hello") }!!
        assertEquals(1, row.sampleCount)
        assertEquals((140.0 * 4 + 120.0) / 5, row.ikiMeanMs, 1e-9)
    }

    @Test
    fun `pause writes nothing, unpause resumes`() {
        vm.setLearningPaused(true)
        typeAndCommit("hello")
        assertNothingWritten()
        vm.setLearningPaused(false)
        typeAndCommit("hello")
        settle()
        assertEquals(1, rows())
    }

    @Test
    fun `capture toggle off writes nothing`() {
        vm.setProsodyCaptureEnabled(false)
        typeAndCommit("hello")
        assertNothingWritten()
    }

    @Test
    fun `password variants write nothing`() {
        listOf(
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        ).forEach { type ->
            vm.onEditorStarted("com.example.bank", "Bank", type)
            typeAndCommit("hunter")
            assertEquals(0, KeystrokeTrail.size())
        }
        assertNothingWritten()
    }

    @Test
    fun `incognito editor writes nothing`() {
        vm.onEditorStarted("com.example.browser", "Browser", text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        typeAndCommit("hello")
        assertNothingWritten()
    }

    @Test
    fun `otp and card hints write nothing`() {
        vm.onEditorStarted("com.example.bank", "Bank", text, hints = listOf("One-time code"))
        typeAndCommit("hello")
        vm.onEditorStarted("com.example.shop", "Shop", text, hints = listOf("Card number"))
        typeAndCommit("hello")
        assertNothingWritten()
    }

    @Test
    fun `twin privacy block writes nothing`() {
        vm.applyTwinPrivacyBlock(true)
        typeAndCommit("hello")
        assertNothingWritten()
    }

    @Test
    fun `pausing after the outer gate but before the write writes nothing`() {
        "hello".forEach { _ -> clock += 140; vm.onProsodyTap() }
        clock += 120
        // Commit from a background thread: the launched write is posted to the (paused)
        // main looper, so the pause below lands between the outer gate and the write.
        val t = Thread {
            vm.onWordCommitted("hello")
            vm.onProsodyWordCommitted("hello", ProsodyCommitSource.TYPED)
        }
        t.start(); t.join()
        vm.setLearningPaused(true)
        assertNothingWritten()
        // The same in-coroutine re-check now guards the vocabulary write too.
        assertNull(runBlocking { db.userVocabularyDao().getWord("hello") })
    }

    @Test
    fun `swipe and suggestion commits never create samples`() {
        typeAndCommit("hello", ProsodyCommitSource.SWIPE)
        typeAndCommit("world", ProsodyCommitSource.SUGGESTION)
        assertEquals(0, KeystrokeTrail.size())
        assertNothingWritten()
    }

    @Test
    fun `stop words and short words store no rhythm`() {
        typeAndCommit("the")
        typeAndCommit("ok")
        assertNothingWritten()
    }

    @Test
    fun `editor start and new session drop an in-flight trail`() {
        "hel".forEach { _ -> clock += 140; vm.onProsodyTap() }
        assertEquals(3, KeystrokeTrail.size())
        vm.onEditorStarted("com.example.other", "Other", text)
        assertEquals(0, KeystrokeTrail.size())
        "hel".forEach { _ -> clock += 140; vm.onProsodyTap() }
        vm.onNewInputSession()
        assertEquals(0, KeystrokeTrail.size())
        vm.onProsodyWordCommitted("hello", ProsodyCommitSource.TYPED)
        assertNothingWritten()
    }

    @Test
    fun `backspace adds a timing event and the row keeps no deleted letters`() {
        "helo".forEach { _ -> clock += 140; vm.onProsodyTap() }
        clock += 300; vm.onProsodyBackspace()
        "lo".forEach { _ -> clock += 140; vm.onProsodyTap() }
        clock += 120
        vm.onProsodyWordCommitted("hello", ProsodyCommitSource.TYPED)
        settle()
        val row = runBlocking { db.wordProsodyDao().get("hello") }!!
        assertEquals(1.0, row.backspacesPerWordEma, 0.0)
        assertEquals(400.0, row.lastCorrectionEmaMs, 0.0)
        // The only text in the table is the learned word itself.
        db.openHelper.readableDatabase.query("SELECT * FROM word_prosody").use { c ->
            c.moveToFirst()
            for (i in 0 until c.columnCount) {
                if (c.getType(i) == android.database.Cursor.FIELD_TYPE_STRING) assertEquals("word", c.getColumnName(i))
            }
        }
    }

    @Test
    fun `turning capture off deletes stored rhythm`() {
        typeAndCommit("xylophone")
        settle()
        assertEquals(1, rows())
        assertNotNull(runBlocking { db.prosodyProfileDao().get() })
        vm.setProsodyCaptureEnabled(false)
        settle()
        assertFalse(vm.isProsodyCaptureEnabled.value)
        assertEquals(0, rows())
        assertNull(runBlocking { db.prosodyProfileDao().get() })
        // Vocabulary is not consent for rhythm and stays (LAB-016: written when the queue flushes).
        vm.flushLearningNow()
        settle()
        assertNotNull(runBlocking { KeyboardRepository(db).getWord("xylophone") })
    }

    @Test
    fun `clearing learned vocabulary also clears rhythm`() {
        typeAndCommit("xylophone")
        settle()
        assertEquals(1, rows())
        vm.clearVocabulary()
        settle()
        assertEquals(0, rows())
        assertNull(runBlocking { db.prosodyProfileDao().get() })
        assertNull(runBlocking { KeyboardRepository(db).getWord("xylophone") })
    }

    @Test
    fun `startup and log-retention changes leave rhythm older than the writing-log window`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = KeyboardSettings(context)
        settings.logRetentionDays = 30
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val features = ProsodyFeatures(
            ikiMeanMs = 100.0, ikiMedianMs = 100.0, ikiP90Ms = 100.0, ikiM2 = 0.0, nIntervals = 3,
            burstShare = 0.0, hesitateShare = 0.0, pauseBeforeMs = 300, backspaces = 0,
            lastCorrectionMs = -1, durationMs = 600, ikiBinCounts = List(16) { 0 },
        )
        runBlocking {
            val repo = KeyboardRepository(db)
            repo.recordWordUsage("stale")
            repo.recordWordUsage("fresh")
            repo.recordWordProsody("stale", features, now = now - 40 * day)
            repo.recordWordProsody("fresh", features, now = now - 2 * day)
        }
        val started = KeyboardViewModel(KeyboardRepository(db), settings)
        settle()
        // Keith: rhythm lives as long as the learned word, not the log window.
        assertNotNull(runBlocking { KeyboardRepository(db).getWordProsody("stale") })
        assertNotNull(runBlocking { KeyboardRepository(db).getWordProsody("fresh") })
        started.setLogRetentionDays(7)
        settle()
        assertNotNull(runBlocking { KeyboardRepository(db).getWordProsody("stale") })
        assertNotNull(runBlocking { KeyboardRepository(db).getWordProsody("fresh") })
        assertNotNull(runBlocking { KeyboardRepository(db).getWord("stale") })
    }
}
