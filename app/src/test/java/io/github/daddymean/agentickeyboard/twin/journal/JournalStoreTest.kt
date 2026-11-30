package io.github.daddymean.agentickeyboard.twin.journal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.diagnostics.CrashRecord
import io.github.daddymean.agentickeyboard.diagnostics.DiagnosticsStore
import io.github.daddymean.agentickeyboard.twin.SoftwareTwinCipher
import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.TwinVault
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
import java.io.File
import kotlin.random.Random

/** KEYBOARD-025 acceptance rows 1–3: permission, recordings at rest, delete and delete-all. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JournalStoreTest {
    private lateinit var context: Context
    private lateinit var dir: File
    private lateinit var cipher: SoftwareTwinCipher
    private lateinit var store: JournalStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dir = File(context.noBackupFilesDir, "twin-journal-test")
        dir.deleteRecursively()
        cipher = SoftwareTwinCipher()
        store = JournalStore(context, dir, cipher)
    }

    @After
    fun tearDown() {
        store.close()
        dir.deleteRecursively()
    }

    // Long unique sentinels: a 3-letter needle such as "Sam" can appear by chance
    // in ciphertext and fail CI (run 46131474965, answersTranscriptsAndAudioAreEncryptedAtRest).
    private val secret = "JT-SECRET-9f3c2a7b-4d18-4e6c-a1b0-c8e55f0d2a91 lake-house-memory"
    private val promptId = "JT-PROMPT-7c1e0b44-9a52-4f3d-b8c6-11d4e2a90f73"
    private val childA = "JT-CHILD-A-b6d21e8f-0c47-4a19-9e3d-5f8a12c0b774"
    private val childB = "JT-CHILD-B-e0a94c31-2f65-48d0-b7a2-3c19de6f81aa"
    private val partner = "JT-PARTNER-55a8d0c2-1e7b-4f9a-8c34-d2b6e0f19c47"
    private val transcriptMarker = "JT-TRANSCRIPT-c4f8a012-6d3e-4b91-a7c5-20e9b1d84f06"

    private fun recording(): Pair<String, ByteArray> {
        val pcm = IntArray(20_000) { (kotlin.math.sin(it / 20.0) * 9000).toInt() + Random(it).nextInt(-50, 50) }
        val (id, out) = store.newRecording()
        out.use { FlacEncoder(it, 48_000, 16).apply { write(pcm); finish() } }
        return id to store.readRecording(id)
    }

    private fun allFiles() = dir.walkTopDown().filter { it.isFile }.toList()

    private fun assertNoPlaintext(vararg needles: String) {
        for (f in allFiles()) {
            val bytes = f.readBytes()
            val a = String(bytes, Charsets.ISO_8859_1)
            val u = String(bytes, Charsets.UTF_16LE)
            for (n in needles) assertFalse("${f.name} contains $n", a.contains(n) || u.contains(n))
        }
    }

    @Test
    fun answersTranscriptsAndAudioAreEncryptedAtRest() {
        val (audioId, flac) = recording()
        assertEquals("fLaC", String(flac, 0, 4, Charsets.US_ASCII))
        val body = JSONObject().put("promptId", promptId).put("text", secret).put("transcript", "$transcriptMarker $secret")
            .put("child", childA).put("audio", JSONArray().put(JSONObject().put("file", audioId).put("ms", 400)))
        store.add(JournalKinds.ANSWER, body, 1_000)
        store.add(JournalKinds.SETTINGS, JournalSettings(listOf(childA, childB), partner).toJson(), 2_000)
        store.close()
        // "fLaC" stays: it is the real FLAC magic, not a chosen secret.
        assertNoPlaintext(secret, promptId, childA, childB, partner, transcriptMarker, "fLaC")
        // Reopened with the key, everything is there.
        val r = JournalStore(context, dir, cipher)
        assertEquals(secret, r.all().first().body.getString("text"))
        assertArrayEquals(flac, r.readRecording(audioId))
        assertEquals(listOf(audioId), JournalStore.audioIds(r.all().first().body))
        r.close()
    }

    @Test
    fun deletingAnEntryDeletesItsRecordings() {
        val (a, _) = recording()
        val (b, _) = recording()
        val (keep, _) = recording()
        val id = store.add(JournalKinds.ANSWER, JSONObject().put("text", "x").put("audio",
            JSONArray().put(JSONObject().put("file", a)).put(JSONObject().put("file", b))), 1)
        store.add(JournalKinds.VOICE_SCRIPT, JSONObject().put("audio", JSONArray().put(JSONObject().put("file", keep))), 2)
        assertTrue(store.delete(id))
        assertEquals(1, store.count())
        assertEquals(listOf("$keep${JournalStore.AUDIO_SUFFIX}"), File(dir, JournalStore.AUDIO_DIR).list()!!.toList())
    }

    @Test
    fun unsavedTakesAreListedNotDeletedAndStayEncrypted() {
        val (saved, _) = recording()
        store.add(JournalKinds.ANSWER, JSONObject().put("audio", JSONArray().put(JSONObject().put("file", saved))), 1)
        val (orphan, _) = recording()
        // A take whose writer was never closed (process killed) is still ciphertext only.
        val (cut, out) = store.newRecording()
        out.write("fLaC-plaintext-header".toByteArray())
        assertNoPlaintext("fLaC")
        assertEquals(setOf(orphan, cut), store.unsavedRecordings().toSet())
        assertTrue(runCatching { store.readRecording(cut) }.isFailure)
        store.deleteAudio(orphan)
        assertEquals(listOf(cut), store.unsavedRecordings())
        assertTrue(runCatching { store.readRecording("../../etc/passwd") }.isFailure)
    }

    @Test
    fun deleteAllRemovesRowsAudioAndTheKeyAndReopensFresh() {
        val twinFile = File(dir, "twin_store.db")
        val twin = TwinStore(context, twinFile, cipher)
        twin.add("a typed message", "pkg", 1)
        val (audioId, _) = recording()
        store.add(JournalKinds.ANSWER, JSONObject().put("text", secret).put("audio", JSONArray().put(JSONObject().put("file", audioId))), 1)
        val oldKey = cipher.key
        val diagnostics = DiagnosticsStore(File(context.cacheDir, "diagnostics-delete-all-test").also { it.deleteRecursively(); it.mkdirs() })
        val now = 1_700_000_000_000L
        diagnostics.recordCrash(CrashRecord(now, "java.lang.RuntimeException", "java.lang.RuntimeException\n", "1.0", "Android 15"))
        TwinVault.deleteAll(store, twin, diagnostics = diagnostics)
        assertTrue(diagnostics.listCrashes(nowEpochMs = now).isEmpty())
        assertEquals(1, cipher.destroyed)
        assertTrue(allFiles().map { it.name }.toString(), allFiles().isEmpty())
        assertEquals(0, store.count())
        assertTrue(store.all().isEmpty())
        // Reopening after delete-all works with a fresh key.
        store.add(JournalKinds.ANSWER, JSONObject().put("text", "new start"), 5)
        assertFalse(oldKey == cipher.key)
        assertEquals(listOf("new start"), store.all().map { it.body.getString("text") })
        twin.close()
    }

    @Test
    fun productionJournalLivesInNoBackupStorage() {
        val d = JournalStore.dir(context)
        assertTrue(d.path.startsWith(context.noBackupFilesDir.path))
        assertFalse(d.path.startsWith(context.filesDir.path + File.separator))
    }

    @Test
    fun withoutMicPermissionRecordingRefusesAndCreatesNoFile() {
        val recorder = JournalRecorder(context, store)
        assertFalse(recorder.hasPermission())
        assertTrue(runCatching { recorder.start() }.isFailure)
        assertFalse(recorder.isRecording)
        assertTrue(allFiles().isEmpty())
        // Text answers still save.
        store.add(JournalKinds.ANSWER, JSONObject().put("text", "typed instead"), 1)
        assertEquals(1, store.count())
    }
}
