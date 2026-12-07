package io.github.daddymean.agentickeyboard.ui

import io.github.daddymean.agentickeyboard.network.GrammarCorrectionResponse
import io.github.daddymean.agentickeyboard.network.ToneAnalysisResponse
import io.github.daddymean.agentickeyboard.util.SafeLog

/**
 * The single active AI surface shown by the keyboard.
 *
 * Only one state can be active at a time, preventing stale results from
 * coexisting and relying on UI priority order to decide which one wins.
 */
sealed interface AiPanelState {
    object Idle : AiPanelState
    object Loading : AiPanelState

    data class ReplyIntent(val contextMessage: String, val ephemeralContext: Boolean = false) : AiPanelState
    data class Replies(val suggestions: List<String>) : AiPanelState
    data class Grammar(val result: GrammarCorrectionResponse) : AiPanelState
    data class Tone(val result: ToneAnalysisResponse) : AiPanelState
    data class Summary(val text: String, val original: String) : AiPanelState
    data class Translation(val text: String, val original: String) : AiPanelState
    data class Rewrite(val text: String, val original: String, val styleLabel: String) : AiPanelState
    data class Compose(val text: String) : AiPanelState
    data class Explanation(val text: String) : AiPanelState
    data class Continuation(val text: String) : AiPanelState
    data class Error(val message: String) : AiPanelState

    /** Text accepted by the result-refinement chips, matching prior behavior. */
    val refinableText: String?
        get() = when (this) {
            is Grammar -> result.corrected
            is Summary -> text
            is Translation -> text
            is Rewrite -> text
            is Compose -> text
            is Continuation -> text
            else -> null
        }

    /** Original text shown in expanded before/after comparisons. */
    val sourceText: String?
        get() = when (this) {
            is Grammar -> result.original
            is Summary -> original
            is Translation -> original
            is Rewrite -> original
            else -> null
        }

    /** True for a completed result that supports regenerate/dismiss controls. */
    val hasResult: Boolean
        get() = when (this) {
            Idle, Loading, is ReplyIntent -> false
            else -> true
        }
}

/**
 * User-visible AI error. The exception contributes only its class name
 * (via [SafeLog.errorName]), never its message, so an API key or the
 * user's prompt cannot appear on the keyboard.
 */
internal fun aiPanelError(prefix: String, error: Throwable): AiPanelState.Error =
    AiPanelState.Error("$prefix: ${SafeLog.errorName(error)}")

/** A fixed, user-facing message with no error or user text in it (e.g. a refused model result). */
internal fun aiPanelNotice(message: String): AiPanelState.Error = AiPanelState.Error(message)
