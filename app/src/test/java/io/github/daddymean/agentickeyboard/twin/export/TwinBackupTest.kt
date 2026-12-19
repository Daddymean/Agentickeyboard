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
import java.util.zip.CRC32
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

    @Test
    fun rejectsTraversalAbsoluteAndMixedSeparators() {
        val sentinel = sentinel()
        for ((name, entry) in listOf(
            "dotdot" to "../SENTINEL",
            "nested" to "audio/../../SENTINEL",
            "absolute" to "/twin/messages.jsonl",
            "backslash" to "audio\\aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa.flac",
            "mixed" to "audio/aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa.flac\\x",
            "drive" to "C:/twin/messages.jsonl",
        )) {
            assertClosed(name, sealedZip(entry to "nope".toByteArray()), tooBig = false)
        }
        assertArrayEquals("keep-me".toByteArray(), sentinel.readBytes())
        assertFalse(File(dir, "evil.txt").exists())
    }

    @Test
    fun rejectsMalformedIdsDirectoriesAndDuplicates() {
        val audio = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
        assertClosed("bad-audio", sealedZip("audio/not-a-uuid.flac" to byteArrayOf(1)), tooBig = false)
        assertClosed("upper-audio", sealedZip("audio/${audio.uppercase()}.flac" to byteArrayOf(1)), tooBig = false)
        assertClosed("short-capsule", sealedZip("capsules/abc.json" to byteArrayOf(1)), tooBig = false)
        assertClosed("directory", sealedZip("capsules/" to ByteArray(0)), tooBig = false)
        assertClosed("dup-file", sealedZip(TwinBackup.MESSAGES to byteArrayOf(1), TwinBackup.MESSAGES to byteArrayOf(2)), tooBig = false)
        assertClosed("dup-manifest", sealedZip(TwinBackup.MANIFEST to "{}".toByteArray(), TwinBackup.MANIFEST to "{}".toByteArray()), tooBig = false)
        assertArrayEquals("keep-me".toByteArray(), sentinel().readBytes())
    }

    @Test
    fun rejectsOversizedEntryTotalManifestAndCount() {
        val wide = ArchiveLimits(maxEntries = 10, maxEntryBytes = 10_000, maxTotalBytes = 10_000, maxManifestBytes = 10_000)
        assertClosed("entry", sealedZip(TwinBackup.MESSAGES to ByteArray(17)), ArchiveLimits(10, 16, 10_000, 10_000), tooBig = true)
        assertClosed(
            "total",
            sealedZip(TwinBackup.MESSAGES to ByteArray(10), TwinBackup.RECORDS to ByteArray(10)),
            ArchiveLimits(10, 100, 15, 100),
            tooBig = true,
        )
        assertClosed(
            "manifest",
            sealedZip(TwinBackup.MESSAGES to byteArrayOf(1), TwinBackup.MANIFEST to ByteArray(64) { 'a'.code.toByte() }),
            ArchiveLimits(10, 10_000, 10_000, 32),
            tooBig = true,
        )
        assertClosed(
            "count",
            sealedZip(TwinBackup.MESSAGES to byteArrayOf(1), TwinBackup.RECORDS to byteArrayOf(1), TwinBackup.MANIFEST to "{}".toByteArray()),
            ArchiveLimits(2, 1000, 1000, 1000),
            tooBig = true,
        )
        // The roomy cap still refuses a name that is not on the allow-list.
        assertClosed("wide-still-refuses", sealedZip("../SENTINEL" to byteArrayOf(1)), wide, tooBig = false)
        assertArrayEquals("keep-me".toByteArray(), sentinel().readBytes())
    }

    @Test
    fun writerAndReaderShareLimits() {
        val source = stores("source").also(::seed)
        val before = picture(source)
        val roomy = ArchiveLimits(100, 1_000_000, 5_000_000, 1_000_000)
        val out = ByteArrayOutputStream()
        val summary = source.backup().backup(out, pass.copyOf(), 1_700_000_000_000, fast, roomy)
        val archive = out.toByteArray()
        val manifest = TwinBackup.verify(archive.inputStream(), pass.copyOf(), File(dir, "spool-verify-limits"), roomy)
        assertEquals(TwinBackup.FORMAT, manifest.getString("format"))
        val target = stores("target")
        val restored = target.backup().restore(archive.inputStream(), pass.copyOf(), File(dir, "spool-restore-limits"), roomy)
        assertEquals(summary.messages, restored.messages)
        assertEquals(summary.journalRecords, restored.journalRecords)
        assertEquals(summary.recordings, restored.recordings)
        assertFalse(File(dir, "spool-restore-limits").exists())

        val tight = runCatching { source.backup().backup(ByteArrayOutputStream(), pass.copyOf(), 1_700_000_000_000, fast, ArchiveLimits(2, 1_000_000, 5_000_000, 1_000_000)) }
        assertTrue(tight.exceptionOrNull() is TwinBackupError)
        assertEquals(before, picture(source))
        val partial = ByteArrayOutputStream()
        runCatching { source.backup().backup(partial, pass.copyOf(), 1_700_000_000_000, fast, ArchiveLimits(100, 8, 5_000_000, 1_000_000)) }
        val fresh = stores("fresh")
        fresh.twin.restore(1, "stay", null, 1)
        val stayed = picture(fresh)
        val opened = runCatching { fresh.backup().restore(partial.toByteArray().inputStream(), pass.copyOf(), File(dir, "spool-partial"), ArchiveLimits.DEFAULT) }
        assertTrue(opened.isFailure)
        assertEquals(stayed, picture(fresh))
        assertFalse(File(dir, "spool-partial").exists())
        source.close(); target.close(); fresh.close()
    }

    @Test
    fun cancelClearsThePlaintextSpool() {
        val source = stores("source").also(::seed)
        val archive = backupBytes(source)
        val target = stores("target")
        val spool = File(dir, "spool-cancel")
        val plan = target.backup().previewMerge(archive.inputStream(), pass.copyOf(), spool)
        assertTrue(spool.isDirectory && spool.list()?.isNotEmpty() == true)
        plan.discard()
        assertFalse(spool.exists())
        val bad = File(dir, "spool-bad")
        val failed = runCatching { target.backup().previewMerge(sealedZip("../SENTINEL" to byteArrayOf(1)).inputStream(), pass.copyOf(), bad) }
        assertTrue(failed.exceptionOrNull() is TwinBackupError)
        assertFalse(bad.exists())
        source.close(); target.close()
    }

    @Test
    fun interruptedWriteIsRecoveredFromTheMarker() {
        val sentinel = sentinel()
        val source = stores("source")
        seedArchive(source)
        val archive = archiveBytes(source)
        val target = stores("target")
        seedDevice(target)
        val engine = target.backup()
        val plan = engine.previewMerge(archive.inputStream(), pass.copyOf(), File(dir, "spool-abandon"))
        val before = picture(target)
        val digest = digest(File(dir, "target"))
        engine.failAfterSuccessfulWrites = 1
        engine.abandonInsteadOfRollback = true
        val abandoned = runCatching { engine.commitMerge(plan) }
        assertTrue(abandoned.exceptionOrNull() is TwinBackup.AbandonedWrite)
        assertTrue(engine.successfulWrites >= 1)
        assertFalse(digest == digest(File(dir, "target")))
        assertTrue(File(dir, "twin-rollback").isDirectory)
        assertFalse(File(dir, "spool-abandon").exists())
        engine.abandonInsteadOfRollback = false
        target.backup().isEmpty()
        assertEquals(digest, digest(File(dir, "target")))
        assertEquals(before, picture(target))
        assertFalse(File(dir, "twin-rollback").exists())
        assertArrayEquals("keep-me".toByteArray(), sentinel.readBytes())
        source.close(); target.close()
    }

    private fun sentinel(): File {
        val file = File(dir, "SENTINEL")
        if (!file.exists()) file.writeBytes("keep-me".toByteArray())
        return file
    }

    /** Stored ZIP, including duplicate names. [ZipOutputStream] refuses those itself. */
    private fun sealedZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val locals = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        var offset = 0
        fun leInt(o: ByteArrayOutputStream, v: Int) { o.write(v); o.write(v ushr 8); o.write(v ushr 16); o.write(v ushr 24) }
        fun leShort(o: ByteArrayOutputStream, v: Int) { o.write(v and 0xff); o.write((v ushr 8) and 0xff) }
        for ((name, data) in entries) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(data) }.value.toInt()
            val local = ByteArrayOutputStream()
            leInt(local, 0x04034b50)
            leShort(local, 20); leShort(local, 0); leShort(local, 0); leShort(local, 0); leShort(local, 0)
            leInt(local, crc); leInt(local, data.size); leInt(local, data.size)
            leShort(local, nameBytes.size); leShort(local, 0)
            local.write(nameBytes); local.write(data)
            val localBytes = local.toByteArray()
            locals.write(localBytes)
            leInt(central, 0x02014b50)
            leShort(central, 20); leShort(central, 20); leShort(central, 0); leShort(central, 0)
            leShort(central, 0); leShort(central, 0)
            leInt(central, crc); leInt(central, data.size); leInt(central, data.size)
            leShort(central, nameBytes.size); leShort(central, 0); leShort(central, 0)
            leShort(central, 0); leShort(central, 0); leInt(central, 0); leInt(central, offset)
            central.write(nameBytes)
            offset += localBytes.size
        }
        val centralBytes = central.toByteArray()
        val out = ByteArrayOutputStream()
        locals.writeTo(out)
        val centralStart = out.size()
        out.write(centralBytes)
        leInt(out, 0x06054b50.toInt())
        leShort(out, 0); leShort(out, 0); leShort(out, entries.size); leShort(out, entries.size)
        leInt(out, centralBytes.size); leInt(out, centralStart); leShort(out, 0)
        val sealed = ByteArrayOutputStream()
        PassphraseArchive.Writer(sealed, pass.copyOf(), fast).use { it.write(out.toByteArray()) }
        return sealed.toByteArray()
    }

    private fun assertClosed(name: String, bytes: ByteArray, limits: ArchiveLimits = ArchiveLimits.DEFAULT, tooBig: Boolean) {
        sentinel()
        val target = stores("target-$name")
        target.twin.restore(1, "stay", null, 1)
        val before = picture(target)
        val digest = digest(File(dir, "target-$name"))
        val spool = File(dir, "spool-$name")
        val preview = runCatching { target.backup().previewMerge(bytes.inputStream(), pass.copyOf(), spool, limits) }
        assertTrue(name, preview.exceptionOrNull() is TwinBackupError)
        val message = preview.exceptionOrNull()!!.message ?: ""
        assertTrue(name + ": " + message, if (tooBig) message.contains("larger") else message.contains("refuses"))
        val verified = runCatching { TwinBackup.verify(bytes.inputStream(), pass.copyOf(), File(dir, "verify-$name"), limits) }
        assertTrue(name, verified.exceptionOrNull() is TwinBackupError)
        assertFalse(name, spool.exists())
        assertFalse(name, File(dir, "verify-$name").exists())
        assertEquals(name, before, picture(target))
        assertEquals(name, digest, digest(File(dir, "target-$name")))
        target.close()
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
