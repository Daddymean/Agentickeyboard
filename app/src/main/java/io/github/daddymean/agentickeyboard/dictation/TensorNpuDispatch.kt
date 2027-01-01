/*
 * Clean-room adaptation of ultrapg/OpenFlow (Apache-2.0).
 * Upstream: https://github.com/ultrapg/OpenFlow
 * Commit: e5a8b3e53c2766a66c6c783e17470693965f8368
 * Explicitly excludes Qualcomm QNN/Hexagon download tasks, ai.desertant:*, and ONNX Runtime.
 */
package io.github.daddymean.agentickeyboard.dictation

import java.io.File
import java.nio.file.Files

enum class TensorSoc(val chipName: String) {
    GOOGLE_TENSOR_G5("Google_Tensor_G5"),
    GOOGLE_TENSOR_G6("Google_Tensor_G6")
}

enum class NpuExecutionPath {
    PRECOMPILED_NPU_AOT,
    ON_DEVICE_JIT_AOT_NPU,
    GPU_OPENCL,
    CPU_XNNPACK
}

data class TensorDispatchDecision(
    val detectedSoc: TensorSoc?,
    val precompiledSoc: TensorSoc?,
    val usePrecompiledEncoder: Boolean,
    val orderedFallbacks: List<NpuExecutionPath>,
    val reason: String
)

/**
 * Resolves Google Tensor NPU dispatch safely across Android 16 (SDK 36) and SDK 37+.
 * OpenFlow gates precompiled Google_Tensor_G5 (`laguna`) encoders at SDK_INT >= 37;
 * on SDK 36 this falls back cleanly to on-device JIT/AoT NPU, GPU OpenCL, or CPU XNNPACK.
 */
object TensorNpuDispatch {
    const val PRECOMPILED_TENSOR_G5_MIN_SDK = 37
    const val GOOGLE_TENSOR_DISPATCH_LIB = "libLiteRtDispatch_GoogleTensor.so"
    const val GOOGLE_TENSOR_COMPILER_PLUGIN_LIB = "libLiteRtCompilerPlugin_google_tensor.so"

    private val TENSOR_G5_REGEX = Regex("""\blaguna\b|google\s*tensor\s*g5""", RegexOption.IGNORE_CASE)
    private val TENSOR_G6_REGEX = Regex("""\bmalibu\b|google\s*tensor\s*g6""", RegexOption.IGNORE_CASE)

    fun detectSoc(socModel: String?): TensorSoc? {
        if (socModel.isNullOrBlank()) return null
        return when {
            TENSOR_G5_REGEX.containsMatchIn(socModel) -> TensorSoc.GOOGLE_TENSOR_G5
            TENSOR_G6_REGEX.containsMatchIn(socModel) -> TensorSoc.GOOGLE_TENSOR_G6
            else -> null
        }
    }

    fun resolveDispatch(
        socModel: String?,
        sdkInt: Int,
        hasCompilerPlugin: Boolean = true,
        hasGpuOpenCl: Boolean = true
    ): TensorDispatchDecision {
        val soc = detectSoc(socModel)
        val allowPrecompiled = soc == TensorSoc.GOOGLE_TENSOR_G5 &&
            sdkInt >= PRECOMPILED_TENSOR_G5_MIN_SDK &&
            hasCompilerPlugin

        val fallbacks = ArrayList<NpuExecutionPath>(4)
        if (allowPrecompiled) {
            fallbacks.add(NpuExecutionPath.PRECOMPILED_NPU_AOT)
        }
        if (soc != null && hasCompilerPlugin) {
            fallbacks.add(NpuExecutionPath.ON_DEVICE_JIT_AOT_NPU)
        }
        if (hasGpuOpenCl) {
            fallbacks.add(NpuExecutionPath.GPU_OPENCL)
        }
        fallbacks.add(NpuExecutionPath.CPU_XNNPACK)

        val reason = when {
            allowPrecompiled -> "Tensor G5 precompiled encoder enabled (SDK $sdkInt >= $PRECOMPILED_TENSOR_G5_MIN_SDK)"
            soc == TensorSoc.GOOGLE_TENSOR_G5 && sdkInt < PRECOMPILED_TENSOR_G5_MIN_SDK ->
                "Tensor G5 detected on SDK $sdkInt (< $PRECOMPILED_TENSOR_G5_MIN_SDK); using non-precompiled fallback"
            soc != null && !hasCompilerPlugin ->
                "${soc.chipName} compiler plugin unavailable; falling back to GPU/CPU"
            soc != null -> "${soc.chipName} using on-device JIT/AoT NPU fallback"
            else -> "Non-Tensor SoC; using GPU/CPU fallback"
        }

        return TensorDispatchDecision(
            detectedSoc = soc,
            precompiledSoc = if (allowPrecompiled) soc else null,
            usePrecompiledEncoder = allowPrecompiled,
            orderedFallbacks = fallbacks,
            reason = reason
        )
    }

    fun stageGoogleTensorDispatchDir(nativeLibDir: File, noBackupFilesDir: File): File? {
        if (!nativeLibDir.isDirectory) return null
        val allowedLibs = listOf(GOOGLE_TENSOR_COMPILER_PLUGIN_LIB, GOOGLE_TENSOR_DISPATCH_LIB)
        val available = allowedLibs.map { File(nativeLibDir, it) }.filter { it.isFile }
        if (available.isEmpty()) return null

        val stagedDir = File(noBackupFilesDir, "litert_tensor_dispatch")
        stagedDir.mkdirs()
        for (src in available) {
            val dest = File(stagedDir, src.name).toPath()
            Files.deleteIfExists(dest)
            Files.createSymbolicLink(dest, src.toPath().toAbsolutePath())
        }
        return stagedDir
    }

    fun resolveAotCacheDir(noBackupFilesDir: File, modelKey: String): File {
        val sanitized = modelKey.lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "_")
            .trim('_')
            .ifBlank { "default_model" }
        return File(noBackupFilesDir, "litert_aot_cache/$sanitized")
    }
}
