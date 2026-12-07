package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.github.daddymean.agentickeyboard.util.ProofreadPolicy.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gates, routing and debounce for the as-you-type proofread. */
class ProofreadPolicyTest {

    private val text = "I recieve the mesage yesterday"
    private val plain = InputType.TYPE_CLASS_TEXT

    private fun route(
        enabled: Boolean = true,
        sensitive: Boolean = false,
        blocked: Boolean = false,
        offline: Boolean = false,
        t: String = text
    ) = ProofreadPolicy.route(enabled, sensitive, blocked, offline, t)

    /** The same editor-level decision the view model feeds into the policy. */
    private fun sensitiveEditor(
        inputType: Int = plain,
        imeOptions: Int = 0,
        hints: List<String?> = emptyList(),
        privateOptions: String? = null,
        pkg: String? = null
    ) = EditorPrivacy.isSensitiveEditor(inputType, imeOptions, hints, privateOptions, pkg)

    // --- routing ---

    @Test
    fun `offline mode is on-device only`() {
        assertEquals(Route.ON_DEVICE_ONLY, route(offline = true))
    }

    @Test
    fun `online mode is on-device first then cloud`() {
        assertEquals(Route.ON_DEVICE_THEN_CLOUD, route(offline = false))
    }

    @Test
    fun `setting off or short text does nothing`() {
        assertEquals(Route.NONE, route(enabled = false))
        assertEquals(Route.NONE, route(enabled = false, offline = true))
        assertEquals(Route.NONE, route(t = "too short"))
        assertEquals(Route.NONE, route(t = "   " + "x".repeat(19) + "   "))
        assertEquals(Route.ON_DEVICE_ONLY, route(offline = true, t = "x".repeat(20)))
    }

    @Test
    fun `no route ever sends offline text to the cloud`() {
        for (blocked in listOf(false, true)) for (sensitive in listOf(false, true)) {
            val r = route(sensitive = sensitive, blocked = blocked, offline = true)
            assertTrue(r == Route.NONE || r == Route.ON_DEVICE_ONLY)
        }
    }

    // --- gates: every one closes both routes ---

    @Test
    fun `sensitive field and the shared privacy block close the route`() {
        for (offline in listOf(false, true)) {
            assertEquals(Route.NONE, route(sensitive = true, offline = offline))
            assertEquals(Route.NONE, route(blocked = true, offline = offline))
        }
    }

    @Test
    fun `password editor is gated`() {
        assertTrue(sensitiveEditor(inputType = plain or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertEquals(Route.NONE, route(sensitive = sensitiveEditor(inputType = plain or InputType.TYPE_TEXT_VARIATION_PASSWORD)))
    }

    @Test
    fun `incognito flag and the private option token are gated`() {
        assertTrue(sensitiveEditor(imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertTrue(sensitiveEditor(privateOptions = "noPersonalizedLearning"))
        assertEquals(Route.NONE, route(sensitive = sensitiveEditor(imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)))
        assertEquals(Route.NONE, route(sensitive = sensitiveEditor(privateOptions = "com.app.noPersonalizedLearning")))
    }

    @Test
    fun `one-time code and card fields are gated`() {
        assertTrue(sensitiveEditor(inputType = InputType.TYPE_CLASS_NUMBER, hints = listOf("Verification code")))
        assertTrue(sensitiveEditor(hints = listOf("otp")))
        assertTrue(sensitiveEditor(hints = listOf("Card number")))
        assertEquals(Route.NONE, route(sensitive = sensitiveEditor(hints = listOf("otp"))))
    }

    @Test
    fun `terminal editors are gated`() {
        assertTrue(sensitiveEditor(inputType = InputType.TYPE_NULL))
        assertTrue(sensitiveEditor(pkg = "com.termux"))
        assertEquals(Route.NONE, route(sensitive = sensitiveEditor(inputType = InputType.TYPE_NULL)))
    }

    @Test
    fun `an ordinary editor is not gated and no-microphone is not a learning block`() {
        assertFalse(sensitiveEditor())
        assertFalse(sensitiveEditor(privateOptions = "nm"))
        assertEquals(Route.ON_DEVICE_ONLY, route(sensitive = sensitiveEditor(), offline = true))
    }

    // --- debounce ---

    @Test
    fun `gemma waits longer than nano`() {
        assertEquals(ProofreadPolicy.NANO_DEBOUNCE_MS, ProofreadPolicy.debounceMs(OnDeviceEngineKind.NANO))
        assertEquals(ProofreadPolicy.NANO_DEBOUNCE_MS, ProofreadPolicy.debounceMs(OnDeviceEngineKind.NONE))
        assertEquals(ProofreadPolicy.GEMMA_DEBOUNCE_MS, ProofreadPolicy.debounceMs(OnDeviceEngineKind.LOCAL_GEMMA))
        assertTrue(ProofreadPolicy.GEMMA_DEBOUNCE_MS > ProofreadPolicy.NANO_DEBOUNCE_MS)
    }

    // --- publishing a finished result ---

    private fun publish(
        enabled: Boolean = true,
        sensitive: Boolean = false,
        blocked: Boolean = false,
        requested: String = text,
        current: String = text,
        cloud: Boolean = false,
        offline: Boolean = false
    ) = ProofreadPolicy.mayPublish(enabled, sensitive, blocked, requested, current, cloud, offline)

    @Test
    fun `a result is published only for the unchanged draft`() {
        assertTrue(publish())
        assertFalse(publish(current = "$text and more"))
    }

    @Test
    fun `a result is dropped if a gate closed while it ran`() {
        assertFalse(publish(enabled = false))
        assertFalse(publish(sensitive = true))
        assertFalse(publish(blocked = true))
    }

    @Test
    fun `a cloud result is dropped if offline mode began meanwhile`() {
        assertFalse(publish(cloud = true, offline = true))
        assertTrue(publish(cloud = false, offline = true))
        assertTrue(publish(cloud = true, offline = false))
    }
}
