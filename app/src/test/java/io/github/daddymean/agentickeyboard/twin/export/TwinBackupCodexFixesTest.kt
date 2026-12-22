package io.github.daddymean.agentickeyboard.twin.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.twin.SoftwareTwinCipher
import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleStore
import io.github.daddymean.agentickeyboard.twin.journal.JournalKinds
import io.github.daddymean.agentickeyboard.twin.journal.JournalRecord
import io.github.daddymean.agentickeyboard.twin.journal.JournalStore
import io.github.daddymean.agentickeyboard.twin.journal.LegacyInterview
import io.github.daddymean.agentickeyboard.twin.memory.MemoryStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** Regression tests for the four post-merge Codex findings on #267. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TwinBackupCodexFixesTest {
    private lateinit var context: Context
    private lateinit var dir: File
    private val cipher = SoftwareTwinCipher()
    private val pass = "correct horse battery staple".toCharArray()
    private val fast = 100_000

    private class Stores(val twin: TwinStore, val journal: JournalStore, val memory: MemoryStore, val capsules: CapsuleStore) {
        fun backup() = TwinBackup(twin, journal, memory, capsules)
        fun close() { twin.close(); journal.close() }
    }

    private fun stores(name: String): Stores {
        val d = File(dir, name).also { it.mkdirs() }
        return Stores(
            TwinStore(context, File(d, "twin_store.db"), cipher),
            JournalStore(context, d, cipher),
            MemoryStore(File(d, "memory.sealed"), cipher),
            CapsuleStore(File(d, "capsules"), cipher)
        )
    }

    /** The production store locations, which [TwinStartupRecovery] uses. */
    private fun production(): Stores = Stores(
        TwinStore(context, TwinStore.storeFile(context), cipher),
        JournalStore(context, JournalStore.dir(context), cipher),
        MemoryStore(MemoryStore.file(context), cipher),
        CapsuleStore(CapsuleStore.dir(context), cipher)
    )

    private fun bytes(s: Stores): ByteArray {
        val out = ByteArrayOutputStream()
        s.backup().backup(out, pass.copyOf(), 1_700_000_000_000, fast)
        return out.toByteArray()
    }

    private fun audio(s: Stores, id: String, content: String) = s.journal.writeRecording(id, content.toByteArray().inputStream())

    private fun record(s: Stores, id: Long, kind: String, body: JSONObject, at: Long = id * 1_000) =
        s.journal.restore(JournalRecord(id, at, kind, body))

    private fun answer(text: String, promptId: String, audioId: String? = null) = JSONObject()
        .put("promptId", promptId).put("text", text).also { b ->
            if (audioId != null) b.put("audio", JSONArray().put(JSONObject().put("file", audioId).put("ms", 1000)))
        }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dir = File(context.noBackupFilesDir, "twin-codex-test").also { it.deleteRecursively(); it.mkdirs() }
        File(context.noBackupFilesDir, "twin").deleteRecursively()
        File(context.noBackupFilesDir, "twin-rollback").deleteRecursively()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    // Finding 1 (r4985013031): recover an interrupted restore before normal access resumes.

    @Test
    fun startupRecoveryPutsBackInterruptedMergeBeforeLaterWrites() {
        val source = stores("source")
        source.twin.restore(1, "from backup", null, 1_000)
        record(source, 1, JournalKinds.ANSWER, answer("backup answer", "LS-001"))
        val archive = bytes(source)

        val device = production()
        device.twin.restore(1, "on phone", null, 1_000)
        record(device, 1, JournalKinds.ANSWER, answer("phone answer", "LS-001"))
        val engine = device.backup()
        val plan = engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-crash"))
        engine.failAfterSuccessfulWrites = 1
        engine.abandonInsteadOfRollback = true
        val crashed = runCatching { engine.commitMerge(plan) }
        assertTrue(crashed.exceptionOrNull() is TwinBackup.AbandonedWrite)
        val rollback = File(context.noBackupFilesDir, "twin-rollback")
        assertTrue(File(rollback, "NEEDS_ROLLBACK").exists())
        device.close()

        // Process restart: recovery runs before any normal reader or writer.
        // Recovery may already have run on another thread (a background twin job) before this
        // call, so only require that the interrupted write is put back before normal access.
        TwinStartupRecovery.recoverAtStartup(context)
        assertFalse(File(rollback, "NEEDS_ROLLBACK").exists())
        assertFalse(rollback.exists())

        // Writes made after the restart must survive the next backup operation.
        val reopened = production()
        reopened.twin.add("typed after restart", null, 50_000)
        val newId = reopened.journal.add(JournalKinds.ANSWER, answer("journal after restart", "LS-002"), 51_000)
        reopened.backup().isEmpty()
        val texts = ArrayList<String>()
        reopened.twin.forEach { texts += it.text }
        assertTrue(texts.toString(), "typed after restart" in texts)
        assertTrue(texts.toString(), "on phone" in texts)
        assertTrue(reopened.journal.all().any { it.id == newId })
        assertEquals("phone answer", reopened.journal.all().single { it.id == 1L }.body.getString("text"))
        reopened.close()
        source.close()
    }

    @Test
    fun startupRecoveryIsHarmlessWhenNothingWasInterrupted() {
        val device = production()
        device.twin.restore(1, "on phone", null, 1_000)
        device.close()
        assertFalse(TwinStartupRecovery.recoverAtStartup(context))
        val reopened = production()
        assertEquals(1, reopened.twin.count())
        reopened.close()
    }

    // Finding 2 (r4985013044): a preview that is never delivered must not leave plaintext behind.

    @Test
    fun startupCleanupRemovesALeftoverPlaintextSpool() {
        val spool = TwinStartupRecovery.spoolDir(context)
        File(spool, "messages.jsonl").also { it.parentFile!!.mkdirs() }.writeText("plaintext")
        assertTrue(spool.exists())
        TwinStartupRecovery.recoverAtStartup(context, wipeLeftoverSpool = true)
        assertFalse(spool.exists())
    }

    @Test
    fun discardingAnUndeliveredPreviewRemovesItsSpool() {
        val source = stores("source").also { it.twin.restore(1, "backup", null, 1_000) }
        val archive = bytes(source)
        val target = stores("target").also { it.twin.restore(1, "phone", null, 1_000) }
        val spool = File(dir, "spool-undelivered")
        val plan = target.backup().previewMerge(archive.inputStream(), pass.copyOf(), spool)
        assertTrue(spool.list()?.isNotEmpty() == true)
        // What the activity's completion handler does for a preview it never received.
        plan.discard()
        assertFalse(spool.exists())
        plan.discard()
        assertFalse(spool.exists())
        source.close(); target.close()
    }

    // Finding 3 (r4985013055): deduplicated audio shared by two records.

    @Test
    fun deletingOneRecordKeepsAudioStillUsedByAnother() {
        val shared = "fLaC-shared-take"
        val source = stores("source")
        audio(source, "aaaaaaaa-0000-4000-8000-000000000001", shared)
        record(source, 1, JournalKinds.ANSWER, answer("backup answer", "LS-009", "aaaaaaaa-0000-4000-8000-000000000001"))
        val archive = bytes(source)

        val target = stores("target")
        audio(target, "bbbbbbbb-0000-4000-8000-000000000002", shared)
        record(target, 1, JournalKinds.ANSWER, answer("phone answer", "LS-001", "bbbbbbbb-0000-4000-8000-000000000002"))
        target.backup().let { it.commitMerge(it.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-shared"))) }

        val records = target.journal.all()
        assertEquals(2, records.size)
        val phone = records.single { it.body.getString("text") == "phone answer" }
        val imported = records.single { it.body.getString("text") == "backup answer" }
        val phoneAudio = JournalStore.audioIds(phone.body).single()
        assertEquals(phoneAudio, JournalStore.audioIds(imported.body).single())

        assertTrue(target.journal.delete(imported.id))
        assertArrayEquals(shared.toByteArray(), target.journal.readRecording(phoneAudio))
        // A later backup still reads the surviving record's recording.
        bytes(target)

        assertTrue(target.journal.delete(phone.id))
        assertTrue(runCatching { target.journal.readRecording(phoneAudio) }.isFailure)
        source.close(); target.close()
    }

    @Test
    fun deletingTheOnlyRecordStillRemovesItsAudio() {
        val target = stores("target")
        audio(target, "cccccccc-0000-4000-8000-000000000003", "fLaC-only")
        record(target, 1, JournalKinds.ANSWER, answer("only", "LS-001", "cccccccc-0000-4000-8000-000000000003"))
        assertTrue(target.journal.delete(1))
        assertTrue(runCatching { target.journal.readRecording("cccccccc-0000-4000-8000-000000000003") }.isFailure)
        target.close()
    }

    // Finding 4 (r4985013064): imported kid-question references follow the remapped record id.

    @Test
    fun importedKidQuestionReferencesFollowTheRemappedId() {
        val source = stores("source")
        record(source, 5, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_KID_QUESTION)
            .put("kid", "Kid 1").put("text", "backup question"))
        record(source, 6, JournalKinds.ANSWER, answer("backup answer to kid", "KQ-5").put("child", "Kid 1"))
        record(source, 7, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_SESSION)
            .put("week", "2026-12-14").put("prompts", JSONArray().put("KQ-5").put("LI-001")))
        val archive = bytes(source)

        val target = stores("target")
        record(target, 5, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_KID_QUESTION)
            .put("kid", "Kid 2").put("text", "phone question"))
        target.backup().let { it.commitMerge(it.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-kid"))) }

        val all = target.journal.all()
        assertEquals("phone question", all.single { it.id == 5L }.body.getString("text"))
        val importedQuestion = all.single { it.body.optString("text") == "backup question" }
        assertTrue(importedQuestion.id != 5L)
        val expected = "KQ-" + importedQuestion.id
        assertEquals(expected, all.single { it.body.optString("text") == "backup answer to kid" }.body.getString("promptId"))
        val prompts = all.single { it.body.optString("type") == LegacyInterview.EVENT_SESSION }.body.getJSONArray("prompts")
        assertEquals(expected, prompts.getString(0))
        assertEquals("LI-001", prompts.getString(1))

        val questions = LegacyInterview.kidQuestions(all)
        assertTrue(questions.single { it.text == "backup question" }.answered)
        assertFalse(questions.single { it.text == "phone question" }.answered)
        source.close(); target.close()
    }

    // Review blocker B1: re-merging the same archive after a kid-question renumber must add nothing.

    @Test
    fun mergingTheSameArchiveTwiceAfterKidQuestionRenumberAddsNothing() {
        val source = stores("source")
        record(source, 5, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_KID_QUESTION)
            .put("kid", "Kid 1").put("text", "backup question"))
        record(source, 6, JournalKinds.ANSWER, answer("backup answer to kid", "KQ-5").put("child", "Kid 1"))
        record(source, 7, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_SESSION)
            .put("week", "2026-12-14").put("prompts", JSONArray().put("KQ-5").put("LI-001")))
        val archive = bytes(source)

        val target = stores("target")
        record(target, 5, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_KID_QUESTION)
            .put("kid", "Kid 2").put("text", "phone question"))
        val engine = target.backup()
        engine.commitMerge(engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-kid-1")))
        assertEquals(4, target.journal.all().size)

        val again = engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-kid-2"))
        assertEquals(0, again.summary.added.journalRecords)
        engine.commitMerge(again)
        assertEquals(4, target.journal.all().size)

        val third = engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-kid-3"))
        engine.commitMerge(third)
        assertEquals(4, target.journal.all().size)
        source.close(); target.close()
    }

    @Test
    fun answersToDifferentKidQuestionsAreNotTreatedAsDuplicates() {
        // Same answer text and time, but the questions differ, so both answers must be kept.
        val source = stores("source")
        record(source, 5, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_KID_QUESTION)
            .put("kid", "Kid 1").put("text", "backup question"))
        record(source, 6, JournalKinds.ANSWER, answer("same words", "KQ-5").put("child", "Kid 1"), 6_000)
        val archive = bytes(source)

        val target = stores("target")
        record(target, 5, JournalKinds.EVENT, JSONObject().put("type", LegacyInterview.EVENT_KID_QUESTION)
            .put("kid", "Kid 2").put("text", "phone question"))
        record(target, 6, JournalKinds.ANSWER, answer("same words", "KQ-5").put("child", "Kid 1"), 6_000)
        val engine = target.backup()
        engine.commitMerge(engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-distinct")))
        val answers = target.journal.all().filter { it.body.optString("text") == "same words" }
        assertEquals(2, answers.size)
        assertEquals(2, answers.map { it.body.getString("promptId") }.toSet().size)
        source.close(); target.close()
    }

    // Review nit N1: an unreadable row may reference shared audio, so keep it.

    @Test
    fun deletingARecordKeepsSharedAudioWhenAnotherRowCannotBeRead() {
        val shared = "dddddddd-0000-4000-8000-000000000004"
        val target = stores("target")
        audio(target, shared, "fLaC-shared")
        record(target, 1, JournalKinds.ANSWER, answer("first", "LS-001", shared))
        record(target, 2, JournalKinds.ANSWER, answer("second", "LS-002", shared))
        target.journal.close()
        val db = android.database.sqlite.SQLiteDatabase.openDatabase(
            File(dir, "target/journal.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)
        db.execSQL("UPDATE journal_records SET body = X'0001020304' WHERE id = 2")
        db.close()

        val reopened = stores("target")
        assertEquals(listOf(1L), reopened.journal.all().map { it.id })
        assertTrue(reopened.journal.delete(1))
        assertArrayEquals("fLaC-shared".toByteArray(), reopened.journal.readRecording(shared))
        reopened.close()
    }
}
