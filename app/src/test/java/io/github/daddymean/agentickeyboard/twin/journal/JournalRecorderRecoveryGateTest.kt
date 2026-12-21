package io.github.daddymean.agentickeyboard.twin.journal

import android.Manifest
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.twin.SoftwareTwinCipher
import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleStore
import io.github.daddymean.agentickeyboard.twin.export.TwinBackup
import io.github.daddymean.agentickeyboard.twin.memory.MemoryStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Review nit on #268: the recorder writes journal audio off the twin worker, so it must put back
 * an interrupted restore/merge before it touches audio. Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JournalRecorderRecoveryGateTest {
    private lateinit var context: Context
    private lateinit var dir: File
    private val cipher = SoftwareTwinCipher()
    private val pass = "correct horse battery staple".toCharArray()
    private val rollback get() = File(context.noBackupFilesDir, "twin-rollback")
    private val marker get() = File(rollback, "NEEDS_ROLLBACK")
    private val audioDir get() = File(JournalStore.dir(context), JournalStore.AUDIO_DIR)

    private class Stores(val twin: TwinStore, val journal: JournalStore, val memory: MemoryStore, val capsules: CapsuleStore) {
        fun backup() = TwinBackup(twin, journal, memory, capsules)
        fun close() { twin.close(); journal.close() }
    }

    private fun production() = Stores(
        TwinStore(context, TwinStore.storeFile(context), cipher),
        JournalStore(context, JournalStore.dir(context), cipher),
        MemoryStore(MemoryStore.file(context), cipher),
        CapsuleStore(CapsuleStore.dir(context), cipher)
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dir = File(context.noBackupFilesDir, "twin-recorder-gate-test").also { it.deleteRecursively(); it.mkdirs() }
        File(context.noBackupFilesDir, "twin").deleteRecursively()
        rollback.deleteRecursively()
        shadowOf(context.applicationContext as android.app.Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, blocking: Boolean): Int {
                Thread.sleep(5)
                java.util.Arrays.fill(audioData, offsetInBytes, offsetInBytes + sizeInBytes, 0)
                return sizeInBytes
            }
        })
    }

    @After
    fun tearDown() {
        ShadowAudioRecord.clearSource()
        dir.deleteRecursively()
    }

    /** Leaves an abandoned, half-written merge in the production stores, as a crash would. */
    private fun leaveInterruptedMerge() {
        val sd = File(dir, "source").also { it.mkdirs() }
        val source = Stores(
            TwinStore(context, File(sd, "twin_store.db"), cipher),
            JournalStore(context, sd, cipher),
            MemoryStore(File(sd, "memory.sealed"), cipher),
            CapsuleStore(File(sd, "capsules"), cipher)
        )
        source.twin.restore(1, "from backup", null, 1_000)
        source.journal.restore(JournalRecord(1, 1_000, JournalKinds.ANSWER, JSONObject().put("promptId", "LS-001").put("text", "backup answer")))
        val out = ByteArrayOutputStream()
        source.backup().backup(out, pass.copyOf(), 1_700_000_000_000, 100_000)
        source.close()

        val device = production()
        device.twin.restore(1, "on phone", null, 1_000)
        device.journal.restore(JournalRecord(1, 1_000, JournalKinds.ANSWER, JSONObject().put("promptId", "LS-001").put("text", "phone answer")))
        val engine = device.backup()
        val plan = engine.previewMerge(out.toByteArray().inputStream(), pass.copyOf(), File(dir, "spool-crash"))
        engine.failAfterSuccessfulWrites = 1
        engine.abandonInsteadOfRollback = true
        assertTrue(runCatching { engine.commitMerge(plan) }.exceptionOrNull() is TwinBackup.AbandonedWrite)
        assertTrue(marker.exists())
        device.close()
    }

    private fun audioFiles() = audioDir.listFiles()?.filter { it.isFile }?.map { it.name }?.toSet() ?: emptySet()

    private fun phoneAnswerKept(): Boolean {
        val s = production()
        val kept = s.journal.all().any { it.id == 1L && it.body.getString("text") == "phone answer" }
        s.close()
        return kept
    }

    @Test
    fun startPutsBackAnInterruptedMergeBeforeCreatingTheNewRecording() {
        leaveInterruptedMerge()
        val store = JournalStore(context, JournalStore.dir(context), cipher)
        val recorder = JournalRecorder(context, store)
        recorder.start()
        assertTrue(recorder.isRecording)
        // Recovery ran before the new recording file was created, so the take is still there.
        assertFalse(marker.exists())
        assertTrue(phoneAnswerKept())
        val (id, _) = recorder.stop()
        assertTrue(File(audioDir, id).exists() || audioFiles().any { it.startsWith(id) })
        store.close()
    }

    @Test
    fun aFailedTakeIsDiscardedOnlyAfterAnInterruptedMergeIsPutBack() {
        val store = JournalStore(context, JournalStore.dir(context), cipher)
        val recorder = JournalRecorder(context, store)
        recorder.start()
        // The take fails while recording, and a merge is interrupted meanwhile.
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, blocking: Boolean): Int =
                throw IllegalStateException("microphone lost")
        })
        val deadline = System.currentTimeMillis() + 5_000
        while (recorder.isRecording && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertFalse(recorder.isRecording)
        leaveInterruptedMerge()
        val before = audioFiles()
        assertTrue(before.isNotEmpty())

        val stopped = runCatching { recorder.stop() }
        assertTrue(stopped.exceptionOrNull() is IllegalStateException)
        assertFalse(marker.exists())
        assertTrue(phoneAnswerKept())
        // The failed take itself is still discarded.
        assertTrue(audioFiles().size < before.size || before.none { it in audioFiles() })
        store.close()
    }

}
