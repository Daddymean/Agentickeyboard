package io.github.daddymean.agentickeyboard.twin.export

import android.content.Context
import io.github.daddymean.agentickeyboard.twin.TwinLearning
import io.github.daddymean.agentickeyboard.twin.TwinVault
import io.github.daddymean.agentickeyboard.twin.journal.JournalStore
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
    @Volatile private var recovered = false

    /** Production spool directory, shared by the backup screen and startup cleanup. */
    fun spoolDir(context: Context): File = File(context.noBackupFilesDir, SPOOL_PATH)

    /**
     * Recovers an interrupted restore/merge and removes a leftover spool, once per process,
     * and again only if a later write was abandoned. Cheap (a volatile read) afterwards.
     * Returns true when a rollback marker was found and put back.
     */
    fun recoverAtStartup(context: Context, wipeLeftoverSpool: Boolean = false): Boolean {
        if (recovered) return false
        val app = context.applicationContext
        synchronized(lock) {
            if (recovered) return false
            // A restore/merge running right now holds the marker on purpose.
            if (TwinBackup.protectedWriteActive) return false
            var restored = false
            try {
                val engine = TwinBackup(
                    TwinLearning.store(app),
                    TwinVault.journal(app),
                    TwinVault.memory(app),
                    TwinVault.capsules(app)
                )
                restored = engine.recoverInterrupted()
                // Only at process start: no preview from an earlier process can be confirmed
                // after a restart, and no preview of this process can exist yet.
                if (wipeLeftoverSpool) spoolDir(app).deleteRecursively()
                recovered = true
            } catch (e: Exception) {
                // Leave the marker; the next call tries again. Never log content.
                SafeLog.w(TAG, "Interrupted twin restore recovery did not finish", e)
            }
            return restored
        }
    }

    /** Test hook: forget that this process already recovered. */
    internal fun resetForTest() { recovered = false }

    /** Test hook: after an abandoned write in this process, require recovery again. */
    internal fun requireAgain() { recovered = false }
}
