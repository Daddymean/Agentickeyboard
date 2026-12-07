package io.github.daddymean.agentickeyboard.util

/**
 * Decisions for the opt-in as-you-type proofread, kept pure so the gates and the
 * routing are unit-tested without a view model.
 *
 * The rules, in order:
 * 1. The setting is on and the text is long enough to be worth checking.
 * 2. Nothing sensitive: [sensitiveField] is the editor-level block (password,
 *    one-time code or card hints, the no-personalized-learning flag or private
 *    option, terminal) and [privacyBlocked] is the shared AI block, which the
 *    twin privacy filter can also set. Either one stops everything.
 * 3. On-device engines first (Gemini Nano, then local Gemma). The cloud is a
 *    fallback only when offline mode is off.
 * 4. Gemma is much slower than Nano, so it waits longer after the last keystroke.
 */
object ProofreadPolicy {

    /** Shorter text is not worth a model call. */
    const val MIN_CHARS = 20

    /** Quiet time after the last keystroke before Gemini Nano is asked. */
    const val NANO_DEBOUNCE_MS = 700L

    /** Quiet time before local Gemma is asked; its call is slow and cannot be aborted. */
    const val GEMMA_DEBOUNCE_MS = 2_500L

    /** Where a background proofread request may go. */
    enum class Route {
        /** Do nothing (setting off, short text, or a gate is closed). */
        NONE,

        /** On-device engines only; if none answers, show nothing. Used in offline mode. */
        ON_DEVICE_ONLY,

        /** On-device engines first, then the cloud check if none answers. */
        ON_DEVICE_THEN_CLOUD
    }

    /** True when a background proofread may start for [text] at all. */
    fun mayRun(
        enabled: Boolean,
        sensitiveField: Boolean,
        privacyBlocked: Boolean,
        text: String
    ): Boolean = enabled && !sensitiveField && !privacyBlocked && text.trim().length >= MIN_CHARS

    fun route(
        enabled: Boolean,
        sensitiveField: Boolean,
        privacyBlocked: Boolean,
        offlineMode: Boolean,
        text: String
    ): Route = when {
        !mayRun(enabled, sensitiveField, privacyBlocked, text) -> Route.NONE
        offlineMode -> Route.ON_DEVICE_ONLY
        else -> Route.ON_DEVICE_THEN_CLOUD
    }

    fun debounceMs(engine: OnDeviceEngineKind): Long =
        if (engine == OnDeviceEngineKind.LOCAL_GEMMA) GEMMA_DEBOUNCE_MS else NANO_DEBOUNCE_MS

    /**
     * Whether a finished result may still be shown: the same gates must hold,
     * the draft must be unchanged since the request, and offline mode must not
     * have started in the meantime if the result came from the cloud.
     */
    fun mayPublish(
        enabled: Boolean,
        sensitiveField: Boolean,
        privacyBlocked: Boolean,
        requestedText: String,
        currentText: String,
        fromCloud: Boolean,
        offlineMode: Boolean
    ): Boolean =
        enabled && !sensitiveField && !privacyBlocked &&
            requestedText == currentText &&
            !(fromCloud && offlineMode)
}
