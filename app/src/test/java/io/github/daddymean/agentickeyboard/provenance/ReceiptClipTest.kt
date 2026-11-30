package io.github.daddymean.agentickeyboard.provenance

import io.github.daddymean.agentickeyboard.util.ClipboardHistoryPolicy
import io.github.daddymean.agentickeyboard.util.ClipboardCaptureDecision
import io.github.daddymean.agentickeyboard.util.ClipboardSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Receipts and key cards must never be saved into clipboard history (second review on #250). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReceiptClipTest {

    @Test
    fun receiptAndKeyCardClipsAreFlaggedSensitiveAndRejectedByHistory() {
        for ((label, text) in listOf(
            ReceiptClip.RECEIPT_LABEL to "⟦pot1.eyJ2IjoxfQ.c2ln⟧",
            ReceiptClip.KEY_CARD_LABEL to """{"chain":["AQID"],"type":"pot-keycard","v":1}"""
        )) {
            val snapshot = ClipboardSensitivity.snapshotOf(ReceiptClip.of(label, text))
            assertEquals(text, snapshot.text)
            assertTrue("$label not flagged", snapshot.flaggedSensitive)
            assertTrue(
                "$label would be saved to history",
                ClipboardHistoryPolicy.evaluate(snapshot.text!!, snapshot.flaggedSensitive) is ClipboardCaptureDecision.Reject
            )
        }
    }
}
