package io.github.daddymean.agentickeyboard.learned

import android.content.Context
import android.os.Looper
import android.text.InputType
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.AppPersona
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.ShortcutTemplate
import io.github.daddymean.agentickeyboard.ui.KeyboardViewModel
import io.github.daddymean.agentickeyboard.util.KeyboardSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** KEYBOARD-047 review fixes that live in the ViewModel: one-time starter rules, live per-app style delete. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardLearnedViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var repo: KeyboardRepository
    private lateinit var settings: KeyboardSettings
    private val made = mutableListOf<KeyboardViewModel>()

    @Before
    fun setUp() {
        context.getSharedPreferences("keyboard_settings", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.SECURE_DELETE).build()
        repo = KeyboardRepository(db)
        settings = KeyboardSettings(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun data() = KeyboardLearnedData(db, settings, context.getSharedPreferences("kld_vm_test", Context.MODE_PRIVATE))
    private fun newVm() = KeyboardViewModel(repo, settings).also { made += it }

    /**
     * Drives the main looper (viewModelScope) and lets Room's executor finish until [done].
     * Up to 10 s; a passing wait returns as soon as [done]. (A timeout here once looked like a
     * slow runner, but it was the race described in deletedPerAppStyleStopsApplyingToTheCurrentEditor.)
     */
    private fun waitFor(what: String, done: () -> Boolean) {
        repeat(1_000) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(10)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private fun corrections() = runBlocking { db.learnedCorrectionDao().count() }

    @Test
    fun clearedCorrectionsStayClearedAfterANewViewModel() {
        newVm()
        waitFor("first-run seed") { corrections() == 3 && settings.isCorrectionsSeeded }
        runBlocking { data().clear(KeyboardStore.CORRECTIONS) }
        assertEquals(0, corrections())

        newVm()
        waitFor("second ViewModel's start-up") { runBlocking { db.shortcutDao().getAllShortcuts().first().isNotEmpty() } }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals(0, corrections())

        runBlocking { data().clearAll() }
        newVm()
        repeat(30) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals(0, corrections())
    }

    @Test
    fun anInstallFromBeforeTheFlagCountsAsSeeded() {
        // Upgrade: shortcuts were seeded on an earlier first run, rules since cleared, no flag yet.
        runBlocking { repo.insertShortcut(ShortcutTemplate(shortcut = "omw", template = "On my way!")) }
        newVm()
        waitFor("flag") { settings.isCorrectionsSeeded }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals(0, corrections())
    }

    @Test
    fun deletedPerAppStyleStopsApplyingToTheCurrentEditor() {
        runBlocking { repo.upsertAppPersonas(listOf(AppPersona("com.slack", "Professional", "Slack"))) }
        val vm = newVm()
        vm.onEditorStarted("com.slack", "Slack", InputType.TYPE_CLASS_TEXT)
        waitFor("stored style applied") { vm.userPersonaPreference.value == "Professional" }
        // The ViewModel drops a style only when a row it has *seen* disappears: its first
        // app_personas emission must include the row before the delete, or (Room emits on its
        // own executor) a late first emission sees no row and nothing is dropped. The clear
        // below already waited this way; the delete didn't (PR #251, run 46796076276).
        waitFor("row seen") { rows().any { it.packageName == "com.slack" } }
        settle()

        val entry = runBlocking { data().entries(KeyboardStore.APP_STYLES, 10).single() }
        assertEquals(1, runBlocking { data().delete(entry) })
        waitFor("style dropped") { vm.userPersonaPreference.value == settings.persona }
        assertEquals(KeyboardViewModel.DEFAULT_PERSONA, vm.userPersonaPreference.value)

        // Clear works the same way.
        runBlocking { repo.upsertAppPersonas(listOf(AppPersona("com.slack", "Casual", "Slack"))) }
        vm.onEditorStarted("com.slack", "Slack", InputType.TYPE_CLASS_TEXT)
        waitFor("stored style applied again") { vm.userPersonaPreference.value == "Casual" }
        waitFor("row seen") { rows().any { it.packageName == "com.slack" } }
        settle()
        assertTrue(runBlocking { data().clear(KeyboardStore.APP_STYLES) } == 1)
        waitFor("style dropped after clear") { vm.userPersonaPreference.value == KeyboardViewModel.DEFAULT_PERSONA }
    }

    /** The stored rows; waiting on them then [settle] lets the ViewModel's collector catch up. */
    private fun rows() = runBlocking { repo.allAppPersonas.first() }

    /** Spins the main looper a while so anything the ViewModel would do has happened. */
    private fun settle() = repeat(30) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

    @Test
    fun editingAnotherAppsStyleNeverResetsAnEditorWithNoStoredRow() {
        // #231 nit 1: only a row that existed and is now gone resets the open editor.
        runBlocking {
            repo.upsertAppPersonas(listOf(AppPersona("com.slack", "Professional", "Slack"), AppPersona("com.mail", "Joyful", "Mail")))
        }
        val vm = newVm()
        vm.onEditorStarted("com.slack", "Slack", InputType.TYPE_CLASS_TEXT)
        waitFor("stored style applied") { vm.userPersonaPreference.value == "Professional" }
        waitFor("rows seen") { rows().size == 2 }
        settle()

        // An app with no stored row keeps the style it is using.
        vm.onEditorStarted("com.notes", "Notes", InputType.TYPE_CLASS_TEXT)
        settle()
        assertEquals("Professional", vm.userPersonaPreference.value)

        // Editing, adding or deleting other apps' styles doesn't touch it.
        vm.setAppPersonaOverride("com.mail", "Mail", "Casual")
        waitFor("edit seen") { rows().any { it.packageName == "com.mail" && it.persona == "Casual" } }
        settle()
        assertEquals("Professional", vm.userPersonaPreference.value)

        runBlocking { data().delete(data().entries(KeyboardStore.APP_STYLES, 10).first { it.key == "com.slack" }) }
        waitFor("delete seen") { rows().none { it.packageName == "com.slack" } }
        settle()
        assertEquals("Professional", vm.userPersonaPreference.value)
    }

    @Test
    fun twoViewModelsStartingTogetherSeedTheStarterRulesOnce() {
        // #231 nit 2: the IME and the Style Hub starting at once on first run.
        repeat(4) { newVm() }
        waitFor("first-run seed") { settings.isCorrectionsSeeded && corrections() > 0 }
        settle()
        assertEquals(3, corrections())
    }

    @Test
    fun anUpgradedInstallWithNothingLearnedIsNotSeeded() {
        // #231 nit 3: an old install the user had emptied (no rules, shortcuts or words) isn't
        // handed the starter rules on upgrade; a fresh install still gets them (first test).
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).apply {
            firstInstallTime = 1_000L
            lastUpdateTime = 2_000L
        }
        assertTrue(settings.isUpgradedInstall)
        newVm()
        waitFor("flag") { settings.isCorrectionsSeeded }
        settle()
        assertEquals(0, corrections())
    }
}
