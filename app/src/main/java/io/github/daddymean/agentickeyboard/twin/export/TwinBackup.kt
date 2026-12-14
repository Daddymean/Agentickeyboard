package io.github.daddymean.agentickeyboard.twin.export

import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.capsule.Capsule
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleStore
import io.github.daddymean.agentickeyboard.twin.journal.JournalRecord
import io.github.daddymean.agentickeyboard.twin.journal.JournalStore
import io.github.daddymean.agentickeyboard.twin.memory.LegacyVault
import io.github.daddymean.agentickeyboard.twin.memory.MemoryStore
import io.github.daddymean.agentickeyboard.twin.memory.VaultState
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What one backup wrote, or one restore put back (counts only; never any content). */
data class BackupSummary(
    val messages: Int,
    val journalRecords: Int,
    val recordings: Int,
    val memories: Int,
    val capsules: Int
)

/** The backup could not be used; nothing on the phone was changed. */
class TwinBackupError(message: String) : Exception(message)

/**
 * Twin backup and restore: the uninstall safety net.
 *
 * The KEYBOARD-026 export ([TwinExporter]) is scrubbed and one-way, for the training
 * machine. This is the other half: an exact, unscrubbed copy of the twin stores in the
 * same passphrase archive ([PassphraseArchive], AES-256-GCM, PBKDF2-SHA256), meant to
 * be restored into a clean install after an uninstall, a lost phone, or a debug-build
 * replacement. Because it is unscrubbed it is more sensitive than the export: the
 * passphrase is the only protection, exactly as with the export.
 *
 * Inside the encryption is a ZIP with a manifest (format, counts, SHA-256 and size of
 * every file) written last:
 * - `twin/messages.jsonl`: every typed-message entry, exact (`id`, `at`, `package`, `text`);
 * - `journal/records.jsonl`: every journal record, exact (`id`, `at`, `kind`, `body`);
 * - `audio/<id>.flac`: each recording the records reference, bit-exact;
 * - `memory/vault.json`: the whole vault state (approved memories, rejected sources,
 *   core blocks) as [LegacyVault.toJson];
 * - `capsules/<id>.json`: each time capsule as [Capsule.toJson] (audio embedded).
 *
 * Deliberately excluded: consent state, dead-man state (restoring stale key-holder
 * state would be dangerous), embedding vectors (derived; rebuilt from memories),
 * preferences and action grants, and keyboard learned data (a separate subsystem).
 *
 * Restore is verify-then-write: the whole archive is decrypted, every manifest hash
 * is checked, and every entry is parsed before any store is touched. A wrong
 * passphrase, a corrupt or truncated file, an unknown format/version, or a hash
 * mismatch changes nothing. Restore only runs into empty stores (a clean install);
 * merging into or overwriting existing twin data is refused. If a write fails midway,
 * what was added is removed again, best effort.
 */
class TwinBackup(
    private val twin: TwinStore,
    private val journal: JournalStore,
    private val memory: MemoryStore,
    private val capsules: CapsuleStore
) {

    fun backup(out: OutputStream, passphrase: CharArray, nowMillis: Long, iterations: Int = PassphraseArchive.ITERATIONS): BackupSummary {
        val normalized = TwinExporter.normalize(passphrase)
        try {
            return write(PassphraseArchive.Writer(out, normalized, iterations), nowMillis)
        } finally {
            normalized.fill('\u0000')
        }
    }

    private fun write(writer: PassphraseArchive.Writer, nowMillis: Long): BackupSummary {
        var messages = 0
        var records = 0
        var recordings = 0
        var capsuleCount = 0
        val vault = memory.load()
        val files = JSONObject()
        writer.use { enc ->
            val zip = ZipOutputStream(NonClosing(enc))
            fun entry(name: String, write: (OutputStream) -> Unit) {
                zip.putNextEntry(ZipEntry(name).apply { time = nowMillis })
                val digest = MessageDigest.getInstance("SHA-256")
                val counting = Hashing(zip, digest)
                write(counting)
                zip.closeEntry()
                files.put(name, JSONObject().put("sha256", hex(digest.digest())).put("bytes", counting.count))
            }

            entry(MESSAGES) { o ->
                twin.forEach { e ->
                    o.write((JSONObject().put("id", e.id).put("at", e.atMillis)
                        .put("package", e.packageName ?: JSONObject.NULL).put("text", e.text)
                        .toString() + "\n").toByteArray(Charsets.UTF_8))
                    messages++
                }
            }

            val audioIds = ArrayList<String>()
            entry(RECORDS) { o ->
                for (r in journal.all()) {
                    o.write((JSONObject().put("id", r.id).put("at", r.atMillis).put("kind", r.kind).put("body", r.body)
                        .toString() + "\n").toByteArray(Charsets.UTF_8))
                    records++
                    audioIds += JournalStore.audioIds(r.body)
                }
            }

            for (id in audioIds.distinct()) {
                val bytes = journal.readRecording(id)
                entry("$AUDIO_DIR$id.flac") { it.write(bytes) }
                bytes.fill(0)
                recordings++
            }

            entry(VAULT) { o -> o.write(LegacyVault.toJson(vault).toString().toByteArray(Charsets.UTF_8)) }

            for (c in capsules.all()) {
                entry("$CAPSULES_DIR${c.id}.json") { it.write(c.toJson().toString().toByteArray(Charsets.UTF_8)) }
                capsuleCount++
            }

            val manifest = JSONObject()
                .put("format", FORMAT)
                .put("created_at_ms", nowMillis)
                .put("counts", JSONObject().put("messages", messages).put("journal_records", records)
                    .put("recordings", recordings).put("memories", vault.memories.size).put("capsules", capsuleCount))
                .put("files", files)
            zip.putNextEntry(ZipEntry(MANIFEST).apply { time = nowMillis })
            zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.finish()
        }
        return BackupSummary(messages, records, recordings, vault.memories.size, capsuleCount)
    }

    /**
     * Restores a backup into empty stores. [spoolDir] holds decrypted entries while
     * they are verified; it is wiped before this returns, success or failure.
     * Throws [TwinBackupError] with nothing changed on any verification failure.
     */
    fun restore(input: InputStream, passphrase: CharArray, spoolDir: File): BackupSummary {
        requireEmpty()
        val normalized = TwinExporter.normalize(passphrase)
        try {
            val parsed = try {
                spoolAndParse(input, normalized, spoolDir)
            } catch (e: TwinBackupError) {
                throw e
            } catch (e: Exception) {
                throw TwinBackupError("That file could not be opened: wrong passphrase, or it is damaged or not a twin backup. Nothing was changed.")
            }
            return apply(parsed)
        } finally {
            normalized.fill('\u0000')
            spoolDir.deleteRecursively()
        }
    }

    private fun requireEmpty() {
        val vault = memory.load()
        val empty = twin.count() == 0 && journal.count() == 0 && capsules.all().isEmpty() &&
            vault.memories.isEmpty() && vault.rejected.isEmpty() && vault.core.all { it.value.isBlank() }
        if (!empty) throw TwinBackupError(
            "Restore only runs into a clean install, and this phone already has twin data. " +
                "Nothing was changed. (Merging a backup into existing data is not supported yet.)"
        )
    }

    private class Parsed(
        val messages: List<JSONObject>,
        val records: List<JournalRecord>,
        val audio: Map<String, File>,
        val vault: VaultState,
        val capsules: List<Capsule>
    )

    /** Decrypts, hash-checks and parses everything. Touches no store. */
    private fun spoolAndParse(input: InputStream, passphrase: CharArray, spoolDir: File): Parsed {
        spoolDir.mkdirs()
        val spooled = LinkedHashMap<String, Pair<File, Pair<String, Long>>>()
        var manifest: JSONObject? = null
        val reader = PassphraseArchive.Reader(input, passphrase)
        ZipInputStream(reader).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                require(!e.isDirectory && e.name !in spooled && SAFE_NAME.matches(e.name)) { "bad entry in backup" }
                if (e.name == MANIFEST) {
                    manifest = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                } else {
                    val f = File(spoolDir, e.name.replace('/', '_'))
                    val digest = MessageDigest.getInstance("SHA-256")
                    var n = 0L
                    f.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val r = zip.read(buf); if (r < 0) break
                            out.write(buf, 0, r); digest.update(buf, 0, r); n += r
                        }
                    }
                    spooled[e.name] = f to (hex(digest.digest()) to n)
                }
            }
            // Decrypt to the very end so a truncated or tampered tail is detected.
            val tail = ByteArray(65536)
            while (reader.read(tail) >= 0) Unit
        }
        val m = manifest ?: throw TwinBackupError("That file is not a twin backup (no manifest). Nothing was changed.")
        if (m.optString("format") != FORMAT) throw TwinBackupError(
            "That file is not a twin backup this version understands (format '${m.optString("format")}'). Nothing was changed."
        )
        val files = m.getJSONObject("files")
        if (files.keys().asSequence().toSet() != spooled.keys) throw TwinBackupError("The backup's file list does not match its manifest. Nothing was changed.")
        for ((name, v) in spooled) {
            val f = files.getJSONObject(name)
            if (f.getString("sha256") != v.second.first || f.getLong("bytes") != v.second.second)
                throw TwinBackupError("The backup is damaged (hash mismatch: $name). Nothing was changed.")
        }

        fun lines(name: String): List<JSONObject> = spooled[name]?.first
            ?.readLines(Charsets.UTF_8)?.filter { it.isNotBlank() }?.map(::JSONObject) ?: emptyList()

        val messages = lines(MESSAGES)
        val records = lines(RECORDS).map { o ->
            JournalRecord(o.getLong("id"), o.getLong("at"), o.getString("kind"), o.getJSONObject("body"))
        }
        val audio = spooled.filterKeys { it.startsWith(AUDIO_DIR) }
            .mapKeys { it.key.removePrefix(AUDIO_DIR).removeSuffix(".flac") }
            .mapValues { it.value.first }
        // Every referenced recording must be present, or the restore would be partial.
        val referenced = records.flatMap { JournalStore.audioIds(it.body) }.toSet()
        if (!audio.keys.containsAll(referenced)) throw TwinBackupError("The backup is missing recordings its records point to. Nothing was changed.")
        val vault = spooled[VAULT]?.let { LegacyVault.fromJson(JSONObject(it.first.readText(Charsets.UTF_8))) } ?: VaultState()
        val capsuleList = spooled.filterKeys { it.startsWith(CAPSULES_DIR) }
            .map { Capsule.fromJson(JSONObject(it.value.first.readText(Charsets.UTF_8))) }
        return Parsed(messages, records, audio, vault, capsuleList)
    }

    /** Writes a verified backup into the (empty) stores; rolls back on failure. */
    private fun apply(p: Parsed): BackupSummary {
        val addedMessages = ArrayList<Long>()
        val addedRecords = ArrayList<Long>()
        val addedAudio = ArrayList<String>()
        val addedCapsules = ArrayList<String>()
        var vaultSaved = false
        try {
            for (o in p.messages) {
                val id = o.getLong("id")
                twin.restore(id, o.getString("text"),
                    if (o.isNull("package")) null else o.optString("package").takeIf { it.isNotEmpty() },
                    o.getLong("at"))
                addedMessages += id
            }
            for (r in p.records) {
                journal.restore(r)
                addedRecords += r.id
            }
            for ((id, file) in p.audio) {
                file.inputStream().use { journal.writeRecording(id, it) }
                addedAudio += id
            }
            memory.save(p.vault)
            vaultSaved = true
            for (c in p.capsules) {
                capsules.save(c)
                addedCapsules += c.id
            }
        } catch (e: Exception) {
            // Best-effort rollback: the stores were empty, so removing what was
            // added returns them to empty.
            runCatching { addedCapsules.forEach { capsules.delete(it) } }
            if (vaultSaved) runCatching { memory.delete() }
            runCatching { addedAudio.forEach { journal.deleteAudio(it) } }
            runCatching { addedRecords.forEach { journal.delete(it) } }
            runCatching { twin.deleteMany(addedMessages) }
            throw TwinBackupError("Restore failed partway and was rolled back. Nothing was kept.")
        }
        return BackupSummary(p.messages.size, p.records.size, p.audio.size, p.vault.memories.size, p.capsules.size)
    }

    private class Hashing(out: OutputStream, private val digest: MessageDigest) : FilterOutputStream(out) {
        var count = 0L
        override fun write(b: Int) { out.write(b); digest.update(b.toByte()); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); digest.update(b, off, len); count += len }
        override fun close() = Unit
    }

    private class NonClosing(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }

    companion object {
        const val FORMAT = "agentickeyboard-twin-backup-v1"
        const val FILE_EXTENSION = ".aktb"
        const val MESSAGES = "twin/messages.jsonl"
        const val RECORDS = "journal/records.jsonl"
        const val AUDIO_DIR = "audio/"
        const val VAULT = "memory/vault.json"
        const val CAPSULES_DIR = "capsules/"
        const val MANIFEST = "manifest.json"

        /** Entry names this format may contain; anything else is refused before spooling. */
        private val SAFE_NAME = Regex(
            "(twin/messages\\.jsonl|journal/records\\.jsonl|memory/vault\\.json|manifest\\.json|" +
                "audio/[0-9a-f-]{36}\\.flac|capsules/[0-9a-f]{16}\\.json)"
        )

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        /** Verifies a backup without restoring it (the read-back check after writing). */
        fun verify(input: InputStream, passphrase: CharArray, spoolDir: File): JSONObject {
            val normalized = TwinExporter.normalize(passphrase)
            try {
                // Reuse the restore parser against throwaway empty stores is wasteful;
                // verify manifest + hashes directly, mirroring TwinExporter.verify.
                val seen = HashMap<String, Pair<String, Long>>()
                var manifest: JSONObject? = null
                val reader = PassphraseArchive.Reader(input, normalized)
                ZipInputStream(reader).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (e.name == MANIFEST) {
                            manifest = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                        } else {
                            val digest = MessageDigest.getInstance("SHA-256")
                            var n = 0L
                            val buf = ByteArray(65536)
                            while (true) {
                                val r = zip.read(buf); if (r < 0) break
                                digest.update(buf, 0, r); n += r
                            }
                            seen[e.name] = hex(digest.digest()) to n
                        }
                    }
                    val tail = ByteArray(65536)
                    while (reader.read(tail) >= 0) Unit
                }
                val m = manifest ?: error("manifest missing")
                require(m.getString("format") == FORMAT) { "unknown format" }
                val files = m.getJSONObject("files")
                require(files.keys().asSequence().toSet() == seen.keys) { "file list does not match the manifest" }
                for ((name, v) in seen) {
                    val f = files.getJSONObject(name)
                    require(f.getString("sha256") == v.first && f.getLong("bytes") == v.second) { "hash mismatch: $name" }
                }
                return m
            } finally {
                normalized.fill('\u0000')
                spoolDir.deleteRecursively()
            }
        }
    }
}
