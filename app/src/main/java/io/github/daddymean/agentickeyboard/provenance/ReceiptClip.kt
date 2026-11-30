package io.github.daddymean.agentickeyboard.provenance

import android.content.ClipData
import android.os.PersistableBundle
import io.github.daddymean.agentickeyboard.util.ClipboardSensitivity

/**
 * The clip a receipt or key card is copied as. It is flagged sensitive so the keyboard's
 * own clipboard history (ClipboardHistoryPolicy rejects flagged clips) and other apps'
 * histories don't store it. A key card carries the attestation chain, and neither belongs
 * in a saved history (second review on #250). The cost is that Android hides the copy
 * preview, which is fine for a token.
 */
object ReceiptClip {
    const val RECEIPT_LABEL = "Proof of Thought receipt"
    const val KEY_CARD_LABEL = "Proof of Thought key card"

    fun of(label: String, text: String): ClipData = ClipData.newPlainText(label, text).apply {
        description.extras = PersistableBundle().apply { putBoolean(ClipboardSensitivity.EXTRA_IS_SENSITIVE, true) }
    }
}
