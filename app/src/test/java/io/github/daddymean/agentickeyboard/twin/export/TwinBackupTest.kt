package io.github.daddymean.agentickeyboard.twin.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.twin.SoftwareTwinCipher
import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleAudio
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleStore
import io.github.daddymean.agentickeyboard.twin.capsule.TimeCapsules
import io.github.daddymean.agentickeyboard.twin.capsule.Unlock
import io.github.daddymean.agentickeyboard.twin.journal.JournalKinds
import io.github.daddymean.agentickeyboard.twin.journal.JournalStore
import io.github.daddymean.agentickeyboard.twin.memory.CoreBlock
import io.github.daddymean.agentickeyboard.twin.memory.LegacyVault
import io.github.daddymean.agentickeyboard.twin.memory.Memory
import io.github.daddymean.agentickeyboard.twin.memory.MemoryStore
import io.github.daddymean.agentickeyboard.twin.memory.SourceRef
import io.github.daddymean.agentickeyboard.twin.memory.VaultState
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

/** Twin backup/restore: exact round trip, and failure never changes existing data. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TwinBackupTest {
    private lateinit var context: Context
    private lateinit var dir: File
    private lateinit var cipher: SoftwareTwinCipher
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

    private lateinit var audioId: String
    private val flac = "fLaC-PelicanHarbor".toByteArray()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dir = File(context.noBackupFilesDir, "twin-backup-test").also { it.deleteRecursively(); it.mkdirs() }
        cipher = SoftwareTwinCipher()
    }

    @After
    fun tearDown() { dir.deleteRecursively() }

    private fun seed(s: Stores) {
        s.twin.add("ZebraMarmalade call me on 415 555 0199", "com.example.chat", 1_000)
        s.twin.add("second message", null, 2_000)
        val (id, out) = s.journal.newRecording()
        out.use { it.write(flac) }
        audioId = id
        val recordId = s.journal.add(JournalKinds.ANSWER, JSONObject()
            .put("promptId", "LS-001").put("prompt", "Tell me about the lake")
            .put("text", "OtterLantern we rowed all day").put("child", "Ava")
            .put("audio", JSONArray().put(JSONObject().put("file", id).put("ms", 12_000))), 4_000)
        s.memory.save(VaultState(
            memories = listOf(Memory("m-1", "OtterLantern we rowed all day", SourceRef(recordId, "text"),
                "OtterLantern we rowed all day", "Tell me about the lake", "Ava", 4_000, 5_000, false)),
            rejected = setOf("journal:99:text"),
            core = listOf(
                CoreBlock(LegacyVault.WHO_I_AM, "Who I am", "MarigoldCompass, a synthetic person.", 6_000),
                CoreBlock(LegacyVault.ABOUT_MY_KIDS, "About my kids", "", 0L)
            )
        ))
        s.capsules.save(TimeCapsules.create("Kid 2", "For your wedding day", Unlock(event = "Wedding"),
            "HeronLantern: be kind to each other.", listOf(CapsuleAudio("take-1", 4200, flac)), 7_000))
    }

    private fun backupBytes(s: Stores): ByteArray {
        val out = ByteArrayOutputStream()
        val summary = s.backup().backup(out, pass.copyOf(), 1_700_000_000_000, fast)
        assertEquals(2, summary.messages)
        assertEquals(1, summary.journalRecords)
        assertEquals(1, summary.recordings)
        assertEquals(1, summary.memories)
        assertEquals(1, summary.capsules)
        return out.toByteArray()
    }

    @Test
    fun backupRestoreRoundTripIsExact() {
        val source = stores("source").also(::seed)
        val archive = backupBytes(source)
        // The archive itself carries no plaintext.
        val raw = String(archive, Charsets.ISO_8859_1)
        for (n in listOf("ZebraMarmalade", "OtterLantern", "MarigoldCompass", "HeronLantern", "PelicanHarbor"))
            assertFalse(n, raw.contains(n))
        val manifest = TwinBackup.verify(archive.inputStream(), pass, File(dir, "spool-verify"))
        assertEquals(TwinBackup.FORMAT, manifest.getString("format"))
        assertEquals(2, manifest.getJSONObject("counts").getInt("messages"))

        val target = stores("target")
        val summary = target.backup().restore(archive.inputStream(), pass.copyOf(), File(dir, "spool"))
        assertEquals(2, summary.messages)
        assertEquals(1, summary.journalRecords)
        assertEquals(1, summary.recordings)
        assertEquals(1, summary.memories)
        assertEquals(1, summary.capsules)

        // Exact, unscrubbed: the phone number the export would redact survives a backup.
        val messages = ArrayList<String>()
        target.twin.forEach { messages += it.text }
        assertEquals(listOf("ZebraMarmalade call me on 415 555 0199", "second message"), messages)
        val record = target.journal.all().single()
        assertEquals("OtterLantern we rowed all day", record.body.getString("text"))
        assertArrayEquals(flac, target.journal.readRecording(audioId))
        val vault = target.memory.load()
        assertEquals("m-1", vault.memories.single().id)
        assertEquals(record.id, vault.memories.single().source.recordId)
        assertEquals(setOf("journal:99:text"), vault.rejected)
        assertEquals("MarigoldCompass, a synthetic person.", vault.coreBlock(LegacyVault.WHO_I_AM)?.value)
        val capsule = target.capsules.all().single()
        assertEquals("HeronLantern: be kind to each other.", capsule.text)
        assertArrayEquals(flac, capsule.audio.single().flac)
        assertFalse(File(dir, "spool").exists())
        source.close(); target.close()
    }

    @Test
    fun corruptWrongPassphraseAndWrongFormatChangeNothing() {
        val source = stores("source").also(::seed)
        val archive = backupBytes(source)

        val corrupt = archive.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        for ((name, bytes, p) in listOf(
            Triple("corrupt", corrupt, pass),
            Triple("truncated", archive.copyOf(archive.size - 10), pass),
            Triple("wrong-pass", archive, "wrong horse battery staple".toCharArray())
        )) {
            val target = stores("target-$name")
            val e = runCatching { target.backup().restore(bytes.inputStream(), p.copyOf(), File(dir, "spool-$name")) }
            assertTrue(name, e.isFailure)
            assertTrue(name, e.exceptionOrNull() is TwinBackupError)
            assertEquals(name, 0, target.twin.count())
            assertEquals(name, 0, target.journal.count())
            assertTrue(name, target.memory.load().memories.isEmpty())
            assertTrue(name, target.capsules.all().isEmpty())
            target.close()
        }

        // A scrubbed export is not a backup: wrong format is refused, nothing changes.
        val exportOut = ByteArrayOutputStream()
        TwinExporter(source.twin, source.journal).export(exportOut, pass.copyOf(), 1_700_000_000_000, fast)
        val target = stores("target-export")
        val e = runCatching { target.backup().restore(exportOut.toByteArray().inputStream(), pass.copyOf(), File(dir, "spool-export")) }
        assertTrue(e.exceptionOrNull() is TwinBackupError)
        assertEquals(0, target.twin.count())
        assertEquals(0, target.journal.count())
        source.close(); target.close()
    }

    @Test
    fun restoreRefusesNonEmptyStores() {
        val source = stores("source").also(::seed)
        val archive = backupBytes(source)
        val target = stores("target")
        target.twin.add("already here", null, 9_000)
        val e = runCatching { target.backup().restore(archive.inputStream(), pass.copyOf(), File(dir, "spool")) }
        assertTrue(e.exceptionOrNull() is TwinBackupError)
        assertEquals(1, target.twin.count())
        assertEquals(0, target.journal.count())
        val texts = ArrayList<String>()
        target.twin.forEach { texts += it.text }
        assertEquals(listOf("already here"), texts)
        source.close(); target.close()
    }
}
