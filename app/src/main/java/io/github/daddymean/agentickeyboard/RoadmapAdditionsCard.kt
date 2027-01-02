package io.github.daddymean.agentickeyboard

import android.os.Build
import android.text.InputType
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.daddymean.agentickeyboard.dictation.DictationPrivacyGate
import io.github.daddymean.agentickeyboard.dictation.NeuralPunctuationRestorer
import io.github.daddymean.agentickeyboard.dictation.PunctLabel
import io.github.daddymean.agentickeyboard.dictation.TensorNpuDispatch
import io.github.daddymean.agentickeyboard.dictation.WordPunctuationClassifier
import io.github.daddymean.agentickeyboard.ui.KeyboardViewModel
import io.github.daddymean.agentickeyboard.ui.theme.LocalCompanionColors
import io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor
import io.github.daddymean.agentickeyboard.util.SwipePoint
import io.github.daddymean.agentickeyboard.util.SwipeToTypeEngine
import java.io.File

/**
 * Interactive testbench card inside [PlaygroundTab] for the Dec 29, 2026
 * Cross-Project Roadmap additions:
 *  - Wave 4B: Offline sentence-opener + bigram next-word prediction and
 *    inflection/LM contextual glide rescoring (`OfflineNextWordPredictor`).
 *  - Wave 2B: Single-engine Parakeet LiteRT NPU dictation dispatch
 *    (`TensorNpuDispatch`), non-generative `NeuralPunctuationRestorer`, and
 *    `DictationPrivacyGate` field verification.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoadmapAdditionsCard(
    viewModel: KeyboardViewModel,
    currentSandboxText: String,
    onInsertWord: (String) -> Unit
) {
    val colors = LocalCompanionColors.current
    val context = LocalContext.current
    val isBigramEnabled by viewModel.isOfflineBigramPredictEnabled.collectAsState()
    val isDictationEnabled by viewModel.isOfflineDictationEnabled.collectAsState()
    val isLearningPaused by viewModel.isLearningPaused.collectAsState()

    val livePredictions = remember(currentSandboxText, isBigramEnabled) {
        if (!isBigramEnabled) emptyList()
        else OfflineNextWordPredictor.shared.predictFromContextBeforeCursor(
            currentSandboxText,
            limit = 4,
            // The Playground sandbox is a plain prose field inside the companion app.
            gate = OfflineNextWordPredictor.PROSE_GATE
        )
    }

    var glideProbeResult by remember { mutableStateOf<String?>(null) }
    var punctDemoOutput by remember { mutableStateOf<String?>(null) }
    var selectedGateProbe by remember { mutableStateOf("prose") }

    val tensorReport = remember(context) {
        val sdk = Build.VERSION.SDK_INT
        val soc = if (sdk >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE.orEmpty()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val hasCompiler = File(nativeDir, TensorNpuDispatch.GOOGLE_TENSOR_COMPILER_PLUGIN_LIB).isFile
        val hasDispatch = File(nativeDir, TensorNpuDispatch.GOOGLE_TENSOR_DISPATCH_LIB).isFile
        val decision = TensorNpuDispatch.resolveDispatch(
            socModel = soc,
            sdkInt = sdk,
            hasCompilerPlugin = hasCompiler,
            hasGpuOpenCl = true
        )
        buildString {
            appendLine("Device: ${Build.MODEL} (SDK $sdk, SoC=${soc.ifBlank { "unknown" }})")
            appendLine("Tensor Libs: dispatch=$hasDispatch, compiler=$hasCompiler")
            appendLine("Execution Chain: ${decision.orderedFallbacks.joinToString(" -> ")}")
            append("Policy: ${decision.reason}")
        }
    }

    val gateVerdict = remember(selectedGateProbe) {
        when (selectedGateProbe) {
            "password" -> DictationPrivacyGate.evaluate(
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                imeOptions = 0,
                audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true
            )
            "termux" -> DictationPrivacyGate.evaluate(
                inputType = InputType.TYPE_NULL,
                imeOptions = 0,
                packageName = "com.termux",
                audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true
            )
            "nm" -> DictationPrivacyGate.evaluate(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = 0,
                privateImeOptions = "nm",
                audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true
            )
            else -> DictationPrivacyGate.evaluate(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = 0,
                audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true
            )
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(1.dp, RoundedCornerShape(28.dp))
            .testTag("roadmap_additions_card"),
        colors = CardDefaults.cardColors(containerColor = colors.card),
        shape = RoundedCornerShape(28.dp),
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Cross-Project Roadmap Lab",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = "Parakeet Dictation Scaffold (no model or decoder yet), Punct & Contextual Glide/Bigram",
                        color = colors.textSecondary,
                        fontSize = 11.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surfaceMuted)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (isLearningPaused) "Learning Paused" else "Zero-Cloud",
                        color = colors.accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Section 1: Offline Next-Word & Contextual Glide (Wave 4B)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Offline Bigram & Glide Rescoring (wmkeyboard MIT)",
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = isBigramEnabled,
                    onCheckedChange = { viewModel.setOfflineBigramPredictEnabled(it) }
                )
            }

            if (livePredictions.isNotEmpty()) {
                Text(
                    text = "Live Next-Word / Opener Chips (tap to insert into sandbox):",
                    color = colors.textTertiary,
                    fontSize = 11.sp
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    livePredictions.forEach { suggestion ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.cardSubtle)
                                .clickable { onInsertWord(suggestion) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "+ $suggestion",
                                color = colors.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = glideProbeResult != null,
                    onClick = {
                        val w = SwipeToTypeEngine.keyCenters.getValue('w')
                        val a = SwipeToTypeEngine.keyCenters.getValue('a')
                        val e = SwipeToTypeEngine.keyCenters.getValue('e')
                        val n = SwipeToTypeEngine.keyCenters.getValue('n')
                        val t = SwipeToTypeEngine.keyCenters.getValue('t')
                        val midAE = SwipePoint((a.x + e.x) * 0.5f, (a.y + e.y) * 0.5f)
                        val path = listOf(w, midAE, n, t)
                        val afterI = SwipeToTypeEngine.getBestContextualSwipeWord(
                            rawPath = path,
                            userVocabulary = listOf("want", "went"),
                            previousWord = "I",
                            gate = OfflineNextWordPredictor.PROSE_GATE
                        )
                        val afterShe = SwipeToTypeEngine.getBestContextualSwipeWord(
                            rawPath = path,
                            userVocabulary = listOf("want", "went"),
                            previousWord = "she",
                            gate = OfflineNextWordPredictor.PROSE_GATE
                        )
                        glideProbeResult = "Ambiguous w-(a/e)-n-t swipe -> after 'I': \"$afterI\" | after 'she': \"$afterShe\""
                    },
                    label = { Text("Run Contextual Glide Demo", fontSize = 11.sp) }
                )

                FilterChip(
                    selected = punctDemoOutput != null,
                    onClick = {
                        val demoClassifier = object : WordPunctuationClassifier {
                            override fun classifyWords(cleanWords: List<String>): List<PunctLabel> =
                                cleanWords.map { word ->
                                    when (word.lowercase()) {
                                        "ready" -> PunctLabel.QUESTION
                                        "offline" -> PunctLabel.COMMA
                                        "device" -> PunctLabel.PERIOD
                                        else -> PunctLabel.NONE
                                    }
                                }
                        }
                        val restorer = NeuralPunctuationRestorer(demoClassifier)
                        val raw = "are parakeet weights ready. and staying offline on tensor g5 device"
                        val restored = restorer.restore(raw, customVocabulary = listOf("Parakeet", "Tensor"))
                        punctDemoOutput = "Raw ASR: $raw\nPunct:   $restored"
                    },
                    label = { Text("Run Non-Generative Punct Demo", fontSize = 11.sp) }
                )
            }

            glideProbeResult?.let { msg ->
                Text(
                    text = msg,
                    color = colors.success,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            punctDemoOutput?.let { msg ->
                Text(
                    text = msg,
                    color = colors.info,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            // Section 2: Single-Engine Parakeet LiteRT NPU Dictation & Privacy Gate (Wave 2B)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Offline Parakeet LiteRT Dictation (OpenFlow/Dictus)",
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = isDictationEnabled,
                    onCheckedChange = { viewModel.setOfflineDictationEnabled(it) }
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.cardSubtle)
                    .padding(10.dp)
            ) {
                Text(
                    text = tensorReport,
                    color = colors.textSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 14.sp
                )
            }

            Text(
                text = "DictationPrivacyGate Live Probe:",
                color = colors.textTertiary,
                fontSize = 11.sp
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    "prose" to "Prose Editor",
                    "password" to "Password",
                    "termux" to "Termux/TYPE_NULL",
                    "nm" to "privateImeOptions=nm"
                ).forEach { (key, label) ->
                    FilterChip(
                        selected = selectedGateProbe == key,
                        onClick = { selectedGateProbe = key },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }
            Text(
                text = if (gateVerdict.allowed) {
                    "Gate Verdict: ALLOWED (non-sensitive prose field)"
                } else {
                    "Gate Verdict: BLOCKED (${gateVerdict.blockReason})"
                },
                color = if (gateVerdict.allowed) colors.success else colors.danger,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
