package io.github.daddymean.agentickeyboard.ondevice

import io.github.daddymean.agentickeyboard.util.AiResultGuard
import io.github.daddymean.agentickeyboard.util.OnDeviceAi
import io.github.daddymean.agentickeyboard.util.OnDeviceEngineKind
import io.github.daddymean.agentickeyboard.util.OnDeviceAiStatus
import io.github.daddymean.agentickeyboard.util.OnDeviceTone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [OnDeviceAi] that prefers Gemini Nano, then local Gemma 4 E2B, then
 * leaves a null result so the existing heuristic path runs. Rewrite prefers
 * local Gemma when it is eligible and falls back to ML Kit (Nano); if both
 * fail it throws [OnDeviceRewriteUnavailableException] so the UI can show a
 * clear state instead of a silent no-op. Privacy-blocked fields never reach
 * either model.
 */
class CascadingOnDeviceAi(
    private val nano: OnDeviceAi,
    private val local: OnDeviceAi,
    private val onFailure: (OnDeviceEngineRouter.Engine, String) -> Unit = { _, _ -> },
    private val context: () -> OnDeviceEngineRouter.Context
) : OnDeviceAi {

    private val _status = MutableStateFlow(resolve(nano.status.value, context()))
    private val _promptStatus = MutableStateFlow(resolve(nano.promptStatus.value, context()))
    override val status = _status.asStateFlow()
    override val promptStatus = _promptStatus.asStateFlow()

    fun refreshStatus() {
        val ctx = context()
        _status.value = resolve(nano.status.value, ctx)
        _promptStatus.value = resolve(nano.promptStatus.value, ctx)
    }

    private fun resolve(nanoStatus: OnDeviceAiStatus, ctx: OnDeviceEngineRouter.Context): OnDeviceAiStatus {
        if (nanoStatus == OnDeviceAiStatus.AVAILABLE) return OnDeviceAiStatus.AVAILABLE
        if (ctx.localEligible) return OnDeviceAiStatus.AVAILABLE
        return nanoStatus
    }

    /**
     * Which engine the cascade would try first for a task request right now,
     * by the same rule as [cascade] (privacy block first, Nano first). Runs no model.
     */
    override fun plannedTaskEngine(): OnDeviceEngineKind {
        val ctx = context().copy(nanoStatus = nano.status.value)
        return when (OnDeviceEngineRouter.decide(ctx)) {
            OnDeviceEngineRouter.Engine.NANO -> OnDeviceEngineKind.NANO
            OnDeviceEngineRouter.Engine.LOCAL_GEMMA -> OnDeviceEngineKind.LOCAL_GEMMA
            OnDeviceEngineRouter.Engine.EXISTING -> OnDeviceEngineKind.NONE
        }
    }

    // A cut-off, thinking-only or empty answer counts as a failed attempt, so the
    // router tries the other on-device engine instead of surfacing it.
    override suspend fun proofread(text: String): String? =
        cascade(task = true) { AiResultGuard.vet(text, it.proofread(text)) }

    override suspend fun rewrite(text: String, tone: OnDeviceTone): String? =
        cascade(task = true, preferLocalIfReady = true, surfaceUnavailable = true) {
            val expectation = if (tone == OnDeviceTone.SHORTEN) {
                AiResultGuard.LengthExpectation.MAY_SHRINK
            } else {
                AiResultGuard.LengthExpectation.KEEP
            }
            AiResultGuard.vet(text, it.rewrite(text, tone), expectation)
        }

    override suspend fun summarize(text: String): String? = cascade(task = true) { it.summarize(text) }

    override suspend fun generate(prompt: String): String? = cascade(task = false) { it.generate(prompt) }

    private suspend fun cascade(
        task: Boolean,
        preferLocalIfReady: Boolean = false,
        surfaceUnavailable: Boolean = false,
        call: suspend (OnDeviceAi) -> String?
    ): String? {
        refreshStatus()
        val ctx = context()
        if (ctx.privacyBlocked) return null
        val nanoStatus = if (task) nano.status.value else nano.promptStatus.value
        return OnDeviceEngineRouter.route(
            ctx.copy(nanoStatus = nanoStatus),
            onNano = { call(nano) },
            onLocal = { call(local) },
            fallback = { null },
            preferLocalIfReady = preferLocalIfReady,
            onFailure = onFailure,
            surfaceUnavailable = surfaceUnavailable
        )
    }

    companion object {
        private const val TAG = "CascadingOnDeviceAi"
    }
}
