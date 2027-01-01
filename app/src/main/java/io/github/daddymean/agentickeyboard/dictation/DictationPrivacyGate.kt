package io.github.daddymean.agentickeyboard.dictation

import io.github.daddymean.agentickeyboard.util.EditorPrivacy

enum class DictationBlockReason {
    SENSITIVE_EDITOR,
    NO_MICROPHONE_OPTION,
    VOICE_CALL_ACTIVE,
    PERMISSION_MISSING,
    MODEL_NOT_STAGED,
    DICTATION_DISABLED
}

data class DictationGateResult(
    val allowed: Boolean,
    val blockReason: DictationBlockReason? = null
)

/**
 * Blocks offline dictation in sensitive editors, no-microphone fields, active calls,
 * missing runtime permission, or when the single Parakeet model is not staged.
 */
object DictationPrivacyGate {

    /**
     * In LatinIME/Gboard, comma-separated token `nm` or `*noMicrophoneKey` forbids microphone UI.
     */
    fun privateImeOptionsForbidMicrophone(privateImeOptions: String?): Boolean {
        if (privateImeOptions.isNullOrBlank()) return false
        return privateImeOptions.split(',').any { raw ->
            val token = raw.trim()
            token.equals("nm", ignoreCase = true) ||
                token.endsWith("noMicrophoneKey", ignoreCase = true)
        }
    }

    fun evaluate(
        inputType: Int,
        imeOptions: Int,
        hints: List<String?> = emptyList(),
        privateImeOptions: String? = null,
        packageName: String? = null,
        audioMode: Int,
        hasRecordPermission: Boolean,
        modelStaged: Boolean,
        dictationEnabled: Boolean
    ): DictationGateResult {
        // The user's offline-dictation setting is off by default and is enforced here.
        if (!dictationEnabled) {
            return DictationGateResult(allowed = false, blockReason = DictationBlockReason.DICTATION_DISABLED)
        }
        if (EditorPrivacy.isSensitiveEditor(inputType, imeOptions, hints, privateImeOptions, packageName)) {
            return DictationGateResult(allowed = false, blockReason = DictationBlockReason.SENSITIVE_EDITOR)
        }
        if (privateImeOptionsForbidMicrophone(privateImeOptions)) {
            return DictationGateResult(allowed = false, blockReason = DictationBlockReason.NO_MICROPHONE_OPTION)
        }
        if (DictationCallGuard.isCallMode(audioMode)) {
            return DictationGateResult(allowed = false, blockReason = DictationBlockReason.VOICE_CALL_ACTIVE)
        }
        if (!hasRecordPermission) {
            return DictationGateResult(allowed = false, blockReason = DictationBlockReason.PERMISSION_MISSING)
        }
        if (!modelStaged) {
            return DictationGateResult(allowed = false, blockReason = DictationBlockReason.MODEL_NOT_STAGED)
        }
        return DictationGateResult(allowed = true)
    }
}
