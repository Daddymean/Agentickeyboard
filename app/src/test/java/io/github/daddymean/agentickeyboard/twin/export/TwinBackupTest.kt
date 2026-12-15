package io.github.daddymean.agentickeyboard.twin.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.twin.SoftwareTwinCipher
import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.capsule.Capsule
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleAudio
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleStore
import io.github.daddymean.agentickeyboard.twin.capsule.TimeCapsules
import io.github.daddymean.agentickeyboard.twin.capsule.Unlock
import io.github.daddymean.agentickeyboard.twin.journal.JournalKinds
import io.github.daddymean.agentickeyboard.twin.journal.JournalRecord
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
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    @Test
    fun mergeAddsNewRecordsAndKeepsExistingOnConflict() {
        val source = stores("source")
        seedArchive(source)
        val archive = archiveBytes(source)
        val target = stores("target")
        seedDevice(target)
        val engine = target.backup()
        val plan = engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-merge"))
        val summary = plan.summary
        assertEquals(2, summary.added.messages)
        assertEquals(1, summary.duplicates.messages)
        assertEquals(1, summary.keptExisting.messages)
        assertEquals(1, summary.added.journalRecords)
        assertEquals(1, summary.duplicates.journalRecords)
        assertEquals(1, summary.keptExisting.journalRecords)
        assertEquals(1, summary.added.recordings)
        assertEquals(1, summary.duplicates.recordings)
        assertEquals(1, summary.keptExisting.recordings)
        assertEquals(2, summary.added.memories)
        assertEquals(1, summary.duplicates.memories)
        assertEquals(1, summary.keptExisting.memories)
        assertEquals(1, summary.added.rejected)
        assertEquals(1, summary.duplicates.rejected)
        assertEquals(1, summary.added.coreBlocks)
        assertEquals(1, summary.keptExisting.coreBlocks)
        assertEquals(2, summary.added.capsules)
        assertEquals(1, summary.duplicates.capsules)
        assertEquals(1, summary.keptExisting.capsules)
        assertTrue(summary.remappedRecords > 0)
        val shown = summary.describe()
        assertTrue(shown.contains("Add:"))
        assertTrue(shown.contains("Skip as duplicates:"))
        assertTrue(shown.contains("Keep existing on conflict:"))
        assertFalse(shown.contains("only-on-phone"))
        assertFalse(shown.contains("phone memory"))

        engine.commitMerge(plan)

        val messages = ArrayList<String>()
        target.twin.forEach { messages += "${it.id}\t${it.text}" }
        assertTrue(messages.any { it == "1\tonly-on-phone" })
        assertTrue(messages.any { it == "2\tsame-words" })
        assertTrue(messages.any { it.endsWith("\tfrom-backup") && !it.startsWith("2\t") })
        assertTrue(messages.any { it.endsWith("\tDIFFERENT words") && !it.startsWith("2\t") })
        assertEquals(1, messages.count { it.endsWith("\tsame-words") })

        val records = target.journal.all()
        val phone = records.single { it.id == 10L }
        assertEquals("phone answer", phone.body.getString("text"))
        assertEquals(audioA, JournalStore.audioIds(phone.body).single())
        assertArrayEquals(flacA, target.journal.readRecording(audioA))
        val imported = records.single { it.body.optString("text") == "backup answer" }
        assertTrue(imported.id != 10L)
        val importedAudio = JournalStore.audioIds(imported.body).single()
        assertTrue(importedAudio != audioA)
        assertArrayEquals(flacC, target.journal.readRecording(importedAudio))
        val shared = records.single { it.body.optString("text") == "shared story" }
        assertEquals(11L, shared.id)

        val vault = target.memory.load()
        val keptMemory = vault.memory("mem-phone")!!
        assertEquals("phone memory", keptMemory.text)
        assertEquals(10L, keptMemory.source.recordId)
        val backupMemory = vault.memories.single { it.text == "backup memory" }
        assertTrue(backupMemory.id != "mem-phone")
        assertEquals(imported.id, backupMemory.source.recordId)
        val newMemory = vault.memories.single { it.text == "new memory" }
        assertEquals(imported.id, newMemory.source.recordId)
        assertEquals(1, vault.memories.count { it.text == "shared memory" })
        assertEquals(11L, vault.memory("mem-shared")!!.source.recordId)
        assertEquals(setOf("journal:11:transcript", "journal:11:text"), vault.rejected)
        assertEquals("phone core", vault.coreBlock(LegacyVault.WHO_I_AM)?.value)
        assertEquals("backup kids", vault.coreBlock(LegacyVault.ABOUT_MY_KIDS)?.value)

        val capsules = target.capsules.all()
        assertEquals("phone capsule", capsules.single { it.id == capPhone }.text)
        assertTrue(capsules.any { it.id != capPhone && it.text == "backup capsule" })
        assertTrue(capsules.any { it.id == capNew && it.text == "new capsule" })
        assertEquals(3, capsules.size)
        source.close(); target.close()
    }

    @Test
    fun importingTheSameArchiveTwiceChangesNothing() {
        val source = stores("source")
        seedArchive(source)
        val archive = archiveBytes(source)
        val target = stores("target")
        seedDevice(target)
        val engine = target.backup()
        engine.commitMerge(engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-once")))
        val picture = picture(target)
        val digest = digest(File(dir, "target"))
        val again = engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-twice"))
        assertEquals(0, again.summary.added.messages)
        assertEquals(0, again.summary.added.journalRecords)
        assertEquals(0, again.summary.added.recordings)
        assertEquals(0, again.summary.added.memories)
        assertEquals(0, again.summary.added.rejected)
        assertEquals(0, again.summary.added.coreBlocks)
        assertEquals(0, again.summary.added.capsules)
        engine.commitMerge(again)
        assertEquals(picture, picture(target))
        assertEquals(digest, digest(File(dir, "target")))
        source.close(); target.close()
    }

    @Test
    fun corruptArchiveMergeChangesNothing() {
        val source = stores("source").also(::seed)
        val archive = backupBytes(source)
        val target = stores("target")
        target.twin.add("already here", null, 9_000)
        val picture = picture(target)
        val digest = digest(File(dir, "target"))
        val corrupt = archive.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        for ((name, bytes, phrase) in listOf(
            Triple("corrupt", corrupt, pass),
            Triple("truncated", archive.copyOf(archive.size - 10), pass),
            Triple("wrong-pass", archive, "wrong horse battery staple".toCharArray())
        )) {
            val e = runCatching {
                target.backup().previewMerge(bytes.inputStream(), phrase.copyOf(), File(dir, "spool-$name"))
            }
            assertTrue(name, e.exceptionOrNull() is TwinBackupError)
        }
        val slipped = maliciousArchive()
        val slip = runCatching { target.backup().previewMerge(slipped.inputStream(), pass.copyOf(), File(dir, "spool-slip")) }
        assertTrue(slip.exceptionOrNull() is TwinBackupError)
        assertFalse(File(dir, "evil.txt").exists())
        assertEquals(picture, picture(target))
        assertEquals(digest, digest(File(dir, "target")))
        source.close(); target.close()
    }

    @Test
    fun mergeFailureRollsBackToTheSameBytes() {
        val source = stores("source")
        seedArchive(source)
        val archive = archiveBytes(source)
        val target = stores("target")
        seedDevice(target)
        val engine = target.backup()
        val plan = engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-fail"))
        val picture = picture(target)
        val digest = digest(File(dir, "target"))
        engine.failAfterSuccessfulWrites = 1
        val e = runCatching { engine.commitMerge(plan) }
        assertTrue(e.exceptionOrNull() is TwinBackupError)
        assertTrue(engine.successfulWrites >= 1)
        assertEquals(digest, digest(File(dir, "target")))
        assertEquals(picture, picture(target))
        source.close(); target.close()
    }

    private val audioA = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
    private val audioB = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
    private val audioC = "cccccccc-cccc-cccc-cccc-cccccccccccc"
    private val flacA = "fLaC-phone-A".toByteArray()
    private val flacB = "fLaC-phone-B".toByteArray()
    private val flacC = "fLaC-backup-C".toByteArray()
    private val capPhone = "0123456789abcdef"
    private val capNew = "abcdef0123456789"
    private val capDup = "1111111111111111"

    private fun seedDevice(s: Stores) {
        s.twin.restore(1, "only-on-phone", null, 1_000)
        s.twin.restore(2, "same-words", "app.one", 2_000)
        putJournal(s, 10, 4_000, "phone answer", audioA, flacA)
        putJournal(s, 11, 5_000, "shared story", audioB, flacB)
        s.memory.save(VaultState(
            memories = listOf(
                Memory("mem-phone", "phone memory", SourceRef(10, "text"), "phone answer", "Tell me", null, 4_000, 4_100, false),
                Memory("mem-shared", "shared memory", SourceRef(11, "text"), "shared story", "Tell me", null, 5_000, 5_100, false)
            ),
            rejected = setOf("journal:11:transcript"),
            core = listOf(
                CoreBlock(LegacyVault.WHO_I_AM, "Who I am", "phone core", 6_000),
                CoreBlock(LegacyVault.ABOUT_MY_KIDS, "About my kids", "", 0L)
            )
        ))
        s.capsules.save(capsule(capPhone, "phone capsule", 7_000))
    }

    private fun seedArchive(s: Stores) {
        s.twin.restore(2, "DIFFERENT words", "app.one", 2_000)
        s.twin.restore(3, "from-backup", null, 3_000)
        s.twin.restore(4, "same-words", "app.one", 2_000)
        putJournal(s, 10, 4_000, "backup answer", audioA, flacC)
        putJournal(s, 12, 5_000, "shared story", audioC, flacB)
        s.memory.save(VaultState(
            memories = listOf(
                Memory("mem-phone", "backup memory", SourceRef(10, "text"), "backup answer", "Tell me", null, 4_000, 4_200, false),
                Memory("mem-dup", "shared memory", SourceRef(12, "text"), "shared story", "Tell me", null, 5_000, 5_100, false),
                Memory("mem-new", "new memory", SourceRef(10, "text"), "backup answer", "Tell me", null, 4_000, 4_300, false)
            ),
            rejected = setOf("journal:12:transcript", "journal:12:text"),
            core = listOf(
                CoreBlock(LegacyVault.WHO_I_AM, "Who I am", "backup core", 8_000),
                CoreBlock(LegacyVault.ABOUT_MY_KIDS, "About my kids", "backup kids", 8_100)
            )
        ))
        s.capsules.save(capsule(capPhone, "backup capsule", 9_000))
        s.capsules.save(capsule(capNew, "new capsule", 9_100))
        s.capsules.save(capsule(capDup, "phone capsule", 7_000))
    }

    private fun putJournal(s: Stores, id: Long, at: Long, text: String, audioId: String, bytes: ByteArray) {
        s.journal.writeRecording(audioId, bytes.inputStream())
        s.journal.restore(JournalRecord(id, at, JournalKinds.ANSWER, JSONObject()
            .put("text", text).put("prompt", "Tell me")
            .put("audio", JSONArray().put(JSONObject().put("file", audioId).put("ms", 1000)))))
    }

    private fun capsule(id: String, text: String, at: Long) =
        Capsule(id, "Kid 1", "Note", Unlock(event = "Wedding"), text, emptyList(), at)

    private fun archiveBytes(s: Stores): ByteArray {
        val out = ByteArrayOutputStream()
        s.backup().backup(out, pass.copyOf(), 1_700_000_000_000, fast)
        return out.toByteArray()
    }

    private fun maliciousArchive(): ByteArray {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { z ->
            z.putNextEntry(ZipEntry("../evil.txt"))
            z.write("pwned".toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry(TwinBackup.MANIFEST))
            z.write("{}".toByteArray())
            z.closeEntry()
        }
        val out = ByteArrayOutputStream()
        PassphraseArchive.Writer(out, pass.copyOf(), fast).use { it.write(zip.toByteArray()) }
        return out.toByteArray()
    }

    private data class Picture(
        val messages: List<String>,
        val journals: List<String>,
        val audios: List<String>,
        val memories: List<String>,
        val rejected: Set<String>,
        val core: List<String>,
        val capsules: List<String>
    )

    private fun picture(s: Stores): Picture {
        val messages = ArrayList<String>()
        s.twin.forEach { messages += "${it.id}|${it.atMillis}|${it.packageName}|${it.text}" }
        val records = s.journal.all()
        val journals = records.map { r -> "${r.id}|${r.body.optString("text")}|${JournalStore.audioIds(r.body).joinToString(",")}" }
        val audios = records.flatMap { JournalStore.audioIds(it.body) }.distinct().sorted()
            .map { id -> id + "|" + sha(s.journal.readRecording(id)) }
        val vault = s.memory.load()
        val memories = vault.memories.map { "${it.id}|${it.text}|${it.source.recordId}" }
        val core = vault.core.map { "${it.label}|${it.value}" }
        val capsules = s.capsules.all().map { "${it.id}|${it.text}" }
        return Picture(messages, journals, audios, memories, vault.rejected, core, capsules)
    }

    private fun digest(root: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        root.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(root).path }.forEach { file ->
            digest.update(file.relativeTo(root).path.toByteArray())
            digest.update(file.readBytes())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
