package io.github.daddymean.agentickeyboard.twin.export

import io.github.daddymean.agentickeyboard.twin.TwinEntry
import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.capsule.Capsule
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleStore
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
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What one backup wrote, or one clean-install restore put back (counts only; never any content). */
data class BackupSummary(
    val messages: Int,
    val journalRecords: Int,
    val recordings: Int,
    val memories: Int,
    val capsules: Int
)

/** Counts for one merge outcome. Numbers only; never any record content. */
data class MergeCounts(
    val messages: Int = 0,
    val journalRecords: Int = 0,
    val recordings: Int = 0,
    val memories: Int = 0,
    val rejected: Int = 0,
    val coreBlocks: Int = 0,
    val capsules: Int = 0
) {
    fun phrase(): String = listOf(
        piece(messages, "message"),
        piece(journalRecords, "journal record"),
        piece(recordings, "recording"),
        piece(memories, "memory", "memories"),
        piece(rejected, "rejected source"),
        piece(coreBlocks, "core block"),
        piece(capsules, "time capsule")
    ).joinToString(", ")

    private fun piece(n: Int, singular: String, plural: String = singular + "s") =
        "$n ${if (n == 1) singular else plural}"
}

/**
 * What a merge would change, counted before anything is written.
 * [remappedRecords] is how many added records took a new id so an on-device id could stay.
 */
data class MergeSummary(
    val added: MergeCounts,
    val duplicates: MergeCounts,
    val keptExisting: MergeCounts,
    val remappedRecords: Int
) {
    fun describe(): String = buildString {
        append("This phone already has twin data. Merging adds only what is not already here. ")
        append("On a conflict, the copy already on the phone stays as it is and is never overwritten.\n\n")
        append("Add: ${added.phrase()}\n")
        append("Skip as duplicates: ${duplicates.phrase()}\n")
        append("Keep existing on conflict: ${keptExisting.phrase()}")
        if (remappedRecords > 0) {
            append("\n\nWhere a backup record used an id already on this phone, that backup record was added under a new id ")
            append("so the on-device record stays put and references still point at the right record.")
        }
        append("\n\nNothing is written until you confirm.")
    }
}

/** The backup could not be used; nothing on the phone was changed. */
class TwinBackupError(message: String) : Exception(message)

/**
 * Twin backup and restore: the uninstall safety net.
 *
 * The KEYBOARD-026 export ([TwinExporter]) is scrubbed and one-way, for the training
 * machine. This is the other half: an exact, unscrubbed copy of the twin stores in the
 * same passphrase archive ([PassphraseArchive], AES-256-GCM, PBKDF2-SHA256). Keith
 * (Dec 14): the passphrase is the only protection. Backups stay manual.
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
 * A clean-install [restore] still writes the archive back into empty stores, with the
 * original ids. [previewMerge] / [commitMerge] merge into a twin that already has data:
 * the whole archive is decrypted, authenticated and parsed before any store is touched;
 * records already present (same id and content, or the same content under another id)
 * are skipped; on an id conflict the on-device record is kept byte-for-byte and the
 * backup's different record is added under a new id, with journal, audio, memory and
 * rejected-source references rewritten so nothing dangles. There is no overwrite and
 * no replace. A failure while writing restores the store files from a snapshot taken
 * before the write.
 */
class TwinBackup(
    private val twin: TwinStore,
    private val journal: JournalStore,
    private val memory: MemoryStore,
    private val capsules: CapsuleStore
) {
    /**
     * Test hook: throw after this many successful store writes so a rollback can be
     * proven. Null disables it. Never set from production code.
     */
    internal var failAfterSuccessfulWrites: Int? = null
    internal var successfulWrites: Int = 0

    fun backup(out: OutputStream, passphrase: CharArray, nowMillis: Long, iterations: Int = PassphraseArchive.ITERATIONS): BackupSummary {
        recoverIfNeeded()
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
                try {
                    entry("$AUDIO_DIR$id.flac") { it.write(bytes) }
                } finally {
                    bytes.fill(0)
                }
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

    /** True when a clean-install restore is allowed: every store this backup touches is empty. */
    fun isEmpty(): Boolean {
        recoverIfNeeded()
        return storesEmpty()
    }

    /**
     * Restores a backup into empty stores. [spoolDir] holds decrypted entries while
     * they are verified; it is wiped before this returns, success or failure.
     * Throws [TwinBackupError] with nothing changed on any verification failure.
     */
    fun restore(input: InputStream, passphrase: CharArray, spoolDir: File): BackupSummary {
        recoverIfNeeded()
        requireEmpty()
        val normalized = TwinExporter.normalize(passphrase)
        try {
            val parsed = openParsed(input, normalized, spoolDir)
            protectedWrite("Restore failed partway and was rolled back. Nothing was kept.") {
                applyExact(parsed)
            }
            return BackupSummary(parsed.messages.size, parsed.records.size, parsed.audio.size, parsed.vault.memories.size, parsed.capsules.size)
        } finally {
            normalized.fill('\u0000')
            spoolDir.deleteRecursively()
        }
    }

    /**
     * Decrypts and checks the whole archive, then plans a merge. Touches no store
     * except to read what is already there. [spoolDir] keeps decrypted recordings
     * until [commitMerge] or [MergePlan.discard].
     */
    fun previewMerge(input: InputStream, passphrase: CharArray, spoolDir: File): MergePlan {
        recoverIfNeeded()
        val normalized = TwinExporter.normalize(passphrase)
        try {
            val parsed = openParsed(input, normalized, spoolDir)
            val resolved = plan(parsed)
            return MergePlan(resolved.summary, resolved.fingerprint, parsed, spoolDir)
        } catch (e: Exception) {
            spoolDir.deleteRecursively()
            throw e
        } finally {
            normalized.fill('\u0000')
        }
    }

    /**
     * Writes a plan from [previewMerge]. If the twin changed since the preview, or a
     * write fails, no store keeps the partial result.
     */
    fun commitMerge(plan: MergePlan): MergeSummary {
        if (!plan.begin()) throw TwinBackupError("This merge was cancelled. Nothing was changed.")
        try {
            recoverIfNeeded()
            val resolved = plan(plan.parsed)
            if (resolved.fingerprint != plan.fingerprint) {
                throw TwinBackupError("The twin changed while you were confirming. Nothing was written.")
            }
            if (resolved.hasWrites) {
                protectedWrite("The merge failed partway and was rolled back. The twin is unchanged.") {
                    applyResolved(resolved)
                }
            }
            return resolved.summary
        } finally {
            plan.finish()
        }
    }

    private fun openParsed(input: InputStream, passphrase: CharArray, spoolDir: File): Parsed = try {
        spoolAndParse(input, passphrase, spoolDir)
    } catch (e: TwinBackupError) {
        throw e
    } catch (e: Exception) {
        throw TwinBackupError("That file could not be opened: wrong passphrase, or it is damaged or not a twin backup. Nothing was changed.")
    }

    private fun requireEmpty() {
        if (!storesEmpty()) throw TwinBackupError(
            "This phone already has twin data, so a clean-install restore was not run. Nothing was changed. Merge the backup instead."
        )
    }

    private fun storesEmpty(): Boolean {
        val vault = memory.load()
        return twin.count() == 0 && journal.count() == 0 && capsules.all().isEmpty() &&
            vault.memories.isEmpty() && vault.rejected.isEmpty() && vault.core.all { it.value.isBlank() }
    }

    internal class Parsed(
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
                if (e.isDirectory || e.name in spooled) {
                    throw TwinBackupError("That file contains an entry this version refuses. Nothing was changed.")
                }
                // The leaf is a fixed name or a regex capture, never the raw entry name.
                val safe = spoolFile(spoolDir, e.name)
                if (e.name == MANIFEST) {
                    manifest = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                } else {
                    val digest = MessageDigest.getInstance("SHA-256")
                    var n = 0L
                    safe.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val r = zip.read(buf); if (r < 0) break
                            out.write(buf, 0, r); digest.update(buf, 0, r); n += r
                        }
                    }
                    spooled[e.name] = safe to (hex(digest.digest()) to n)
                }
            }
            // Decrypt to the very end so a truncated or tampered tail is detected.
            val tail = ByteArray(65536)
            while (reader.read(tail) >= 0) {
                // Drain the authenticated tail. The read is the check.
            }
        }
        val m = manifest ?: throw TwinBackupError("That file is not a twin backup (no manifest). Nothing was changed.")
        if (m.optString("format") != FORMAT) throw TwinBackupError(
            "That file is not a twin backup this version understands (format '${m.optString("format")}'). Nothing was changed."
        )
        val files = m.optJSONObject("files") ?: throw TwinBackupError("The backup's file list does not match its manifest. Nothing was changed.")
        if (files.keys().asSequence().toSet() != spooled.keys) throw TwinBackupError("The backup's file list does not match its manifest. Nothing was changed.")
        for ((name, v) in spooled) {
            val f = files.optJSONObject(name) ?: throw TwinBackupError("The backup's file list does not match its manifest. Nothing was changed.")
            if (f.optString("sha256") != v.second.first || f.optLong("bytes", -1L) != v.second.second)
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
        val referenced = records.flatMap { JournalStore.audioIds(it.body) }.toSet()
        if (!audio.keys.containsAll(referenced)) throw TwinBackupError("The backup is missing recordings its records point to. Nothing was changed.")
        val vault = spooled[VAULT]?.let { LegacyVault.fromJson(JSONObject(it.first.readText(Charsets.UTF_8))) } ?: VaultState()
        val capsuleList = spooled.filterKeys { it.startsWith(CAPSULES_DIR) }
            .map { Capsule.fromJson(JSONObject(it.value.first.readText(Charsets.UTF_8))) }
        val parsed = Parsed(messages, records, audio, vault, capsuleList)
        validate(parsed)
        return parsed
    }

    private fun validate(p: Parsed) {
        val messageIds = HashSet<Long>()
        for (o in p.messages) {
            val id = o.getLong("id")
            if (id <= 0L || !messageIds.add(id)) throw TwinBackupError("The backup's messages are not usable. Nothing was changed.")
        }
        val recordIds = HashSet<Long>()
        for (r in p.records) {
            if (r.id <= 0L || !recordIds.add(r.id)) throw TwinBackupError("The backup's journal is not usable. Nothing was changed.")
        }
        if (p.audio.keys.any { !RECORDING_ID.matches(it) }) {
            throw TwinBackupError("The backup's recordings are not usable. Nothing was changed.")
        }
        val memoryIds = HashSet<String>()
        for (mem in p.vault.memories) {
            if (mem.id.isBlank() || mem.id.length > 80 || !memoryIds.add(mem.id)) {
                throw TwinBackupError("The backup's memories are not usable. Nothing was changed.")
            }
            if (mem.source.recordId !in recordIds) {
                throw TwinBackupError("The backup has a memory whose journal record is missing. Nothing was changed.")
            }
        }
        val capsuleIds = HashSet<String>()
        for (c in p.capsules) {
            if (!CAPSULE_ID.matches(c.id) || !capsuleIds.add(c.id)) {
                throw TwinBackupError("The backup's time capsules are not usable. Nothing was changed.")
            }
        }
    }

    private class OutMessage(val id: Long, val text: String, val pkg: String?, val at: Long)

    private class Resolved(
        val summary: MergeSummary,
        val fingerprint: String,
        val messages: List<OutMessage>,
        val records: List<JournalRecord>,
        val audio: List<Pair<String, File>>,
        val vault: VaultState,
        val writeVault: Boolean,
        val capsules: List<Capsule>
    ) {
        val hasWrites: Boolean
            get() = messages.isNotEmpty() || records.isNotEmpty() || audio.isNotEmpty() || capsules.isNotEmpty() || writeVault
    }

    /**
     * Plans the merge from a fully parsed archive and a read of the current stores.
     * Same inputs always produce the same ids, so a confirm can detect a twin that
     * changed while the summary was on screen.
     */
    private fun plan(p: Parsed): Resolved = try {
        planChecked(p)
    } catch (e: TwinBackupError) {
        throw e
    } catch (e: Exception) {
        throw TwinBackupError("That backup could not be read. Nothing was changed.")
    }

    private fun planChecked(p: Parsed): Resolved {
        val deviceMessages = ArrayList<TwinEntry>()
        twin.forEach { deviceMessages += it }
        val deviceRecords = journal.all()
        val deviceAudioIds = (deviceRecords.flatMap { JournalStore.audioIds(it.body) } + journal.unsavedRecordings(deviceRecords)).toSet()
        val deviceVault = memory.load()
        val deviceCapsules = capsules.all()

        val deviceAudioHash = HashMap<String, String>()
        fun deviceAudio(id: String): String = deviceAudioHash.getOrPut(id) {
            val bytes = try {
                journal.readRecording(id)
            } catch (e: Exception) {
                throw TwinBackupError("A recording already on this phone could not be opened, so nothing was changed.")
            }
            try { sha256(bytes) } finally { bytes.fill(0) }
        }
        val importAudioHash = HashMap<String, String>()
        fun importAudio(id: String): String = importAudioHash.getOrPut(id) {
            sha256(p.audio.getValue(id))
        }

        val deviceRecordHash = deviceRecords.associate { it.id to journalHash(it.kind, it.atMillis, it.body, ::deviceAudio) }
        val importRecordHash = p.records.associate { it.id to journalHash(it.kind, it.atMillis, it.body, ::importAudio) }

        val added = Tally()
        val dups = Tally()
        val kept = Tally()
        var remapped = 0
        val lines = ArrayList<String>()

        // Recordings first, so journal bodies can store the id that will really exist.
        val audioIds = StringIds(deviceAudioIds, p.audio.keys, ::uuidShape)
        val audioByHash = HashMap<String, String>()
        for (id in deviceAudioIds) audioByHash.putIfAbsent(deviceAudio(id), id)
        val audioMap = HashMap<String, String>()
        val audioWrites = ArrayList<Pair<String, File>>()
        for (id in p.audio.keys.sorted()) {
            val hash = importAudio(id)
            val existing = audioByHash[hash]
            if (existing != null) {
                audioMap[id] = existing
                dups.recordings++
                lines += "A dup $id->$existing"
            } else if (audioIds.onDevice(id)) {
                val fresh = audioIds.fresh("audio:$id:$hash")
                audioMap[id] = fresh
                audioByHash[hash] = fresh
                audioWrites += fresh to p.audio.getValue(id)
                added.recordings++
                kept.recordings++
                remapped++
                lines += "A conflict $id->$fresh"
            } else {
                audioMap[id] = id
                audioByHash[hash] = id
                audioWrites += id to p.audio.getValue(id)
                added.recordings++
                lines += "A add $id->$id"
            }
        }

        val recordIds = LongIds(deviceRecords.map { it.id }.toSet(), p.records.map { it.id }.toSet())
        val recordByHash = HashMap<String, Long>()
        for (r in deviceRecords) recordByHash.putIfAbsent(deviceRecordHash.getValue(r.id), r.id)
        val recordMap = HashMap<Long, Long>()
        val recordWrites = ArrayList<JournalRecord>()
        for (r in p.records.sortedBy { it.id }) {
            val hash = importRecordHash.getValue(r.id)
            val existing = recordByHash[hash]
            val body = remapAudio(r.body, audioMap)
            if (existing != null) {
                recordMap[r.id] = existing
                dups.journalRecords++
                lines += "J dup ${r.id}->$existing"
            } else if (recordIds.onDevice(r.id)) {
                val fresh = recordIds.fresh()
                recordMap[r.id] = fresh
                recordByHash[hash] = fresh
                recordWrites += JournalRecord(fresh, r.atMillis, r.kind, body)
                added.journalRecords++
                kept.journalRecords++
                remapped++
                lines += "J conflict ${r.id}->$fresh"
            } else {
                recordMap[r.id] = r.id
                recordByHash[hash] = r.id
                recordWrites += JournalRecord(r.id, r.atMillis, r.kind, body)
                added.journalRecords++
                lines += "J add ${r.id}->${r.id}"
            }
        }

        val messageIds = LongIds(deviceMessages.map { it.id }.toSet(), p.messages.map { it.getLong("id") }.toSet())
        val messageByHash = HashMap<String, Long>()
        for (m in deviceMessages) messageByHash.putIfAbsent(messageHash(m.text, m.packageName, m.atMillis), m.id)
        val messageWrites = ArrayList<OutMessage>()
        for (o in p.messages.sortedBy { it.getLong("id") }) {
            val id = o.getLong("id")
            val text = o.getString("text")
            val pkg = if (o.isNull("package")) null else o.optString("package").takeIf { it.isNotEmpty() }
            val at = o.getLong("at")
            val hash = messageHash(text, pkg, at)
            val existing = messageByHash[hash]
            if (existing != null) {
                dups.messages++
                lines += "M dup $id->$existing"
            } else if (messageIds.onDevice(id)) {
                val fresh = messageIds.fresh()
                messageByHash[hash] = fresh
                messageWrites += OutMessage(fresh, text, pkg, at)
                added.messages++
                kept.messages++
                remapped++
                lines += "M conflict $id->$fresh"
            } else {
                messageByHash[hash] = id
                messageWrites += OutMessage(id, text, pkg, at)
                added.messages++
                lines += "M add $id->$id"
            }
        }

        fun journalContent(id: Long, imported: Boolean): String = if (imported) {
            importRecordHash[id] ?: throw TwinBackupError("The backup has a memory whose journal record is missing. Nothing was changed.")
        } else {
            deviceRecordHash[id] ?: "missing:$id"
        }
        val memoryIds = StringIds(deviceVault.memories.map { it.id }.toSet(), p.vault.memories.map { it.id }.toSet(), ::memoryShape)
        val memoryByHash = HashMap<String, String>()
        for (m in deviceVault.memories) {
            memoryByHash.putIfAbsent(memoryHash(m, journalContent(m.source.recordId, imported = false)), m.id)
        }
        val memoryWrites = ArrayList<Memory>()
        for (m in p.vault.memories.sortedBy { it.id }) {
            val hash = memoryHash(m, journalContent(m.source.recordId, imported = true))
            val targetRecord = recordMap[m.source.recordId]
                ?: throw TwinBackupError("The backup has a memory whose journal record is missing. Nothing was changed.")
            val existing = memoryByHash[hash]
            if (existing != null) {
                dups.memories++
                lines += "R dup ${m.id}->$existing"
            } else if (memoryIds.onDevice(m.id)) {
                val fresh = memoryIds.fresh("memory:${m.id}:$hash")
                memoryByHash[hash] = fresh
                memoryWrites += m.copy(id = fresh, source = SourceRef(targetRecord, m.source.field))
                added.memories++
                kept.memories++
                remapped++
                lines += "R conflict ${m.id}->$fresh"
            } else {
                memoryByHash[hash] = m.id
                memoryWrites += m.copy(source = SourceRef(targetRecord, m.source.field))
                added.memories++
                lines += "R add ${m.id}->${m.id}"
            }
        }

        val rejected = HashSet(deviceVault.rejected)
        for (key in p.vault.rejected.sorted()) {
            val mapped = remapRejected(key, recordMap)
            if (mapped in rejected) {
                dups.rejected++
                lines += "X dup $key->$mapped"
            } else {
                rejected += mapped
                added.rejected++
                lines += "X add $key->$mapped"
            }
        }

        val core = ArrayList<CoreBlock>()
        for ((label, title) in LegacyVault.CORE_LABELS) {
            val cur = deviceVault.coreBlock(label) ?: CoreBlock(label, title, "", 0L)
            val inc = deviceImportedCore(p.vault, label)
            when {
                cur.value.trim() == inc -> {
                    if (inc.isNotEmpty()) {
                        dups.coreBlocks++
                        lines += "C dup $label"
                    }
                    core += cur
                }
                cur.value.isNotBlank() -> {
                    kept.coreBlocks++
                    lines += "C keep $label"
                    core += cur
                }
                else -> {
                    added.coreBlocks++
                    lines += "C add $label"
                    val updated = p.vault.coreBlock(label)?.updatedAtMillis ?: 0L
                    core += CoreBlock(label, title, inc, updated)
                }
            }
        }
        val mergedVault = VaultState(deviceVault.memories + memoryWrites, rejected, core)
        val writeVault = mergedVault != deviceVault

        val capsuleIds = StringIds(deviceCapsules.map { it.id }.toSet(), p.capsules.map { it.id }.toSet(), ::capsuleShape)
        val capsuleByHash = HashMap<String, String>()
        for (c in deviceCapsules) capsuleByHash.putIfAbsent(capsuleHash(c), c.id)
        val capsuleWrites = ArrayList<Capsule>()
        for (c in p.capsules.sortedBy { it.id }) {
            val hash = capsuleHash(c)
            val existing = capsuleByHash[hash]
            if (existing != null) {
                dups.capsules++
                lines += "P dup ${c.id}->$existing"
            } else if (capsuleIds.onDevice(c.id)) {
                val fresh = capsuleIds.fresh("capsule:${c.id}:$hash")
                capsuleByHash[hash] = fresh
                capsuleWrites += c.copy(id = fresh)
                added.capsules++
                kept.capsules++
                remapped++
                lines += "P conflict ${c.id}->$fresh"
            } else {
                capsuleByHash[hash] = c.id
                capsuleWrites += c
                added.capsules++
                lines += "P add ${c.id}->${c.id}"
            }
        }

        val summary = MergeSummary(added.build(), dups.build(), kept.build(), remapped)
        return Resolved(
            summary,
            lines.sorted().joinToString("\n"),
            messageWrites,
            recordWrites,
            audioWrites,
            mergedVault,
            writeVault,
            capsuleWrites
        )
    }

    private fun deviceImportedCore(vault: VaultState, label: String): String = (vault.coreBlock(label)?.value ?: "").trim()

    /** Writes a verified backup into empty stores. [protectedWrite] rolls the files back on failure. */
    private fun applyExact(p: Parsed) {
        for (o in p.messages) {
            twin.restore(
                o.getLong("id"), o.getString("text"),
                if (o.isNull("package")) null else o.optString("package").takeIf { it.isNotEmpty() },
                o.getLong("at")
            )
            wrote()
        }
        for (r in p.records) {
            journal.restore(r)
            wrote()
        }
        for ((id, file) in p.audio) {
            file.inputStream().use { journal.writeRecording(id, it) }
            wrote()
        }
        memory.save(p.vault)
        wrote()
        for (c in p.capsules) {
            capsules.save(c)
            wrote()
        }
    }

    /** Inserts only the planned records. Refuses to replace anything already stored. */
    private fun applyResolved(r: Resolved) {
        for (m in r.messages) {
            twin.restore(m.id, m.text, m.pkg, m.at)
            wrote()
        }
        for (rec in r.records) {
            journal.restore(rec)
            wrote()
        }
        for ((id, file) in r.audio) {
            file.inputStream().use { journal.writeRecording(id, it) }
            wrote()
        }
        if (r.writeVault) {
            val current = memory.load()
            for (m in current.memories) check(r.vault.memory(m.id) == m) { "refusing to modify an existing memory" }
            for (c in current.core) {
                if (c.value.isNotBlank()) check(r.vault.coreBlock(c.label) == c) { "refusing to modify an existing core block" }
            }
            check(r.vault.rejected.containsAll(current.rejected)) { "refusing to drop an existing rejected source" }
            memory.save(r.vault)
            wrote()
        }
        for (c in r.capsules) {
            check(!capsules.contains(c.id)) { "refusing to replace an existing time capsule" }
            capsules.save(c)
            wrote()
        }
    }

    private fun wrote() {
        successfulWrites++
        val limit = failAfterSuccessfulWrites ?: return
        if (successfulWrites >= limit) throw IOException("injected")
    }

    /**
     * Copies every store, then runs [block]. On any failure the copies are put back,
     * so a half-written merge does not stay. A crash while [block] is running leaves
     * a marker that the next backup, restore or merge uses to put the copies back.
     */
    private fun protectedWrite(failure: String, block: () -> Unit) {
        val root = journal.rollbackRoot()
        root.deleteRecursively()
        root.mkdirs()
        snapshotInto(root)
        val marker = File(root, "NEEDS_ROLLBACK")
        marker.writeText("1")
        successfulWrites = 0
        try {
            block()
            marker.delete()
        } catch (e: Exception) {
            try {
                restoreSnapshots(root)
                marker.delete()
            } catch (rollback: Exception) {
                throw TwinBackupError("The write failed and the rollback could not be finished. A recovery copy was kept.")
            }
            throw TwinBackupError(failure)
        } finally {
            if (!marker.exists()) root.deleteRecursively()
        }
    }

    private fun recoverIfNeeded() {
        val root = journal.rollbackRoot()
        val marker = File(root, "NEEDS_ROLLBACK")
        if (!marker.exists()) {
            if (root.exists()) root.deleteRecursively()
            return
        }
        restoreSnapshots(root)
        root.deleteRecursively()
    }

    private fun snapshotInto(root: File) {
        twin.snapshotTo(File(root, "twin"))
        journal.snapshotTo(File(root, "journal"))
        memory.snapshotTo(File(root, "memory"))
        capsules.snapshotTo(File(root, "capsules"))
    }

    private fun restoreSnapshots(root: File) {
        twin.restoreSnapshot(File(root, "twin"))
        journal.restoreSnapshot(File(root, "journal"))
        memory.restoreSnapshot(File(root, "memory"))
        capsules.restoreSnapshot(File(root, "capsules"))
    }

    private class Tally {
        var messages = 0
        var journalRecords = 0
        var recordings = 0
        var memories = 0
        var rejected = 0
        var coreBlocks = 0
        var capsules = 0
        fun build() = MergeCounts(messages, journalRecords, recordings, memories, rejected, coreBlocks, capsules)
    }

    /** Ids already on the phone, plus fresh ids that cannot collide with the backup's own ids. */
    private class LongIds(original: Set<Long>, imported: Set<Long>) {
        private val onDevice = original
        private var next = (original + imported).filter { it > 0L }.maxOrNull() ?: 0L
        fun onDevice(id: Long) = id in onDevice
        fun fresh(): Long {
            next++
            if (next <= 0L) throw TwinBackupError("The backup is too large to merge. Nothing was changed.")
            return next
        }
    }

    private class StringIds(original: Set<String>, imported: Set<String>, private val shape: (ByteArray) -> String) {
        private val onDevice = original
        private val taken = HashSet<String>(original + imported)
        fun onDevice(id: String) = id in onDevice
        fun fresh(material: String): String {
            var n = 0
            while (n < 10_000) {
                val id = shape(sha256Bytes("$material#$n".toByteArray(Charsets.UTF_8)))
                if (taken.add(id)) return id
                n++
            }
            throw TwinBackupError("Could not assign a free id. Nothing was changed.")
        }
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

    /**
     * A confirmed merge. Holds no passphrase. [discard] wipes the decrypted spool
     * without writing. [commitMerge] writes, then wipes it.
     */
    class MergePlan internal constructor(
        val summary: MergeSummary,
        internal val fingerprint: String,
        internal val parsed: Parsed,
        private val spoolDir: File
    ) {
        private var open = true
        private var committing = false

        /** Drops the decrypted spool. Does nothing once a commit has started. */
        fun discard() {
            synchronized(this) {
                if (committing || !open) return
                open = false
            }
            spoolDir.deleteRecursively()
        }

        internal fun begin(): Boolean = synchronized(this) {
            if (!open || committing) false else { committing = true; true }
        }

        internal fun finish() {
            synchronized(this) { committing = false; open = false }
            spoolDir.deleteRecursively()
        }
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

        private val AUDIO_ENTRY = Regex("audio/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.flac")
        private val CAPSULE_ENTRY = Regex("capsules/([0-9a-f]{16})\\.json")
        private val RECORDING_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val CAPSULE_ID = Regex("[0-9a-f]{16}")
        private val JOURNAL_KEY = Regex("journal:(\\d+):([^\\s]+)")

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        private fun sha256Bytes(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

        private fun sha256(data: ByteArray): String = hex(sha256Bytes(data))

        private fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return hex(digest.digest())
        }

        private fun sha256(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))

        /**
         * A name this format may spool. The returned leaf contains no path separators.
         * Anything else is refused before a file is created.
         */
        private fun spoolFile(spoolDir: File, entryName: String): File {
            val leaf = when (entryName) {
                MESSAGES -> "messages.jsonl"
                RECORDS -> "records.jsonl"
                VAULT -> "vault.json"
                MANIFEST -> "manifest.json"
                else -> {
                    val audio = AUDIO_ENTRY.matchEntire(entryName)?.groupValues?.getOrNull(1)
                    val capsule = CAPSULE_ENTRY.matchEntire(entryName)?.groupValues?.getOrNull(1)
                    when {
                        audio != null -> "a_$audio.flac"
                        capsule != null -> "c_$capsule.json"
                        else -> throw TwinBackupError("That file contains an entry this version refuses. Nothing was changed.")
                    }
                }
            }
            val root = spoolDir.canonicalFile
            val dest = File(root, leaf).canonicalFile
            val prefix = root.path + File.separator
            if (!dest.path.startsWith(prefix) || dest.parentFile != root) {
                throw TwinBackupError("That file contains an entry this version refuses. Nothing was changed.")
            }
            return dest
        }

        private fun uuidShape(d: ByteArray): String {
            val h = hex(d.copyOf(16))
            return h.substring(0, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16) + "-" +
                h.substring(16, 20) + "-" + h.substring(20, 32)
        }

        private fun memoryShape(d: ByteArray): String = "m-" + hex(d.copyOf(16))

        private fun capsuleShape(d: ByteArray): String = hex(d.copyOf(8))

        private fun messageHash(text: String, pkg: String?, at: Long): String =
            sha256("$text\u0000${pkg ?: ""}\u0000$at")

        private fun journalHash(kind: String, at: Long, body: JSONObject, audioHash: (String) -> String): String {
            val copy = JSONObject(body.toString())
            val audio = copy.optJSONArray("audio")
            if (audio != null) {
                for (i in 0 until audio.length()) {
                    val o = audio.optJSONObject(i) ?: continue
                    val id = o.optString("file")
                    if (id.isNotEmpty()) o.put("file", audioHash(id))
                }
            }
            return sha256("$kind\u0000$at\u0000${canonical(copy)}")
        }

        private fun memoryHash(m: Memory, journalContent: String): String = sha256(
            listOf(m.text, m.source.field, m.sourceText, m.prompt ?: "", m.child ?: "", m.atMillis.toString(),
                m.approvedAtMillis.toString(), m.edited.toString(), journalContent).joinToString("\u0000")
        )

        private fun capsuleHash(c: Capsule): String {
            val audio = c.audio.joinToString("\u0000") { "${it.name}\u0000${it.ms}\u0000${sha256(it.flac)}" }
            return sha256("${c.kid}\u0000${c.title}\u0000${canonical(c.unlock.toJson())}\u0000${c.text}\u0000${c.createdAtMillis}\u0000$audio")
        }

        private fun remapAudio(body: JSONObject, audioMap: Map<String, String>): JSONObject {
            val copy = JSONObject(body.toString())
            val audio = copy.optJSONArray("audio") ?: return copy
            for (i in 0 until audio.length()) {
                val o = audio.optJSONObject(i) ?: continue
                val id = o.optString("file")
                if (id.isEmpty()) continue
                val mapped = audioMap[id] ?: throw TwinBackupError("The backup is missing recordings its records point to. Nothing was changed.")
                o.put("file", mapped)
            }
            return copy
        }

        private fun remapRejected(key: String, recordMap: Map<Long, Long>): String {
            val match = JOURNAL_KEY.matchEntire(key) ?: return key
            // A rejected key can name a record this archive does not carry (a tombstone).
            // Leave that key as it is. Keys for records we did import follow the new id.
            val mapped = recordMap[match.groupValues[1].toLong()] ?: return key
            return "journal:$mapped:${match.groupValues[2]}"
        }

        private fun canonical(value: Any?): String = when (value) {
            null, JSONObject.NULL -> "null"
            is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { k ->
                JSONObject.quote(k) + ":" + canonical(if (value.isNull(k)) null else value.get(k))
            }
            is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
            is String -> JSONObject.quote(value)
            is Boolean -> value.toString()
            is Number -> {
                val asLong = value.toLong()
                if (value.toDouble() == asLong.toDouble()) asLong.toString() else value.toString()
            }
            else -> JSONObject.quote(value.toString())
        }

        /** Verifies a backup without restoring it (the read-back check after writing). */
        fun verify(input: InputStream, passphrase: CharArray, spoolDir: File): JSONObject {
            val normalized = TwinExporter.normalize(passphrase)
            try {
                val seen = HashMap<String, Pair<String, Long>>()
                var manifest: JSONObject? = null
                val reader = PassphraseArchive.Reader(input, normalized)
                ZipInputStream(reader).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (e.name == MANIFEST) {
                            manifest = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                        } else {
                            spoolFile(spoolDir, e.name)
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
                    while (reader.read(tail) >= 0) {
                        // Drain the authenticated tail. The read is the check.
                    }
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
