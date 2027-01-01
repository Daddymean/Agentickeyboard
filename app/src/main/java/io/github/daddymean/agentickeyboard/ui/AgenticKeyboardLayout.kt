package io.github.daddymean.agentickeyboard.ui

import android.view.inputmethod.InputConnection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import io.github.daddymean.agentickeyboard.provenance.Origin
import io.github.daddymean.agentickeyboard.provenance.withOrigin
import io.github.daddymean.agentickeyboard.util.TapOffset
import io.github.daddymean.agentickeyboard.util.TapTrail
import io.github.daddymean.agentickeyboard.util.ProsodyCommitSource
import io.github.daddymean.agentickeyboard.util.TouchBounds
import io.github.daddymean.agentickeyboard.util.TouchCalibration
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.daddymean.agentickeyboard.network.CloudPrivacyPolicy
import io.github.daddymean.agentickeyboard.stealth.StealthInkCodec
import io.github.daddymean.agentickeyboard.ui.theme.KeyboardTheme
import io.github.daddymean.agentickeyboard.ui.theme.LocalKeyboardColors
import io.github.daddymean.agentickeyboard.util.AiApplyGuard
import io.github.daddymean.agentickeyboard.util.AutoCapitalization
import io.github.daddymean.agentickeyboard.util.ClipboardSensitivity
import io.github.daddymean.agentickeyboard.util.CloudTextSanitizer
import io.github.daddymean.agentickeyboard.util.CommandPalette
import io.github.daddymean.agentickeyboard.util.CommitmentDetector
import io.github.daddymean.agentickeyboard.util.CommittedEditUndo
import io.github.daddymean.agentickeyboard.util.ContextNotes
import io.github.daddymean.agentickeyboard.util.EditClipboardAction
import io.github.daddymean.agentickeyboard.util.RedactionApplyGuard
import io.github.daddymean.agentickeyboard.util.ReplyIntents
import io.github.daddymean.agentickeyboard.util.SelectionCommand
import io.github.daddymean.agentickeyboard.util.SelectionTransform
import io.github.daddymean.agentickeyboard.util.EditTimeline
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import io.github.daddymean.agentickeyboard.util.LatencyMeter
import io.github.daddymean.agentickeyboard.util.SwipePoint
import io.github.daddymean.agentickeyboard.util.SwipeToTypeEngine
import io.github.daddymean.agentickeyboard.util.TrustPrism
import io.github.daddymean.agentickeyboard.util.captureCommittedEditUndo
import io.github.daddymean.agentickeyboard.util.commitTextWithCaret
import io.github.daddymean.agentickeyboard.util.commitInserted
import io.github.daddymean.agentickeyboard.util.commitTyped
import io.github.daddymean.agentickeyboard.util.commitSuggestionPick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Shift key behavior: one-shot shift resets after a letter; double-tap locks caps. */
enum class ShiftState { OFF, SHIFT, CAPS_LOCK }

/** Long-press alternatives for accent characters and common punctuation. */
/** One live-preview decode: the path so far and the swipe it belongs to. */
private class SwipePreviewRequest(val swipeId: Int, val path: List<SwipePoint>, val vocabulary: List<String>)

private val keyVariants = mapOf(
    "a" to listOf("à", "á", "â", "ä", "ã", "å"),
    "e" to listOf("è", "é", "ê", "ë"),
    "i" to listOf("ì", "í", "î", "ï"),
    "o" to listOf("ò", "ó", "ô", "ö", "õ"),
    "u" to listOf("ù", "ú", "û", "ü"),
    "n" to listOf("ñ"),
    "c" to listOf("ç"),
    "s" to listOf("ß"),
    "y" to listOf("ý", "ÿ"),
    "." to listOf(",", "!", "?", ";", ":", "…")
)

@Composable
fun AgenticKeyboardLayout(
    viewModel: KeyboardViewModel,
    modifier: Modifier = Modifier,
    // One typed key (a single character). Anything longer sent here counts as inserted
    // text for the legacy twin (KEYBOARD-024); use the two callbacks below instead.
    onKeyPress: (String) -> Unit = {},
    // KEYBOARD-024: text the user did not type here (paste chip, AI, smart replies...).
    onInsertText: (String) -> Unit = onKeyPress,
    // KEYBOARD-024: a whole word the user typed by swiping.
    onTypedWord: (String) -> Unit = onKeyPress,
    onDelete: () -> Unit = {},
    onAction: () -> Unit = {},
    onMicPress: () -> Unit = {},
    onCursorMove: (Int) -> Unit = {},
    // LAB-011: hold space, then slide to climb word -> link/amount/quote -> clause
    // -> sentence -> paragraph -> all. Each returns the rung label, or null when
    // nothing changed (start returns null when smart select is unavailable).
    onSmartSelectStart: () -> String? = { null },
    onSmartSelectRung: (Int) -> String? = { null },
    // LAB-013: the hold ended; with flickUp the selection's on-device transforms come back as chips.
    onSmartSelectEnd: (flickUp: Boolean) -> List<SelectionTransform> = { emptyList() },
    // LAB-014: Rewind. hasRewind is an O(1) check made after a backspace;
    // rewindVersions builds the chips only when the user taps Rewind.
    hasRewind: () -> Boolean = { false },
    rewindVersions: () -> List<EditTimeline.Version> = { emptyList() },
    onRewind: (String) -> Unit = {},
    onSelectionCommand: (SelectionCommand) -> Unit = {},
    onClipboardAction: (EditClipboardAction) -> Unit = {},
    inputConnectionProvider: () -> InputConnection? = { null },
    // A read that always asks the editor, even where inputConnectionProvider is served
    // from the LAB-009 mirror: for taps that size a delete from the text before the caret.
    freshTextBeforeCursor: (Int) -> CharSequence? = { n -> inputConnectionProvider()?.getTextBeforeCursor(n, 0) },
    inPlaygroundMode: Boolean = false,
    playgroundTextState: String = "",
    onPlaygroundTextChange: (String) -> Unit = {},
    // Opens the app's keyboard settings; null hides the gear (e.g. in-app playground).
    onOpenSettings: (() -> Unit)? = null,
    /** Proof of Thought: sign a receipt for the field; the message comes back on the main thread. */
    onReceipt: (((String) -> Unit) -> Unit)? = null,
    /** Proof of Thought: copy this app's key card. */
    onKeyCard: (((String) -> Unit) -> Unit)? = null,
    // Height of the system navigation bar the IME window extends behind; the
    // keyboard background fills it while the keys stay above it.
    navigationBarInset: Dp = 0.dp,
    // Context results are displayed over the keys by the IME without resizing the host.
    suppressAiPanels: Boolean = false,
    // Terminal key row (Esc, Tab, Ctrl, arrows): the service sends the real key events.
    onTerminalKey: (io.github.daddymean.agentickeyboard.util.TerminalKey) -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    // Lend the view model a clipboard reader only while the keyboard is on screen.
    // It calls this back solely for a template that names {clipboard}, so an ordinary
    // keystroke never touches the clipboard.
    DisposableEffect(clipboardManager) {
        viewModel.setClipboardProvider { clipboardManager.getText()?.text?.toString() }
        onDispose { viewModel.setClipboardProvider(null) }
    }
    var shiftState by remember { mutableStateOf(ShiftState.OFF) }
    var lastShiftTapTime by remember { mutableLongStateOf(0L) }
    var lastSpaceTime by remember { mutableLongStateOf(0L) }
    var isNumberMode by remember { mutableStateOf(false) }
    var trainingStep by remember { mutableStateOf<Int?>(null) }
    var trainingProfile by remember { mutableStateOf<TouchCalibration?>(null) }
    val letterBounds = remember { mutableMapOf<Char, TouchBounds>() }
    val calibration = viewModel.touchCalibration

    // Collect states from ViewModel
    val collectedAiPanelState by viewModel.aiPanelState.collectAsState()
    val aiPanelState = if (suppressAiPanels) AiPanelState.Idle else collectedAiPanelState
    val voiceMatch by viewModel.voiceMatch.collectAsState()
    val isLoading = aiPanelState == AiPanelState.Loading
    val proofreadHint by viewModel.proofreadHint.collectAsState()
    val isOfflineMode by viewModel.isOfflineMode.collectAsState()
    val isOfflineBigramPredictEnabled by viewModel.isOfflineBigramPredictEnabled.collectAsState()
    val predictiveSuggestions by viewModel.predictiveSuggestions.collectAsState()
    val topVocabulary by viewModel.topVocabulary.collectAsState()
    // LAB-008: held as State, not read here. Reading it in this body re-ran the whole
    // keyboard (every key row) on every keystroke; composition now reads it only
    // through derivedStateOf below, and event handlers read .value when they run.
    val trackedInputTextState = viewModel.inputText.collectAsState()
    // Mirrors the editor's selection state (playground mode never selects, and
    // the service only updates this flow for real editors, so it stays false).
    val hasEditorSelection by viewModel.hasSelection.collectAsState()
    // Any selection at all, whitespace included — see KeyboardViewModel.
    val hasEditorSelectionRange by viewModel.hasSelectionRange.collectAsState()
    val isSensitiveField by viewModel.isSensitiveField.collectAsState()
    // Display-only personal context (in-memory StateFlow, never a binder call).
    val contextSnapshot by viewModel.contextSnapshot.collectAsState()
    val isSwipeToTypeEnabled by viewModel.isSwipeEnabled.collectAsState()
    val isAutoCapitalizeEnabled by viewModel.isAutoCapitalizeEnabled.collectAsState()
    val isNumberRowEnabled by viewModel.isNumberRowEnabled.collectAsState()
    val isTerminalField by viewModel.isTerminalField.collectAsState()
    val terminalRowVisible by viewModel.terminalRowVisible.collectAsState()
    val terminalCtrlArmed by viewModel.terminalCtrlArmed.collectAsState()
    // Size budget for the window the IME was actually given. In a short window
    // (phone in landscape, split screen) the optional number row is the first
    // thing dropped so the keyboard still leaves room for the field being edited.
    val metrics = LocalKeyboardMetrics.current
    val showNumberRow = isNumberRowEnabled && !metrics.isCompact
    val isHapticsEnabled by viewModel.isHapticsEnabled.collectAsState()
    val isLearningPaused by viewModel.isLearningPaused.collectAsState()
    val correctionsPaused by viewModel.correctionsPaused.collectAsState()
    val learnedCorrectionRules by viewModel.learnedCorrections.collectAsState()
    val sendGuardWarning by viewModel.sendGuardWarning.collectAsState()
    val customCommands by viewModel.customCommands.collectAsState()

    fun buzz(type: HapticFeedbackType) {
        if (isHapticsEnabled) haptic.performHapticFeedback(type)
    }

    // Swipe gesture metrics
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var gestureAlert by remember { mutableStateOf<String?>(null) }
    // LAB-013: transform chips for the selection after a smart-select flick up.
    var transformChips by remember { mutableStateOf<List<SelectionTransform>>(emptyList()) }
    // LAB-014: "⟲ Rewind" offer after a backspace, then the versions to jump to.
    var rewindOffered by remember { mutableStateOf(false) }
    var rewindChoices by remember { mutableStateOf<List<EditTimeline.Version>>(emptyList()) }
    // Quiet, dismissible follow-up offer when the draft contains an actionable commitment.
    var detectedCommitment by remember { mutableStateOf<CommitmentDetector.DetectedCommitment?>(null) }
    var dismissedCommitmentNote by remember { mutableStateOf<String?>(null) }
    var dragPreview by remember { mutableStateOf<String?>(null) }
    var showGestureGuide by remember { mutableStateOf(false) }
    var showClipboardActions by remember { mutableStateOf(false) }
    var clipboardText by remember { mutableStateOf<String?>(null) }

    // StealthInk: volatile RAM-only drawer state for E2EE envelopes & Invisible Ink.
    var showStealthInk by remember { mutableStateOf(false) }
    var stealthInitialTab by remember { mutableStateOf(StealthTab.SEAL) }
    var stealthPeekPayload by remember { mutableStateOf<String?>(null) }
    var stealthPassphrase by remember { mutableStateOf("") }
    var stealthPassphraseFocused by remember { mutableStateOf(false) }
    val capturingSecret = showStealthInk && stealthPassphraseFocused

    fun closeAndWipeStealthInk() {
        showStealthInk = false
        stealthPassphraseFocused = false
        stealthPassphrase = ""
        stealthPeekPayload = null
    }

    LaunchedEffect(isSensitiveField) {
        if (isSensitiveField) closeAndWipeStealthInk()
    }
    DisposableEffect(Unit) {
        onDispose { closeAndWipeStealthInk() }
    }
    // While the passphrase bar has focus: no suggestion chips computed or shown,
    // and the mic must not hand off to a voice IME (same class of leak as swipe).
    DisposableEffect(capturingSecret) {
        viewModel.setPredictiveSuggestionsPaused(capturingSecret)
        onDispose { viewModel.setPredictiveSuggestionsPaused(false) }
    }

    // Swipe-to-Type Gesture States
    var keysAreaWidth by remember { mutableFloatStateOf(0f) }
    var keysAreaHeight by remember { mutableFloatStateOf(0f) }
    val swipePathPoints = remember { mutableStateListOf<SwipePoint>() }
    var liveSwipePreviewWord by remember { mutableStateOf<String?>(null) }
    // The live preview decodes off the main thread so a slow pass cannot hold up
    // the gesture. Requests are conflated: only the newest path is decoded, and a
    // result is shown only if its swipe is still the one in progress.
    var swipeId by remember { mutableIntStateOf(0) }
    val swipePreviewRequests = remember { Channel<SwipePreviewRequest>(Channel.CONFLATED) }
    LaunchedEffect(swipePreviewRequests) {
        for (request in swipePreviewRequests) {
            val best = withContext(Dispatchers.Default) {
                LatencyMeter.time(LatencyMeter.Metric.SWIPE) {
                    SwipeToTypeEngine.getBestSwipeWord(request.path, request.vocabulary) // LAB-018: no sort, no list
                }
            }
            if (request.swipeId == swipeId && swipePathPoints.size > 1) liveSwipePreviewWord = best
        }
    }

    // The draft as the keyboard last saw it. In IME mode the service keeps the
    // ViewModel in sync through onUpdateSelection. Call it from derivedStateOf or
    // event handlers, not directly in this body (LAB-008).
    fun activeTextNow(): String = if (inPlaygroundMode) playgroundTextState else trackedInputTextState.value

    // Fresh editor text for event handlers: reading the InputConnection at event
    // time avoids acting on a stale snapshot captured during composition.
    //
    // [fresh] skips the LAB-009 mirror. The mirror is current for the keyboard's own
    // edits, but an app's own change to the field (a mention picker, a cleared draft)
    // only reaches it with the next onUpdateSelection. Per-keystroke paths delete at
    // most a word and keep the cached read; taps that delete up to the whole window
    // pay one editor read so the delete is sized from what the field holds now.
    // Either way the read is the last 1,000 characters before the caret: a longer
    // draft is truncated to that window, so AI actions see and replace only that.
    fun currentText(fresh: Boolean = false): String = if (inPlaygroundMode) {
        playgroundTextState
    } else {
        val read = if (fresh) freshTextBeforeCursor(1000) else inputConnectionProvider()?.getTextBeforeCursor(1000, 0)
        read?.toString() ?: trackedInputTextState.value
    }

    // Text the user has selected in the active editor, or null when nothing is
    // selected. Playground mode has no editor selection to read.
    fun selectedText(): String? = if (inPlaygroundMode) {
        null
    } else {
        inputConnectionProvider()?.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
    }

    // Source text for AI actions: the selection when one exists, else the draft.
    // [fresh] for checks that guard an edit (see currentText).
    fun aiSourceText(fresh: Boolean = false): String = selectedText() ?: currentText(fresh)

    // Uppercase rendering combines explicit shift with auto-capitalization, which
    // never applies in a password, sensitive or incognito field (KEYBOARD-007).
    val autoCapFromText by remember(isAutoCapitalizeEnabled, isSensitiveField, inPlaygroundMode, playgroundTextState) {
        derivedStateOf { AutoCapitalization.applies(isAutoCapitalizeEnabled, isSensitiveField, activeTextNow()) }
    }
    val autoCapActive = !isNumberMode && shiftState == ShiftState.OFF && autoCapFromText
    val shiftActive = shiftState != ShiftState.OFF || autoCapActive

    /**
     * Replaces the active selection with [newText] when one exists, otherwise
     * replaces everything before the cursor. commitText on its own already
     * replaces a selection, so only the no-selection case needs a delete first.
     */
    fun replaceActiveText(newText: String, cursorOffset: Int? = null, origin: Origin = Origin.INSERTED) {
        // One fresh read serves both the undo record and the delete length.
        val selection = selectedText()
        val before = if (selection == null) currentText(fresh = true) else null
        val original = selection ?: before.orEmpty()
        var editorUndo: CommittedEditUndo? = null
        if (inPlaygroundMode) {
            onPlaygroundTextChange(newText)
        } else {
            inputConnectionProvider()?.let { conn ->
                if (conn.getSelectedText(0).isNullOrEmpty()) {
                    conn.deleteSurroundingText((before ?: currentText(fresh = true)).length, 0)
                }
                conn.withOrigin(origin) { conn.commitTextWithCaret(newText, cursorOffset) } // twin: inserted (AI apply, template, palette)
                editorUndo = conn.captureCommittedEditUndo(original, newText, cursorOffset)
            }
        }
        if (newText != original) {
            val caretInside = if (inPlaygroundMode) null else cursorOffset
            viewModel.registerAiApply(original, newText, editorUndo, caretInside)
            gestureAlert = if (caretInside == null || editorUndo != null) "Applied ✨ (⌫ undoes)" else "Applied ✨"
        }
    }

    /**
     * Locally scrubs PII and secrets from the active selection or draft using
     * [CloudTextSanitizer] with zero network calls and full backspace undo.
     */
    fun scrubActiveText() {
        val source = aiSourceText(fresh = true)
        if (source.isBlank()) {
            gestureAlert = "Nothing to scrub 🛡️"
            return
        }
        val redacted = CloudTextSanitizer.sanitizeDetailed(source)
        if (!redacted.changed) {
            gestureAlert = "🛡️ Nothing sensitive found to scrub"
            return
        }
        replaceActiveText(redacted.text)
        gestureAlert = "🛡️ Scrubbed ${redacted.summaryLabel()} (⌫ undoes)"
    }

    /**
     * Applies an AI result unless it carries redaction markers the user never typed
     * (ADR-0002): the cloud only saw placeholders for phone numbers, emails and the
     * like, and writing them back would replace the user's real values. Returns false
     * when refused, so the caller keeps the result on screen to copy or dismiss.
     */
    // Opt-in where/what confirm: the Apply action waits here until Confirm.
    var pendingApplyAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val pendingAiApply by viewModel.pendingAiApply.collectAsState()
    fun confirmThenApply(result: String, action: () -> Unit) {
        if (viewModel.requestAiApply(result)) pendingApplyAction = action else action()
    }

    fun applyAiResult(result: String): Boolean {
        // A result is bound to the draft it was generated from; never write it over
        // text the user typed or selected afterwards.
        // Fresh: an app's own edit since the result was generated must fail this check,
        // and the mirror may not have seen it yet.
        val source = aiSourceText(fresh = true)
        if (AiApplyGuard.isStale(viewModel.aiResultSource, source)) {
            buzz(HapticFeedbackType.LongPress)
            gestureAlert = AiApplyGuard.STALE_MESSAGE
            return false
        }
        val introduced = RedactionApplyGuard.introducedMarkers(source, result)
        if (introduced.isNotEmpty()) {
            buzz(HapticFeedbackType.LongPress)
            gestureAlert = RedactionApplyGuard.blockedMessage(introduced)
            return false
        }
        replaceActiveText(result, origin = Origin.AI)
        return true
    }

    /** Routes single-key presses to the volatile StealthInk passphrase buffer when focused. */
    fun dispatchKeyChar(text: String) {
        if (capturingSecret) {
            if (stealthPassphrase.length + text.length <= StealthInkCodec.MAX_PASSPHRASE_CHARS) {
                stealthPassphrase += text
            }
            return
        }
        onKeyPress(text) // twin: single key
    }

    /**
     * Smart space: double-tap inserts ". ", a committed word is expanded from
     * shortcut templates or auto-corrected from learned typo rules (revertible
     * with backspace), and every committed word feeds on-device learning. In a
     * sensitive field none of these rewrites apply and space types a space
     * (KEYBOARD-006).
     */
    fun handleSpace() {
        if (capturingSecret) {
            if (stealthPassphrase.length < StealthInkCodec.MAX_PASSPHRASE_CHARS) {
                stealthPassphrase += " "
            }
            return
        }
        val text = currentText()
        val now = System.currentTimeMillis()

        val rewritesAllowed = viewModel.allowsSmartSpaceRewrites()
        if (rewritesAllowed && now - lastSpaceTime < 400 &&
            text.endsWith(" ") && text.trimEnd().lastOrNull()?.isLetterOrDigit() == true
        ) {
            lastSpaceTime = 0L
            if (inPlaygroundMode) {
                onPlaygroundTextChange(text.dropLast(1) + ". ")
            } else {
                inputConnectionProvider()?.let { conn ->
                    conn.deleteSurroundingText(1, 0)
                    conn.commitTyped(". ", 1) // twin: typed (double-space period)
                }
            }
            gestureAlert = "Period inserted ✏️"
            return
        }
        // A space typed in a sensitive field must not arm the double-space period
        // for the next editor (the input view is reused across onStartInput).
        lastSpaceTime = if (rewritesAllowed) now else 0L

        val lastWord = text.takeLastWhile { !it.isWhitespace() }
        if (lastWord.isNotEmpty()) {
            val replacement = LatencyMeter.time(LatencyMeter.Metric.WORD_COMMIT) {
                viewModel.resolveWordCommit(lastWord, text.dropLast(lastWord.length))
            }
            // Learn the word as it ends up: an auto-fixed typo is not the user's word.
            val fixed = replacement?.takeIf { it.fromLearnedRule || it.fromAutoFix }?.replacement
            viewModel.onWordCommitted(fixed ?: lastWord)
            // LAB-015: space is the commit, never a TAP in the rhythm.
            viewModel.onProsodyWordCommitted(fixed ?: lastWord, ProsodyCommitSource.TYPED)
            if (replacement != null && replacement.replacement != lastWord) {
                var editorUndo: CommittedEditUndo? = null
                if (inPlaygroundMode) {
                    onPlaygroundTextChange(text.dropLast(lastWord.length) + replacement.replacement + " ")
                } else {
                    inputConnectionProvider()?.let { conn ->
                        conn.deleteSurroundingText(lastWord.length, 0)
                        // twin: typed only for an auto-fix / learned fix of the word just typed;
                        // a shortcut expansion is inserted text.
                        conn.commitTextWithCaret(
                            "${replacement.replacement} ",
                            replacement.cursorOffset,
                            typed = replacement.fromLearnedRule || replacement.fromAutoFix
                        )
                        editorUndo = conn.captureCommittedEditUndo(
                            "$lastWord ", "${replacement.replacement} ", replacement.cursorOffset
                        )
                    }
                }
                val caretInside = if (inPlaygroundMode) null else replacement.cursorOffset
                viewModel.registerAutoCorrection(
                    lastWord, replacement.replacement, replacement.fromLearnedRule, editorUndo, caretInside,
                    fromAutoFix = replacement.fromAutoFix
                )
                if (replacement.fromLearnedRule || replacement.fromAutoFix) {
                    viewModel.recordAutoCorrectionStat()
                } else {
                    viewModel.recordShortcutExpansionStat()
                }
                gestureAlert = "✨ $lastWord → ${replacement.replacement}" +
                    if (caretInside == null || editorUndo != null) " (⌫ undoes)" else ""
                return
            }
        }
        onKeyPress(" ")
    }

    /**
     * Backspace with auto-correction undo: pressed right after a smart-space
     * replacement it restores what the user actually typed; reverting the same
     * learned rule twice deletes that rule.
     */
    fun handleBackspace() {
        if (capturingSecret) {
            if (stealthPassphrase.isNotEmpty()) {
                stealthPassphrase = stealthPassphrase.dropLast(1)
            }
            return
        }
        val pending = viewModel.peekPendingUndo()
        val text = currentText()
        // Exact-range revert first: it is the only one that can find a replacement
        // whose caret was left inside it, and it refuses if anything changed.
        if (!inPlaygroundMode && pending?.editorUndo != null &&
            inputConnectionProvider()?.let { pending.editorUndo.undoIfUnchanged(it) } == true
        ) {
            viewModel.onUndoApplied()
            gestureAlert = "Reverted to \"${pending.original}\""
            return
        }
        // Otherwise the existing suffix match, which is only valid when the caret was
        // left at the end of the replacement.
        if (pending != null && pending.cursorOffset == null &&
            text.endsWith(pending.replacement + " ")
        ) {
            val restored = pending.original + " "
            if (inPlaygroundMode) {
                onPlaygroundTextChange(text.dropLast(pending.replacement.length + 1) + restored)
            } else {
                inputConnectionProvider()?.let { conn ->
                    conn.deleteSurroundingText(pending.replacement.length + 1, 0)
                    conn.commitInserted(restored, 1) // twin: inserted (undo restore, conservative)
                }
            }
            viewModel.onUndoApplied()
            gestureAlert = "Reverted to \"${pending.original}\""
            return
        }
        // Same idea for a just-applied AI result: one backspace restores the
        // draft/selection the Apply replaced.
        val aiPending = viewModel.peekPendingAiUndo()
        if (!inPlaygroundMode && aiPending?.editorUndo != null &&
            inputConnectionProvider()?.let { aiPending.editorUndo.undoIfUnchanged(it) } == true
        ) {
            viewModel.clearPendingAiUndo()
            gestureAlert = "Restored original ↩️"
            return
        }
        if (aiPending != null && aiPending.cursorOffset == null &&
            aiPending.replacement.isNotEmpty() && text.endsWith(aiPending.replacement)
        ) {
            if (inPlaygroundMode) {
                onPlaygroundTextChange(text.dropLast(aiPending.replacement.length) + aiPending.original)
            } else {
                inputConnectionProvider()?.let { conn ->
                    conn.deleteSurroundingText(aiPending.replacement.length, 0)
                    if (aiPending.original.isNotEmpty()) conn.commitInserted(aiPending.original, 1) // twin: inserted
                }
            }
            viewModel.clearPendingAiUndo()
            gestureAlert = "Restored original ↩️"
            return
        }
        viewModel.clearPendingUndo()
        viewModel.clearPendingAiUndo()
        // LAB-015: only this branch is a real user backspace (the undo restores above are
        // not rhythm). Timing only: nothing about the deleted character is passed.
        viewModel.onProsodyBackspace()
        onDelete()
        if (!rewindOffered && hasRewind()) rewindOffered = true
    }

    // Active AI actions visibility
    val showAiActions by viewModel.aiToolsExpanded.collectAsState()
    // The edit bar is opt-in per input session: it costs a row of vertical space,
    // and most typing never needs it. The playground has no real editor to select
    // in. State lives in the view model so an input-view rebuild does not close
    // it, and the service clears it when a genuinely new field starts.
    val showEditBar by viewModel.editBarExpanded.collectAsState()

    // Keyboard palette follows the user's theme override ("System" defers to the
    // OS light/dark setting). Providing it here (once, at the root) themes both
    // call sites (IME service and the in-app playground) and every descendant
    // composable through LocalKeyboardColors.
    val themeOverride by viewModel.themeOverride.collectAsState()
    // KEYBOARD-018: one press order for every key, so overlapping taps type in press order.
    val keyPressOrder = remember { KeyPressOrder() }
    KeyboardTheme(
        darkTheme = when (themeOverride) {
            "Light" -> false
            "Dark" -> true
            else -> isSystemInDarkTheme()
        }
    ) {
    CompositionLocalProvider(LocalKeyPressOrder provides keyPressOrder) {
    val keyboardColors = LocalKeyboardColors.current
    // Command gestures belong only to the explicit guide pad, never the typing surface.
    // A root drag detector consumes normal thumb drift even with Swipe-to-Type off.
    val commandGestureModifier = Modifier.pointerInput(Unit) {
        detectDragGestures(
            onDragStart = {
                dragX = 0f
                dragY = 0f
                dragPreview = null
            },
            onDragCancel = {
                dragX = 0f
                dragY = 0f
                dragPreview = null
            },
            onDragEnd = {
                val deltaX = dragX
                val deltaY = dragY
                dragX = 0f
                dragY = 0f
                dragPreview = null

                if (abs(deltaX) > 100 && abs(deltaY) > 100) {
                    if (deltaX > 0 && deltaY < 0) {
                        // Up-Right -> Translate
                        buzz(HapticFeedbackType.LongPress)
                        gestureAlert = "Gesture Triggered: Translating! 🌐"
                        viewModel.translateText(aiSourceText())
                    } else if (deltaX < 0 && deltaY < 0) {
                        // Up-Left -> Summarize
                        buzz(HapticFeedbackType.LongPress)
                        gestureAlert = "Gesture Triggered: Summarizing! 🔍"
                        viewModel.summarizeMessage(aiSourceText())
                    } else if (deltaX < 0 && deltaY > 0) {
                        // Down-Left -> Analyze Tone
                        buzz(HapticFeedbackType.LongPress)
                        gestureAlert = "Gesture Triggered: Analyzing Tone! 🎭"
                        viewModel.analyzeTone(aiSourceText())
                    } else {
                        // Down-Right -> Expand Templates
                        buzz(HapticFeedbackType.LongPress)
                        val text = currentText()
                        val expanded = viewModel.tryExpandAbbreviation(text)
                        if (expanded.text != text) {
                            viewModel.recordShortcutExpansionStat()
                            replaceActiveText(expanded.text, expanded.cursorOffset)
                            val undoable = viewModel.peekPendingAiUndo()
                                ?.let { it.cursorOffset == null || it.editorUndo != null } == true
                            gestureAlert = if (undoable) "Template Expanded! ⚡ (⌫ undoes)" else "Template Expanded! ⚡"
                        } else {
                            gestureAlert = "No abbreviations found to expand. ⚡"
                        }
                    }
                } else if (abs(deltaX) > abs(deltaY) && abs(deltaX) > 120) {
                    if (deltaX > 0) {
                        gestureAlert = "Gesture: Space"
                        dispatchKeyChar(" ") // routed to the passphrase while StealthInk captures it
                    } else {
                        gestureAlert = "Gesture: Backspace"
                        if (capturingSecret) {
                            if (stealthPassphrase.isNotEmpty()) stealthPassphrase = stealthPassphrase.dropLast(1)
                        } else {
                            onDelete()
                        }
                    }
                } else if (abs(deltaY) > abs(deltaX) && abs(deltaY) > 120) {
                    if (deltaY < 0) {
                        gestureAlert = "Gesture: Show AI Actions"
                        showGestureGuide = false
                        viewModel.setAiToolsExpanded(true)
                    } else {
                        gestureAlert = "Gesture: Hide AI Actions"
                        viewModel.setAiToolsExpanded(false)
                    }
                }
            },
            onDrag = { change, dragAmount ->
                change.consume()
                dragX += dragAmount.x
                dragY += dragAmount.y

                val dx = dragX
                val dy = dragY
                dragPreview = when {
                    abs(dx) > 100 && abs(dy) > 100 -> {
                        when {
                            dx > 0 && dy < 0 -> "🌐 Release to Translate (Up-Right)"
                            dx < 0 && dy < 0 -> "🔍 Release to Summarize (Up-Left)"
                            dx < 0 && dy > 0 -> "🎭 Release to Analyze Tone (Down-Left)"
                            else -> "⚡ Release to Expand Custom Shortcut (Down-Right)"
                        }
                    }
                    abs(dx) > abs(dy) && abs(dx) > 120 -> {
                        if (dx > 0) "␠ Release for Space (Right)" else "⌫ Release to Backspace (Left)"
                    }
                    abs(dy) > abs(dx) && abs(dy) > 120 -> {
                        if (dy < 0) "💡 Release to Show AI Panel (Up)" else "❌ Release to Collapse (Down)"
                    }
                    else -> "Drawing Gesture Trail..."
                }
            }
        )
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(keyboardColors.background)
            .padding(bottom = metrics.bottomPadding + navigationBarInset)
    ) {
        // Keep transient feedback in a fixed slot: inserting/removing a row moves
        // every key while the user's next finger may already be down.
        Box(
            modifier = Modifier.fillMaxWidth().height(20.dp).testTag("typing_feedback"),
            contentAlignment = Alignment.Center
        ) {
            if (rewindChoices.isNotEmpty() || rewindOffered) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("rewind_strip"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    @Composable
                    fun Chip(label: String, tag: String, onTap: () -> Unit) = Text(
                        text = label,
                        color = keyboardColors.text,
                        fontSize = 11.sp,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(keyboardColors.keySpecial)
                            .clickable(onClick = onTap)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .testTag(tag)
                    )
                    if (rewindChoices.isEmpty()) {
                        Chip("⟲ Rewind", "rewind_offer") {
                            buzz(HapticFeedbackType.TextHandleMove)
                            rewindChoices = rewindVersions()
                            rewindOffered = false
                        }
                    } else {
                        rewindChoices.forEachIndexed { index, version ->
                            Chip("⟲ ${version.label}", "rewind_$index") {
                                buzz(HapticFeedbackType.LongPress)
                                rewindChoices = emptyList()
                                onRewind(version.text)
                                gestureAlert = "Rewound ⟲"
                            }
                        }
                    }
                }
            } else if (transformChips.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("transform_chips"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    transformChips.forEachIndexed { index, chip ->
                        Text(
                            text = chip.label,
                            color = keyboardColors.text,
                            fontSize = 11.sp,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(keyboardColors.keySpecial)
                                .clickable {
                                    buzz(HapticFeedbackType.TextHandleMove)
                                    transformChips = emptyList()
                                    onInsertText(chip.output) // twin: inserted (selection transform replaces the selection)
                                }
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                .testTag("transform_chip_$index")
                        )
                    }
                }
            } else if (gestureAlert != null) {
                Text(
                    text = gestureAlert!!,
                    color = keyboardColors.keyActive,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else detectedCommitment?.let { commitment ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.testTag("commitment_strip")
                ) {
                    Text(
                        text = commitment.chipLabel,
                        color = keyboardColors.text,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(keyboardColors.keySpecial)
                            .clickable {
                                buzz(HapticFeedbackType.TextHandleMove)
                                dismissedCommitmentNote = commitment.noteText
                                detectedCommitment = null
                                gestureAlert = if (viewModel.saveNote(commitment.noteText)) {
                                    "Follow-up saved 📌"
                                } else {
                                    "Could not save follow-up"
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .testTag("commitment_save_chip")
                    )
                    Text(
                        text = "✕",
                        color = keyboardColors.textMuted,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                dismissedCommitmentNote = commitment.noteText
                                detectedCommitment = null
                            }
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                            .testTag("commitment_dismiss_chip")
                    )
                }
            }
        }
        // Chips go away after 8 s or at the next edit. The text is watched through
        // snapshotFlow only while chips are showing, so keystrokes never recompose
        // the keyboard for this.
        androidx.compose.runtime.LaunchedEffect(transformChips) {
            if (transformChips.isEmpty()) return@LaunchedEffect
            kotlinx.coroutines.withTimeoutOrNull(8000) {
                androidx.compose.runtime.snapshotFlow { trackedInputTextState.value }
                    .drop(1)
                    .first()
            }
            transformChips = emptyList()
        }
        androidx.compose.runtime.LaunchedEffect(rewindOffered, rewindChoices) {
            if (!rewindOffered && rewindChoices.isEmpty()) return@LaunchedEffect
            delay(if (rewindChoices.isEmpty()) 4000 else 10000)
            rewindOffered = false
            rewindChoices = emptyList()
        }
        androidx.compose.runtime.LaunchedEffect(gestureAlert) {
            val message = gestureAlert ?: return@LaunchedEffect
            delay(1500)
            if (gestureAlert == message) gestureAlert = null
        }
        // Debounced local commitment catcher: reads the draft via snapshotFlow so
        // rapid typing never recomposes the keyboard body, and stays completely off
        // in sensitive fields or when personal note saving is unavailable.
        androidx.compose.runtime.LaunchedEffect(isSensitiveField, inPlaygroundMode, viewModel.canSaveNotes) {
            if (!CommitmentDetector.shouldOffer(isSensitiveField, inPlaygroundMode, viewModel.canSaveNotes)) {
                detectedCommitment = null
                return@LaunchedEffect
            }
            androidx.compose.runtime.snapshotFlow { trackedInputTextState.value }
                .collectLatest { draft ->
                    if (draft.isBlank()) {
                        detectedCommitment = null
                        dismissedCommitmentNote = null
                        return@collectLatest
                    }
                    delay(450)
                    val found = CommitmentDetector.detect(draft)
                    detectedCommitment = found?.takeUnless { it.noteText == dismissedCommitmentNote }
                }
        }

        // --- AI RESULTS & INTERACTIVE SHELF BAR ---
        val hasAiResult = aiPanelState.hasResult || sendGuardWarning != null || pendingAiApply != null

        // Tap a result's text to expand the shelf and read the full output
        // (plus the original it replaces) before applying. Resets per result.
        var resultExpanded by remember(aiPanelState) { mutableStateOf(false) }
        fun toggleResultDetails() {
            resultExpanded = !resultExpanded
            if (resultExpanded) {
                showGestureGuide = false
                viewModel.setAiToolsExpanded(false)
            }
        }

        StableAiShelf(
            expanded = resultExpanded,
            modifier = Modifier
                .background(keyboardColors.shelf)
                .padding(horizontal = 8.dp, vertical = if (resultExpanded) 8.dp else 0.dp)
        ) {
            if (isLoading) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = keyboardColors.accent)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("Agentic AI processing...", color = keyboardColors.text, fontSize = 12.sp)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                    val activePendingApply = pendingAiApply
                    val activeSendGuard = sendGuardWarning
                    if (activePendingApply != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("ai_apply_confirm"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Insert into ${activePendingApply.where}?", color = keyboardColors.text, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("\u201C${activePendingApply.preview}\u201D", color = keyboardColors.textMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            ClipActionChip("Cancel") {
                                buzz(HapticFeedbackType.TextHandleMove)
                                pendingApplyAction = null
                                viewModel.cancelAiApply()
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Button(
                                onClick = {
                                    buzz(HapticFeedbackType.LongPress)
                                    val action = pendingApplyAction
                                    pendingApplyAction = null
                                    if (viewModel.confirmAiApply()) action?.invoke()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.accent),
                                modifier = Modifier.height(32.dp).testTag("ai_apply_confirm_button"),
                                contentPadding = RowDefaultsButtonPadding
                            ) {
                                Text("Confirm", color = keyboardColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else if (activeSendGuard != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("⚠️ This might land harshly", color = keyboardColors.error, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text("Keep editing, or send it as-is.", color = keyboardColors.textMuted, fontSize = 10.sp, maxLines = 1)
                            }
                            ClipActionChip("✏️ Revise") {
                                buzz(HapticFeedbackType.TextHandleMove)
                                viewModel.dismissSendGuardWarning()
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Button(
                                onClick = {
                                    buzz(HapticFeedbackType.LongPress)
                                    // interceptSend sees the armed warning and lets this one through
                                    onAction()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.error),
                                modifier = Modifier.height(32.dp).testTag("send_anyway_button"),
                                contentPadding = RowDefaultsButtonPadding
                            ) {
                                Text("Send anyway", color = keyboardColors.onError, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else when (val panel = aiPanelState) {
                        is AiPanelState.Grammar -> {
                            val correction = panel.result
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                ExpandableResult(
                                    label = "Corrected:",
                                    labelColor = keyboardColors.success,
                                    result = correction.corrected,
                                    expanded = resultExpanded,
                                    onToggle = { toggleResultDetails() },
                                    original = correction.original,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        buzz(HapticFeedbackType.LongPress)
                                        val result = correction.corrected
                                        confirmThenApply(result) {
                                            if (applyAiResult(result)) {
                                                viewModel.recordAiApplyStat()
                                                viewModel.dismissResults()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.accent),
                                    modifier = Modifier.height(32.dp),
                                    contentPadding = RowDefaultsButtonPadding
                                ) {
                                    Text("Apply", color = keyboardColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        is AiPanelState.Tone -> {
                            val analysis = panel.result
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = "🎭 ${analysis.sentiment} (${(analysis.toneScore * 100).toInt()}%)",
                                        color = keyboardColors.onChip,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    analysis.note?.let { note ->
                                        Text(note, color = keyboardColors.textMuted, fontSize = 9.sp, maxLines = 1)
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    // Compact writing-quality meter chips
                                    val meterChips = listOfNotNull(
                                        analysis.clarity?.let { "🔍 $it" },
                                        analysis.warmth?.let { "🤝 $it" },
                                        analysis.firmness?.let { "💪 $it" },
                                        analysis.risk?.let { "⚠️ Risk $it" },
                                        analysis.lengthLabel?.let { "📏 $it" }
                                    )
                                    items(meterChips) { chip ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(keyboardColors.keyActive)
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(chip, color = keyboardColors.onChip, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                        }
                                    }
                                    // Tone-matched emoji, insertable with a tap
                                    items(viewModel.emojisForSentiment(analysis.sentiment)) { emoji ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(keyboardColors.emojiChip)
                                                .clickable {
                                                    buzz(HapticFeedbackType.TextHandleMove)
                                                    onInsertText(emoji) // twin: inserted (tone emoji chip)
                                                }
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(emoji, fontSize = 13.sp)
                                        }
                                    }
                                    items(analysis.suggestions) { tip ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(keyboardColors.chip)
                                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text(tip, color = keyboardColors.onChip, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                        }
                                    }
                                }
                            }
                        }
                        is AiPanelState.Summary -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                ExpandableResult(
                                    label = "Summary:",
                                    labelColor = keyboardColors.labelSummary,
                                    result = panel.text,
                                    expanded = resultExpanded,
                                    onToggle = { toggleResultDetails() },
                                    original = panel.original,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        val result = panel.text
                                        confirmThenApply(result) {
                                            if (applyAiResult(result)) {
                                                viewModel.recordAiApplyStat()
                                                viewModel.dismissResults()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.accent),
                                    modifier = Modifier.height(32.dp),
                                    contentPadding = RowDefaultsButtonPadding
                                ) {
                                    Text("Replace", color = keyboardColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        is AiPanelState.Translation -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                ExpandableResult(
                                    label = "Translated:",
                                    labelColor = keyboardColors.labelTranslate,
                                    result = panel.text,
                                    expanded = resultExpanded,
                                    onToggle = { toggleResultDetails() },
                                    original = panel.original,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        val result = panel.text
                                        confirmThenApply(result) {
                                            if (applyAiResult(result)) {
                                                viewModel.recordAiApplyStat()
                                                viewModel.dismissResults()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.accent),
                                    modifier = Modifier.height(32.dp),
                                    contentPadding = RowDefaultsButtonPadding
                                ) {
                                    Text("Insert", color = keyboardColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        is AiPanelState.Rewrite -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                ExpandableResult(
                                    label = "Rewritten (${panel.styleLabel}):",
                                    labelColor = keyboardColors.labelRewrite,
                                    result = panel.text,
                                    expanded = resultExpanded,
                                    onToggle = { toggleResultDetails() },
                                    original = panel.original,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        buzz(HapticFeedbackType.LongPress)
                                        val result = panel.text
                                        confirmThenApply(result) {
                                            if (applyAiResult(result)) {
                                                viewModel.recordAiApplyStat()
                                                viewModel.dismissResults()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.accent),
                                    modifier = Modifier.height(32.dp),
                                    contentPadding = RowDefaultsButtonPadding
                                ) {
                                    Text("Apply", color = keyboardColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        is AiPanelState.Compose -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                ExpandableResult(
                                    label = "Composed draft:",
                                    labelColor = keyboardColors.labelCompose,
                                    result = panel.text,
                                    expanded = resultExpanded,
                                    onToggle = { toggleResultDetails() },
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        buzz(HapticFeedbackType.LongPress)
                                        val result = panel.text
                                        confirmThenApply(result) {
                                            if (applyAiResult(result)) {
                                                viewModel.recordAiApplyStat()
                                                viewModel.dismissResults()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.accent),
                                    modifier = Modifier.height(32.dp),
                                    contentPadding = RowDefaultsButtonPadding
                                ) {
                                    Text("Use", color = keyboardColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        is AiPanelState.Continuation -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                ExpandableResult(
                                    label = "Continue with:",
                                    labelColor = keyboardColors.labelContinue,
                                    result = panel.text,
                                    expanded = resultExpanded,
                                    onToggle = { toggleResultDetails() },
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        buzz(HapticFeedbackType.LongPress)
                                        val continuationText = panel.text
                                        confirmThenApply(continuationText) {
                                            val text = currentText()
                                            val introduced = RedactionApplyGuard.introducedMarkers(text, continuationText)
                                            if (introduced.isNotEmpty()) {
                                                gestureAlert = RedactionApplyGuard.blockedMessage(introduced)
                                            } else {
                                                val separator = if (text.isEmpty() || text.last().isWhitespace()) "" else " "
                                                onInsertText(separator + continuationText) // twin: inserted (AI continuation)
                                                // Undo of an append restores by deleting it (empty original)
                                                viewModel.registerAiApply("", separator + continuationText)
                                                gestureAlert = "Appended ✨ (⌫ undoes)"
                                                viewModel.recordAiApplyStat()
                                                viewModel.dismissResults()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = keyboardColors.accent),
                                    modifier = Modifier.height(32.dp),
                                    contentPadding = RowDefaultsButtonPadding
                                ) {
                                    Text("Append", color = keyboardColors.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        is AiPanelState.Explanation -> {
                            ExpandableResult(
                                label = "Plain-language explanation:",
                                labelColor = keyboardColors.success,
                                result = panel.text,
                                expanded = resultExpanded,
                                onToggle = { toggleResultDetails() },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        is AiPanelState.Error -> {
                            Column(modifier = Modifier.fillMaxWidth().testTag("ai_error_panel")) {
                                Text("AI action failed", color = keyboardColors.error, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    panel.message,
                                    color = keyboardColors.text,
                                    fontSize = 12.sp,
                                    maxLines = if (resultExpanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        is AiPanelState.Replies -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("💡", fontSize = 12.sp, modifier = Modifier.padding(end = 4.dp))
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    items(panel.suggestions) { reply ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(keyboardColors.chip)
                                                .clickable {
                                                    buzz(HapticFeedbackType.TextHandleMove)
                                                    onInsertText(reply) // twin: inserted (smart reply)
                                                    viewModel.recordAiApplyStat()
                                                    viewModel.dismissResults()
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(reply, color = keyboardColors.onChip, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        AiPanelState.Idle, AiPanelState.Loading, is AiPanelState.ReplyIntent -> {
                            // Standard Active Input display with Predictive Autocomplete options!
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                // Slim toolbar (Gboard-style): settings, AI tools toggle, privacy
                                // status icon, then suggestions in the remaining space.
                                if (onOpenSettings != null) {
                                    IconButton(
                                        onClick = {
                                            buzz(HapticFeedbackType.TextHandleMove)
                                            onOpenSettings()
                                        },
                                        modifier = Modifier.size(36.dp).testTag("open_settings")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = "Keyboard settings",
                                            tint = keyboardColors.textMuted,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                if (!isSensitiveField) {
                                    IconButton(
                                        onClick = {
                                            buzz(HapticFeedbackType.TextHandleMove)
                                            viewModel.setAiToolsExpanded(!showAiActions)
                                        },
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(if (showAiActions) keyboardColors.keyActive else Color.Transparent)
                                            .testTag("toggle_ai_tools")
                                    ) {
                                        Text("✨", fontSize = 16.sp)
                                    }
                                }
                                val prism = TrustPrism.resolve(
                                    isOfflineMode = isOfflineMode,
                                    isSensitiveField = isSensitiveField,
                                    cloudRedactionEnabled = CloudPrivacyPolicy.redactionEnabled
                                )
                                IconButton(
                                    onClick = {
                                        gestureAlert = if (isLearningPaused && !isSensitiveField) {
                                            "${prism.label} · learning paused"
                                        } else {
                                            prism.label
                                        }
                                    },
                                    modifier = Modifier.size(32.dp).testTag("privacy_status")
                                ) {
                                    Text(prism.icon, fontSize = 14.sp)
                                }
                                // KEYBOARD-002: pause learned typo fixes for this field only.
                                // Shown when there is something to pause (or it is paused),
                                // so it does not take suggestion space from new users. Hidden in the
                                // companion playground, like the edit bar: only the IME service marks
                                // new input sessions, so a pause there would never be cleared.
                                if (!inPlaygroundMode && !isSensitiveField &&
                                    (correctionsPaused || learnedCorrectionRules.isNotEmpty())
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 2.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (correctionsPaused) keyboardColors.keyActive else Color.Transparent)
                                            .clickable {
                                                buzz(HapticFeedbackType.TextHandleMove)
                                                val pause = !correctionsPaused
                                                viewModel.setCorrectionsPaused(pause)
                                                gestureAlert = if (pause) {
                                                    "Learned fixes off for this field · shortcuts still expand"
                                                } else {
                                                    "Learned fixes back on"
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                            .testTag("toggle_learned_fixes")
                                    ) {
                                        Text(
                                            if (correctionsPaused) "Fixes off" else "Fixes",
                                            color = if (correctionsPaused) keyboardColors.accent else keyboardColors.textMuted,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                    }
                                }
                                val activeLine: @Composable () -> Unit = {
                                    val swipePreview = liveSwipePreviewWord
                                    val activeProofread = proofreadHint
                                    if (swipePreview != null) {
                                        Text(
                                            text = "Swiping: $swipePreview ✍️",
                                            color = keyboardColors.accent,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(vertical = 4.dp)
                                        )
                                    } else if (activeProofread != null && !isSensitiveField) {
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(keyboardColors.successChip)
                                                .clickable { viewModel.promoteProofreadHint() }
                                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                                .testTag("proofread_hint")
                                        ) {
                                            Text(
                                                "📝 ${activeProofread.correctionsCount} fix(es) found — tap to review",
                                                color = keyboardColors.success,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    } else if (predictiveSuggestions.isNotEmpty() && !isSensitiveField && !capturingSecret) {
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                                        ) {
                                            items(predictiveSuggestions) { chip ->
                                                val suggestion = chip.word
                                                Box(
                                                    modifier = Modifier
                                                        .testTag("suggestion_chip")
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(keyboardColors.chipAlt)
                                                        .clickable {
                                                            if (capturingSecret) return@clickable
                                                            buzz(HapticFeedbackType.TextHandleMove)
                                                            val text = currentText(fresh = true)
                                                            val lastWord = text.takeLastWhile { !it.isWhitespace() }
                                                            if (inPlaygroundMode) {
                                                                onPlaygroundTextChange(text.dropLast(lastWord.length) + suggestion + " ")
                                                            } else {
                                                                inputConnectionProvider()?.let { conn ->
                                                                    // twin: typed when it completes/corrects the current word (bounded), else inserted
                                                                    conn.commitSuggestionPick(lastWord, suggestion, chip.sourceWord)
                                                                }
                                                            }
                                                            // LAB-015: a chip pick has no key timing; it only ends the trail.
                                                            viewModel.onProsodyWordCommitted(suggestion, ProsodyCommitSource.SUGGESTION)
                                                            if (chip.quickAnswer) viewModel.onQuickAnswerCommitted()
                                                            else viewModel.onWordCommitted(suggestion)
                                                        }
                                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                                ) {
                                                    Text(chip.label, color = keyboardColors.onChip, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    } else {
                                        // Idle: leave the strip empty rather than echo the field.
                                    }
                                }
                                Box(
                                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) { activeLine() }
                                if (!isSensitiveField) {
                                    IconButton(
                                        onClick = {
                                            // One read: text and sensitivity flag come from the same ClipData.
                                            val systemClipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                            val snapshot = systemClipboard?.let { manager ->
                                                runCatching { ClipboardSensitivity.readPrimaryClip(manager) }.getOrNull()
                                            }
                                            val clip = snapshot?.text
                                            if (clip.isNullOrBlank()) {
                                                gestureAlert = "Clipboard is empty 📋"
                                            } else if (snapshot?.flaggedSensitive != false) {
                                                // A clip the source app marked sensitive never reaches AI actions.
                                                clipboardText = null
                                                showClipboardActions = false
                                                gestureAlert = "Clip marked sensitive 🔒"
                                            } else {
                                                clipboardText = clip
                                                showClipboardActions = !showClipboardActions
                                                // Clipper check: address changed since the keyboard last saw it.
                                                viewModel.clipboardPasteWarning(clip)?.let { gestureAlert = it }
                                            }
                                        },
                                        modifier = Modifier.size(36.dp).testTag("clipboard_actions")
                                    ) {
                                        Text("📋", fontSize = 14.sp)
                                    }
                                }
                            }
                        }
                    }
                    voiceMatch?.takeIf { resultExpanded }?.let { match ->
                        Spacer(modifier = Modifier.height(4.dp))
                        VoiceMatchBadge(match)
                    }
                    }
                    if (hasAiResult) {
                        IconButton(
                            onClick = { toggleResultDetails() },
                            modifier = Modifier.size(28.dp).testTag("expand_result")
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = if (resultExpanded) "Collapse AI result" else "Expand AI result",
                                tint = keyboardColors.textMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                buzz(HapticFeedbackType.TextHandleMove)
                                viewModel.regenerate()
                            },
                            modifier = Modifier.size(28.dp).testTag("regenerate_result")
                        ) {
                            Text("↻", color = keyboardColors.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                        IconButton(
                            onClick = { viewModel.dismissResults() },
                            modifier = Modifier.size(28.dp).testTag("dismiss_results")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss AI result",
                                tint = keyboardColors.textMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // --- ITERATE CHIPS (refine the AI text result that is showing) ---
        AnimatedVisibility(
            visible = resultExpanded && aiPanelState.refinableText != null && !isLoading,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(keyboardColors.shelf)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
                    .horizontalScroll(rememberScrollState())
                    .testTag("iterate_chips"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KeyboardViewModel.RESULT_REFINEMENTS.keys.forEach { adjustment ->
                    ClipActionChip(adjustment) {
                        buzz(HapticFeedbackType.TextHandleMove)
                        viewModel.refineResult(adjustment)
                    }
                }
            }
        }

        // --- CLIPBOARD INTELLIGENCE PANEL ---
        AnimatedVisibility(
            visible = showClipboardActions && clipboardText != null && !isSensitiveField,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = keyboardColors.panel),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = "📋 " + (clipboardText ?: "").take(60).replace("\n", " ") +
                            if ((clipboardText ?: "").length > 60) "…" else "",
                        color = keyboardColors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val clipStealthKind = remember(clipboardText) {
                        clipboardText?.let(StealthInkCodec::detect)
                    }
                    val clipRedaction = remember(clipboardText) {
                        clipboardText?.let(CloudTextSanitizer::sanitizeDetailed)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (clipStealthKind != null) {
                            ClipActionChip("🔓 Peek StealthInk") {
                                buzz(HapticFeedbackType.TextHandleMove)
                                stealthPeekPayload = clipboardText
                                stealthInitialTab = StealthTab.PEEK
                                showStealthInk = true
                                stealthPassphraseFocused = stealthPassphrase.isEmpty()
                                showClipboardActions = false
                            }
                        }
                        ClipActionChip("Paste") {
                            onInsertText(clipboardText ?: "") // twin: inserted (Clipboard Intelligence Paste chip)
                            showClipboardActions = false
                        }
                        if (clipRedaction?.changed == true) {
                            ClipActionChip("Safe Paste 🛡️") {
                                buzz(HapticFeedbackType.TextHandleMove)
                                onInsertText(clipRedaction.text) // twin: inserted (Clipboard Intelligence Safe Paste chip)
                                showClipboardActions = false
                                gestureAlert = "🛡️ Safe-pasted (${clipRedaction.summaryLabel()})"
                            }
                        }
                        ClipActionChip("Reply Ideas 💡") {
                            viewModel.requestReplyIdeas(clipboardText ?: "")
                            showClipboardActions = false
                        }
                        ClipActionChip("Translate 🌐") {
                            viewModel.translateText(clipboardText ?: "")
                            showClipboardActions = false
                        }
                        ClipActionChip("Summarize 🔍") {
                            viewModel.summarizeMessage(clipboardText ?: "")
                            showClipboardActions = false
                        }
                        ClipActionChip("Explain 🧠") {
                            viewModel.explainText(clipboardText ?: "")
                            showClipboardActions = false
                        }
                    }
                }
            }
        }

        // --- STEALTHINK DRAWER (passphrase-encrypted envelopes & Invisible Ink) ---
        AnimatedVisibility(
            visible = showStealthInk && !isSensitiveField,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            StealthInkPanel(
                initialTab = stealthInitialTab,
                initialPeekPayload = stealthPeekPayload,
                passphrase = stealthPassphrase,
                passphraseFocused = stealthPassphraseFocused,
                isCompact = metrics.isCompact,
                onTogglePassphraseFocus = { focused -> stealthPassphraseFocused = focused },
                onSetPassphrase = { updated -> stealthPassphrase = updated },
                readDraftText = { aiSourceText(fresh = true) },
                onCommitSealed = { sealedText, statusMessage ->
                    replaceActiveText(sealedText)
                    closeAndWipeStealthInk()
                    gestureAlert = statusMessage
                },
                onClose = { closeAndWipeStealthInk() }
            )
        }

        // --- REPLY INTENT CHIPS PANEL ---
        // Shown after "Reply Ideas" is tapped: the user picks the direction the
        // generated replies should take before anything is sent to the model.
        AnimatedVisibility(
            visible = aiPanelState is AiPanelState.ReplyIntent && !isSensitiveField,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = keyboardColors.panel),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = "Reply with which intent?",
                        color = keyboardColors.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("reply_intent_chips"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ClipActionChip("✨ Any") {
                            buzz(HapticFeedbackType.TextHandleMove)
                            viewModel.chooseReplyIntent(null)
                        }
                        ReplyIntents.ALL.forEach { intent ->
                            ClipActionChip(intent) {
                                buzz(HapticFeedbackType.TextHandleMove)
                                viewModel.chooseReplyIntent(intent)
                            }
                        }
                    }
                }
            }
        }

        // --- GESTURE GUIDE CHEAT SHEET PANEL ---
        AnimatedVisibility(
            visible = showGestureGuide,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                colors = CardDefaults.cardColors(containerColor = keyboardColors.panel),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .heightIn(max = if (metrics.isCompact) 100.dp else 240.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "📐 Gestures Cheat Sheet",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = keyboardColors.accent
                        )
                        IconButton(
                            onClick = { showGestureGuide = false },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Close",
                                tint = keyboardColors.textMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                            .background(keyboardColors.shelf, RoundedCornerShape(8.dp))
                            .then(commandGestureModifier)
                            .testTag("command_gesture_pad"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = dragPreview ?: "Draw command gestures here, away from the keys",
                            color = keyboardColors.accent,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        Column {
                            Text("↖ Swipe Up-Left: Summarize", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("↙ Swipe Down-Left: Analyze Tone", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("← Swipe Left: Backspace", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("␣␣ Double Space: Period", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("⌫ After auto-fix: Undo", fontSize = 11.sp, color = keyboardColors.textMuted)
                        }
                        Column {
                            Text("↗ Swipe Up-Right: Translate", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("↘ Swipe Down-Right: Expand Shortcut", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("→ Swipe Right: Space", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("⇧⇧ Double Shift: Caps Lock", fontSize = 11.sp, color = keyboardColors.textMuted)
                            Text("␣ Slide on Space: Move cursor", fontSize = 11.sp, color = keyboardColors.textMuted)
                        }
                    }
                }
            }
        }

        // --- COMMAND PALETTE (draft starts with a "/" token) ---
        val paletteCommands by remember(isSensitiveField, customCommands, inPlaygroundMode, playgroundTextState) {
            derivedStateOf(structuralEqualityPolicy()) {
                if (isSensitiveField) emptyList() else CommandPalette.matches(
                    activeTextNow(),
                    customCommands.map { CommandPalette.Command(it.token, "Custom", CommandPalette.Action.REWRITE, it.instruction) }
                )
            }
        }
        AnimatedVisibility(
            visible = paletteCommands.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(keyboardColors.chipAlt)
                    .padding(vertical = 4.dp, horizontal = 6.dp)
                    .horizontalScroll(rememberScrollState())
                    .testTag("command_palette"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                paletteCommands.forEach { cmd ->
                    ClipActionChip("${cmd.token} ${cmd.label}") {
                        buzz(HapticFeedbackType.TextHandleMove)
                        val body = CommandPalette.stripToken(currentText())
                        if (body.isBlank()) {
                            gestureAlert = "Type your text after ${cmd.token} first ⌨️"
                        } else if (cmd.action == CommandPalette.Action.REDACT) {
                            val redacted = CloudTextSanitizer.sanitizeDetailed(body)
                            replaceActiveText(if (redacted.changed) redacted.text else body)
                            gestureAlert = if (redacted.changed) {
                                "🛡️ Scrubbed ${redacted.summaryLabel()} (⌫ undoes)"
                            } else {
                                "🛡️ Nothing sensitive found to scrub"
                            }
                        } else {
                            replaceActiveText(body)
                            when (cmd.action) {
                                CommandPalette.Action.REWRITE -> viewModel.rewriteWithStyle(body, cmd.instruction)
                                CommandPalette.Action.PROOFREAD -> viewModel.fixGrammar(body)
                                CommandPalette.Action.TRANSLATE -> viewModel.translateText(body)
                                CommandPalette.Action.REDACT -> Unit
                            }
                        }
                    }
                }
            }
        }

        // --- AI ACTIONS BUTTONS ROW ---
        AnimatedVisibility(
            visible = showAiActions && !isSensitiveField,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(keyboardColors.shelf)
                    .padding(vertical = 4.dp, horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AiActionButton(
                        label = "Fix Grammar",
                        icon = "📝",
                        highlighted = true,
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            viewModel.fixGrammar(aiSourceText())
                        },
                        modifier = Modifier.testTag("action_grammar")
                    )

                    if (!isLearningPaused) {
                        AiActionButton(
                            label = "Calibrate touch",
                            icon = "🎯",
                            onClick = {
                                buzz(HapticFeedbackType.TextHandleMove)
                                trainingProfile = TouchCalibration()
                                trainingStep = 0
                                isNumberMode = false
                                viewModel.setAiToolsExpanded(false)
                            },
                            modifier = Modifier.testTag("action_calibrate_touch")
                        )
                    }

                    // Selection is the precondition for every action in this row,
                    // so its entry point lives here rather than behind a gesture.
                    if (!inPlaygroundMode) {
                        AiActionButton(
                            label = "Select",
                            icon = "⌗",
                            highlighted = showEditBar,
                            onClick = {
                                buzz(HapticFeedbackType.TextHandleMove)
                                viewModel.setEditBarExpanded(!showEditBar)
                            },
                            modifier = Modifier.testTag("action_select")
                        )
                    }

                    if (onReceipt != null && !inPlaygroundMode && viewModel.isProofOfThoughtEnabled()) {
                        AiActionButton(
                            label = "Receipt",
                            icon = "🧾",
                            onClick = {
                                buzz(HapticFeedbackType.TextHandleMove)
                                gestureAlert = "🧾 Signing…"
                                onReceipt { gestureAlert = it }
                            },
                            onLongPress = onKeyCard?.let { keyCard ->
                                {
                                    buzz(HapticFeedbackType.LongPress)
                                    keyCard { gestureAlert = it }
                                }
                            },
                            modifier = Modifier.testTag("action_receipt")
                        )
                    }

                    AiActionButton(
                        label = "Compose",
                        icon = "✉️",
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            val text = aiSourceText()
                            if (text.isBlank()) {
                                gestureAlert = "Type an instruction first, e.g. \"tell her I'm 20 min late\" ✉️"
                            } else {
                                viewModel.composeFromInstruction(text)
                            }
                        },
                        modifier = Modifier.testTag("action_compose")
                    )

                    AiActionButton(
                        label = "Rewrite",
                        icon = "✨",
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            viewModel.rewriteTone(aiSourceText())
                        },
                        onLongPress = {
                            buzz(HapticFeedbackType.LongPress)
                            val next = viewModel.cyclePersona()
                            gestureAlert = "Persona: $next 🎭"
                        },
                        modifier = Modifier.testTag("action_rewrite")
                    )

                    AiActionButton(
                        label = "Continue",
                        icon = "✒️",
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            viewModel.continueDraft(currentText())
                        },
                        modifier = Modifier.testTag("action_continue")
                    )

                    AiActionButton(
                        label = "Summarize",
                        icon = "🔍",
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            viewModel.summarizeMessage(aiSourceText())
                        },
                        modifier = Modifier.testTag("action_summarize")
                    )

                    AiActionButton(
                        label = "Translate",
                        icon = "🌐",
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            viewModel.translateText(aiSourceText())
                        },
                        modifier = Modifier.testTag("action_translate")
                    )

                    AiActionButton(
                        label = "Analyze Tone",
                        icon = "🎭",
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            viewModel.analyzeTone(aiSourceText())
                        },
                        modifier = Modifier.testTag("action_tone")
                    )

                    AiActionButton(
                        label = "StealthInk",
                        icon = "🔐",
                        highlighted = showStealthInk,
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            if (showStealthInk) {
                                closeAndWipeStealthInk()
                            } else {
                                val existing = aiSourceText(fresh = true)
                                val hasStealth = StealthInkCodec.detect(existing) != null
                                stealthPeekPayload = if (hasStealth) existing else null
                                stealthInitialTab = if (hasStealth) StealthTab.PEEK else StealthTab.SEAL
                                showStealthInk = true
                                stealthPassphraseFocused = stealthPassphrase.isEmpty()
                            }
                        },
                        modifier = Modifier.testTag("action_stealth_ink")
                    )

                    // Local PII/secret scrub for the active selection or draft; zero
                    // network calls, works in offline mode, and registers backspace undo.
                    AiActionButton(
                        label = "Scrub PII",
                        icon = "🛡️",
                        onClick = {
                            buzz(HapticFeedbackType.TextHandleMove)
                            scrubActiveText()
                        },
                        modifier = Modifier.testTag("action_scrub_pii")
                    )

                    // Local note to the personal context service; no model, no
                    // cloud call here. Only exists inside the IME (the row is
                    // already hidden in sensitive fields).
                    if (viewModel.canSaveNotes && !inPlaygroundMode) {
                        AiActionButton(
                            label = "Save note",
                            icon = "📌",
                            onClick = {
                                buzz(HapticFeedbackType.TextHandleMove)
                                gestureAlert = if (viewModel.saveNote(aiSourceText())) {
                                    "Note saved 📌"
                                } else {
                                    "Nothing to save yet"
                                }
                            },
                            modifier = Modifier.testTag("action_save_note")
                        )
                    }
                }

                // Selection-scope indicator: the actions above silently operate
                // on the selection when one exists; make that discoverable.
                if (hasEditorSelection && !inPlaygroundMode) {
                    Text(
                        text = "Acting on selection",
                        color = keyboardColors.accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(keyboardColors.accent.copy(alpha = 0.15f))
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                            .testTag("selection_badge")
                    )
                }

                // Read-only context chip: next calendar event or current
                // episode. Hidden with no snapshot (service absent, previews,
                // screenshot tests) and in sensitive fields.
                val contextChip = if (isSensitiveField) null
                else ContextNotes.chipText(contextSnapshot, System.currentTimeMillis())
                if (contextChip != null) {
                    Text(
                        text = contextChip,
                        color = keyboardColors.accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .widthIn(max = 140.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(keyboardColors.accent.copy(alpha = 0.15f))
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                            .testTag("context_chip")
                    )
                }

                IconButton(
                    onClick = {
                        viewModel.setSwipeEnabled(!isSwipeToTypeEnabled)
                        gestureAlert = if (!isSwipeToTypeEnabled) "Swipe-to-Type Enabled ✍️" else "Standard Typing Enabled ⌨️"
                    },
                    modifier = Modifier.size(32.dp).testTag("toggle_swipe")
                ) {
                    Text(if (isSwipeToTypeEnabled) "✍️" else "⌨️", fontSize = 15.sp)
                }
                IconButton(
                    onClick = {
                        showGestureGuide = !showGestureGuide
                        if (showGestureGuide) viewModel.setAiToolsExpanded(false)
                    },
                    modifier = Modifier.size(32.dp).testTag("toggle_gesture_guide")
                ) {
                    Text("❓", fontSize = 14.sp)
                }
                IconButton(
                    onClick = { viewModel.setAiToolsExpanded(false) },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Collapse",
                        tint = keyboardColors.textMuted
                    )
                }
            }
        }

        TextEditBar(
            visible = showEditBar && !inPlaygroundMode && !isSensitiveField,
            hasSelection = hasEditorSelectionRange,
            onCommand = { command ->
                buzz(HapticFeedbackType.TextHandleMove)
                onSelectionCommand(command)
            },
            onClipboardAction = { action ->
                buzz(HapticFeedbackType.TextHandleMove)
                onClipboardAction(action)
            },
            onDismiss = { viewModel.setEditBarExpanded(false) }
        )

        Spacer(modifier = Modifier.height(4.dp))

        // --- KEYBOARD KEYS MATRIX ---
        val digitRow = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        // Training uses intentional targets rather than treating mistypes as truth.
        if (!isSensitiveField && !isLearningPaused && (showEditBar || trainingStep != null)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ClipActionChip(if (trainingStep == null) "Calibrate touch" else "Cancel calibration") {
                    if (trainingStep == null) {
                        trainingProfile = TouchCalibration()
                        trainingStep = 0
                    } else {
                        trainingStep = null
                        trainingProfile = null
                    }
                    isNumberMode = false
                }
                ClipActionChip("Reset touch") {
                    trainingStep = null
                    trainingProfile = null
                    viewModel.resetTouchCalibration()
                    gestureAlert = "Touch calibration reset"
                }
                trainingStep?.let { step ->
                    Text("Tap ${TouchCalibration.TRAINING_KEYS[step].uppercaseChar()} · ${step + 1}/78",
                        color = keyboardColors.text, fontSize = 12.sp)
                }
            }
        }
        androidx.compose.runtime.LaunchedEffect(isSensitiveField, isLearningPaused, isNumberMode) {
            if (isSensitiveField || isLearningPaused || isNumberMode) {
                trainingStep = null
                trainingProfile = null
            }
        }

        val qwertyRows = if (isNumberMode) {
            listOf(
                digitRow,
                listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/"),
                listOf("*", "\"", "'", ":", ";", "!", "?", "\\", "%", "=")
            )
        } else {
            buildList {
                if (showNumberRow) add(digitRow)
                add(listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"))
                add(listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"))
                add(listOf("z", "x", "c", "v", "b", "n", "m"))
            }
        }
        val bottomLetterRowIndex = qwertyRows.size - 1

        if (terminalRowVisible) {
            TerminalKeyRow(
                ctrlArmed = terminalCtrlArmed,
                onCtrl = {
                    buzz(HapticFeedbackType.TextHandleMove)
                    viewModel.toggleTerminalCtrl()
                },
                onKey = { key ->
                    buzz(HapticFeedbackType.TextHandleMove)
                    onTerminalKey(key)
                }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { size ->
                    keysAreaWidth = size.width.toFloat()
                    keysAreaHeight = size.height.toFloat()
                }
                .pointerInput(isSwipeToTypeEnabled, isNumberMode, showNumberRow, trainingStep != null, isTerminalField) {
                    // No swipe typing in a terminal: shell input is typed key by key.
                    if (isSwipeToTypeEnabled && !isNumberMode && trainingStep == null && !isTerminalField) {
                        // The swipe decoder maps onto the 3 QWERTY rows; skip the
                        // optional number row band when it is shown.
                        val rowCount = if (showNumberRow) 4f else 3f
                        val yOffsetRows = rowCount - 3f
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                swipeId++
                                swipePathPoints.clear()
                                if (keysAreaWidth > 0 && keysAreaHeight > 0) {
                                    val relX = (startOffset.x / keysAreaWidth) * 10f
                                    val relY = (startOffset.y / keysAreaHeight) * rowCount - yOffsetRows
                                    swipePathPoints.add(SwipePoint(relX, relY))
                                }
                            },
                            onDragEnd = {
                                if (capturingSecret) {
                                    // The StealthInk passphrase is typed key by key. A swiped word would
                                    // be committed to the host field and fed to the twin, so drop it.
                                    swipePathPoints.clear()
                                    gestureAlert = "Tap keys to type the passphrase"
                                } else if (swipePathPoints.size > 1) {
                                    val prevContextWord = if (isOfflineBigramPredictEnabled && !isSensitiveField) {
                                        currentText().trimEnd().split(Regex("\\s+")).lastOrNull()?.takeIf { it.isNotEmpty() }
                                    } else null
                                    val matches = LatencyMeter.time(LatencyMeter.Metric.SWIPE) {
                                        if (isOfflineBigramPredictEnabled && !isSensitiveField) {
                                            SwipeToTypeEngine.getContextualSwipeMatches(
                                                rawPath = swipePathPoints.toList(),
                                                userVocabulary = topVocabulary.map { it.word },
                                                previousWord = prevContextWord,
                                                gate = viewModel.currentEditorGate()
                                            )
                                        } else {
                                            SwipeToTypeEngine.getSwipeWordMatches(
                                                swipePathPoints.toList(),
                                                userVocabulary = topVocabulary.map { it.word }
                                            )
                                        }
                                    }
                                    val finalWord = matches.firstOrNull()
                                    if (finalWord != null) {
                                        buzz(HapticFeedbackType.LongPress)
                                        val capitalize = shiftState != ShiftState.OFF ||
                                            AutoCapitalization.applies(
                                                isAutoCapitalizeEnabled, isSensitiveField, currentText()
                                            )
                                        val typedText = when {
                                            shiftState == ShiftState.CAPS_LOCK -> finalWord.uppercase()
                                            capitalize -> finalWord.replaceFirstChar { it.uppercase() }
                                            else -> finalWord
                                        }
                                        if (shiftState == ShiftState.SHIFT) shiftState = ShiftState.OFF
                                        onTypedWord(typedText) // twin: typed (swipe word)
                                        onKeyPress(" ")
                                        // LAB-015: no per-key timing exists for a swipe; never invent one.
                                        viewModel.onProsodyWordCommitted(finalWord, ProsodyCommitSource.SWIPE)
                                        viewModel.onWordCommitted(finalWord)
                                        viewModel.recordSwipeWordStat()
                                        gestureAlert = "Swiped: $typedText ✨"
                                    } else {
                                        gestureAlert = "Pattern not recognized ⌨️"
                                    }
                                }
                                swipePathPoints.clear()
                                liveSwipePreviewWord = null
                            },
                            onDragCancel = {
                                swipePathPoints.clear()
                                liveSwipePreviewWord = null
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                if (keysAreaWidth > 0 && keysAreaHeight > 0) {
                                    val relX = (change.position.x / keysAreaWidth) * 10f
                                    val relY = (change.position.y / keysAreaHeight) * rowCount - yOffsetRows

                                    val lastPt = swipePathPoints.lastOrNull()
                                    if (lastPt == null || abs(lastPt.x - relX) > 0.05f || abs(lastPt.y - relY) > 0.05f) {
                                        swipePathPoints.add(SwipePoint(relX, relY))
                                    }

                                    // Throttled: rescoring the dictionary on every
                                    // single pointer move is wasted work.
                                    if (swipePathPoints.size > 1 && swipePathPoints.size % 4 == 0) {
                                        swipePreviewRequests.trySend(
                                            SwipePreviewRequest(swipeId, swipePathPoints.toList(), topVocabulary.map { it.word })
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
        ) {
            // KEYBOARD-015: taps between rows or beside the middle row go to the
            // nearest letter instead of being lost.
            KeyGridTouchTargets(metrics) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Render QWERTY Rows
                for (rowIndex in qwertyRows.indices) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = metrics.rowGap),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        val currentRow = qwertyRows[rowIndex]
                        val isBottomLetterRow = !isNumberMode && rowIndex == bottomLetterRowIndex

                        // Bottom row Shift Key
                        if (isBottomLetterRow) {
                            KeyButton(
                                text = when {
                                    shiftState == ShiftState.CAPS_LOCK -> "⇪"
                                    shiftActive -> "⬆"
                                    else -> "⇧"
                                },
                                onClick = {
                                    buzz(HapticFeedbackType.TextHandleMove)
                                    val now = System.currentTimeMillis()
                                    shiftState = when {
                                        shiftState == ShiftState.SHIFT && now - lastShiftTapTime < 350 -> ShiftState.CAPS_LOCK
                                        shiftState == ShiftState.OFF -> ShiftState.SHIFT
                                        else -> ShiftState.OFF
                                    }
                                    lastShiftTapTime = now
                                },
                                isSpecial = true,
                                isHighlighted = shiftState != ShiftState.OFF,
                                modifier = Modifier
                                    .width(metrics.wideKeyWidth)
                                    .testTag("key_shift")
                            )
                            Spacer(modifier = Modifier.width(metrics.keyGap))
                        }

                        // Standard characters
                        for (char in currentRow) {
                            val isLetter = char.length == 1 && char[0] in 'a'..'z'
                            val keyText = if (shiftActive && isLetter) char.uppercase() else char
                            val variants = if (!isNumberMode) {
                                keyVariants[char].orEmpty().map { if (shiftActive && isLetter) it.uppercase() else it }
                            } else {
                                emptyList()
                            }
                            KeyButton(
                                text = keyText,
                                onClick = {
                                    buzz(HapticFeedbackType.TextHandleMove)
                                    if (trainingStep == null) dispatchKeyChar(keyText) // twin: single key
                                    // One-shot shift consumes itself after a letter
                                    if (shiftState == ShiftState.SHIFT && isLetter) {
                                        shiftState = ShiftState.OFF
                                    }
                                },
                                onTapPosition = if (isLetter && !isNumberMode) { point ->
                                    val tapped = letterBounds[char[0]]
                                    if (tapped != null) {
                                        val x = tapped.left + point.x
                                        val y = tapped.top + point.y
                                        val step = trainingStep
                                        if (step != null && !isSensitiveField && !isLearningPaused) {
                                            val target = TouchCalibration.TRAINING_KEYS[step]
                                            val targetBounds = letterBounds[target]
                                            if (targetBounds != null && trainingProfile?.learn(target, x, y, targetBounds) == true) {
                                                buzz(HapticFeedbackType.TextHandleMove)
                                                val next = step + 1
                                                if (next == TouchCalibration.TRAINING_KEYS.length) {
                                                    viewModel.saveTouchCalibration(trainingProfile?.encode().orEmpty())
                                                    trainingProfile = null
                                                    trainingStep = null
                                                    gestureAlert = "Touch calibration saved on this device"
                                                } else trainingStep = next
                                            }
                                        } else {
                                            val resolved = if (isSensitiveField || capturingSecret) char[0] else
                                                calibration.resolve(char[0], x, y, letterBounds)
                                            // KEYBOARD-019: remember where this letter was tapped (memory
                                            // only) so spelling suggestions can tell which neighbour was meant.
                                            val resolvedBounds = letterBounds[resolved]
                                            if (!isSensitiveField && !capturingSecret && !isLearningPaused && resolvedBounds != null &&
                                                resolvedBounds.width > 0f && resolvedBounds.height > 0f
                                            ) {
                                                TapTrail.record(
                                                    resolved,
                                                    TapOffset(
                                                        (x - resolvedBounds.left) / resolvedBounds.width - 0.5f,
                                                        (y - resolvedBounds.top) / resolvedBounds.height - 0.5f
                                                    )
                                                )
                                            }
                                            buzz(HapticFeedbackType.TextHandleMove)
                                            // LAB-015: a timestamp only; the view model applies the learning gate.
                                            // Skip while the StealthInk passphrase field is capturing (no editor text).
                                            if (!capturingSecret) viewModel.onProsodyTap()
                                            dispatchKeyChar(if (shiftActive) resolved.uppercaseChar().toString() else resolved.toString()) // twin: single key
                                            if (shiftState == ShiftState.SHIFT) shiftState = ShiftState.OFF
                                        }
                                    }
                                } else null,
                                longPressVariants = if (trainingStep == null) variants else emptyList(),
                                onVariant = { variant ->
                                    buzz(HapticFeedbackType.LongPress)
                                    if (isLetter && !isNumberMode && !capturingSecret) viewModel.onProsodyTap() // LAB-015: accent letter
                                    dispatchKeyChar(variant) // twin: single key (accent / punctuation variant)
                                    if (shiftState == ShiftState.SHIFT && isLetter) {
                                        shiftState = ShiftState.OFF
                                    }
                                },
                                modifier = Modifier.testTag("key_$char").onGloballyPositioned { coordinates ->
                                    if (isLetter && !isNumberMode) {
                                        val bounds = coordinates.boundsInRoot()
                                        letterBounds[char[0]] = TouchBounds(bounds.left, bounds.top, bounds.width, bounds.height)
                                    }
                                }
                            )
                            Spacer(modifier = Modifier.width(metrics.keyGap))
                        }

                        // Bottom row Backspace Key (undo-aware, repeats on hold)
                        if (isBottomLetterRow) {
                            KeyButton(
                                text = "⌫",
                                onClick = {
                                    buzz(HapticFeedbackType.LongPress)
                                    handleBackspace()
                                },
                                isSpecial = true,
                                repeatOnHold = true,
                                modifier = Modifier
                                    .width(metrics.wideKeyWidth)
                                    .testTag("key_backspace")
                            )
                        }
                    }
                }
            }
            }

            // Visual trailing gesture path canvas overlay
            if (isSwipeToTypeEnabled && swipePathPoints.size > 1) {
                val rowCount = if (showNumberRow && !isNumberMode) 4f else 3f
                val yOffsetRows = rowCount - 3f
                Canvas(modifier = Modifier.matchParentSize()) {
                    val path = androidx.compose.ui.graphics.Path()
                    val firstPt = swipePathPoints.first()
                    val startX = (firstPt.x / 10f) * size.width
                    val startY = ((firstPt.y + yOffsetRows) / rowCount) * size.height
                    path.moveTo(startX, startY)

                    for (i in 1 until swipePathPoints.size) {
                        val pt = swipePathPoints[i]
                        val px = (pt.x / 10f) * size.width
                        val py = ((pt.y + yOffsetRows) / rowCount) * size.height
                        path.lineTo(px, py)
                    }

                    drawPath(
                        path = path,
                        color = keyboardColors.accent.copy(alpha = 0.5f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = 6.dp.toPx(),
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            join = androidx.compose.ui.graphics.StrokeJoin.Round
                        )
                    )
                }
            }
        }


        // Compact utility keys leave the remaining width to the spacebar.
        // Row 4: bottom command bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Mode key (ABC / 123)
            KeyButton(
                text = if (isNumberMode) "ABC" else "?123",
                onClick = {
                    buzz(HapticFeedbackType.TextHandleMove)
                    isNumberMode = !isNumberMode
                },
                isSpecial = true,
                modifier = Modifier
                    .width(metrics.mediumKeyWidth)
                    .testTag("key_mode")
            )

            Spacer(modifier = Modifier.width(metrics.keyGap))

            // Global/Local Privacy Mode Fast Switch
            KeyButton(
                text = if (isOfflineMode) "🔒" else "🚀",
                onClick = {
                    buzz(HapticFeedbackType.LongPress)
                    viewModel.toggleOfflineMode()
                    gestureAlert = if (isOfflineMode) "Cloud AI Mode Enabled" else "Local Privacy Mode Active"
                },
                isSpecial = true,
                modifier = Modifier
                    .width(metrics.smallKeyWidth)
                    .testTag("key_privacy_toggle")
            )

            Spacer(modifier = Modifier.width(metrics.keyGap))

            // Voice input handoff
            KeyButton(
                text = "🎤",
                onClick = {
                    buzz(HapticFeedbackType.LongPress)
                    if (capturingSecret) {
                        // Do not switch to a voice IME: that would capture audio
                        // and type into the host field, not the passphrase buffer.
                        gestureAlert = "Voice input is off while typing the passphrase"
                    } else if (inPlaygroundMode) {
                        gestureAlert = "Voice input works when used as your keyboard 🎤"
                    } else {
                        onMicPress()
                    }
                },
                isSpecial = true,
                modifier = Modifier
                    .width(metrics.smallKeyWidth)
                    .testTag("key_mic")
            )

            Spacer(modifier = Modifier.width(metrics.keyGap))

            KeyButton(
                text = ",",
                onClick = {
                    buzz(HapticFeedbackType.TextHandleMove)
                    dispatchKeyChar(",")
                },
                modifier = Modifier.width(metrics.smallKeyWidth).testTag("key_comma")
            )
            Spacer(modifier = Modifier.width(metrics.keyGap))

            // Space Key (smart: expands shortcuts, applies learned auto-corrections,
            // inserts a period on double-tap, and slides to move the cursor)
            KeyButton(
                text = "Space",
                onClick = {
                    buzz(HapticFeedbackType.TextHandleMove)
                    handleSpace()
                },
                onHorizontalDrag = if (inPlaygroundMode) null else onCursorMove,
                onSpaceHold = if (inPlaygroundMode) null else ({
                    SpaceHoldCallbacks(
                        onHold = {
                            val label = onSmartSelectStart()
                            if (label != null) {
                                buzz(HapticFeedbackType.LongPress)
                                gestureAlert = "Select: $label ⇆"
                            }
                            label != null
                        },
                        onRung = { delta ->
                            onSmartSelectRung(delta)?.let { label ->
                                buzz(HapticFeedbackType.TextHandleMove)
                                gestureAlert = "Select: $label"
                            }
                        },
                        onHoldEnd = { flickUp ->
                            val chips = onSmartSelectEnd(flickUp)
                            if (chips.isNotEmpty()) buzz(HapticFeedbackType.LongPress)
                            transformChips = chips
                        }
                    )
                }),
                modifier = Modifier
                    .weight(1f)
                    .testTag("key_space")
            )

            Spacer(modifier = Modifier.width(metrics.keyGap))

            // Period key with punctuation variants on long-press
            KeyButton(
                text = ".",
                onClick = {
                    buzz(HapticFeedbackType.TextHandleMove)
                    dispatchKeyChar(".")
                },
                longPressVariants = keyVariants["."].orEmpty(),
                onVariant = { variant ->
                    buzz(HapticFeedbackType.LongPress)
                    dispatchKeyChar(variant) // twin: single key (accent / punctuation variant)
                },
                modifier = Modifier
                    .width(metrics.smallKeyWidth)
                    .testTag("key_period")
            )

            Spacer(modifier = Modifier.width(metrics.keyGap))

            // Action/Enter Key
            KeyButton(
                text = "Enter",
                onClick = {
                    buzz(HapticFeedbackType.LongPress)
                    if (capturingSecret) {
                        stealthPassphraseFocused = false
                    } else {
                        onAction()
                    }
                },
                isSpecial = true,
                modifier = Modifier
                    .width(metrics.mediumKeyWidth)
                    .testTag("key_enter")
            )
        }
    }
    }
    }
}
