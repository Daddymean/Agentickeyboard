package io.github.daddymean.agentickeyboard.service

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.context.core.client.ContextClient
import io.github.daddymean.agentickeyboard.AgenticKeyboardApplication
import io.github.daddymean.agentickeyboard.ClipboardHistoryActivity
import io.github.daddymean.agentickeyboard.ConversationCaptureActivity
import io.github.daddymean.agentickeyboard.MainActivity
import io.github.daddymean.agentickeyboard.SnippetVaultActivity
import io.github.daddymean.agentickeyboard.db.ClipboardHistoryItem
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.provenance.KeystoreReceiptSigner
import io.github.daddymean.agentickeyboard.provenance.Origin
import io.github.daddymean.agentickeyboard.provenance.OriginLedger
import io.github.daddymean.agentickeyboard.provenance.ProvenanceInputConnection
import io.github.daddymean.agentickeyboard.provenance.ReceiptClip
import io.github.daddymean.agentickeyboard.provenance.ReceiptIssuer
import io.github.daddymean.agentickeyboard.provenance.withOrigin
import io.github.daddymean.agentickeyboard.ui.AgenticKeyboardLayout
import io.github.daddymean.agentickeyboard.ui.ConversationContextPreview
import io.github.daddymean.agentickeyboard.ui.ConversationContextResult
import io.github.daddymean.agentickeyboard.ui.AiPanelState
import io.github.daddymean.agentickeyboard.ui.ConversationContextBar
import io.github.daddymean.agentickeyboard.ui.ConversationContextUiState
import io.github.daddymean.agentickeyboard.ui.ConversationContextAction
import io.github.daddymean.agentickeyboard.ui.ClipboardHistoryBar
import io.github.daddymean.agentickeyboard.ui.KeyboardViewModel
import io.github.daddymean.agentickeyboard.ui.KeyboardViewModelFactory
import io.github.daddymean.agentickeyboard.ui.ProvideKeyboardMetrics
import io.github.daddymean.agentickeyboard.ui.ReplyCompletenessBar
import io.github.daddymean.agentickeyboard.ui.SnippetVaultBar
import io.github.daddymean.agentickeyboard.ui.TrustPrismBanner
import io.github.daddymean.agentickeyboard.util.AppLabelCache
import io.github.daddymean.agentickeyboard.util.EditorPrivacy
import io.github.daddymean.agentickeyboard.util.TerminalKey
import io.github.daddymean.agentickeyboard.util.TerminalKeyStroke
import io.github.daddymean.agentickeyboard.util.TerminalKeys
import io.github.daddymean.agentickeyboard.util.EditorSelectionProbe
import io.github.daddymean.agentickeyboard.util.EditorTextMirror
import io.github.daddymean.agentickeyboard.util.ClipboardCapture
import io.github.daddymean.agentickeyboard.util.ClipboardCaptureOutcome
import io.github.daddymean.agentickeyboard.util.ClipboardCutoff
import io.github.daddymean.agentickeyboard.util.SafeLog
import io.github.daddymean.agentickeyboard.util.LatencyMeter
import io.github.daddymean.agentickeyboard.util.commitTextWithCaret
import io.github.daddymean.agentickeyboard.util.commitInserted
import io.github.daddymean.agentickeyboard.util.commitTyped
import io.github.daddymean.agentickeyboard.twin.TwinCaptureSession
import io.github.daddymean.agentickeyboard.twin.TwinPrivacyFilter
import io.github.daddymean.agentickeyboard.twin.TwinBubblePolicy
import io.github.daddymean.agentickeyboard.twin.TwinLearning
import io.github.daddymean.agentickeyboard.twin.TwinPreferences
import io.github.daddymean.agentickeyboard.twin.TwinTextWindow
import io.github.daddymean.agentickeyboard.twin.TwinTrackingInputConnection
import io.github.daddymean.agentickeyboard.util.ClipboardSensitivity
import io.github.daddymean.agentickeyboard.util.KeyboardSettings
import io.github.daddymean.agentickeyboard.util.EditClipboardAction
import io.github.daddymean.agentickeyboard.util.ReplyCompletenessSession
import io.github.daddymean.agentickeyboard.util.ConversationCapturePreferences
import io.github.daddymean.agentickeyboard.util.IncomingMoodSession
import io.github.daddymean.agentickeyboard.util.IncomingSentiment
import io.github.daddymean.agentickeyboard.ui.IncomingMoodBadge
import io.github.daddymean.agentickeyboard.util.VisibleContextLease
import io.github.daddymean.agentickeyboard.util.VisibleContextPolicy
import io.github.daddymean.agentickeyboard.util.SelectionCommand
import io.github.daddymean.agentickeyboard.util.SelectionPlanner
import io.github.daddymean.agentickeyboard.util.SelectionRange
import io.github.daddymean.agentickeyboard.util.SmartSelectLadder
import io.github.daddymean.agentickeyboard.util.SmartSelectSession
import io.github.daddymean.agentickeyboard.util.EditTimeline
import io.github.daddymean.agentickeyboard.util.SelectionTransform
import io.github.daddymean.agentickeyboard.util.SelectionTransforms
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class AgenticKeyboardService : InputMethodService(), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private companion object {
        const val TAG = "AgenticKeyboardIME"
        const val CONTEXT_CHARS = 1000
        /** LAB-014: a full 1,000-char read may be truncated, so the timeline stops one short. */
        const val EDIT_TIMELINE_MAX_CHARS = CONTEXT_CHARS - 1
        const val MAX_CURSOR_STEPS = 20
        const val MOOD_SETTLE_MS = 300L
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)
    private val replyCompletenessSession = ReplyCompletenessSession()
    private val conversationContext = MutableStateFlow(ConversationContextUiState())
    private val contextLease = VisibleContextLease()
    private val contextToolActive = MutableStateFlow(false)
    private var contextExpiryJob: Job? = null
    // KEYBOARD-022: only the estimated mood and its deadline; never message text.
    private val incomingMood = IncomingMoodSession()
    private val moodBadge = MutableStateFlow<IncomingMoodSession.Badge?>(null)
    /** Tone mirror pressure flags for the same message (labels only, never the text). */
    private val pressureFlags = MutableStateFlow<List<io.github.daddymean.agentickeyboard.util.ToneMirror.Pressure>>(emptyList())
    private var moodJob: Job? = null
    private var inputViewShown = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // KEYBOARD-024: length bookkeeping only on the main thread; the store work is queued.
    private val twinSession = TwinCaptureSession()
    /** Proof of Thought slice 1: memory-only origin of each character; inactive unless enabled. */
    private val originLedger = OriginLedger()
    /** Proof of Thought slice 2: signs receipts with a per-app Keystore key (created on first use). */
    private val receiptIssuer by lazy { ReceiptIssuer(KeystoreReceiptSigner()) }
    private lateinit var twinPrefs: TwinPreferences
    private val clipboardHistoryEnabled = MutableStateFlow(false)
    private val clipboardHistoryPaused = MutableStateFlow(false)
    private val clipboardStatus = MutableStateFlow<String?>(null)

    /**
     * Content-free: only tells ClipboardCutoff the system clipboard changed, so a clip with no
     * copy time copied after a clear can be saved again. Reads nothing from the clip.
     */
    private val primaryClipChanged = ClipboardManager.OnPrimaryClipChangedListener {
        ClipboardCutoff.onPrimaryClipChanged(settings)
    }
    private val navigationBarInsetPx = MutableStateFlow(0)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private lateinit var viewModel: KeyboardViewModel
    private lateinit var repository: KeyboardRepository
    private lateinit var settings: KeyboardSettings

    // One client per IME process. Binding is lazy and drops when idle, and every
    // call degrades silently when the context service is not installed.
    private lateinit var contextClient: ContextClient

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        val app = application as AgenticKeyboardApplication
        repository = app.repository
        settings = app.settings
        contextClient = ContextClient(this)
        twinPrefs = TwinPreferences(this)
        refreshClipboardSettings()
        runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(primaryClipChanged) }
            .onFailure { SafeLog.w(TAG, "Clipboard change listener unavailable", it) }
        viewModel = ViewModelProvider(
            this,
            KeyboardViewModelFactory(repository, settings, contextClient)
        )[KeyboardViewModel::class.java]
        if (io.github.daddymean.agentickeyboard.BuildConfig.DEBUG) {
            serviceScope.launch {
                viewModel.learnedCorrections.first { list ->
                    list.any { it.typo == "teh" && it.correction == "the" }
                }
                runCatching {
                    java.io.File(filesDir, "qa-corrections-ready").writeText(android.os.Process.myPid().toString())
                }
            }
        }
        serviceScope.launch(Dispatchers.Main) {
            ConversationCaptureService.invalidations.collect {
                if (conversationContext.value.active || conversationContext.value.pending != null) {
                    clearConversationContext("Screen changed. Capture the conversation again.")
                }
                // The mood belongs to the screen it was read from: drop it, and
                // re-read once the screen settles if the keyboard is still up.
                clearIncomingMood()
                if (inputViewShown) scheduleIncomingMood()
            }
        }
        viewModel.setReplyContextValidator {
            conversationContext.value.active && validateConversationContext()
        }
        viewModel.onAiTextInserted = { twinSession.markInserted(System.currentTimeMillis()) }
    }

    override fun onCreateInputView(): View {
        // Compose builds its recomposer from the root of the window, not from the
        // ComposeView, so the owners must be on the IME window's decor view too —
        // otherwise the first time the keyboard is shown it throws
        // "ViewTreeLifecycleOwner not found" and the IME process dies.
        window?.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(this)
            decor.setViewTreeViewModelStoreOwner(this)
            decor.setViewTreeSavedStateRegistryOwner(this)
        }
        val composeView = ComposeView(this)
        composeView.setViewTreeLifecycleOwner(this)
        composeView.setViewTreeViewModelStoreOwner(this)
        composeView.setViewTreeSavedStateRegistryOwner(this)
        // With edge-to-edge (targetSdk 35+) the IME window is laid out behind the
        // navigation bar, so the bottom key row would sit under the system's
        // back/home/gesture area. Track the bar's height and lift the keys by it.
        ViewCompat.setOnApplyWindowInsetsListener(composeView) { _, insets ->
            navigationBarInsetPx.value =
                insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            insets
        }

        composeView.setContent {
            val historyEnabled by clipboardHistoryEnabled.collectAsState()
            val historyPaused by clipboardHistoryPaused.collectAsState()
            val historyStatus by clipboardStatus.collectAsState()
            val sensitiveField by viewModel.isSensitiveField.collectAsState()
            val aiToolsExpanded by viewModel.aiToolsExpanded.collectAsState()
            val keyHeightScale by viewModel.keyHeightScale.collectAsState()
            val navInsetPx by navigationBarInsetPx.collectAsState()
            val capturedContext by conversationContext.collectAsState()
            val themeOverride by viewModel.themeOverride.collectAsState()
            val offline by viewModel.isOfflineMode.collectAsState()
            val contextResultActive by contextToolActive.collectAsState()
            val contextPanel by viewModel.aiPanelState.collectAsState()
            val navigationBarInset = with(LocalDensity.current) { navInsetPx.toDp() }

            // Every surface below sizes itself from the window the IME was given,
            // so the keyboard still leaves room for the field in short windows.
            ProvideKeyboardMetrics(keyHeightScale) {
                Column {
                    TrustPrismBanner(viewModel)
                    // Isolated child composable so collecting viewModel.inputText does not
                    // recompose the root IME Column and AgenticKeyboardLayout on every keystroke.
                    DraftMoodAndHintStrip(
                        viewModel = viewModel,
                        moodBadgeFlow = moodBadge,
                        pressureFlagsFlow = pressureFlags,
                        sensitiveField = sensitiveField,
                        themeOverride = themeOverride,
                        onMatchTone = { matchToneForDraft() },
                        onDismissMood = { clearIncomingMood() }
                    )
                    if (aiToolsExpanded && !sensitiveField) {
                        ConversationContextBar(
                            state = capturedContext,
                            themeOverride = themeOverride,
                            offline = offline,
                            onCapture = { captureConversation() },
                            onSettings = { openConversationCaptureSettings() },
                            onClear = { clearConversationContext() },
                            onAction = { runConversationAction(it) }
                        )
                    }
                    ReplyCompletenessBar(
                        viewModel = viewModel,
                        session = replyCompletenessSession,
                        onSendAnyway = { performEnterAction() },
                        showIdle = aiToolsExpanded,
                        onClipboardContext = { clearConversationContext() },
                        onClearContext = { clearConversationContext() }
                    )
                    SnippetVaultBar(
                        viewModel = viewModel,
                        repository = repository,
                        onReplaceDraft = { text, caret -> replaceDraftBeforeCursor(text, caret) },
                        onOpenManager = { openSnippetVaultManager() }
                    )
                    ClipboardHistoryBar(
                        repository = repository,
                        enabled = historyEnabled,
                        paused = historyPaused,
                        sensitiveField = sensitiveField,
                        statusMessage = historyStatus,
                        onTogglePause = { toggleClipboardHistoryPause() },
                        onCaptureCurrent = { captureCurrentClipboard(silent = false) },
                        onInsert = { insertClipboardItem(it) },
                        onOpenManager = { openClipboardHistoryManager() }
                    )
                    Box {
                        Box(modifier = if (capturedContext.pending != null || contextResultActive) {
                            Modifier.clearAndSetSemantics { }
                        } else Modifier) {
                            AgenticKeyboardLayout(
                                viewModel = viewModel,
                                suppressAiPanels = contextResultActive,
                                onKeyPress = { text ->
                                    // Sticky Ctrl (terminal key row): the next key goes out as Ctrl+key.
                                    if (!sendCtrlChord(text)) {
                                        // twin: single key; a longer payload is treated as inserted by the connection
                                        LatencyMeter.time(LatencyMeter.Metric.KEY) {
                                            trackedInputConnection()?.commitText(text, 1)
                                        }
                                    }
                                },
                                onInsertText = { text ->
                                    viewModel.consumeTerminalCtrl()
                                    twinSession.markInserted(System.currentTimeMillis())
                                    trackedInputConnection()?.commitInserted(text, 1) // twin: inserted
                                },
                                onTypedWord = { word ->
                                    trackedInputConnection()?.let { ic ->
                                        ic.withOrigin(Origin.SWIPED) { ic.commitTyped(word, 1) } // twin: typed (swipe word)
                                    }
                                },
                                onDelete = {
                                    viewModel.consumeTerminalCtrl()
                                    trackedInputConnection()?.deleteSurroundingText(1, 0)
                                },
                                onAction = {
                                    viewModel.consumeTerminalCtrl()
                                    performEnterAction()
                                },
                                onTerminalKey = { key -> sendTerminalKey(key) },
                                onMicPress = { switchToVoiceInput() },
                                onCursorMove = { steps -> moveCursor(steps) },
                                onSmartSelectStart = { startSmartSelect() },
                                onSmartSelectRung = { delta -> moveSmartSelect(delta) },
                                onSmartSelectEnd = { flickUp -> endSmartSelect(flickUp) },
                                hasRewind = { editTimeline.size > 0 },
                                rewindVersions = { editTimeline.versions() },
                                onRewind = { text -> rewindTo(text) },
                                onSelectionCommand = { command -> applySelectionCommand(command) },
                                onClipboardAction = { action -> performClipboardAction(action) },
                                inputConnectionProvider = { trackedInputConnection(serveCachedReads = true) },
                                freshTextBeforeCursor = { n -> currentInputConnection?.getTextBeforeCursor(n, 0) },
                                navigationBarInset = navigationBarInset,
                                onOpenSettings = { openKeyboardSettings() },
                                onReceipt = { done -> issueReceipt(done) },
                                onKeyCard = { done -> copyKeyCard(done) }
                            )
                        }
                        capturedContext.pending?.takeIf { !sensitiveField }?.let { pending ->
                            Box(Modifier.matchParentSize()) {
                                ConversationContextPreview(
                                    pending = pending,
                                    themeOverride = themeOverride,
                                    onConfirm = { confirmConversationContext(it) },
                                    onClear = { clearConversationContext() }
                                )
                            }
                        }
                        if (contextResultActive && !sensitiveField) {
                            Box(Modifier.matchParentSize()) {
                                ConversationContextResult(
                                    panel = contextPanel,
                                    themeOverride = themeOverride,
                                    onIntent = { viewModel.chooseReplyIntent(it) },
                                    onInsert = { text ->
                                        if (validateConversationContext()) {
                                            twinSession.markInserted(System.currentTimeMillis())
                                            currentInputConnection?.let { ic ->
                                                ic.withOrigin(Origin.AI) { ic.commitText(text, 1) } // twin: inserted (context reply)
                                            }
                                            clearConversationContext()
                                            syncEditorText()
                                        }
                                    },
                                    onDismiss = {
                                        viewModel.dismissResults()
                                        contextToolActive.value = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
        return composeView
    }

    private fun replaceDraftBeforeCursor(text: String, cursorOffset: Int? = null) {
        val ic = currentInputConnection ?: return
        val existing = ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.length ?: 0
        twinSession.markInserted(System.currentTimeMillis())
        ic.beginBatchEdit()
        try {
            if (existing > 0) ic.deleteSurroundingText(existing, 0)
            ic.commitTextWithCaret(text, cursorOffset) // twin: inserted (snippet / draft replace)
        } finally {
            ic.endBatchEdit()
        }
        syncEditorText()
    }

    private fun insertClipboardItem(item: ClipboardHistoryItem) {
        if (viewModel.isSensitiveField.value) return
        twinSession.markInserted(System.currentTimeMillis())
        val ic = currentInputConnection ?: return
        ic.withOrigin(Origin.PASTED) { ic.commitText(item.content, 1) } // twin: inserted (clipboard history)
        clipboardStatus.value = "Inserted from local history."
        serviceScope.launch { repository.recordClipboardUse(item.id) }
    }

    private fun openKeyboardSettings() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_SETTINGS)
        requestHideSelf(0)
        runCatching { startActivity(intent) }
            .onFailure { SafeLog.w(TAG, "Unable to open keyboard settings", it) }
    }

    private fun openConversationCaptureSettings() {
        val target = currentInputEditorInfo?.packageName ?: return
        val intent = Intent(this, ConversationCaptureActivity::class.java)
            .putExtra(ConversationCaptureActivity.EXTRA_SOURCE_PACKAGE, target)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        clearConversationContext()
        requestHideSelf(0)
        runCatching { startActivity(intent) }
    }

    private fun clearConversationContext(status: String? = null) {
        // Clearing an attached conversation must cancel only an AI action that
        // actually uses that conversation. A regular grammar/rewrite/compose
        // result may coexist with an attached context and should survive expiry,
        // accessibility invalidation, or the user's Clear action.
        val hadContextTool = contextToolActive.value
        contextExpiryJob?.cancel()
        contextExpiryJob = null
        contextLease.clear()
        contextToolActive.value = false
        conversationContext.value = ConversationContextUiState(status = status)
        replyCompletenessSession.clear()
        if (hadContextTool) viewModel.dismissResults()
    }

    /**
     * KEYBOARD-022: when the keyboard opens in an app the user allowed, read the
     * latest incoming message once, keep only its estimated mood, and drop the text.
     * Runs on the phone only; nothing is sent, saved or logged.
     */
    private fun scheduleIncomingMood() {
        moodJob?.cancel()
        moodJob = serviceScope.launch(Dispatchers.Main) {
            // Let the host settle after the keyboard or a window change.
            delay(MOOD_SETTLE_MS)
            val target = currentInputEditorInfo?.packageName ?: return@launch
            val prefs = ConversationCapturePreferences(this@AgenticKeyboardService)
            if (!IncomingMoodSession.shouldRead(
                    autoMoodOn = prefs.isAutoMoodEnabled,
                    appAllowed = prefs.isAllowed(target),
                    serviceConnected = ConversationCaptureService.isConnected(),
                    sensitiveField = viewModel.isSensitiveField.value,
                    keyboardShown = inputViewShown
                )) return@launch
            // Read and score off the main thread so opening the keyboard never waits on it;
            // the text stays inside this block and only the mood comes back.
            val pressureOn = io.github.daddymean.agentickeyboard.util.ToneMirror.allowed(
                settings.isToneMirrorIncoming,
                currentInputEditorInfo?.inputType ?: 0,
                currentInputEditorInfo?.imeOptions ?: 0
            )
            val (mood, pressure) = withContext(Dispatchers.Default) {
                val text = ConversationCaptureService.latestIncoming(target)
                (text?.let { IncomingSentiment.score(it) }) to
                    (if (pressureOn && text != null) io.github.daddymean.agentickeyboard.util.ToneMirror.pressureFlags(text) else emptyList())
            }
            // The field or screen may have changed while reading: re-check before showing.
            if (!inputViewShown || viewModel.isSensitiveField.value ||
                currentInputEditorInfo?.packageName != target) return@launch
            val badge = incomingMood.set(mood, SystemClock.elapsedRealtime())
            pressureFlags.value = if (badge != null) pressure else emptyList()
            moodBadge.value = badge
            if (badge != null) {
                delay(VisibleContextPolicy.TTL_MS)
                incomingMood.clear()
                pressureFlags.value = emptyList()
                moodBadge.value = null
            }
        }
    }

    /** KEYBOARD-023: the same source text the AI panel's Apply guard checks against. */
    private fun matchToneForDraft() {
        val badge = moodBadge.value ?: return
        if (viewModel.isSensitiveField.value) return
        val ic = currentInputConnection ?: return
        val draft = ic.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
            ?: ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString().orEmpty()
        viewModel.matchTone(draft, badge)
    }

    private fun clearIncomingMood() {
        moodJob?.cancel()
        moodJob = null
        incomingMood.clear()
        moodBadge.value = null
    }

    private fun captureConversation() {
        clearConversationContext()
        if (viewModel.isSensitiveField.value) return
        if (viewModel.aiPanelState.value != AiPanelState.Idle) {
            conversationContext.value = ConversationContextUiState(
                status = "Dismiss the current AI panel before capturing.")
            return
        }
        val target = currentInputEditorInfo?.packageName ?: return
        if (!ConversationCapturePreferences(this).isAllowed(target) ||
            !ConversationCaptureService.isConnected()) {
            openConversationCaptureSettings()
            return
        }
        val snapshot = ConversationCaptureService.capture(target)
        if (snapshot == null) {
            conversationContext.value = ConversationContextUiState(
                status = "Visible text is unavailable. Use the clipboard fallback.")
            return
        }
        contextLease.capture(snapshot, SystemClock.elapsedRealtime())
        conversationContext.value = ConversationContextUiState(pending = snapshot)
        contextExpiryJob = serviceScope.launch(Dispatchers.Main) {
            delay(VisibleContextPolicy.TTL_MS)
            clearConversationContext("Context expired. Capture again to use it.")
        }
    }

    private fun validateConversationContext(): Boolean {
        val target = currentInputEditorInfo?.packageName
        val current = if (!viewModel.isSensitiveField.value && target != null) {
            ConversationCaptureService.capture(target)
        } else null
        if (!contextLease.matches(current, SystemClock.elapsedRealtime())) {
            clearConversationContext("Context changed or expired. Capture again.")
            return false
        }
        return true
    }

    private fun confirmConversationContext(indices: List<Int>) {
        val snapshot = conversationContext.value.pending ?: return
        if (!validateConversationContext()) return
        val text = indices.distinct().sorted().mapNotNull { snapshot.lines.getOrNull(it) }.joinToString("\n")
        if (!replyCompletenessSession.setIncomingContext(text)) return
        conversationContext.value = ConversationContextUiState(active = true)
    }

    private fun runConversationAction(action: ConversationContextAction) {
        if (!conversationContext.value.active || !validateConversationContext()) return
        val text = replyCompletenessSession.incomingContext() ?: return
        contextToolActive.value = true
        when (action) {
            ConversationContextAction.REPLY -> viewModel.requestReplyIdeas(text, ephemeralContext = true)
            ConversationContextAction.SUMMARY -> viewModel.summarizeMessage(text, ephemeralContext = true)
            ConversationContextAction.TRANSLATE -> viewModel.translateText(text, ephemeralContext = true)
            ConversationContextAction.EXPLAIN -> viewModel.explainText(text, ephemeralContext = true)
        }
    }

    private fun openSnippetVaultManager() {
        val intent = Intent(this, SnippetVaultActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
            .onFailure { SafeLog.w(TAG, "Unable to open Snippet Vault manager", it) }
    }

    private fun openClipboardHistoryManager() {
        val intent = Intent(this, ClipboardHistoryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
            .onFailure { SafeLog.w(TAG, "Unable to open clipboard manager", it) }
    }

    private fun toggleClipboardHistoryPause() {
        if (!settings.isClipboardHistoryEnabled) return
        settings.isClipboardHistoryPaused = !settings.isClipboardHistoryPaused
        refreshClipboardSettings()
        clipboardStatus.value = if (settings.isClipboardHistoryPaused) {
            "Paused. Existing clips remain available."
        } else {
            "Resumed. Foreground capture is active."
        }
        if (!settings.isClipboardHistoryPaused) captureCurrentClipboard(silent = true)
    }

    private fun refreshClipboardSettings() {
        clipboardHistoryEnabled.value = settings.isClipboardHistoryEnabled
        clipboardHistoryPaused.value = settings.isClipboardHistoryPaused
    }

    /**
     * Reads only the current primary text clip, only while the opted-in IME is in
     * the foreground. Android clipboard access can still be denied by an OEM,
     * device policy, or a lifecycle race; those failures must never terminate the
     * keyboard process.
     */
    private fun captureCurrentClipboard(silent: Boolean) {
        refreshClipboardSettings()
        if (!settings.isClipboardHistoryEnabled || settings.isClipboardHistoryPaused) return
        if (viewModel.isSensitiveField.value) return

        // One read: text and sensitivity flag come from the same ClipData.
        val snapshot = runCatching {
            val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            ClipboardSensitivity.readPrimaryClip(manager)
        }.onFailure {
            SafeLog.w(TAG, "Clipboard access unavailable; continuing without capture", it)
        }.getOrNull()
        val text = snapshot?.text
        val flaggedSensitive = snapshot?.flaggedSensitive ?: false
        viewModel.observeClipboard(text, flaggedSensitive)

        if (text == null) {
            if (!silent) clipboardStatus.value = ClipboardCapture.message(ClipboardCaptureOutcome.NoText)
            return
        }

        // One capture path (ClipboardCapture): skips clips copied at or before the last
        // clipboard-history delete/clear, so a deleted clip isn't saved again (#231 review).
        serviceScope.launch {
            runCatching { ClipboardCapture.capture(snapshot, settings, repository) }
                .onSuccess { if (!silent) clipboardStatus.value = ClipboardCapture.message(it) }
                .onFailure { SafeLog.e(TAG, "Clipboard history write failed", it) }
        }
    }

    private fun performEnterAction() {
        val ic = currentInputConnection ?: return
        val options = currentInputEditorInfo?.imeOptions ?: EditorInfo.IME_NULL
        val action = options and EditorInfo.IME_MASK_ACTION
        val hasAction = action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED &&
            (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
        if (hasAction && action == EditorInfo.IME_ACTION_SEND) {
            if (conversationContext.value.active) validateConversationContext()
            val draft = ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString() ?: ""
            if (replyCompletenessSession.interceptSend(draft, viewModel.isSensitiveField.value)) return
            if (viewModel.interceptSend(draft)) return
        }
        // KEYBOARD-024: the keyboard's Send or Go is the strong send signal.
        if (hasAction && (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_GO)) {
            captureTwinOnSend(ic)
        }
        if (hasAction) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    /**
     * Terminal key row: Esc, Tab and the arrows as real key events, wrapped in
     * Ctrl when the sticky Ctrl was armed. Sends no text, so nothing here is
     * ever seen by the learning or twin paths (terminal editors are blocked anyway).
     */
    private fun sendTerminalKey(key: TerminalKey) {
        sendKeyStroke(TerminalKeys.strokeFor(key, viewModel.consumeTerminalCtrl()))
    }

    /**
     * With sticky Ctrl armed, a typed character goes out as Ctrl+key (Ctrl+C, Ctrl+D...).
     * Returns true when it was sent that way. A character with no key code is typed
     * as text instead; the Ctrl is spent either way.
     */
    private fun sendCtrlChord(text: String): Boolean {
        if (text.length != 1 || !viewModel.consumeTerminalCtrl()) return false
        val stroke = TerminalKeys.strokeForChar(text[0], ctrl = true) ?: return false
        sendKeyStroke(stroke)
        return true
    }

    private fun sendKeyStroke(stroke: TerminalKeyStroke) {
        val ic = currentInputConnection ?: return
        val now = android.os.SystemClock.uptimeMillis()
        TerminalKeys.eventsFor(stroke).forEach { e ->
            ic.sendKeyEvent(KeyEvent(now, now, e.action, e.keyCode, 0, e.metaState))
        }
    }

    private fun moveCursor(steps: Int) {
        if (steps == 0) return
        val ic = currentInputConnection ?: return
        val keyCode = if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        repeat(minOf(kotlin.math.abs(steps), MAX_CURSOR_STEPS)) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    /** LAB-014: checkpoints of this field's draft, in memory only. */
    private val editTimeline = EditTimeline(maxChars = EDIT_TIMELINE_MAX_CHARS)

    /**
     * LAB-014: put the draft back to [target]. Only for a draft the keyboard
     * fully sees (cursor at the end, under the timeline's length cap), so the
     * replacement can never cut text it did not know about.
     */
    private fun rewindTo(target: String) {
        if (viewModel.isSensitiveField.value) return
        val ic = currentInputConnection ?: return
        if (!ic.getTextAfterCursor(1, 0).isNullOrEmpty()) return
        val before = ic.getTextBeforeCursor(EDIT_TIMELINE_MAX_CHARS + 1, 0)?.toString() ?: return
        if (before.length > EDIT_TIMELINE_MAX_CHARS) return
        editTimeline.checkpoint(before)
        val now = System.currentTimeMillis()
        twinSession.markOwnDelete(now)
        twinSession.markInserted(now)
        ic.beginBatchEdit()
        ic.deleteSurroundingText(before.length, 0)
        trackedInputConnection()?.commitInserted(target, 1) // twin: inserted
        ic.endBatchEdit()
    }

    /** LAB-011: the current space-bar hold, if any. Memory only, dropped on release. */
    private var smartSelect: SmartSelectSession? = null
    private var smartSelectText: String? = null
    private var smartSelectOffset: Int = 0

    /**
     * LAB-011: the space bar was held still. Builds the smart-select ladder from
     * the extracted text and selects the word under the caret. Off in sensitive
     * fields and in fields that will not extract their text; returns the rung
     * label, or null to let the press type a space as usual.
     */
    private fun startSmartSelect(): String? {
        smartSelect = null
        if (viewModel.isSensitiveField.value) return null
        val ic = currentInputConnection ?: return null
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val text = extracted.text?.toString() ?: return null
        val start = extracted.selectionStart
        val end = extracted.selectionEnd
        if (start < 0 || end < 0) return null
        val steps = SmartSelectLadder.ladder(text, minOf(start, end))
        if (steps.isEmpty()) return null
        val origin = SelectionPlanner.toDocumentRange(SelectionRange(start, end), extracted.startOffset)
        val session = SmartSelectSession(steps, extracted.startOffset.coerceAtLeast(0), origin)
        smartSelect = session
        smartSelectText = text
        smartSelectOffset = extracted.startOffset.coerceAtLeast(0)
        session.documentRange.let { ic.setSelection(it.start, it.end) }
        return session.label
    }

    /**
     * LAB-013: the hold ended. A flick up returns on-device transforms of the
     * selected text as chips; either way the hold's text copy is dropped here.
     */
    private fun endSmartSelect(flickUp: Boolean): List<SelectionTransform> {
        val session = smartSelect
        val text = smartSelectText
        smartSelect = null
        smartSelectText = null
        if (!flickUp || session == null || text == null || viewModel.isSensitiveField.value) return emptyList()
        val range = session.documentRange
        val start = (range.min - smartSelectOffset).coerceIn(0, text.length)
        val end = (range.max - smartSelectOffset).coerceIn(start, text.length)
        if (start == end) return emptyList()
        return SelectionTransforms.suggest(text.substring(start, end))
    }

    private fun moveSmartSelect(delta: Int): String? {
        val session = smartSelect ?: return null
        if (!session.move(delta)) return null
        val ic = currentInputConnection ?: return null
        session.documentRange.let { ic.setSelection(it.start, it.end) }
        return session.label
    }

    /**
     * Runs one edit-bar command against the focused field.
     *
     * Cursor movement via DPAD events (see [moveCursor]) cannot express a
     * selection, so the edit bar goes through the extracted text instead: it
     * reads the real offsets, asks [SelectionPlanner] where the selection
     * belongs, and sets it in one call. Fields that refuse to extract their
     * text — some password and WebView editors do — report no offsets, and the
     * command is dropped rather than guessed at.
     */
    private fun applySelectionCommand(command: SelectionCommand) {
        val ic = currentInputConnection ?: return

        // Select-all goes to the editor rather than the planner. An extracted
        // snapshot can cover only part of the document, so planning it here
        // would select the snapshot and quietly leave the rest unselected.
        if (command == SelectionCommand.SelectAll) {
            // Never select the whole field while an AI request runs: a result applied
            // over that selection would replace the whole field, not the text asked about.
            if (viewModel.isAiRunning) return
            twinSession.markOwnDelete(System.currentTimeMillis())
            ic.performContextMenuAction(android.R.id.selectAll)
            syncEditorText()
            return
        }

        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return
        val text = extracted.text?.toString() ?: return
        val start = extracted.selectionStart
        val end = extracted.selectionEnd
        if (start < 0 || end < 0) return

        val next = SelectionPlanner.plan(text, SelectionRange(start, end), command)

        // Snapshot-relative -> absolute, via the pure helper so the mapping is
        // covered by a test rather than only by this comment.
        val absolute = SelectionPlanner.toDocumentRange(next, extracted.startOffset)

        // No explicit state push here: setSelection makes the host call
        // onUpdateSelection, which runs syncEditorText and keeps one definition
        // of "has a selection" for the whole keyboard.
        ic.setSelection(absolute.start, absolute.end)
    }

    /**
     * Cut / copy / paste handed to the host editor, which owns the real
     * clipboard interaction and its own permission prompts.
     */
    private fun performClipboardAction(action: EditClipboardAction) {
        val ic = currentInputConnection ?: return
        val id = when (action) {
            EditClipboardAction.Cut -> android.R.id.cut
            EditClipboardAction.Copy -> android.R.id.copy
            EditClipboardAction.Paste -> android.R.id.paste
        }
        val now = System.currentTimeMillis()
        if (action == EditClipboardAction.Paste) twinSession.markInserted(now)
        if (action == EditClipboardAction.Cut) twinSession.markOwnDelete(now)
        ic.performContextMenuAction(id)
        syncEditorText()
    }

    private fun switchToVoiceInput() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val voiceIme = imm.enabledInputMethodList.firstOrNull { imi ->
            (0 until imi.subtypeCount).any { imi.getSubtypeAt(it).mode == "voice" }
        }
        try {
            if (voiceIme != null) {
                switchInputMethod(voiceIme.id)
            } else {
                imm.showInputMethodPicker()
            }
        } catch (e: Exception) {
            imm.showInputMethodPicker()
        }
    }

    /**
     * [selStart]/[selEnd] are the bounds onUpdateSelection reported, or -1 when
     * unknown. A known collapsed caret skips the getSelectedText round trip
     * (LAB-001, see EditorSelectionProbe) and lets the editor mirror trust the
     * read (LAB-009); anything else reads the editor as before.
     */
    private fun syncEditorText(selStart: Int = -1, selEnd: Int = -1) {
        val ic = rawInputConnection()
        val read = ic?.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString()
        val textBefore = read ?: ""
        // LAB-009: a real read for a known caret; the layout's next reads reuse it.
        if (read != null) editorMirror.record(read, selStart, selEnd, ic) else editorMirror.invalidate()
        // Proof of Thought: the read ends at the reported caret, so the ledger can check itself against it.
        if (read != null && selStart >= 0 && selStart == originLedger.selStart) originLedger.resyncBefore(read)
        viewModel.setInputText(textBefore)
        // LAB-014: memory-only draft timeline; never fed from sensitive fields.
        if (viewModel.isSensitiveField.value) editTimeline.clear() else editTimeline.observe(textBefore)
        val selected = EditorSelectionProbe.selectedText(selStart, selEnd) { ic?.getSelectedText(0) }
        observeTwinText(textBefore, selectionActive = !selected.isNullOrEmpty())
        // Two different questions: whether an AI action has a meaningful target
        // (non-blank), and whether the editor holds any selection at all, which
        // a run of spaces or newlines satisfies and the edit bar acts on.
        viewModel.setSelectionActive(!selected.isNullOrBlank())
        viewModel.setSelectionRangeActive(!selected.isNullOrEmpty())
    }

    // --- KEYBOARD-024: legacy twin learning hook -----------------------------------

    private fun twinGate() = TwinCaptureSession.Gate(
        twinEnabled = twinPrefs.isEnabled,
        twinPaused = twinPrefs.isPaused,
        learningPaused = settings.isLearningPaused,
        sensitiveField = viewModel.isSensitiveField.value || twinFieldBlocked
    )

    /** KEYBOARD-042: the current field fails the twin's stricter filter; true until a field is known. */
    private var twinFieldBlocked = true

    /**
     * Field metadata the privacy checks read: hint, label, field name, private IME options.
     * (EditorInfo exposes no autofill hints; apps' autofill hints live on the View only.)
     */
    private fun editorHints(info: EditorInfo?): List<String?> =
        if (info == null) emptyList()
        else listOf(
            EditorPrivacy.boundedMetadata(info.hintText),
            EditorPrivacy.boundedMetadata(info.label),
            EditorPrivacy.boundedMetadata(info.fieldName),
            EditorPrivacy.boundedMetadata(info.privateImeOptions)
        )

    private fun twinFieldBlocked(info: EditorInfo?): Boolean {
        if (info == null) return true
        // A terminal is shell input: the twin never captures it (also in sensitiveField).
        if (EditorPrivacy.isTerminalEditor(info.inputType, info.packageName)) return true
        val field = TwinPrivacyFilter.Field(
            inputType = info.inputType,
            imeOptions = info.imeOptions,
            hints = editorHints(info),
            packageName = info.packageName,
            privateImeOptions = EditorPrivacy.boundedMetadata(info.privateImeOptions)
        )
        return TwinPrivacyFilter.blocksCapture(field, twinPrefs.secureApps, ownPackage = packageName)
    }

    /**
     * The text the twin sees: the normal 1,000-character window, or up to
     * [TwinTextWindow.CHARS] when that window is full, so long messages are not cut.
     * The larger read happens only when the twin may learn here.
     */
    private fun twinText(window: String): String =
        if (!twinGate().allowsCapture) window
        else TwinTextWindow.expand(window, CONTEXT_CHARS) { currentInputConnection?.getTextBeforeCursor(it, 0) }

    /**
     * A new field: report both sides of the caret and the selection (KEYBOARD-024,
     * r4238828515). Reads are bounded; the text after the caret is only checked for
     * emptiness. In a field where the twin may not learn nothing more is read, and
     * the unknown state disables clear-as-send for the session.
     */
    private fun startTwinSession(info: EditorInfo?) {
        val ic = currentInputConnection
        val gate = twinGate()
        val before = ic?.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString()?.let(::twinText)
        val after = if (gate.allowsCapture) ic?.getTextAfterCursor(1, 0)?.toString() else null
        val selStart = info?.initialSelStart ?: -1
        val selEnd = info?.initialSelEnd ?: -1
        val hasSelection = if (selStart < 0 || selEnd < 0) null else selStart != selEnd
        twinSession.start(
            info?.packageName,
            before,
            gate,
            chatField = TwinCaptureSession.isChatField(info?.packageName, info?.inputType ?: 0, info?.imeOptions ?: 0),
            textAfter = after,
            hasSelection = hasSelection
        )
    }

    /** Main thread, every editor update: a few preference reads and a draft-sized comparison. */
    private fun observeTwinText(textBefore: String, selectionActive: Boolean) {
        twinSession.updateGate(twinGate())
        twinSession.onText(twinText(textBefore), System.currentTimeMillis(), selectionActive) {
            currentInputConnection?.getTextAfterCursor(1, 0)?.isEmpty() // null: the editor cannot say
        }?.let(::submitTwin)
    }

    /**
     * The connection the keyboard edits through, reporting each edit to the twin.
     * LAB-009: the mirror layer sits *inside* the twin wrapper, so the twin still sees
     * a TypingAwareConnection and classifies commits exactly as before; with
     * [serveCachedReads] (the layout's connection) getTextBeforeCursor is answered
     * from [editorMirror] while it is provably current.
     */
    private fun trackedInputConnection(serveCachedReads: Boolean = false): InputConnection? =
        rawInputConnection()?.let {
            withProvenance(TwinTrackingInputConnection(editorMirror.wrap(it, it, serveCachedReads), twinSession))
        }

    /**
     * Proof of Thought: while the ledger records, every connection handed out gets the
     * provenance wrapper as its outermost layer, so each edit is applied to the ledger
     * exactly once. Off (the default) or in a sensitive field, nothing is wrapped.
     */
    private fun withProvenance(ic: InputConnection): InputConnection =
        if (originLedger.active) ProvenanceInputConnection(ic, originLedger) else ic

    /**
     * Proof of Thought: reconcile the ledger with a fresh read of the whole field on the main
     * thread, sign off it (Keystore key generation can take a second), then copy the token.
     * Errors report the exception class only.
     */
    private fun issueReceipt(done: (String) -> Unit) {
        if (viewModel.isSensitiveField.value) return done("🔒 No receipts in secure fields.")
        if (!settings.isProofOfThoughtEnabled) return done("🧾 Turn on Proof of Thought in Settings first.")
        val app = currentInputEditorInfo?.packageName
        val prepared = receiptIssuer.prepare(originLedger, readWholeField(), app)
        serviceScope.launch(Dispatchers.Default) {
            val message = runCatching { receiptIssuer.sign(prepared) }.fold(
                onSuccess = { result ->
                    when (result) {
                        is ReceiptIssuer.Result.Refused -> "🧾 ${result.reason}"
                        is ReceiptIssuer.Result.Issued -> {
                            withContext(Dispatchers.Main) { copyClip(ReceiptClip.of(ReceiptClip.RECEIPT_LABEL, result.token)) }
                            "🧾 Receipt copied · ${ReceiptIssuer.summary(result.shares)}"
                        }
                    }
                },
                onFailure = { "🧾 Couldn't sign (${it.javaClass.simpleName})." }
            )
            withContext(Dispatchers.Main) { done(message) }
        }
    }

    /** Proof of Thought: the current app's key card (public key + attestation chain). */
    private fun copyKeyCard(done: (String) -> Unit) {
        if (viewModel.isSensitiveField.value) return done("🔒 No receipts in secure fields.")
        val app = currentInputEditorInfo?.packageName ?: return done("🧾 Unknown app; no key card.")
        serviceScope.launch(Dispatchers.Default) {
            val message = runCatching { receiptIssuer.keyCard(app) }.fold(
                onSuccess = { card ->
                    withContext(Dispatchers.Main) { copyClip(ReceiptClip.of(ReceiptClip.KEY_CARD_LABEL, card)) }
                    "🔑 Key card for this app copied. Share it once with whoever checks your receipts."
                },
                onFailure = { "🔑 Couldn't read the key (${it.javaClass.simpleName})." }
            )
            withContext(Dispatchers.Main) { done(message) }
        }
    }

    /**
     * The whole field, or null when the editor won't give all of it: a receipt never covers
     * text the keyboard couldn't read (spec §4.3).
     */
    private fun readWholeField(): String? {
        val ic = rawInputConnection() ?: return null
        val request = ExtractedTextRequest().apply { hintMaxChars = OriginLedger.MAX_CHARS + 1 }
        val extracted = ic.getExtractedText(request, 0) ?: return null
        val text = extracted.text?.toString() ?: return null
        if (extracted.startOffset != 0 || extracted.selectionEnd > text.length) return null
        return text
    }

    /** Receipts and key cards are copied flagged sensitive, so no clipboard history keeps them. */
    private fun copyClip(clip: android.content.ClipData) {
        runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip) }
    }

    /** A new field: record only when Proof of Thought is on and the field is not sensitive. */
    private fun startOriginLedger(info: EditorInfo?) {
        if (settings.isProofOfThoughtEnabled && !viewModel.isSensitiveField.value && info != null) {
            originLedger.begin(info.initialSelStart, info.initialSelEnd, System.currentTimeMillis())
        } else {
            originLedger.reset()
        }
    }

    // --- LAB-009: editor text mirror -------------------------------------------------
    private val editorMirror = EditorTextMirror(CONTEXT_CHARS)

    private fun rawInputConnection(): InputConnection? = super.getCurrentInputConnection()

    private var mirroredFor: InputConnection? = null
    private var mirroredConnection: InputConnection? = null

    /**
     * Every connection this service hands out (the framework's own helpers such as
     * sendDownUpKeyEvents included) invalidates the editor mirror on any edit. Reads
     * through it go to the editor as before; only the layout's connection is served.
     */
    override fun getCurrentInputConnection(): InputConnection? {
        val raw = rawInputConnection() ?: return null
        if (mirroredFor !== raw) {
            mirroredFor = raw
            mirroredConnection = editorMirror.wrap(raw, raw, serveReads = false)
        }
        return mirroredConnection?.let(::withProvenance)
    }

    /** Send/Go: the whole field must equal what was typed here (checked in the session). */
    private fun captureTwinOnSend(ic: InputConnection) {
        twinSession.updateGate(twinGate())
        if (!twinGate().allowsCapture) return
        val before = ic.getTextBeforeCursor(TwinTextWindow.CHARS, 0)?.toString() ?: return
        val after = ic.getTextAfterCursor(TwinTextWindow.CHARS, 0)?.toString() ?: return
        twinSession.onSend(before + after, System.currentTimeMillis())?.let(::submitTwin)
    }

    private fun submitTwin(candidate: TwinCaptureSession.Candidate) {
        TwinLearning.submit(this, candidate) { twinGate().copy(sensitiveField = false).allowsCapture }
    }

    // LAB-003: field focus no longer asks PackageManager for the same label each time.
    private val appLabels = AppLabelCache()

    @Suppress("DEPRECATION")
    private fun resolveAppLabel(packageName: String?): String = appLabels.get(packageName) { pkg ->
        runCatching {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        }.getOrDefault("")
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // A locale change can change app labels.
        appLabels.clear()
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        editorMirror.invalidate() // LAB-009: a new or restarted field
        super.onStartInput(info, restarting)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        clearConversationContext()
        clearIncomingMood()
        clipboardStatus.value = null

        viewModel.onEditorStarted(
            info?.packageName,
            resolveAppLabel(info?.packageName),
            info?.inputType ?: 0,
            info?.imeOptions ?: 0,
            editorHints(info),
            EditorPrivacy.boundedMetadata(info?.privateImeOptions)
        )
        refreshClipboardSettings()
        twinFieldBlocked = twinFieldBlocked(info)
        viewModel.applyTwinPrivacyBlock(twinFieldBlocked)
        applyImeWindowSecurity()
        if (!restarting) {
            // KEYBOARD-024: a new field. Whatever it already holds was not typed here.
            startTwinSession(info)
            startOriginLedger(info)
        } else if (viewModel.isSensitiveField.value) {
            originLedger.reset()
        }

        if (!restarting) {
            viewModel.dismissResults()
            viewModel.onNewInputSession()
            // The edit bar is opt-in per input session, so a genuinely new field
            // starts with it closed. This is the same boundary dismissResults
            // uses: a restart of the same editor (an input-view rebuild) keeps
            // the bar open, a different field does not inherit it.
            viewModel.setEditBarExpanded(false)
        }
        syncEditorText()
        // Do not read the clipboard here. On Android 13+ and some OEM builds,
        // onStartInput can run before the IME window is recognized as foreground.
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        originLedger.select(newSelStart, newSelEnd)
        syncEditorText(newSelStart, newSelEnd)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        refreshClipboardSettings()
        captureCurrentClipboard(silent = true)
        // Refresh the context chip off the keystroke path: returns the cache at
        // once and fetches in the background only when it is stale, so the
        // context service is not kept bound by every keyboard show.
        if (!viewModel.isSensitiveField.value) contextClient.cachedSnapshot()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        inputViewShown = true
        // Re-evaluate here: onStartInput can run before the IME window exists.
        applyImeWindowSecurity()
        scheduleIncomingMood()
        updateQuickAskBubble()
    }

    /**
     * Keep the IME window out of screenshots, recordings and Recents while
     * the focused editor is sensitive (password, OTP, incognito, and the
     * privateImeOptions noPersonalizedLearning token). Cleared again in a
     * non-sensitive editor. Always on; no setting weakens it.
     *
     * Adapted from wasi-master/wmkeyboard (MIT); see NOTICE.
     */
    private fun applyImeWindowSecurity() {
        val win = window?.window ?: return
        if (viewModel.isSensitiveField.value) {
            win.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            win.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    // --- KEYBOARD-044: optional quick-ask bubble -------------------------------------
    private val quickAskBubble by lazy { TwinQuickAskBubble(this) }

    private fun updateQuickAskBubble() {
        val enabled = twinPrefs.isBubbleEnabled
        if (!enabled) { quickAskBubble.hide(); return }
        quickAskBubble.setVisible(
            TwinBubblePolicy.visible(
                TwinBubblePolicy.State(
                    enabled = true,
                    overlayGranted = quickAskBubble.canDraw(),
                    keyboardShown = inputViewShown,
                    sensitiveField = viewModel.isSensitiveField.value,
                    twinFieldBlocked = twinFieldBlocked
                )
            )
        )
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        inputViewShown = false
        clearIncomingMood()
        quickAskBubble.hide()
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowHidden() {
        viewModel.flushLearningNow() // LAB-016
        inputViewShown = false
        clearIncomingMood()
        clearConversationContext()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        quickAskBubble.hide()
        super.onWindowHidden()
    }

    override fun onFinishInput() {
        viewModel.flushLearningNow() // LAB-016: write the queued word counts before the process can be reclaimed
        editorMirror.invalidate() // LAB-009
        mirroredFor = null // drop the finished field's connection
        mirroredConnection = null
        editTimeline.clear() // LAB-014: the draft history dies with the field
        originLedger.reset() // Proof of Thought: the origin record dies with the field too
        // The field is gone: cancel any in-flight AI action so its result cannot
        // appear later in a different editor.
        viewModel.dismissResults()
        clearConversationContext()
        clearIncomingMood()
        clipboardStatus.value = null
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        quickAskBubble.hide()
        super.onFinishInput()
    }

    override fun onDestroy() {
        runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(primaryClipChanged) }
        clearConversationContext()
        clearIncomingMood()
        viewModel.setReplyContextValidator(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        quickAskBubble.hide()
        serviceScope.cancel()
        store.clear()
        // Flushes queued notes (bounded) and unbinds in the background.
        if (::contextClient.isInitialized) contextClient.close()
        super.onDestroy()
    }
}

/**
 * Isolated draft-aware strip for incoming mood, haggle advice, and tone mirror hints.
 * Collecting [KeyboardViewModel.inputText] here keeps per-keystroke recompositions
 * out of [AgenticKeyboardService.onCreateInputView]'s root scope and [AgenticKeyboardLayout].
 */
@Composable
private fun DraftMoodAndHintStrip(
    viewModel: KeyboardViewModel,
    moodBadgeFlow: kotlinx.coroutines.flow.StateFlow<IncomingMoodSession.Badge?>,
    pressureFlagsFlow: kotlinx.coroutines.flow.StateFlow<List<io.github.daddymean.agentickeyboard.util.ToneMirror.Pressure>>,
    sensitiveField: Boolean,
    themeOverride: String,
    onMatchTone: () -> Unit,
    onDismissMood: () -> Unit
) {
    if (sensitiveField) return
    val mood by moodBadgeFlow.collectAsState()
    val pressure by pressureFlagsFlow.collectAsState()
    val draftText by viewModel.inputText.collectAsState()
    val hasDraft = draftText.isNotBlank()

    mood?.let { badge ->
        IncomingMoodBadge(
            badge = badge,
            pressure = pressure,
            themeOverride = themeOverride,
            hasDraft = hasDraft,
            onMatchTone = { _ -> onMatchTone() },
            onDismiss = onDismissMood
        )
    }
    // Haggle mode (opt-in): counter ideas from Flip medians. Shown only; never inserted or sent.
    if (hasDraft) {
        viewModel.haggleAdviceFor(draftText)?.let { advice ->
            androidx.compose.material3.Text(
                "💬 Counter ideas: " + advice.counters.joinToString(" / ") {
                    io.github.daddymean.agentickeyboard.util.HaggleAdvisor.money(it)
                } + " · " + advice.summary,
                fontSize = 11.sp,
                maxLines = 2,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp).testTag("haggle_hint")
            )
        }
        // Tone mirror (opt-in): how the draft will likely land. A hint only; nothing is changed or sent.
        viewModel.toneHintFor(draftText)
            ?.takeIf { it.tone != io.github.daddymean.agentickeyboard.util.ToneMirror.Tone.NEUTRAL }
            ?.let { hint ->
                androidx.compose.material3.Text(
                    "✍️ ${hint.tone.label}" + if (hint.reason.isNotEmpty()) " · ${hint.reason}" else "",
                    fontSize = 11.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp).testTag("tone_mirror_hint")
                )
            }
    }
}
