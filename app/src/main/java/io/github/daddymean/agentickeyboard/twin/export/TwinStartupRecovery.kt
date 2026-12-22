package io.github.daddymean.agentickeyboard.twin.export

import android.content.Context
import io.github.daddymean.agentickeyboard.twin.KeystoreTwinCipher
import io.github.daddymean.agentickeyboard.twin.TwinStore
import io.github.daddymean.agentickeyboard.twin.capsule.CapsuleStore
import io.github.daddymean.agentickeyboard.twin.journal.JournalStore
import io.github.daddymean.agentickeyboard.twin.memory.MemoryStore
import io.github.daddymean.agentickeyboard.util.SafeLog
import java.io.File

/**
 * Startup recovery for twin backup/restore (Codex review of #267).
 *
 * - A restore or merge that the process did not finish leaves a rollback marker next to the
 *   twin stores. Until it is put back, the stores hold a half-written state, and the next
 *   backup operation would replace them with the pre-crash snapshot, discarding anything
 *   written since the restart. [recoverAtStartup] runs before any normal reader or writer:
 *   it runs on the twin worker before every queued twin write or read through
 *   [io.github.daddymean.agentickeyboard.twin.TwinLearning.onWorker], and once at process
 *   start. Afterwards every call is one file-existence check.
 * - A merge preview whose activity was destroyed leaves decrypted plaintext in
 *   [spoolDir]. The activity cleans up its own undelivered preview; [recoverAtStartup]
 *   also removes a spool left by a process death, when no preview can still be using it.
 *
 * Nothing here logs content.
 */
object TwinStartupRecovery {
    private const val TAG = "TwinRecovery"
    const val SPOOL_PATH = "twin/restore-spool"

    private val lock = Any()

    /** Production spool directory, shared by the backup screen and startup cleanup. */
    fun spoolDir(context: Context): File = File(context.noBackupFilesDir, SPOOL_PATH)

    /**
     * Puts back an interrupted restore/merge when the rollback marker is present.
     * Returns true when a marker was found and put back.
     *
     * There is deliberately no "already recovered" flag: another thread (for example a
     * background twin job) may call this at any time, and a cached flag could make a later
     * call skip a marker that is still present. Every call checks the marker under [lock],
     * which is one file-existence check when nothing was interrupted.
     *
     * [wipeLeftoverSpool] is set only by the process-start call: no preview from an earlier
     * process can be confirmed after a restart, and no preview of this process exists yet.
     */
    fun recoverAtStartup(context: Context, wipeLeftoverSpool: Boolean = false): Boolean {
        val app = context.applicationContext
        synchronized(lock) {
            // A restore/merge running right now holds the marker on purpose.
            if (TwinBackup.protectedWriteActive) return false
            var restored = false
            try {
                // Build stores for this context's own noBackupFilesDir instead of the cached
                // TwinLearning/TwinVault singletons. Under Robolectric each test gets a fresh
                // noBackupFilesDir while those singletons can still point at an earlier test's
                // directory, which would make recovery look in the wrong place. On a phone the
                // directory never changes, so these are the same files the singletons use.
                val cipher = KeystoreTwinCipher()
                val engine = TwinBackup(
                    TwinStore(app, TwinStore.storeFile(app), cipher),
                    JournalStore(app, JournalStore.dir(app), cipher),
                    MemoryStore(MemoryStore.file(app), cipher),
                    CapsuleStore(CapsuleStore.dir(app), cipher)
                )
                restored = engine.recoverInterrupted()
                if (wipeLeftoverSpool) spoolDir(app).deleteRecursively()
            } catch (e: Exception) {
                // Leave the marker; the next call tries again. Never log content.
                SafeLog.w(TAG, "Interrupted twin restore recovery did not finish", e)
            }
            return restored
        }
    }
}
