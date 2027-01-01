package io.github.daddymean.agentickeyboard.dictation

import io.github.daddymean.agentickeyboard.util.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface DictationOutcome {
    data class Transcript(val text: String) : DictationOutcome
    data object TooShort : DictationOutcome
    data object Empty : DictationOutcome
    data class Blocked(val reason: DictationBlockReason) : DictationOutcome
    data object Busy : DictationOutcome
    data object Cancelled : DictationOutcome
}

/**
 * Coordinates privacy gate, start guard, call guard, in-memory capture, and single-engine
 * Parakeet transcription. Audio buffers are always zeroed once transcribed or cancelled.
 */
class OfflineDictationCoordinator(
    private val audioCapture: DictationAudioCapture,
    private val engine: ParakeetDictationEngine
) {
    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    val state: StateFlow<DictationState> = _state.asStateFlow()

    @Volatile
    private var startPending = false

    private val lock = Any()

    /** Bumped by [cancel] so a transcription that finishes after a cancel is discarded. */
    private var sessionGeneration = 0

    /**
     * [dictationEnabled] is the user's offline-dictation setting, which defaults to off.
     * It is required so a caller cannot start capture without checking it.
     */
    fun start(
        source: DictationSource,
        gate: DictationGateResult,
        scope: CoroutineScope,
        dictationEnabled: Boolean
    ): DictationOutcome? {
        if (!dictationEnabled) {
            return DictationOutcome.Blocked(DictationBlockReason.DICTATION_DISABLED)
        }
        if (!gate.allowed) {
            return DictationOutcome.Blocked(gate.blockReason ?: DictationBlockReason.SENSITIVE_EDITOR)
        }
        if (!DictationStartGuard.canStartNewDictation(_state.value, startPending)) {
            return DictationOutcome.Busy
        }
        startPending = true
        val started = try {
            audioCapture.start(scope)
        } finally {
            startPending = false
        }
        if (!started) {
            _state.value = DictationState.Idle
            return DictationOutcome.Blocked(DictationBlockReason.PERMISSION_MISSING)
        }
        _state.value = DictationState.Recording(source = source)
        return null
    }

    fun onEnergy(energy: List<Float>) {
        val current = _state.value
        if (current is DictationState.Recording) {
            _state.value = current.copy(energy = energy)
        }
    }

    fun stopAndTranscribe(
        enablePunctuation: Boolean = true,
        customVocabulary: List<String> = emptyList()
    ): DictationOutcome {
        val current = _state.value
        if (current !is DictationState.Recording) {
            return DictationOutcome.Busy
        }
        _state.value = DictationState.Transcribing
        val session = synchronized(lock) { sessionGeneration }
        val pcm = audioCapture.stopAndDrain()
        return try {
            val outcome = if (!RecordingDurationPolicy.canTranscribe(pcm.size)) {
                DictationOutcome.TooShort
            } else {
                val text = engine.transcribe(
                    samples16k = pcm,
                    enablePunctuation = enablePunctuation,
                    customVocabulary = customVocabulary
                ).trim()
                if (text.isEmpty()) DictationOutcome.Empty else DictationOutcome.Transcript(text)
            }
            if (synchronized(lock) { session != sessionGeneration }) DictationOutcome.Cancelled else outcome
        } catch (e: Exception) {
            SafeLog.w(TAG, "Offline dictation transcription failed", e)
            if (synchronized(lock) { session != sessionGeneration }) DictationOutcome.Cancelled else DictationOutcome.Empty
        } finally {
            pcm.fill(0f)
            if (synchronized(lock) { session == sessionGeneration }) {
                _state.value = DictationState.Idle
            }
        }
    }

    fun onAudioModeChanged(
        audioMode: Int,
        enablePunctuation: Boolean = true,
        customVocabulary: List<String> = emptyList()
    ): DictationOutcome? {
        if (!DictationCallGuard.isCallMode(audioMode)) return null
        return when (DictationCallGuard.decideOnIncomingCall(_state.value, audioCapture.capturedSampleCount)) {
            DictationCallGuard.CallDecision.TRANSCRIBE_CAPTURED ->
                stopAndTranscribe(enablePunctuation, customVocabulary)

            DictationCallGuard.CallDecision.DISCARD_TOO_SHORT -> {
                cancel()
                DictationOutcome.TooShort
            }

            DictationCallGuard.CallDecision.LET_TRANSCRIPTION_FINISH,
            DictationCallGuard.CallDecision.NOTHING_TO_STOP -> null
        }
    }

    fun cancel() {
        synchronized(lock) { sessionGeneration += 1 }
        audioCapture.cancel()
        _state.value = DictationState.Idle
    }

    companion object {
        private const val TAG = "OfflineDictation"
    }
}
