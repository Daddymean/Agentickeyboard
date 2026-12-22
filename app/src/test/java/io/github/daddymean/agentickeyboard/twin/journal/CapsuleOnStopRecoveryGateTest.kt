package io.github.daddymean.agentickeyboard.twin.journal

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.TwinCapsuleActivity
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Review nit on #268: TwinCapsuleActivity.onStop discards an unfinished take with a direct
 * journal delete, off the twin worker, so it must put back an interrupted restore/merge first.
 * Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CapsuleOnStopRecoveryGateTest {
    private lateinit var context: Context
    private lateinit var dir: File
    private val cipher = SoftwareTwinCipher()
    private val pass = "correct horse battery staple".toCharArray()
    private val rollback get() = File(context.noBackupFilesDir, "twin-rollback")
    private val marker get() = File(rollback, "NEEDS_ROLLBACK")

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
        dir = File(context.noBackupFilesDir, "twin-capsule-gate-test").also { it.deleteRecursively(); it.mkdirs() }
        File(context.noBackupFilesDir, "twin").deleteRecursively()
        rollback.deleteRecursively()
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, blocking: Boolean): Int {
                Thread.sleep(5)
                return sizeInBytes
            }
        })
    }

    @After
    fun tearDown() {
        ShadowAudioRecord.clearSource()
        dir.deleteRecursively()
    }

    /**
     * Leaves an abandoned, half-written merge behind, as a crash would, and keeps a copy of its
     * rollback directory so the same pending rollback can be put back later, after recording has
     * started (the recorder itself recovers before it starts a take).
     */
    private fun leaveInterruptedMergeAndKeepRollbackCopy(): File {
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
        val copy = File(dir, "rollback-copy")
        rollback.copyRecursively(copy, overwrite = true)
        io.github.daddymean.agentickeyboard.twin.export.TwinStartupRecovery.recoverAtStartup(context)
        assertFalse(marker.exists())
        return copy
    }

    @Test
    fun leavingTheCapsuleScreenWhileRecordingPutsBackAnInterruptedMergeBeforeDiscardingTheTake() {
        // Robolectric has no AndroidKeyStore, so give the capsule screen a journal sealed with the
        // software test cipher; otherwise every take fails when its recording is sealed.
        io.github.daddymean.agentickeyboard.twin.TwinVault::class.java.getDeclaredField("journal")
            .apply { isAccessible = true }
            .set(io.github.daddymean.agentickeyboard.twin.TwinVault, JournalStore(context, JournalStore.dir(context), cipher))
        val controller = Robolectric.buildActivity(TwinCapsuleActivity::class.java).setup()
        val recorder = controller.get().javaClass.getDeclaredField("recorder").apply { isAccessible = true }
            .get(controller.get()) as JournalRecorder
        val rollbackCopy = leaveInterruptedMergeAndKeepRollbackCopy()
        recorder.start()
        assertTrue(recorder.isRecording)
        // A merge is interrupted while the take is being recorded.
        rollbackCopy.copyRecursively(rollback, overwrite = true)
        assertTrue(marker.exists())
        assertTrue("still recording when the screen stops", recorder.isRecording)

        controller.pause().stop()

        assertFalse(recorder.isRecording)
        assertFalse("onStop recovers before deleting the take", marker.exists())
        val s = production()
        assertTrue(s.journal.all().any { it.id == 1L && it.body.getString("text") == "phone answer" })
        s.close()
        controller.destroy()
    }
}
