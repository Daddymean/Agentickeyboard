package io.github.daddymean.agentickeyboard

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.daddymean.agentickeyboard.twin.TwinAction
import io.github.daddymean.agentickeyboard.twin.TwinActionGate
import io.github.daddymean.agentickeyboard.twin.TwinApprovals
import io.github.daddymean.agentickeyboard.twin.TwinLearning
import io.github.daddymean.agentickeyboard.twin.TwinVault
import io.github.daddymean.agentickeyboard.twin.export.PassphraseArchive
import io.github.daddymean.agentickeyboard.twin.export.TwinBackup
import io.github.daddymean.agentickeyboard.twin.export.TwinBackup.MergePlan
import io.github.daddymean.agentickeyboard.twin.export.TwinBackupError
import io.github.daddymean.agentickeyboard.twin.export.TwinStartupRecovery
import io.github.daddymean.agentickeyboard.util.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Twin backup and restore: the uninstall safety net.
 *
 * Backup writes an exact, unscrubbed copy of the twin stores (typed messages, journal
 * records and recordings, approved memories and core blocks, time capsules) into one
 * passphrase-encrypted file on this phone, verified by reading it back. Restore reads
 * such a file back into a clean install. When this phone already has twin data, the
 * same file can be merged: it is fully verified before anything is written, the summary
 * is shown, and nothing is written until it is confirmed. Existing records are never
 * overwritten.
 *
 * Unlike the scrubbed export, a backup is not redacted, so it is more sensitive: the
 * passphrase (never stored) is the only protection. Only on-device document providers
 * are accepted, for both directions; nothing is uploaded or shared.
 */
class TwinBackupActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var first: EditText
    private lateinit var second: EditText
    private lateinit var status: TextView
    private lateinit var backupButton: Button
    private lateinit var restoreButton: Button
    private lateinit var mergeButton: Button
    private lateinit var cancelMergeButton: Button
    private var pending: CharArray? = null
    private var pendingNonce: String? = null
    private var pendingRestore = false
    private var plan: MergePlan? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        layout.addView(TextView(this).apply { textSize = 22f; text = "Twin backup & restore" })
        layout.addView(TextView(this).apply { textSize = 15f; text = NOTICE })
        first = passphraseField("Passphrase (at least ${PassphraseArchive.MIN_PASSPHRASE} characters)")
        second = passphraseField("Type it again (backup only)")
        layout.addView(first)
        layout.addView(second)
        backupButton = Button(this).apply {
            text = "Back up: choose where to save on this phone…"
            setOnClickListener { TwinActionGate.run(this@TwinBackupActivity, TwinAction.BACKUP_TWIN) { nonce -> pendingNonce = nonce; startBackup() } }
        }
        layout.addView(backupButton)
        restoreButton = Button(this).apply {
            text = "Restore: choose a backup file on this phone…"
            setOnClickListener { TwinActionGate.run(this@TwinBackupActivity, TwinAction.RESTORE_BACKUP) { nonce -> pendingNonce = nonce; startRestore() } }
        }
        layout.addView(restoreButton)
        mergeButton = Button(this).apply {
            text = "Merge into the twin on this phone"
            visibility = View.GONE
            setOnClickListener {
                val summary = plan?.summary?.describe()
                TwinActionGate.run(this@TwinBackupActivity, TwinAction.RESTORE_BACKUP, summary) { nonce ->
                    commitMerge(nonce)
                }
            }
        }
        layout.addView(mergeButton)
        cancelMergeButton = Button(this).apply {
            text = "Cancel merge"
            visibility = View.GONE
            setOnClickListener { clearPlan("Cancelled. Nothing was changed.") }
        }
        layout.addView(cancelMergeButton)
        status = TextView(this).apply { textSize = 15f; setPadding(0, pad / 2, 0, 0) }
        layout.addView(status)
        setContentView(ScrollView(this).apply { addView(layout) })
    }

    override fun onDestroy() {
        pending?.fill('\u0000')
        pending = null
        clearPlan(null)
        scope.cancel()
        super.onDestroy()
    }

    private fun passphraseField(hint: String) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
    }

    private fun takePassphrase(field: EditText): CharArray {
        val e = field.text
        val out = CharArray(e.length) { e[it] }
        e.clear()
        return out
    }

    private fun startBackup() {
        val a = takePassphrase(first)
        val b = takePassphrase(second)
        val problem = TwinExportActivity.problem(a, b)
        b.fill('\u0000')
        if (problem != null) { a.fill('\u0000'); pendingNonce = null; status.text = problem; return }
        clearPlan(null)
        pending?.fill('\u0000')
        pending = a
        pendingRestore = false
        val name = "twin-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + TwinBackup.FILE_EXTENSION
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, name)
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_CREATE)
    }

    private fun startRestore() {
        val a = takePassphrase(first)
        takePassphrase(second).fill('\u0000')
        if (a.isEmpty()) { a.fill('\u0000'); pendingNonce = null; status.text = "Type the backup's passphrase first."; return }
        clearPlan(null)
        pending?.fill('\u0000')
        pending = a
        pendingRestore = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_OPEN)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CREATE && requestCode != REQUEST_OPEN) return
        val passphrase = pending
        pending = null
        val nonce = pendingNonce
        pendingNonce = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || passphrase == null || nonce == null) {
            passphrase?.fill('\u0000'); status.text = "Cancelled. Nothing was changed."; return
        }
        if (!isLocalProvider(uri)) {
            passphrase.fill('\u0000')
            if (!pendingRestore) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
            status.text = "That location isn't on this phone. Choose a folder on the phone (for example Downloads); " +
                "cloud locations are refused so nothing leaves the device."
            return
        }
        if (pendingRestore) runRestore(uri, passphrase, nonce) else runBackup(uri, passphrase, nonce)
    }

    private fun backup() = TwinBackup(
        TwinLearning.store(this), TwinVault.journal(this), TwinVault.memory(this), TwinVault.capsules(this)
    )

    private fun runBackup(uri: Uri, passphrase: CharArray, nonce: String) {
        setBusy(true, "Encrypting backup… this takes a little while.")
        scope.launch {
            val result = runCatching {
                TwinLearning.onWorker {
                    TwinApprovals.shared.require(TwinAction.BACKUP_TWIN, nonce)
                    val summary = contentResolver.openOutputStream(uri, "wt")!!.use {
                        backup().backup(it, passphrase, System.currentTimeMillis())
                    }
                    contentResolver.openInputStream(uri)!!.use {
                        TwinBackup.verify(it, passphrase, spoolDir())
                    }
                    summary
                }
            }
            passphrase.fill('\u0000')
            setBusy(false)
            result.onSuccess { s ->
                status.text = "Backup saved and verified: ${s.messages} messages, ${s.journalRecords} journal records, " +
                    "${s.recordings} recordings, ${s.memories} approved memories, ${s.capsules} time capsules.\n\n" +
                    "It survives uninstalling the app, but not losing the file or the passphrase. " +
                    "Copy it somewhere safe yourself; without the passphrase it can't be opened."
            }.onFailure {
                SafeLog.w(TAG, "Twin backup failed", it)
                runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
                status.text = "Backup failed and the partial file was removed. Nothing was sent anywhere."
            }
        }
    }

    private fun runRestore(uri: Uri, passphrase: CharArray, nonce: String) {
        setBusy(true, "Verifying backup… nothing is changed until it checks out.")
        // The preview this job produced, until the activity takes ownership of it. If the job is
        // cancelled first (the activity is destroyed while the worker is still decrypting), the
        // synchronous worker still finishes and writes the decrypted spool, but its result is never
        // delivered. The completion handler then discards that plan on the twin worker, which runs
        // after the preview, so no plaintext stays in twin/restore-spool.
        val produced = java.util.concurrent.atomic.AtomicReference<MergePlan?>(null)
        val job = scope.launch {
            val result = runCatching {
                TwinLearning.onWorker {
                    TwinApprovals.shared.require(TwinAction.RESTORE_BACKUP, nonce)
                    val engine = backup()
                    contentResolver.openInputStream(uri)!!.use { input ->
                        if (engine.isEmpty()) {
                            engine.restore(input, passphrase, spoolDir()) to null
                        } else {
                            null to engine.previewMerge(input, passphrase, spoolDir()).also { produced.set(it) }
                        }
                    }
                }
            }
            passphrase.fill('\u0000')
            setBusy(false)
            result.onSuccess { (restored, merge) ->
                if (restored != null) {
                    val s = restored
                    status.text = "Restored: ${s.messages} messages, ${s.journalRecords} journal records, " +
                        "${s.recordings} recordings, ${s.memories} approved memories, ${s.capsules} time capsules."
                } else if (merge != null) {
                    if (!isActive || isDestroyed) {
                        merge.discard()
                        produced.set(null)
                        return@onSuccess
                    }
                    plan?.discard()
                    plan = merge
                    produced.set(null)
                    mergeButton.visibility = View.VISIBLE
                    cancelMergeButton.visibility = View.VISIBLE
                    status.text = merge.summary.describe()
                }
            }.onFailure {
                if (it is CancellationException) return@onFailure
                SafeLog.w(TAG, "Twin restore failed", it)
                status.text = (it as? TwinBackupError)?.message
                    ?: "Restore failed. Nothing was changed."
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) {
                val orphan = produced.getAndSet(null) ?: return@invokeOnCompletion
                TwinLearning.discardLater(orphan)
            }
        }
    }

    private fun commitMerge(nonce: String) {
        val pendingPlan = plan ?: return
        setBusy(true, "Merging… nothing already on this phone is overwritten.")
        scope.launch {
            val result = runCatching {
                TwinLearning.onWorker {
                    TwinApprovals.shared.require(TwinAction.RESTORE_BACKUP, nonce)
                    backup().commitMerge(pendingPlan)
                }
            }
            plan = null
            mergeButton.visibility = View.GONE
            cancelMergeButton.visibility = View.GONE
            setBusy(false)
            result.onSuccess { s ->
                status.text = "Merged. Added: ${s.added.phrase()}. Skipped as duplicates: ${s.duplicates.phrase()}. " +
                    "Kept existing on conflict: ${s.keptExisting.phrase()}."
            }.onFailure {
                SafeLog.w(TAG, "Twin merge failed", it)
                status.text = (it as? TwinBackupError)?.message
                    ?: "Merge failed. Nothing was changed."
            }
        }
    }

    private fun clearPlan(message: String?) {
        plan?.discard()
        plan = null
        if (::mergeButton.isInitialized) {
            mergeButton.visibility = View.GONE
            cancelMergeButton.visibility = View.GONE
        }
        if (message != null && ::status.isInitialized) status.text = message
    }

    private fun spoolDir() = TwinStartupRecovery.spoolDir(this)

    private fun setBusy(busy: Boolean, message: String? = null) {
        backupButton.isEnabled = !busy
        restoreButton.isEnabled = !busy
        mergeButton.isEnabled = !busy
        cancelMergeButton.isEnabled = !busy
        if (message != null) status.text = message
    }

    private fun isLocalProvider(uri: Uri) = uri.scheme == "content" && TwinExportActivity.isLocalAuthority(uri.authority)

    companion object {
        private const val TAG = "TwinBackup"
        private const val REQUEST_CREATE = 4027
        private const val REQUEST_OPEN = 4028

        const val NOTICE =
            "A backup is an exact copy of your twin data (typed messages, journal answers and recordings, " +
                "approved memories, core blocks, time capsules) in one encrypted file on this phone. " +
                "Restore puts it back into a clean install, for example after uninstalling.\n\n" +
                "• Unlike the export, a backup is NOT scrubbed or redacted. It is protected only by your " +
                "passphrase (AES-256-GCM, PBKDF2-SHA256 600,000 rounds), which is never stored and can't be recovered.\n" +
                "• Nothing is uploaded or shared; cloud locations are refused.\n" +
                "• A clean install is restored directly. If this phone already has twin data, you get a summary " +
                "(added, skipped as duplicates, kept as they are where they conflict) and nothing is written until you confirm. " +
                "A damaged file or wrong passphrase changes nothing.\n" +
                "• Not included: consent state, dead-man switch state, search vectors (rebuilt), settings, " +
                "and keyboard learned data."
    }
}
