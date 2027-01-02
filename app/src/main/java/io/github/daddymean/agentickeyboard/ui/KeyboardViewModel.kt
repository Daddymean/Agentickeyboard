package io.github.daddymean.agentickeyboard.ui

import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.context.core.client.ContextClient
import dev.context.core.model.Snapshot
import io.github.daddymean.agentickeyboard.db.AppPersona
import io.github.daddymean.agentickeyboard.db.CustomCommand
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.WordLearningQueue
import io.github.daddymean.agentickeyboard.db.LearnedCorrection
import io.github.daddymean.agentickeyboard.db.ShortcutTemplate
import io.github.daddymean.agentickeyboard.db.UserVocabulary
import io.github.daddymean.agentickeyboard.db.WritingLog
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.network.GrammarCorrectionResponse
import io.github.daddymean.agentickeyboard.network.ToneAnalysisResponse
import io.github.daddymean.agentickeyboard.util.AiApplyGuard
import io.github.daddymean.agentickeyboard.util.AiResultGuard
import io.github.daddymean.agentickeyboard.util.ProofreadChunks
import io.github.daddymean.agentickeyboard.util.ProofreadPolicy
import io.github.daddymean.agentickeyboard.util.ProofreadWindow
import io.github.daddymean.agentickeyboard.util.QuickAnswers
import io.github.daddymean.agentickeyboard.util.CtrlLatch
import io.github.daddymean.agentickeyboard.util.EditorPrivacy
import io.github.daddymean.agentickeyboard.util.IncomingMoodSession
import io.github.daddymean.agentickeyboard.util.ToneMatch
import io.github.daddymean.agentickeyboard.util.CommandPalette
import io.github.daddymean.agentickeyboard.util.CommittedEditUndo
import io.github.daddymean.agentickeyboard.util.ContextNotes
import io.github.daddymean.agentickeyboard.util.KeyboardSettings
import io.github.daddymean.agentickeyboard.util.ProjectGlossary
import io.github.daddymean.agentickeyboard.util.mastery.KeyboardMastery
import io.github.daddymean.agentickeyboard.util.mastery.MasteryEvent
import io.github.daddymean.agentickeyboard.util.mastery.MasteryState
import io.github.daddymean.agentickeyboard.util.mastery.MasteryStateCodec
import io.github.daddymean.agentickeyboard.util.PersonalModelSerializer
import io.github.daddymean.agentickeyboard.util.ReplyIntents
import io.github.daddymean.agentickeyboard.util.SendGuard
import io.github.daddymean.agentickeyboard.util.TextExpansion
import io.github.daddymean.agentickeyboard.util.VoiceMatchScorer
import io.github.daddymean.agentickeyboard.util.VoiceSample
import io.github.daddymean.agentickeyboard.util.VoiceVocabulary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.daddymean.agentickeyboard.util.AutoFix
import io.github.daddymean.agentickeyboard.util.LatencyMeter
import io.github.daddymean.agentickeyboard.util.LearnedRuleCleanup
import io.github.daddymean.agentickeyboard.util.LearnedRuleFilter
import io.github.daddymean.agentickeyboard.util.LocalSpelling
import io.github.daddymean.agentickeyboard.util.TapTrail
import io.github.daddymean.agentickeyboard.util.KeystrokeTrail
import io.github.daddymean.agentickeyboard.util.ProsodyCommitSource
import io.github.daddymean.agentickeyboard.util.ProsodyExtractor
import io.github.daddymean.agentickeyboard.db.ProsodyProfile
import io.github.daddymean.agentickeyboard.util.TouchCalibration
import io.github.daddymean.agentickeyboard.util.lastWordOrNull
import io.github.daddymean.agentickeyboard.util.wordCount
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class KeyboardViewModel(
    private val repository: KeyboardRepository,
    private val settings: KeyboardSettings? = null,
    /** Personal context service client; null outside the IME (companion app, tests). */
    private val contextClient: ContextClient? = null
) : ViewModel() {

    companion object {
        /** Characters of an AI result shown in the where/what apply confirm. */
        const val AI_APPLY_PREVIEW_CHARS = 60

        /** Shown when a model result is empty or looks cut off (see AiResultGuard). */
        const val INCOMPLETE_RESULT_MESSAGE = "The result looked incomplete — try again"
        private const val PERSONAL_WORD_MIN_COUNT = 3
        /** LAB-016: how long learned-word counts wait in memory before one combined write. */
        internal const val LEARNING_FLUSH_DELAY_MS = 2_000L
        internal const val LEARNING_FLUSH_MAX_PENDING = 32
        private val NON_ALPHA_REGEX = "[^a-zA-Z]".toRegex()
        private val WHITESPACE_REGEX = "\\s+".toRegex()
        const val DEFAULT_PERSONA = "Match my history"
        /** One starter-rule seed at a time per process (IME + Style Hub starting together, #231 nit 2). */
        private val seedLock = Mutex()
        val PERSONAS = listOf("Match my history", "Professional", "Joyful", "Empathetic", "Casual")
        /** Keyboard palette override choices (see KeyboardSettings.themeOverride). */
        val THEME_MODES = listOf("System", "Light", "Dark")
        /** Iterate chips on AI result panels → rewrite instruction they apply. */
        val RESULT_REFINEMENTS = linkedMapOf(
            "Shorter" to "the same message, noticeably shorter and tighter",
            "Longer" to "the same message, expanded with a bit more detail",
            "Warmer" to "the same message with a warmer, friendlier feel",
            "Firmer" to "the same message with a firmer, more assertive edge",
            "More formal" to "the same message in a more formal register"
        )
        private val STOP_WORDS = setOf(
            "the", "and", "a", "of", "to", "in", "is", "that", "it", "for",
            "on", "with", "as", "at", "by", "an", "be", "this", "are", "from"
        )
        private const val DAY_MS = 86_400_000L
        /**
         * In-memory writing-log window for persona matching and VoiceMatch.
         * VoiceMatch reads 30 non-"Corrected" samples; 64 leaves headroom for
         * those rows without loading the full retention window at IME start.
         */
        const val RECENT_LOG_LIMIT = 64
    }

    // Shortcuts and logs from local Room DB.
    // NOTE: shortcuts, recentLogs, topVocabulary, and learnedCorrections are
    // read imperatively (.value) from event handlers (word commit, AI context,
    // persona-from-history). The keyboard UI never collects most of them, so
    // under WhileSubscribed their upstream never started and .value stayed an
    // empty list forever — shortcut expansion, learned-correction replacement,
    // and "Match my history" were silently dead in the IME process. They must
    // be shared Eagerly. The high-frequency UI projections are bounded; the
    // auto-fix guard intentionally keeps every qualifying personal word.
    val shortcuts: StateFlow<List<ShortcutTemplate>> = repository.allShortcuts
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // IME persona / VoiceMatch only need a recent window. Loading the full
    // writing_logs table Eagerly at process start held every retained row in
    // the IME heap (default 30-day retention, unbounded query).
    val recentLogs: StateFlow<List<WritingLog>> = repository.recentLogs(RECENT_LOG_LIMIT)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Full history is for the Style Hub / export UI, which collects it.
    val logs: StateFlow<List<WritingLog>> = repository.allLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // User-defined "/token" commands extending the built-in command palette;
    // collected by the UI, so subscription-scoped sharing is fine here.
    val customCommands: StateFlow<List<CustomCommand>> = repository.allCustomCommands
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // App→persona mappings, learned automatically as the user picks a persona in
    // each app and surfaced in the Style Hub for review/override. UI-collected only.
    val appPersonas: StateFlow<List<AppPersona>> = repository.allAppPersonas
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // On-device Personalization state flows
    val topVocabulary: StateFlow<List<UserVocabulary>> = repository.topVocabularyOnChange()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val personalAutoFixWords: StateFlow<Set<String>> = repository
        .vocabularyWordsWithMinimumCount(PERSONAL_WORD_MIN_COUNT)
        .map { words -> words.mapTo(mutableSetOf()) { it.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val learnedCorrections: StateFlow<List<LearnedCorrection>> = repository.allCorrections
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Selected style persona preference (Match history, Professional, Joyful, Empathetic, Casual)
    private val _userPersonaPreference = MutableStateFlow(settings?.persona ?: DEFAULT_PERSONA)
    val userPersonaPreference = _userPersonaPreference.asStateFlow()

    // Real-time predictive autocomplete completions
    // KEYBOARD-024 (Codex review on 2cfae3f, r4239826918): each chip carries the word its
    // list was generated for, in one immutable value, so a chip that is still rendered
    // from an older list can never borrow a newer list's source.
    private val _predictiveSuggestions = MutableStateFlow<List<PredictionChip>>(emptyList())
    val predictiveSuggestions = _predictiveSuggestions.asStateFlow()


    // Active input text state
    private val _inputText = MutableStateFlow("")
    val inputText = _inputText.asStateFlow()

    // True while the editor has a non-blank selection; mirrored by the IME
    // service from onUpdateSelection so the AI action row can show that
    // actions will operate on the selection instead of the whole draft.
    private val _hasSelection = MutableStateFlow(false)
    val hasSelection = _hasSelection.asStateFlow()

    fun setSelectionActive(active: Boolean) {
        _hasSelection.value = active
    }

    // True whenever the editor's selection covers any text at all, including a
    // run of only spaces or newlines. The edit bar needs this rather than
    // [hasSelection]: selecting whitespace is a real selection that can be cut
    // or copied, but it is not something an AI action should be aimed at, so
    // the two questions stay separate instead of one being widened.
    private val _hasSelectionRange = MutableStateFlow(false)
    val hasSelectionRange = _hasSelectionRange.asStateFlow()

    fun setSelectionRangeActive(active: Boolean) {
        _hasSelectionRange.value = active
    }

    // Exactly one AI panel can be active at a time; the controller owns
    // foreground request lifecycle and the backing result state.
    private val aiSession = AiSessionController(viewModelScope)
    private val _aiPanelState = aiSession.mutablePanelState
    val aiPanelState = aiSession.panelState

    private val _voiceMatch = MutableStateFlow<VoiceMatchState?>(null)
    val voiceMatch = _voiceMatch.asStateFlow()
    private var pendingVoiceBaseline: Int? = null

    // Debounced background grammar check result (opt-in; see isProofreadEnabled)
    private val _proofreadHint = MutableStateFlow<GrammarCorrectionResponse?>(null)
    val proofreadHint = _proofreadHint.asStateFlow()

    // Settings-backed state (persisted when a KeyboardSettings store is provided)
    private val _isOfflineMode = MutableStateFlow(settings?.isOfflineMode ?: false)
    val isOfflineMode = _isOfflineMode.asStateFlow()

    // Whether the AI tools panel (action chips, reply coach) is open above the keys.
    // Collapsed by default so the keyboard opens as a single slim toolbar.
    private val _aiToolsExpanded = MutableStateFlow(false)
    val aiToolsExpanded = _aiToolsExpanded.asStateFlow()

    // Whether the edit bar is open. This lives here rather than in a Compose
    // remember{} because the IME rebuilds its input view on configuration and
    // theme changes, which would silently close the bar mid-edit; the view model
    // is owned by the service and outlives onCreateInputView. The AI toolbar
    // above already moved here for the same reason.
    private val _editBarExpanded = MutableStateFlow(false)
    val editBarExpanded = _editBarExpanded.asStateFlow()

    fun setEditBarExpanded(expanded: Boolean) {
        _editBarExpanded.value = expanded
    }

    // KEYBOARD-002: learned typo->fix replacements paused for the current input
    // session only. In memory, never persisted, and independent of "pause learning"
    // (which stops new rules being learned). Lives here, not in a Compose remember{},
    // so it survives input-view rebuilds; the service clears it on a genuinely new
    // editor session via [onNewInputSession], not on every onStartInput restart.
    private val _correctionsPaused = MutableStateFlow(false)
    val correctionsPaused = _correctionsPaused.asStateFlow()

    fun setCorrectionsPaused(paused: Boolean) {
        _correctionsPaused.value = paused
    }

    /** A different editor or app took focus (onStartInput with restarting == false). */
    fun onNewInputSession() {
        _correctionsPaused.value = false
        autoFixKeptThisSession.clear()
        // LAB-015: a reused input view must not splice one field's timing onto the next.
        clearProsodyTrail()
    }

    fun setAiToolsExpanded(expanded: Boolean) {
        _aiToolsExpanded.value = expanded
    }

    private val _isSwipeEnabled = MutableStateFlow(settings?.isSwipeEnabled ?: true)
    val isSwipeEnabled = _isSwipeEnabled.asStateFlow()

    private val _isAutoCapitalizeEnabled = MutableStateFlow(settings?.isAutoCapitalizeEnabled ?: true)
    val isAutoCapitalizeEnabled = _isAutoCapitalizeEnabled.asStateFlow()

    // KEYBOARD-011: auto-fix on space is on by default (Keith, 2026-10-08 21:24 PT).
    private val _isAutoFixEnabled = MutableStateFlow(settings?.isAutoFixOnSpace ?: true)
    val isAutoFixEnabled = _isAutoFixEnabled.asStateFlow()

    /** Words whose auto-fix the user undid in this text field; cleared by onNewInputSession. */
    private val autoFixKeptThisSession = mutableSetOf<String>()

    /**
     * Words whose auto-fix was undone at least once since the keyboard started. In memory only:
     * after a word is deleted from "Words auto-fix leaves alone", one more undo of it in the
     * same keyboard session (not two) puts it back. That takes a new undo by the user, so it is
     * accepted rather than cleared on delete (#231 review 2, note 1).
     */
    private val autoFixUndoneBefore = mutableSetOf<String>()

    /** Words the user undid twice: never auto-fixed again (kept in settings). */
    private val autoFixNeverWords = MutableStateFlow(settings?.autoFixNeverWords ?: emptySet())

    /** Curated project nouns, never auto-fixed (glossary from a user-edited list only). */
    private val glossaryGuardWords = MutableStateFlow(
        ProjectGlossary.autoFixGuard(ProjectGlossary.parse(settings?.projectGlossary.orEmpty()))
    )

    private val _isNumberRowEnabled = MutableStateFlow(settings?.isNumberRowEnabled ?: false)
    val isNumberRowEnabled = _isNumberRowEnabled.asStateFlow()

    private val _keyHeightScale = MutableStateFlow(
        settings?.keyHeightScale ?: KeyboardSettings.DEFAULT_KEY_HEIGHT_SCALE
    )
    val keyHeightScale = _keyHeightScale.asStateFlow()

    private val _isProofreadEnabled = MutableStateFlow(settings?.isProofreadEnabled ?: false)
    val isProofreadEnabled = _isProofreadEnabled.asStateFlow()

    private val _isLearningPaused = MutableStateFlow(settings?.isLearningPaused ?: false)
    val isLearningPaused = _isLearningPaused.asStateFlow()

    // Wave 4B: enabled by default when backed by real KeyboardSettings; off in settings-less
    // equivalence tests (Lab023PersonalWordsEquivalenceTest) so historical strip assertions hold.
    private val _isOfflineBigramPredictEnabled = MutableStateFlow(settings?.isOfflineBigramPredictEnabled ?: false)
    val isOfflineBigramPredictEnabled = _isOfflineBigramPredictEnabled.asStateFlow()

    private val _isOfflineDictationEnabled = MutableStateFlow(settings?.isOfflineDictationEnabled ?: false)
    val isOfflineDictationEnabled = _isOfflineDictationEnabled.asStateFlow()

    // LAB-015: opt-in typing-rhythm capture (default off).
    private val _isProsodyCaptureEnabled = MutableStateFlow(settings?.isProsodyCaptureEnabled ?: false)
    val isProsodyCaptureEnabled = _isProsodyCaptureEnabled.asStateFlow()

    private val _isHapticsEnabled = MutableStateFlow(settings?.isHapticsEnabled ?: true)
    val isHapticsEnabled = _isHapticsEnabled.asStateFlow()

    private val _isVoiceLockEnabled = MutableStateFlow(settings?.isVoiceLockEnabled ?: false)
    val isVoiceLockEnabled = _isVoiceLockEnabled.asStateFlow()

    private val _isSendGuardEnabled = MutableStateFlow(settings?.isSendGuardEnabled ?: false)
    val isSendGuardEnabled = _isSendGuardEnabled.asStateFlow()

    private val _isAiApplyConfirmEnabled = MutableStateFlow(settings?.isAiApplyConfirmEnabled ?: false)
    val isAiApplyConfirmEnabled = _isAiApplyConfirmEnabled.asStateFlow()

    private val _pendingAiApply = MutableStateFlow<PendingAiApply?>(null)
    val pendingAiApply = _pendingAiApply.asStateFlow()

    private val _isSyncNotesToCloud = MutableStateFlow(settings?.isSyncNotesToCloud ?: false)
    val isSyncNotesToCloud = _isSyncNotesToCloud.asStateFlow()

    /**
     * Latest context snapshot (in-memory; never a binder call). Display-only:
     * its contents must never be sent to Gemini or any other cloud service.
     */
    val contextSnapshot: StateFlow<Snapshot?> = contextClient?.snapshot ?: MutableStateFlow(null)

    /** Whether "Save note" can do anything here (only inside the IME). */
    val canSaveNotes: Boolean get() = contextClient != null

    private val _themeOverride = MutableStateFlow(settings?.themeOverride ?: "System")
    val themeOverride = _themeOverride.asStateFlow()

    // Draft that armed the send-guard; non-null while "Send anyway?" is shown.
    private val _sendGuardWarning = MutableStateFlow<String?>(null)
    val sendGuardWarning = _sendGuardWarning.asStateFlow()

    private val _sourceLanguage = MutableStateFlow(settings?.sourceLanguage ?: "English")
    val sourceLanguage = _sourceLanguage.asStateFlow()

    private val _targetLanguage = MutableStateFlow(settings?.targetLanguage ?: "Spanish")
    val targetLanguage = _targetLanguage.asStateFlow()

    // Secure/password fields: AI features and learning are suppressed entirely
    private val _isSensitiveField = MutableStateFlow(false)
    val isSensitiveField = _isSensitiveField.asStateFlow()

    // Terminal editors (TYPE_NULL, Termux and similar) are also sensitive: see
    // EditorPrivacy.isTerminalEditor. This flag only drives the terminal key row.
    private val _isTerminalField = MutableStateFlow(false)
    val isTerminalField = _isTerminalField.asStateFlow()

    private val _isTerminalRowEnabled = MutableStateFlow(settings?.isTerminalRowEnabled ?: false)
    val isTerminalRowEnabled = _isTerminalRowEnabled.asStateFlow()

    /** The terminal key row shows in a terminal editor, or anywhere when the setting is on. */
    private val _terminalRowVisible = MutableStateFlow(_isTerminalRowEnabled.value)
    val terminalRowVisible = _terminalRowVisible.asStateFlow()

    private val ctrlLatch = CtrlLatch()
    private val _terminalCtrlArmed = MutableStateFlow(false)
    val terminalCtrlArmed = _terminalCtrlArmed.asStateFlow()

    private fun refreshTerminalRow() {
        _terminalRowVisible.value = _isTerminalField.value || _isTerminalRowEnabled.value
        if (!_terminalRowVisible.value) clearTerminalCtrl()
    }

    fun toggleTerminalCtrl() {
        ctrlLatch.toggle()
        _terminalCtrlArmed.value = ctrlLatch.armed
    }

    /** True when Ctrl was armed; it is disarmed either way (one-shot). */
    fun consumeTerminalCtrl(): Boolean {
        val was = ctrlLatch.consume()
        _terminalCtrlArmed.value = false
        return was
    }

    private fun clearTerminalCtrl() {
        ctrlLatch.clear()
        _terminalCtrlArmed.value = false
    }

    private val _usageStats = MutableStateFlow(
        UsageStats(
            autoCorrections = settings?.statAutoCorrections ?: 0,
            swipeWords = settings?.statSwipeWords ?: 0,
            aiApplies = settings?.statAiApplies ?: 0,
            shortcutExpansions = settings?.statShortcutExpansions ?: 0
        )
    )
    val usageStats = _usageStats.asStateFlow()

    private val _isMasteryEnabled = MutableStateFlow(settings?.isMasteryEnabled ?: true)
    val isMasteryEnabled = _isMasteryEnabled.asStateFlow()

    private val initialMasteryState = MasteryStateCodec.decode(
        settings?.masteryState,
        enabledFallback = _isMasteryEnabled.value
    ).copy(enabled = _isMasteryEnabled.value)
    private val _masteryState = MutableStateFlow(initialMasteryState)
    val masteryState = _masteryState.asStateFlow()

    private var activeAppPackage: String? = null
    private var activeAppLabel: String = ""
    private var previousCommittedWord: String? = null
    private var previousOfflineLearnableWord: String? = null
    private var pendingUndo: AutoCorrectionUndo? = null
    private var pendingAiUndo: AiApplyUndo? = null
    private val correctionReverts = mutableMapOf<String, Int>()
    private var proofreadJob: Job? = null

    // The last draft the as-you-type proofread found nothing to fix in. In memory
    // only, like the draft itself; dropped when any proofread gate closes or the
    // editor changes. Later checks send the model only what changed since (LAT-001).
    private var proofreadCleanText: String? = null

    // What the last shown proofread hint would turn the draft into. A draft that
    // becomes exactly that (the writer took the correction) is clean without asking again.
    private var proofreadOfferedText: String? = null
    // LAB-021: one long-lived worker computes predictions instead of a new coroutine per
    // keystroke. Requests are conflated, and [predictionGeneration] moves on whenever a
    // newer request, a pause or an editor change makes the running computation stale, so a
    // slow lookup for old text never lands after (or instead of) a newer result.
    private val predictionRequests = Channel<PredictionRequest>(Channel.CONFLATED)
    private val predictionGeneration = java.util.concurrent.atomic.AtomicInteger()
    private var predictionWorker: Job? = null

    // [submittedAtNs] is taken when the text change submits the request, so the SUGGESTIONS
    // latency includes any time the request waits in the channel behind an older computation.
    private class PredictionRequest(val text: String, val generation: Int, val submittedAtNs: Long)

    // Last text pushed through setInputText; null until the first sync so the
    // initial (possibly empty) editor state still seeds predictions.
    private var lastSyncedText: String? = null

    // StealthInk passphrase capture: no predictive chips computed or shown, so a
    // tap cannot insert into the host field or call onWordCommitted.
    private var predictiveSuggestionsPaused = false

    // Keeps this ViewModel in sync when the other component (companion app vs IME
    // service) changes a shared setting — they hold separate ViewModel instances.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        val s = settings ?: return@OnSharedPreferenceChangeListener
        when (key) {
            KeyboardSettings.KEY_OFFLINE_MODE -> {
                _isOfflineMode.value = s.isOfflineMode
                // Turned on from the companion app: drop any proofread still queued.
                if (s.isOfflineMode) proofreadJob?.cancel()
            }
            KeyboardSettings.KEY_SWIPE_ENABLED -> _isSwipeEnabled.value = s.isSwipeEnabled
            KeyboardSettings.KEY_AUTO_CAPITALIZE -> _isAutoCapitalizeEnabled.value = s.isAutoCapitalizeEnabled
            KeyboardSettings.KEY_AUTO_FIX -> _isAutoFixEnabled.value = s.isAutoFixOnSpace
            KeyboardSettings.KEY_AUTO_FIX_NEVER -> autoFixNeverWords.value = s.autoFixNeverWords
            KeyboardSettings.KEY_PROJECT_GLOSSARY ->
                glossaryGuardWords.value = ProjectGlossary.autoFixGuard(ProjectGlossary.parse(s.projectGlossary))
            KeyboardSettings.KEY_NUMBER_ROW -> _isNumberRowEnabled.value = s.isNumberRowEnabled
            KeyboardSettings.KEY_TERMINAL_ROW -> {
                _isTerminalRowEnabled.value = s.isTerminalRowEnabled
                refreshTerminalRow()
            }
            KeyboardSettings.KEY_KEY_HEIGHT_SCALE -> _keyHeightScale.value = s.keyHeightScale
            KeyboardSettings.KEY_PROOFREAD -> _isProofreadEnabled.value = s.isProofreadEnabled
            KeyboardSettings.KEY_LEARNING_PAUSED -> {
                _isLearningPaused.value = s.isLearningPaused
                if (s.isLearningPaused) {
                    io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.shared.clearLearnedBigrams()
                }
            }
            KeyboardSettings.KEY_OFFLINE_BIGRAM_PREDICT_ENABLED -> {
                _isOfflineBigramPredictEnabled.value = s.isOfflineBigramPredictEnabled
                if (!s.isOfflineBigramPredictEnabled) {
                    io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.shared.clearLearnedBigrams()
                }
            }
            KeyboardSettings.KEY_OFFLINE_DICTATION_ENABLED ->
                _isOfflineDictationEnabled.value = s.isOfflineDictationEnabled
            KeyboardSettings.KEY_PROSODY_CAPTURE -> {
                _isProsodyCaptureEnabled.value = s.isProsodyCaptureEnabled
                if (!s.isProsodyCaptureEnabled) {
                    clearProsodyTrail()
                    // Companion may have already wiped; bump this process's generation
                    // so an in-flight IME write cannot restore rows.
                    viewModelScope.launch { repository.clearProsody() }
                }
            }
            KeyboardSettings.KEY_HAPTICS -> _isHapticsEnabled.value = s.isHapticsEnabled
            KeyboardSettings.KEY_VOICE_LOCK -> _isVoiceLockEnabled.value = s.isVoiceLockEnabled
            KeyboardSettings.KEY_SEND_GUARD -> _isSendGuardEnabled.value = s.isSendGuardEnabled
            KeyboardSettings.KEY_AI_APPLY_CONFIRM -> {
                _isAiApplyConfirmEnabled.value = s.isAiApplyConfirmEnabled
                if (!s.isAiApplyConfirmEnabled) _pendingAiApply.value = null
            }
            KeyboardSettings.KEY_SYNC_NOTES_TO_CLOUD -> _isSyncNotesToCloud.value = s.isSyncNotesToCloud
            KeyboardSettings.KEY_THEME_OVERRIDE -> _themeOverride.value = s.themeOverride
            KeyboardSettings.KEY_PERSONA -> _userPersonaPreference.value = s.persona
            KeyboardSettings.KEY_SOURCE_LANG -> _sourceLanguage.value = s.sourceLanguage
            KeyboardSettings.KEY_TARGET_LANG -> _targetLanguage.value = s.targetLanguage
            KeyboardSettings.KEY_MASTERY_ENABLED -> {
                _isMasteryEnabled.value = s.isMasteryEnabled
                _masteryState.value = _masteryState.value.copy(enabled = s.isMasteryEnabled)
            }
            // KEYBOARD-047: a calibration cleared on the learned-data screen must not be
            // written back from this process's in-memory copy.
            KeyboardSettings.KEY_TOUCH_CALIBRATION -> touchCalibration.restore(s.touchCalibration)
            KeyboardSettings.KEY_MASTERY_STATE -> {
                _masteryState.value = MasteryStateCodec.decode(
                    s.masteryState, enabledFallback = s.isMasteryEnabled
                ).copy(enabled = s.isMasteryEnabled)
            }
        }
    }

    init {
        settings?.registerListener(prefsListener)

        // Seed defaults exactly once when the database is empty. Using first()
        // instead of collect{} means the "Clear" actions in the Style Hub are not
        // immediately undone by a re-seeding collector.
        viewModelScope.launch {
            // Runs before the shortcut seed so "shortcuts exist" still means "not first run".
            seedCorrectionsOnce()
            if (repository.allShortcuts.first().isEmpty()) {
                repository.insertShortcut(ShortcutTemplate(shortcut = "omw", template = "On my way! Running late."))
                repository.insertShortcut(ShortcutTemplate(shortcut = "gr", template = "Great! Talk to you soon."))
                repository.insertShortcut(ShortcutTemplate(shortcut = "ty", template = "Thank you so much! Really appreciate it."))
                repository.insertShortcut(ShortcutTemplate(shortcut = "brb", template = "Be right back! Just in a quick meeting."))
            }
        }

        // KEYBOARD-047 (#231 review): a per-app style deleted on the learned-data screen
        // (or in the Style Hub) stops applying to the current editor right away.
        viewModelScope.launch {
            repository.allAppPersonas.collect { rows -> dropDeletedActivePersona(rows) }
        }

        // Data retention: expire old writing logs. Typing rhythm is kept as
        // long as the learned word exists (Keith, 29 Nov 2026) and is not
        // pruned on this timer.
        viewModelScope.launch { pruneExpiredPersonalData() }
    }

    /**
     * KEYBOARD-047 (#231 review blocker 1): the three starter auto-correct rules are seeded
     * once per install, behind a persisted flag, so clearing them on the learned-data screen
     * (or the Style Hub) is permanent. Installs from before the flag count as seeded when
     * they already have rules, shortcuts (seeded on the same first run) or learned words, or
     * when the app was updated rather than freshly installed (#231 nit 3: an upgraded install
     * whose user had emptied everything isn't handed the starter rules). The check and the
     * seed run under [seedLock], so two ViewModels starting together seed once (#231 nit 2).
     * Without settings (unit tests) the old empty-table seed is kept.
     */
    private suspend fun seedCorrectionsOnce() = seedLock.withLock {
        val s = settings
        if (s != null && s.isCorrectionsSeeded) return@withLock
        val hasRules = repository.allCorrections.first().isNotEmpty()
        val seed = if (s == null) {
            !hasRules
        } else {
            val existingInstall = hasRules || repository.allShortcuts.first().isNotEmpty() ||
                repository.topVocabulary.first().isNotEmpty() || s.isUpgradedInstall
            !existingInstall
        }
        if (seed) {
            repository.insertCorrections(
                listOf(
                    LearnedCorrection(typo = "teh", correction = "the", count = 15),
                    LearnedCorrection(typo = "tomorow", correction = "tomorrow", count = 8),
                    LearnedCorrection(typo = "definately", correction = "definitely", count = 5),
                )
            )
        }
        s?.isCorrectionsSeeded = true
    }

    /** Apps that had a stored style at the last `app_personas` emission; null before the first. */
    private var lastStyledApps: Set<String>? = null

    /**
     * The active app's stored style row was just deleted: fall back to the global persona.
     * Only a row that existed and is now gone counts (#231 nit 1), so editing another app's
     * style, or an app that never had a row, never resets the open editor.
     */
    private fun dropDeletedActivePersona(rows: List<AppPersona>) {
        val now = rows.mapTo(HashSet()) { it.packageName }
        val before = lastStyledApps
        lastStyledApps = now
        val pkg = activeAppPackage ?: return
        if (before == null || pkg !in before || pkg in now) return
        val global = settings?.persona ?: DEFAULT_PERSONA
        if (_userPersonaPreference.value != global) _userPersonaPreference.value = global
    }

    override fun onCleared() {
        // LAB-016: the queue outlives this ViewModel; write what is waiting on a detached scope.
        if (WordLearningQueue.pendingCount > 0) {
            val repo = repository
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { repo.flushWordLearning() } }
        }
        aiSession.cancel()
        settings?.unregisterListener(prefsListener)
        super.onCleared()
    }

    // Re-runs the most recent AI action with the response cache bypassed, so the
    // ↻ button on a result panel always produces a fresh variant.
    fun regenerate() {
        aiSession.regenerate()
    }

    /**
     * Iterate on the currently shown text result (Shorter/Longer/Warmer/...):
     * clears the panels and rewrites the result text with the chip's instruction.
     */
    fun refineResult(adjustment: String) {
        val current = aiSession.currentState.refinableText ?: return
        // The refined text still lands on the draft the first result was for.
        val draftSource = aiSession.resultSource ?: current
        val instruction = RESULT_REFINEMENTS[adjustment] ?: adjustment
        val baseline = _voiceMatch.value?.percent
        recordMastery(MasteryEvent.REFINEMENT)
        dismissResults()
        pendingVoiceBaseline = baseline
        rewriteWithStyle(current, instruction, bypassCache = true, source = draftSource)
    }

    /**
     * Starts a foreground AI action. [source] is the editor text the result will
     * be applied over; Apply refuses once the draft no longer matches it.
     */
    private fun launchAi(
        source: String? = null,
        draftBound: Boolean = false,
        block: suspend () -> Unit
    ) {
        _voiceMatch.value = null
        // One generation at a time: the background proofread yields to this action.
        proofreadJob?.cancel()
        // Grammar and rewrite results describe the draft as it was when asked.
        draftBoundRequest = if (draftBound) _inputText.value else null
        aiSession.launch(source) { block() }
    }

    /** Draft text a running grammar or rewrite request was made for; null when none is bound. */
    private var draftBoundRequest: String? = null

    /** True when the draft changed (beyond trailing space) since the running request began. */
    private fun draftChangedSinceRequest(): Boolean =
        draftBoundRequest?.let { AiApplyGuard.isStale(it, _inputText.value) } == true

    /** True while a foreground AI request is in flight. The IME refuses select-all meanwhile. */
    val isAiRunning: Boolean
        get() = aiSession.currentState == AiPanelState.Loading

    /** Editor text the shown result was generated from (see AiApplyGuard). */
    val aiResultSource: String?
        get() = aiSession.resultSource

    /** Clears the active AI panel and any armed send warning. */
    fun dismissResults() {
        aiSession.clear()
        _pendingAiApply.value = null
        _voiceMatch.value = null
        pendingVoiceBaseline = null
        _sendGuardWarning.value = null
    }

    private fun publishAiPanel(state: AiPanelState) {
        _aiPanelState.value = state
        val candidate = when (state) {
            is AiPanelState.Grammar -> state.result.corrected
            is AiPanelState.Rewrite -> state.text
            is AiPanelState.Compose -> state.text
            is AiPanelState.Continuation -> state.text
            else -> null
        }?.takeUnless { it.startsWith("[Offline:", ignoreCase = true) }

        val score = candidate
            ?.takeIf { !_isSensitiveField.value }
            ?.let { text ->
                VoiceMatchScorer.score(
                    candidate = text,
                    vocabulary = topVocabulary.value.take(100).map {
                        VoiceVocabulary(word = it.word, count = it.count)
                    },
                    samples = recentLogs.value.asSequence()
                        .filter { it.sentiment != "Corrected" }
                        .take(30)
                        .map { VoiceSample(text = it.originalText, wordCount = it.wordCount) }
                        .toList()
                )
            }

        _voiceMatch.value = score?.let {
            VoiceMatchState(
                percent = it.percent,
                confidence = it.confidence,
                label = it.label,
                signals = it.signals,
                delta = pendingVoiceBaseline?.let { baseline -> it.percent - baseline }
            )
        }
        pendingVoiceBaseline = null
    }

    fun setInputText(text: String) {
        // onUpdateSelection also fires for pure cursor moves; predictions and
        // the proofread debounce only depend on the text, so skip the downstream
        // work (and its coroutine churn) when nothing changed.
        if (text == lastSyncedText) return
        lastSyncedText = text
        _inputText.value = text
        // New input makes a running grammar/rewrite result stale: cancel it. (A
        // native Gemma call cannot be aborted; its late result is discarded.)
        if (draftBoundRequest != null && aiSession.currentState == AiPanelState.Loading && draftChangedSinceRequest()) {
            aiSession.cancel()
        }
        updatePredictiveSuggestions(text)
        scheduleProofread(text)
    }

    /**
     * Called by the IME service whenever a new editor gains focus: detects
     * password/secure fields and incognito editors (IME_FLAG_NO_PERSONALIZED_LEARNING)
     * and restores the persona last used in this app.
     */
    private var haggleEditorSensitive = false
    private var haggleComps: List<io.github.daddymean.agentickeyboard.util.HaggleAdvisor.Comp>? = null

    fun isHaggleModeEnabled(): Boolean = settings?.isHaggleModeEnabled ?: false
    fun setHaggleModeEnabled(on: Boolean) { settings?.isHaggleModeEnabled = on }

    /** Proof of Thought: origin ledger + signed receipts (off by default; never in sensitive fields). */
    fun isProofOfThoughtEnabled(): Boolean = settings?.isProofOfThoughtEnabled ?: false
    fun setProofOfThoughtEnabled(on: Boolean) { settings?.isProofOfThoughtEnabled = on }

    /** Imports a Flip median cache; returns how many items were accepted. */
    fun importHaggleCache(json: String): Int {
        val comps = io.github.daddymean.agentickeyboard.util.HaggleAdvisor.parseCache(json)
        if (comps.isNotEmpty() || json.isBlank()) settings?.hagglePriceCache = json
        haggleComps = comps
        return comps.size
    }

    /**
     * Counter-offer suggestions for Keith's own draft. Null unless haggle mode is on and the
     * editor is not sensitive. Suggestions only: nothing is inserted or sent.
     */
    fun haggleAdviceFor(draft: String): io.github.daddymean.agentickeyboard.util.HaggleAdvisor.Advice? {
        if (!isHaggleModeEnabled() || haggleEditorSensitive || _isSensitiveField.value) return null
        val comps = haggleComps ?: io.github.daddymean.agentickeyboard.util.HaggleAdvisor
            .parseCache(settings?.hagglePriceCache.orEmpty()).also { haggleComps = it }
        return io.github.daddymean.agentickeyboard.util.HaggleAdvisor.advise(draft, comps)
    }

    fun isToneMirrorOutgoing(): Boolean = settings?.isToneMirrorOutgoing ?: false
    fun isToneMirrorIncoming(): Boolean = settings?.isToneMirrorIncoming ?: false
    fun setToneMirrorOutgoing(on: Boolean) { settings?.isToneMirrorOutgoing = on }
    fun setToneMirrorIncoming(on: Boolean) { settings?.isToneMirrorIncoming = on }

    private var editorInputType = 0
    private var editorImeOptions = 0
    private var editorHints: List<String?> = emptyList()
    private var editorPrivateImeOptions: String? = null
    private var twinPrivacyBlocked = false

    /**
     * Snapshot of the current editor for [OfflineNextWordPredictor]'s own privacy re-check.
     * Before any editor has started, inputType is 0 (TYPE_NULL), which is treated as a
     * terminal and therefore denied. The twin privacy block is carried separately because
     * it is not part of the editor metadata.
     */
    fun currentEditorGate(): io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.EditorGate =
        io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.EditorGate(
            inputType = editorInputType,
            imeOptions = editorImeOptions,
            hints = editorHints,
            privateImeOptions = editorPrivateImeOptions,
            packageName = activeAppPackage,
            learningPaused = _isLearningPaused.value,
            privacyBlocked = twinPrivacyBlocked || _isSensitiveField.value
        )

    /**
     * Tone mirror hint for Keith's own draft: null unless the opt-in toggle is on and the
     * editor is not sensitive. Rule-based on the phone; the draft is not stored.
     */
    fun toneHintFor(draft: String): io.github.daddymean.agentickeyboard.util.ToneMirror.Hint? {
        val on = settings?.isToneMirrorOutgoing ?: false
        if (!io.github.daddymean.agentickeyboard.util.ToneMirror.allowed(on, editorInputType, editorImeOptions)) return null
        return io.github.daddymean.agentickeyboard.util.ToneMirror.outgoingHint(draft)
    }

    /** In-memory clipboard provenance for the IME paste path (no clip text kept). */
    private val clipProvenance = io.github.daddymean.agentickeyboard.util.ClipboardProvenance()

    /** Called with clips the keyboard already reads in the foreground; skipped in sensitive fields. */
    fun observeClipboard(text: String?, flaggedSensitive: Boolean) {
        clipProvenance.observe(text, activeAppPackage, System.currentTimeMillis(), flaggedSensitive || _isSensitiveField.value)
    }

    /** A warning to show before pasting [text] through the keyboard, or null. */
    fun clipboardPasteWarning(text: String?): String? =
        (clipProvenance.checkPaste(text, System.currentTimeMillis()) as? io.github.daddymean.agentickeyboard.util.ClipboardProvenance.Verdict.Changed)?.message

    /**
     * [hints]: autofill hints, hint text, label, field name and private IME options.
     * Card, PIN and one-time-code hints make the field sensitive just like a
     * password field (shared word list with the twin's filter).
     */
    fun onEditorStarted(
        packageName: String?,
        appLabel: String = "",
        inputType: Int,
        imeOptions: Int = 0,
        hints: List<String?> = emptyList(),
        privateImeOptions: String? = null
    ) {
        // A terminal (TYPE_NULL, Termux...) is sensitive: shell input is never learned.
        _isSensitiveField.value = EditorPrivacy.isSensitiveEditor(inputType, imeOptions, hints, privateImeOptions, packageName)
        _isTerminalField.value = EditorPrivacy.isTerminalEditor(inputType, packageName)
        clearTerminalCtrl() // Ctrl never carries over to another editor
        refreshTerminalRow()
        GeminiManager.privacyBlocked = _isSensitiveField.value
        _pendingAiApply.value = null
        haggleEditorSensitive = _isSensitiveField.value
        editorInputType = inputType
        editorImeOptions = imeOptions
        editorHints = hints
        editorPrivateImeOptions = privateImeOptions
        twinPrivacyBlocked = false
        activeAppPackage = packageName
        activeAppLabel = appLabel
        previousCommittedWord = null
        previousOfflineLearnableWord = null
        pendingUndo = null
        // The proofread's clean-text memory never carries over to another editor.
        proofreadCleanText = null
        proofreadOfferedText = null
        // KEYBOARD-019: tap positions never carry over to another editor.
        TapTrail.clear()
        // LAB-015: neither does key timing.
        clearProsodyTrail()
        maybePruneExpiredPersonalData()
        proofreadJob?.cancel()
        predictionGeneration.incrementAndGet()
        _predictiveSuggestions.value = emptyList()
        lastSyncedText = null
        // A backspace in the next app must never splice in text from this one.
        pendingAiUndo = null
        _proofreadHint.value = null
        if (packageName != null && !_isSensitiveField.value) {
            viewModelScope.launch {
                repository.getAppPersona(packageName)?.let { stored ->
                    _userPersonaPreference.value = stored
                }
            }
        }
    }

    /**
     * The IME applies the twin privacy filter here so this class does not
     * import twin code. Banking / secure-app fields are treated as sensitive
     * for AI as well as for twin capture.
     */
    fun applyTwinPrivacyBlock(blocked: Boolean) {
        twinPrivacyBlocked = blocked
        if (blocked) _isSensitiveField.value = true
        GeminiManager.privacyBlocked = _isSensitiveField.value
        haggleEditorSensitive = _isSensitiveField.value
    }

    // --- Settings setters (persisted when a settings store is attached) ---

    fun setLanguages(source: String, target: String) {
        _sourceLanguage.value = source
        _targetLanguage.value = target
        settings?.sourceLanguage = source
        settings?.targetLanguage = target
    }

    fun toggleOfflineMode() {
        val newValue = !_isOfflineMode.value
        _isOfflineMode.value = newValue
        settings?.isOfflineMode = newValue
        if (newValue) proofreadJob?.cancel()
    }

    fun setSwipeEnabled(enabled: Boolean) {
        _isSwipeEnabled.value = enabled
        settings?.isSwipeEnabled = enabled
    }

    fun setAutoCapitalizeEnabled(enabled: Boolean) {
        _isAutoCapitalizeEnabled.value = enabled
        settings?.isAutoCapitalizeEnabled = enabled
    }

    private val _projectGlossaryText = MutableStateFlow(settings?.projectGlossary.orEmpty())
    val projectGlossaryText = _projectGlossaryText.asStateFlow()

    /** Saves the curated glossary text; its terms join the auto-fix guard immediately. */
    fun setProjectGlossary(text: String) {
        _projectGlossaryText.value = text
        glossaryGuardWords.value = ProjectGlossary.autoFixGuard(ProjectGlossary.parse(text))
        settings?.projectGlossary = text
    }

    fun setAutoFixEnabled(enabled: Boolean) {
        _isAutoFixEnabled.value = enabled
        settings?.isAutoFixOnSpace = enabled
    }

    fun setKeyHeightScale(scale: Float) {
        _keyHeightScale.value = scale
        settings?.keyHeightScale = scale
    }

    fun setNumberRowEnabled(enabled: Boolean) {
        _isNumberRowEnabled.value = enabled
        settings?.isNumberRowEnabled = enabled
    }

    fun setTerminalRowEnabled(enabled: Boolean) {
        _isTerminalRowEnabled.value = enabled
        settings?.isTerminalRowEnabled = enabled
        refreshTerminalRow()
    }

    fun setProofreadEnabled(enabled: Boolean) {
        _isProofreadEnabled.value = enabled
        settings?.isProofreadEnabled = enabled
        if (!enabled) {
            proofreadJob?.cancel()
            _proofreadHint.value = null
        }
    }

    fun setLearningPaused(paused: Boolean) {
        _isLearningPaused.value = paused
        settings?.isLearningPaused = paused
        if (paused) {
            clearProsodyTrail()
            WordLearningQueue.discard() // LAB-016: pausing also drops counts not yet written
            io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.shared.clearLearnedBigrams()
        }
    }

    fun setOfflineBigramPredictEnabled(enabled: Boolean) {
        _isOfflineBigramPredictEnabled.value = enabled
        settings?.isOfflineBigramPredictEnabled = enabled
        if (!enabled) {
            io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.shared.clearLearnedBigrams()
        }
    }

    fun setOfflineDictationEnabled(enabled: Boolean) {
        _isOfflineDictationEnabled.value = enabled
        settings?.isOfflineDictationEnabled = enabled
    }

    /** LAB-015: "Learn typing rhythm". Turning it off erases stored rhythm and the in-memory trail. */
    fun setProsodyCaptureEnabled(enabled: Boolean) {
        _isProsodyCaptureEnabled.value = enabled
        settings?.isProsodyCaptureEnabled = enabled
        if (!enabled) {
            clearProsodyTrail()
            viewModelScope.launch { repository.clearProsody() }
        }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        _isHapticsEnabled.value = enabled
        settings?.isHapticsEnabled = enabled
    }

    fun setVoiceLockEnabled(enabled: Boolean) {
        _isVoiceLockEnabled.value = enabled
        settings?.isVoiceLockEnabled = enabled
    }

    fun setThemeOverride(mode: String) {
        _themeOverride.value = mode
        settings?.themeOverride = mode
    }

    fun setSyncNotesToCloud(enabled: Boolean) {
        _isSyncNotesToCloud.value = enabled
        settings?.isSyncNotesToCloud = enabled
    }

    /**
     * Queues [text] as a `kb.note` with the context service. Returns false (and
     * does nothing) for blank text, sensitive fields, or when there is no
     * context client. Never blocks: the client batches and spools in the
     * background, and keeps notes on disk if the service is not installed.
     */
    fun saveNote(text: String): Boolean {
        val client = contextClient ?: return false
        if (_isSensitiveField.value) return false
        val note = ContextNotes.noteTextOrNull(text) ?: return false
        return runCatching {
            client.logNote(note, ContextNotes.noteSensitivity(_isSyncNotesToCloud.value))
        }.isSuccess
    }

    fun setSendGuardEnabled(enabled: Boolean) {
        _isSendGuardEnabled.value = enabled
        settings?.isSendGuardEnabled = enabled
        if (!enabled) _sendGuardWarning.value = null
    }

    /**
     * Called by the IME right before a Send editor action fires. Returns true
     * when the action should be held back: the first Enter on a hostile-reading
     * draft arms an inline "Send anyway?" warning; the next Enter (or the
     * shelf's Send button, which re-triggers the action) goes through.
     */
    fun interceptSend(draft: String): Boolean {
        if (_sendGuardWarning.value != null) {
            // Second Enter while the warning is showing: let the send happen.
            _sendGuardWarning.value = null
            return false
        }
        if (!_isSendGuardEnabled.value || _isSensitiveField.value || draft.isBlank()) return false
        if (!SendGuard.shouldWarn(draft)) return false
        _sendGuardWarning.value = draft
        return true
    }

    fun dismissSendGuardWarning() {
        _sendGuardWarning.value = null
    }

    fun setAiApplyConfirmEnabled(enabled: Boolean) {
        _isAiApplyConfirmEnabled.value = enabled
        settings?.isAiApplyConfirmEnabled = enabled
        if (!enabled) _pendingAiApply.value = null
    }

    /**
     * Called before an AI result is written into the field. Returns true when the
     * opt-in confirm is on and has been armed (the caller waits for [confirmAiApply]);
     * false when the result may be applied right away.
     */
    fun requestAiApply(text: String): Boolean {
        if (!_isAiApplyConfirmEnabled.value || _isSensitiveField.value) return false
        val where = activeAppLabel.ifBlank { "this app" }
        val flat = text.replace(WHITESPACE_REGEX, " ").trim()
        val preview = if (flat.length > AI_APPLY_PREVIEW_CHARS) flat.take(AI_APPLY_PREVIEW_CHARS).trimEnd() + "…" else flat
        _pendingAiApply.value = PendingAiApply(where, preview)
        return true
    }

    /** Clears the armed confirm; true if one was pending (the caller then applies). */
    fun confirmAiApply(): Boolean {
        val had = _pendingAiApply.value != null
        _pendingAiApply.value = null
        return had
    }

    fun cancelAiApply() {
        _pendingAiApply.value = null
    }

    fun setLogRetentionDays(days: Int) {
        settings?.logRetentionDays = days
        viewModelScope.launch { pruneExpiredPersonalData() }
    }

    fun getLogRetentionDays(): Int = settings?.logRetentionDays ?: 30

    /**
     * Drops writing logs older than [getLogRetentionDays]. No-op when days is 0
     * (keep forever). Also called on startup and, at most once an hour, when a
     * new editor is started. Does not touch typing rhythm.
     */
    private var lastLogPruneElapsedMs = 0L
    private suspend fun pruneExpiredPersonalData() {
        val days = settings?.logRetentionDays ?: 30
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days * DAY_MS
        repository.deleteLogsOlderThan(cutoff)
        lastLogPruneElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    private fun maybePruneExpiredPersonalData() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastLogPruneElapsedMs < 3_600_000L) return
        viewModelScope.launch { pruneExpiredPersonalData() }
    }

    fun setMasteryEnabled(enabled: Boolean) {
        _isMasteryEnabled.value = enabled
        settings?.isMasteryEnabled = enabled
        val updated = _masteryState.value.copy(enabled = enabled)
        _masteryState.value = updated
        settings?.masteryState = MasteryStateCodec.encode(updated)
    }

    fun resetMasteryProgress() {
        val reset = MasteryState.fresh(enabled = _isMasteryEnabled.value)
        _masteryState.value = reset
        settings?.masteryState = MasteryStateCodec.encode(reset)
    }

    fun setUserPersonaPreference(persona: String) {
        _userPersonaPreference.value = persona
        settings?.persona = persona
        activeAppPackage?.let { pkg ->
            viewModelScope.launch { repository.setAppPersona(pkg, persona, activeAppLabel) }
        }
    }

    /** Style Hub: change the stored persona for an app that isn't the active one. */
    fun setAppPersonaOverride(packageName: String, appLabel: String, persona: String) {
        viewModelScope.launch { repository.setAppPersona(packageName, persona, appLabel) }
        if (packageName == activeAppPackage) _userPersonaPreference.value = persona
    }

    /** Style Hub: forget the per-app persona mapping for [packageName]. */
    fun removeAppPersona(packageName: String) {
        viewModelScope.launch { repository.deleteAppPersona(packageName) }
    }

    /** Advances to the next persona (used by long-pressing Rewrite on the keyboard). */
    fun cyclePersona(): String {
        val current = _userPersonaPreference.value
        val index = PERSONAS.indexOf(current)
        val next = PERSONAS[(index + 1).mod(PERSONAS.size)]
        setUserPersonaPreference(next)
        return next
    }

    /**
     * The persona the AI should write as: the explicit user choice, or the dominant
     * tone observed in the writing history when set to "Match my history".
     */
    fun effectivePersona(): String {
        val personaPref = _userPersonaPreference.value
        if (personaPref != "Match my history") return personaPref
        return recentLogs.value
            .filter { it.sentiment != "Corrected" && it.sentiment.isNotEmpty() }
            .groupBy { it.sentiment }
            .maxByOrNull { it.value.size }?.key ?: "Casual"
    }

    /**
     * Compute dynamic personalization context to inject into AI requests
     */
    fun getPersonalizationContext(): String {
        val vocabularyList = topVocabulary.value.take(5).joinToString(", ") { it.word }
        val selectedPersona = effectivePersona()

        return buildString {
            append("User selected style persona: $selectedPersona. ")
            if (vocabularyList.isNotEmpty()) {
                append("User frequently uses these personalized keywords: [$vocabularyList]. ")
            }
            append("Make recommendations and response suggestions match this vocabulary and tone.")
        }
    }

    private fun isLearningAllowed(): Boolean =
        !_isLearningPaused.value && !_isSensitiveField.value

    /**
     * Grammar fix and tone check write a writing-log row only when learning is
     * allowed: not paused, and not in a password, incognito, sensitive or
     * never-learn (twin privacy-blocked) field. User-initiated imports are
     * not routed through this helper.
     */
    private suspend fun maybeSaveWritingLog(
        originalText: String,
        sentiment: String,
        toneScore: Float
    ) {
        if (!isLearningAllowed()) return
        repository.insertLog(
            WritingLog(
                originalText = originalText,
                sentiment = sentiment,
                toneScore = toneScore,
                wordCount = originalText.wordCount()
            )
        )
    }

    /**
     * Parse word usage and count them on-device
     */
    fun recordWordUsage(text: String) {
        if (text.isBlank() || !isLearningAllowed()) return
        val wordsToRecord = text.split(WHITESPACE_REGEX).mapNotNull { w ->
            val cleaned = w.replace(NON_ALPHA_REGEX, "").lowercase().trim()
            cleaned.takeIf { it.length > 2 && !STOP_WORDS.contains(it) }
        }
        if (wordsToRecord.isEmpty()) return
        viewModelScope.launch {
            // Re-check: learning may have been paused, or the field may have
            // become sensitive, between the gate above and this write.
            if (!isLearningAllowed()) return@launch
            repository.recordWordsUsage(wordsToRecord)
        }
    }

    /**
     * Called when the user commits a single word with the space bar or a swipe.
     * Feeds vocabulary learning and the bigram model for next-word prediction.
     */
    /** LAB-007: a quick answer was picked. Nothing is learned; it also ends the bigram chain. */
    fun onQuickAnswerCommitted() {
        previousCommittedWord = null
        previousOfflineLearnableWord = null
    }

    fun onWordCommitted(rawWord: String) {
        if (!isLearningAllowed()) {
            previousCommittedWord = null
            previousOfflineLearnableWord = null
            return
        }
        val cleaned = rawWord.replace(NON_ALPHA_REGEX, "").lowercase()
        val previous = previousCommittedWord
        previousCommittedWord = if (cleaned.length in 2..24) cleaned else null
        if (_isOfflineBigramPredictEnabled.value) {
            // Run token hygiene on the original word, before non-letters are stripped, so
            // digits, emails and URLs are rejected instead of becoming plain letter strings.
            // A rejected word also ends the offline chain so it cannot bridge two learned words.
            // The offline chain is tracked separately so stored vocabulary/bigram learning is unchanged.
            val learnable = io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor
                .sanitizeLearnableWord(rawWord)
            val previousOffline = previousOfflineLearnableWord
            previousOfflineLearnableWord = learnable
            if (learnable != null && previousOffline != null) {
                io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.shared
                    .observePair(previousOffline, learnable, currentEditorGate())
            }
        } else {
            previousOfflineLearnableWord = null
        }
        // LAB-016: the gate above has just passed, so the counts are queued here and written
        // together a moment later (see WordLearningQueue) instead of two transactions per word.
        val pending = repository.queueWordLearning(
            word = cleaned.takeIf { it.length > 2 && !STOP_WORDS.contains(it) },
            // Stop words stay in pairs: "on my" carries the signal.
            pair = if (previous != null && cleaned.length >= 2) previous to cleaned else null
        )
        if (pending > 0) scheduleLearningFlush(pending)
    }

    private var learningFlushJob: Job? = null

    /** Writes at the latest [LEARNING_FLUSH_DELAY_MS] after the first queued word, or at once when many are waiting. */
    private fun scheduleLearningFlush(pending: Int) {
        if (pending >= LEARNING_FLUSH_MAX_PENDING) {
            flushLearningNow()
            return
        }
        if (learningFlushJob?.isActive == true) return
        learningFlushJob = viewModelScope.launch {
            delay(LEARNING_FLUSH_DELAY_MS)
            flushLearningQuietly()
        }
    }

    /** Writes queued word counts now. Called when the keyboard hides or the field ends. */
    fun flushLearningNow() {
        if (WordLearningQueue.pendingCount == 0) return
        viewModelScope.launch { flushLearningQuietly() }
    }

    private suspend fun flushLearningQuietly() {
        // Re-check at write time, as the per-word write always did: paused, or now in a
        // sensitive field, means the waiting counts are dropped, never written.
        if (!isLearningAllowed()) {
            WordLearningQueue.discard()
            return
        }
        try {
            repository.flushWordLearning()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Learning is best-effort; a storage error must not crash typing.
        }
    }

    // --- LAB-015 keystroke prosody (timing only, gated like every other learning write) ---

    /** Test hook: the clock for key timing. Production uses elapsedRealtime. */
    internal var prosodyClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /** Last word commit in this editor session (elapsedRealtime), for the pause before a word. */
    private var lastProsodyCommitMs: Long? = null

    /** Baseline cached for the relative burst / hesitate thresholds; refreshed after writes. */
    @Volatile
    private var prosodyProfileCache: ProsodyProfile? = null
    private var prosodyProfileLoaded = false

    private fun prosodyCaptureAllowed(): Boolean = isProsodyCaptureStillEnabled() && isLearningAllowed()

    /** Memory flag plus the SharedPreferences value, so a companion toggle-off is visible here. */
    private fun isProsodyCaptureStillEnabled(): Boolean {
        val pref = settings?.isProsodyCaptureEnabled
        return if (pref == null) _isProsodyCaptureEnabled.value else pref && _isProsodyCaptureEnabled.value
    }

    /** A letter was typed. Records a timestamp only: no character is passed or kept. */
    fun onProsodyTap() {
        if (!prosodyCaptureAllowed()) return
        KeystrokeTrail.record(KeystrokeTrail.Kind.TAP, prosodyClock())
    }

    /**
     * A real user backspace (not an undo restore). Takes no text: the deleted character,
     * the draft and any surrounding text never reach this method.
     */
    fun onProsodyBackspace() {
        if (!prosodyCaptureAllowed()) return
        KeystrokeTrail.record(KeystrokeTrail.Kind.BACKSPACE, prosodyClock())
    }

    /** Drops the in-memory trail and the session's last-commit time. */
    fun clearProsodyTrail() {
        KeystrokeTrail.clear()
        lastProsodyCommitMs = null
        // The baseline may have been cleared from Settings in the other process: reload lazily.
        prosodyProfileLoaded = false
        prosodyProfileCache = null
    }

    /**
     * A word was committed. Only [ProsodyCommitSource.TYPED] words with real key timing
     * are learned; swipe and suggestion commits only clear the trail. Rhythm is stored
     * only next to a word that vocabulary learning would also keep.
     */
    fun onProsodyWordCommitted(rawWord: String, source: ProsodyCommitSource) {
        val now = prosodyClock()
        val previous = lastProsodyCommitMs
        lastProsodyCommitMs = now
        if (source != ProsodyCommitSource.TYPED || !prosodyCaptureAllowed()) {
            KeystrokeTrail.clear()
            return
        }
        val cleaned = rawWord.replace(NON_ALPHA_REGEX, "").lowercase()
        if (cleaned.length <= 2 || STOP_WORDS.contains(cleaned)) {
            KeystrokeTrail.clear()
            return
        }
        val events = KeystrokeTrail.snapshot()
        KeystrokeTrail.clear()
        if (events.none { it.kind == KeystrokeTrail.Kind.TAP }) return
        viewModelScope.launch {
            // Re-check: paused, switched to a sensitive field, or toggled off since the gate.
            if (!isLearningAllowed() || !isProsodyCaptureStillEnabled()) return@launch
            val wipeGeneration = repository.prosodyWipeGeneration
            try {
                if (!prosodyProfileLoaded) {
                    prosodyProfileCache = repository.getProsodyProfile()
                    prosodyProfileLoaded = true
                }
                val profile = prosodyProfileCache
                val features = ProsodyExtractor.extract(
                    events, now, previous,
                    profileWordCount = profile?.wordCount ?: 0,
                    profileIkiMeanMs = profile?.ikiMeanMs ?: 0.0,
                ) ?: return@launch
                if (!isLearningAllowed() || !isProsodyCaptureStillEnabled()) return@launch
                repository.recordWordProsody(
                    cleaned, features,
                    captureAllowed = { isLearningAllowed() && isProsodyCaptureStillEnabled() },
                    expectedWipeGeneration = wipeGeneration,
                )
                // If consent was withdrawn while the write ran, drop anything that landed.
                if (!isLearningAllowed() || !isProsodyCaptureStillEnabled()) {
                    repository.clearProsody()
                    return@launch
                }
                prosodyProfileCache = repository.getProsodyProfile()
                onProsodyFeaturesRecorded(features)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Learning is best-effort; a storage error must not crash typing.
            }
        }
    }

    /** Hook for later slices (session tone window). Features only, never the word. */
    private fun onProsodyFeaturesRecorded(@Suppress("UNUSED_PARAMETER") features: io.github.daddymean.agentickeyboard.util.ProsodyFeatures) = Unit

    /**
     * Resolves what a just-typed word should be replaced with when the user commits
     * it (presses space): a shortcut template expansion first, then a learned
     * spelling auto-correction (skipped while [correctionsPaused]). Returns null when
     * the word should stand as typed, which is always the case in a sensitive
     * (password or incognito) field (KEYBOARD-006).
     */
    fun resolveWordCommit(word: String, textBefore: String = ""): WordReplacement? =
        WordCommitResolver.resolve(
            word,
            shortcuts.value,
            learnedCorrections.value,
            _correctionsPaused.value,
            ::expandTemplate,
            sensitiveField = _isSensitiveField.value,
            autoFix = if (_isAutoFixEnabled.value) { typed -> autoFix(typed, textBefore) } else null
        )

    /** KEYBOARD-011: see [AutoFix]. Tap positions are used only where learning is allowed. */
    private fun autoFix(typed: String, textBefore: String): String? {
        val learning = isLearningAllowed()
        return AutoFix.fix(
            typed,
            textBefore,
            LocalSpelling.shared,
            personalAutoFixGuard(),
            tapsFor = { core -> if (learning) TapTrail.offsetsFor(core) else null }
        )
    }

    /**
     * The user's own words for the auto-fix guard: words typed at least
     * [PERSONAL_WORD_MIN_COUNT] times, plus words whose fix was undone. The
     * vocabulary records typed words as they were typed, so a single count may be
     * a typo; three is a word the user means.
     */
    private fun personalAutoFixGuard(): Set<String> {
        val personal = personalAutoFixWords.value
        val never = autoFixNeverWords.value
        val glossary = glossaryGuardWords.value
        if (autoFixKeptThisSession.isEmpty() && never.isEmpty() && glossary.isEmpty()) return personal
        return buildSet(personal.size + autoFixKeptThisSession.size + never.size + glossary.size) {
            addAll(personal)
            addAll(autoFixKeptThisSession)
            addAll(never)
            addAll(glossary)
        }
    }

    /**
     * Whether smart space may rewrite text the user already typed (the double-space
     * ". " shortcut). False in sensitive fields, where a doubled space in a
     * passphrase must stay two spaces (KEYBOARD-006).
     */
    fun allowsSmartSpaceRewrites(): Boolean = !_isSensitiveField.value

    // --- Auto-correction undo -------------------------------------------------

    fun registerAutoCorrection(
        original: String,
        replacement: String,
        fromLearnedRule: Boolean,
        editorUndo: CommittedEditUndo? = null,
        cursorOffset: Int? = null,
        fromAutoFix: Boolean = false
    ) {
        pendingUndo = AutoCorrectionUndo(original, replacement, fromLearnedRule, editorUndo, cursorOffset, fromAutoFix)
        pendingAiUndo = null
    }

    fun peekPendingUndo(): AutoCorrectionUndo? = pendingUndo

    /**
     * Marks the pending undo as applied. Reverting the same learned correction
     * twice deletes the rule — the user is telling us we got it wrong.
     */
    fun onUndoApplied() {
        val undo = pendingUndo ?: return
        pendingUndo = null
        if (undo.fromAutoFix) {
            // KEYBOARD-011: undoing keeps the word for the rest of this text field;
            // undoing the same word again (in a later field) means "never correct it".
            val word = LearnedRuleFilter.splitTrailingPunctuation(undo.original.trim()).first
                .trimStart { !it.isLetter() }.lowercase()
            if (word.isEmpty()) return
            autoFixKeptThisSession.add(word)
            if (!autoFixUndoneBefore.add(word)) {
                val never = autoFixNeverWords.value + word
                autoFixNeverWords.value = never
                settings?.autoFixNeverWords = never
            }
            return
        }
        if (!undo.fromLearnedRule) return
        // "teh," was corrected by the rule for "teh" (KEYBOARD-008).
        val typo = LearnedRuleFilter.splitTrailingPunctuation(undo.original.trim()).first.lowercase()
        val reverts = (correctionReverts[typo] ?: 0) + 1
        correctionReverts[typo] = reverts
        if (reverts >= 2) {
            viewModelScope.launch {
                repository.getCorrectionForTypo(typo)?.let { repository.deleteCorrectionById(it.id) }
            }
        }
    }

    fun clearPendingUndo() {
        pendingUndo = null
    }

    // --- AI apply undo ---------------------------------------------------------

    /**
     * Remembers a just-applied AI result so backspace pressed right after can
     * restore [original]. Mirrors the auto-correction undo above but for whole
     * drafts/selections replaced through the result panels.
     */
    /**
     * KEYBOARD-024: told when the keyboard has just written AI text into the field,
     * so the legacy twin does not count it as the user's own typing.
     */
    var onAiTextInserted: (() -> Unit)? = null

    fun registerAiApply(
        original: String,
        replacement: String,
        editorUndo: CommittedEditUndo? = null,
        cursorOffset: Int? = null
    ) {
        onAiTextInserted?.invoke()
        pendingUndo = null
        pendingAiUndo = AiApplyUndo(original, replacement, editorUndo, cursorOffset)
            .takeIf { original != replacement }
    }

    fun peekPendingAiUndo(): AiApplyUndo? = pendingAiUndo

    fun clearPendingAiUndo() {
        pendingAiUndo = null
    }

    // --- Usage statistics (local only) ----------------------------------------

    private fun updateStats(transform: (UsageStats) -> UsageStats) {
        val updated = transform(_usageStats.value)
        _usageStats.value = updated
        settings?.let {
            it.statAutoCorrections = updated.autoCorrections
            it.statSwipeWords = updated.swipeWords
            it.statAiApplies = updated.aiApplies
            it.statShortcutExpansions = updated.shortcutExpansions
        }
    }

    private fun recordMastery(event: MasteryEvent) {
        val award = KeyboardMastery.record(
            state = _masteryState.value,
            event = event,
            epochDay = System.currentTimeMillis() / DAY_MS,
            isSensitiveField = _isSensitiveField.value
        )
        if (award.state != _masteryState.value) {
            _masteryState.value = award.state
            settings?.masteryState = MasteryStateCodec.encode(award.state)
        }
    }

    fun recordAutoCorrectionStat() {
        updateStats { it.copy(autoCorrections = it.autoCorrections + 1) }
        recordMastery(MasteryEvent.AUTO_CORRECTION)
    }

    fun recordSwipeWordStat() {
        updateStats { it.copy(swipeWords = it.swipeWords + 1) }
        recordMastery(MasteryEvent.SWIPE_WORD)
    }

    fun recordAiApplyStat() {
        updateStats { it.copy(aiApplies = it.aiApplies + 1) }
        val event = when {
            _isOfflineMode.value -> MasteryEvent.OFFLINE_AI_APPLY
            aiSession.currentState is AiPanelState.Translation -> MasteryEvent.TRANSLATION_APPLY
            _isVoiceLockEnabled.value && aiSession.currentState is AiPanelState.Rewrite ->
                MasteryEvent.VOICE_LOCK_APPLY
            else -> MasteryEvent.AI_APPLY
        }
        recordMastery(event)
    }

    fun recordShortcutExpansionStat() {
        updateStats { it.copy(shortcutExpansions = it.shortcutExpansions + 1) }
        recordMastery(MasteryEvent.SHORTCUT_EXPANSION)
    }

    val touchCalibration = TouchCalibration(settings?.touchCalibration.orEmpty())

    fun saveTouchCalibration(encoded: String) {
        if (!isLearningAllowed()) return
        touchCalibration.restore(encoded)
        settings?.touchCalibration = touchCalibration.encode()
    }

    fun resetTouchCalibration() {
        touchCalibration.clear()
        settings?.touchCalibration = ""
    }

    // --- Prediction ------------------------------------------------------------

    /**
     * Compute predictive options: next-word predictions from the bigram model when
     * a word was just committed, prefix completions from personal vocabulary while
     * a word is being typed, and frequent words as prompts when the field is empty.
     */
    /**
     * Pause or resume predictive suggestion computation. While paused the strip is
     * cleared and [updatePredictiveSuggestions] is a no-op, so leftover chips cannot
     * be tapped into the host field. Used while the StealthInk passphrase bar has
     * focus. Resuming recomputes from the current editor text.
     */
    fun setPredictiveSuggestionsPaused(paused: Boolean) {
        if (predictiveSuggestionsPaused == paused) return
        predictiveSuggestionsPaused = paused
        if (paused) {
            predictionGeneration.incrementAndGet()
            _predictiveSuggestions.value = emptyList()
        } else {
            updatePredictiveSuggestions(_inputText.value)
        }
    }

    fun updatePredictiveSuggestions(activeText: String) {
        // One computation at a time: a slow bigram lookup for an old
        // keystroke must not land after (and overwrite) a newer result.
        val generation = predictionGeneration.incrementAndGet()
        if (predictiveSuggestionsPaused) {
            _predictiveSuggestions.value = emptyList()
            return
        }
        ensurePredictionWorker()
        predictionRequests.trySend(PredictionRequest(activeText, generation, System.nanoTime()))
    }

    private fun ensurePredictionWorker() {
        if (predictionWorker?.isActive == true) return
        predictionWorker = viewModelScope.launch {
            for (request in predictionRequests) {
                val generation = request.generation
                // Superseded while it waited: a newer request carries the newest text.
                if (predictionStale(generation)) continue
                // Only a result that is actually published counts: a computation superseded
                // by a newer request, a pause or an editor change never reaches the strip.
                if (computePredictiveSuggestions(request.text, generation)) {
                    LatencyMeter.record(LatencyMeter.Metric.SUGGESTIONS, System.nanoTime() - request.submittedAtNs)
                }
            }
        }
    }

    /** True when a newer request, a pause or an editor change superseded [generation]. */
    private fun predictionStale(generation: Int): Boolean =
        predictionGeneration.get() != generation || predictiveSuggestionsPaused

    /** Publishes [chips] unless a newer request, a pause or an editor change superseded [generation]. Returns whether they were published. */
    private fun publishPredictiveSuggestions(generation: Int, chips: List<PredictionChip>): Boolean {
        if (predictionStale(generation)) return false
        _predictiveSuggestions.value = chips
        return true
    }

    // LAB-023: the personal word list only changes when topVocabulary emits a new list, so
    // the mapped words are kept for that list instead of rebuilt on every keystroke.
    private var personalWordsSource: List<UserVocabulary>? = null
    private var personalWordsCache: List<String> = emptyList()

    private fun personalWords(): List<String> {
        val source = topVocabulary.value
        if (source !== personalWordsSource) {
            personalWordsCache = source.map { it.word }
            personalWordsSource = source
        }
        return personalWordsCache
    }

    /** Computes and publishes the strip for [activeText]; returns whether the result was published. */
    private suspend fun computePredictiveSuggestions(activeText: String, generation: Int): Boolean {
        return when {
            activeText.isEmpty() -> {
                val topWords = topVocabulary.value.take(3).map { it.word }
                publishPredictiveSuggestions(generation, PredictionChip.unbound(if (topWords.isNotEmpty()) {
                    topWords.map { it.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase() else c.toString() } }
                } else {
                    listOf("Hello", "Awesome", "Got it")
                }))
            }
            activeText.last().isWhitespace() -> {
                val previous = activeText.lastWordOrNull()
                    ?.replace(NON_ALPHA_REGEX, "")?.lowercase().orEmpty()
                val personalNext = if (previous.length >= 2) {
                    repository.nextWords(previous, 3)
                } else {
                    emptyList()
                }
                val mergedNext = if (_isOfflineBigramPredictEnabled.value && !_isSensitiveField.value) {
                    val offline = io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.shared
                        .predictFromContextBeforeCursor(activeText, limit = 3, gate = currentEditorGate())
                    val out = ArrayList<String>(3)
                    for (w in personalNext + offline) {
                        if (out.size >= 3) break
                        if (out.none { it.equals(w, ignoreCase = true) }) out.add(w)
                    }
                    out
                } else {
                    personalNext
                }
                publishPredictiveSuggestions(generation, PredictionChip.unbound(mergedNext))
            }
            else -> {
                val sourceWord = activeText.lastWordOrNull().orEmpty()
                val lastWord = sourceWord.lowercase()
                val completions = if (lastWord.isNotEmpty()) {
                    val personal = personalWords()
                    val learned = learnedCorrections.value.firstOrNull { it.typo == lastWord }?.correction
                    // KEYBOARD-019: keyboard-aware corrections, off in sensitive fields;
                    // tap positions only while learning is allowed.
                    val proximity = !_isSensitiveField.value
                    val taps = if (isLearningAllowed()) TapTrail.offsetsFor(sourceWord) else null
                    withContext(Dispatchers.Default) {
                        LocalSpelling.shared.predictiveSuggestions(
                            sourceWord, personal, learned, proximity = proximity, taps = taps
                        )
                    }
                } else {
                    emptyList()
                }
                // LAB-007: an offline quick answer (math or unit conversion) leads the
                // strip. Unbound (sourceWord = null), so a pick is committed as inserted text.
                val quick = QuickAnswers.answer(activeText)
                    ?.let { listOf(PredictionChip(it.replacement, null, label = it.label, quickAnswer = true)) }
                    .orEmpty()
                publishPredictiveSuggestions(generation,
                    (quick + completions.map { PredictionChip(it, sourceWord) }).take(3)
                )
            }
        }
    }

    /**
     * Expand custom shortcuts in text based on templates
     */
    fun tryExpandAbbreviation(text: String): TextExpansion.ExpandedText {
        if (text.isEmpty()) return TextExpansion.ExpandedText(text)
        val words = text.split(WHITESPACE_REGEX)
        if (words.isEmpty()) return TextExpansion.ExpandedText(text)
        val lastWord = words.last().lowercase().trim()
        val match = shortcuts.value.find { it.shortcut == lastWord }
            ?: return TextExpansion.ExpandedText(text)
        val prefix = text.substring(0, text.length - words.last().length)
        val expanded = expandTemplate(match.template)
        return TextExpansion.ExpandedText(
            prefix + expanded.text,
            expanded.cursorOffset?.let { prefix.length + it }
        )
    }

    // --- Template tokens --------------------------------------------------------

    /**
     * Supplies clipboard text to the {clipboard} token. The view model never reaches
     * for the system clipboard itself; the keyboard UI registers this while it is on
     * screen, keeping clipboard reads on the same foreground-only path as the rest of
     * the keyboard.
     */
    private var clipboardProvider: (() -> String?)? = null

    fun setClipboardProvider(provider: (() -> String?)?) {
        clipboardProvider = provider
    }

    /**
     * Expands {date}, {time}, {clipboard} and {cursor} in a stored template.
     *
     * The clipboard is read only when the template holds a real `{clipboard}` token
     * (any case, not the escaped `{{clipboard}}`), and never in a sensitive field — the same treatment password and OTP inputs get
     * everywhere else in the keyboard.
     */
    fun expandTemplate(template: String): TextExpansion.ExpandedText {
        return TextExpansion.expand(
            template,
            clipboardReader = if (_isSensitiveField.value) null else clipboardProvider
        )
    }

    // --- Background proofread (opt-in) ------------------------------------------

    /**
     * As-you-type proofread (opt-in). Routing and gates live in [ProofreadPolicy].
     *
     * On-device engines run first (Gemini Nano, then local Gemma through the same
     * cascade the foreground actions use), so it works in offline mode. Offline mode
     * never reaches the cloud; with offline mode off, the cloud check is only the
     * fallback when no on-device engine gave a usable answer. Every gate that blocks
     * AI elsewhere blocks this: sensitive, incognito, terminal, one-time-code and
     * no-personalized-learning editors, and the twin privacy block. Nothing is logged.
     *
     * One generation at a time: a new keystroke cancels the waiting coroutine, and a
     * foreground AI action cancels this one. A native Gemma call cannot be aborted;
     * the engine keeps discarding its late result and reports busy until it ends, so
     * the next request then skips Gemma rather than queueing a second call.
     */
    private fun scheduleProofread(text: String) {
        proofreadJob?.cancel()
        val route = proofreadRoute(text)
        if (route == ProofreadPolicy.Route.NONE) {
            proofreadCleanText = null
            proofreadOfferedText = null
            _proofreadHint.value = null
            return
        }
        if (_proofreadHint.value?.original == text) return
        if (text == proofreadOfferedText) {
            // The writer took the correction: it is the model's own clean text.
            proofreadCleanText = text
            proofreadOfferedText = null
            _proofreadHint.value = null
            return
        }
        // After a clean check only the sentences that changed go to the model. A draft
        // that differs from the clean one by spacing alone has nothing to ask.
        val window = ProofreadWindow.plan(proofreadCleanText, text)
        _proofreadHint.value = null
        if (window == null) return
        // Durations only (LatencyMeter): no text, never the cloud path.
        val keyAt = System.nanoTime()
        proofreadJob = viewModelScope.launch {
            // Base wait first; only then ask which engine is next, so a burst of
            // typing never touches the on-device stack.
            delay(ProofreadPolicy.NANO_DEBOUNCE_MS)
            val engine = withContext(Dispatchers.Default) { GeminiManager.plannedProofreadEngine() }
            val extra = ProofreadPolicy.debounceMs(engine) - ProofreadPolicy.NANO_DEBOUNCE_MS
            if (extra > 0) delay(extra)
            // Gates may have closed during the wait (offline mode, a secure field,
            // the setting, a foreground action that now owns the engine).
            if (proofreadRoute(text) == ProofreadPolicy.Route.NONE) return@launch
            if (aiSession.currentState == AiPanelState.Loading) return@launch
            try {
                val slice = window.of(text)
                val onDevice = proofreadOnDevice(text, slice)
                var result = onDevice?.let { found ->
                    // The window's answer, put back into the whole draft.
                    found.copy(
                        original = text,
                        corrected = ProofreadWindow.stitch(text, window, found.corrected)
                    )
                }
                var fromCloud = false
                if (result == null && proofreadRoute(text) == ProofreadPolicy.Route.ON_DEVICE_THEN_CLOUD) {
                    val cloud = GeminiManager.fixGrammar(text, getPersonalizationContext())
                    result = AiResultGuard.vet(text, cloud.corrected)?.let { cloud.copy(corrected = it) }
                    fromCloud = true
                }
                if (result == null || !ProofreadPolicy.mayPublish(
                        enabled = _isProofreadEnabled.value,
                        sensitiveField = _isSensitiveField.value,
                        privacyBlocked = GeminiManager.privacyBlocked,
                        requestedText = text,
                        currentText = _inputText.value,
                        fromCloud = fromCloud,
                        offlineMode = _isOfflineMode.value
                    )
                ) {
                    return@launch
                }
                if (!fromCloud) {
                    LatencyMeter.record(LatencyMeter.Metric.PROOFREAD_HINT, System.nanoTime() - keyAt)
                }
                val changed = result.correctionsCount > 0 && result.corrected.isNotBlank() && result.corrected != text
                _proofreadHint.value = if (changed) result.copy(original = text) else null
                proofreadOfferedText = if (changed) result.corrected else null
                // Nothing to fix: later checks only need to look at what is typed after this.
                if (result.corrected.isNotBlank() && result.corrected.trim() == text.trim()) proofreadCleanText = text
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Background check: fail silently
            }
        }
    }

    /**
     * On-device proofread of [slice] (a part of [draft]). A long slice goes in short chunks
     * (LAT-003): each call is bounded, the gates are checked again between chunks, and the
     * answers are joined. One chunk with no answer means no answer: nothing is marked clean
     * that was not checked. Records one model-call duration per call (durations only).
     */
    private suspend fun proofreadOnDevice(draft: String, slice: String): GrammarCorrectionResponse? {
        val spans = ProofreadChunks.split(slice)
        val answers = ArrayList<GrammarCorrectionResponse>(spans.size)
        for ((index, span) in spans.withIndex()) {
            if (index > 0 && proofreadRoute(draft) == ProofreadPolicy.Route.NONE) return null
            val modelAt = System.nanoTime()
            val answer = withContext(Dispatchers.Default) {
                GeminiManager.onDeviceProofreadOrNull(span.of(slice))
            } ?: return null
            LatencyMeter.record(LatencyMeter.Metric.PROOFREAD_MODEL, System.nanoTime() - modelAt)
            answers += answer
        }
        if (answers.size == 1) return answers[0]
        return answers[0].copy(
            original = slice,
            corrected = ProofreadChunks.join(slice, spans, answers.map { it.corrected }),
            correctionsCount = answers.sumOf { it.correctionsCount }
        )
    }

    private fun proofreadRoute(text: String): ProofreadPolicy.Route = ProofreadPolicy.route(
        enabled = _isProofreadEnabled.value,
        sensitiveField = _isSensitiveField.value,
        privacyBlocked = GeminiManager.privacyBlocked,
        offlineMode = _isOfflineMode.value,
        text = text
    )

    /** Surfaces the background proofread result as an actionable correction. */
    fun promoteProofreadHint() {
        _proofreadHint.value?.let {
            dismissResults()
            // The background check ran on this draft; typing since then makes it stale.
            aiSession.bindResultSource(it.original)
            aiSession.setRegenerateAction { fixGrammar(it.original, bypassCache = true) }
            publishAiPanel(AiPanelState.Grammar(it))
            _proofreadHint.value = null
        }
    }

    // --- AI actions --------------------------------------------------------------

    /**
     * Trigger grammar correction
     */
    fun fixGrammar(text: String, bypassCache: Boolean = false) {
        if (text.isBlank() || _isSensitiveField.value) return
        if (!bypassCache && _proofreadHint.value?.original == text) {
            promoteProofreadHint()
            return
        }
        aiSession.setRegenerateAction { fixGrammar(text, bypassCache = true) }
        launchAi(text, draftBound = true) {
            try {
                // Incorporate personalization preferences inside grammar suggestions
                val personalization = getPersonalizationContext()
                val raw = if (_isOfflineMode.value) {
                    GeminiManager.offlineGrammarFix(text)
                } else {
                    GeminiManager.fixGrammar(text, personalization, bypassCache)
                }
                // The draft moved on while the model worked: drop the result.
                if (draftChangedSinceRequest()) return@launchAi
                // Strip thinking/preamble; refuse an answer that lost much of the text.
                val vetted = AiResultGuard.vet(text, raw.corrected)
                if (vetted == null) {
                    publishAiPanel(aiPanelNotice(INCOMPLETE_RESULT_MESSAGE))
                    return@launchAi
                }
                val result = raw.copy(corrected = vetted)
                publishAiPanel(AiPanelState.Grammar(result))

                // On-device learning: auto-extract spelling correction rules!
                if (isLearningAllowed()) {
                    extractAndLearnCorrections(text, result.corrected)
                    recordWordUsage(result.corrected)
                }

                // Save log for personalized model export (skipped while learning is paused)
                maybeSaveWritingLog(text, "Corrected", 0.9f)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publishAiPanel(aiPanelError("Grammar check failed", e))
            }
        }
    }

    /** KEYBOARD-008: puts back the rules the one-time cleanup removed. */
    fun restoreCleanedUpCorrections(prefs: android.content.SharedPreferences, onDone: (Int) -> Unit) {
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) { LearnedRuleCleanup.restore(prefs, repository) }
            onDone(restored)
        }
    }

    /**
     * Dynamic alignment of original and corrected text to extract custom spelling fixes
     */
    private suspend fun extractAndLearnCorrections(original: String, corrected: String) {
        // KEYBOARD-008: only real misspellings become rules. Apostrophes are kept,
        // outer punctuation is ignored, and real words are never rewritten. (The
        // personal vocabulary is not used as a guard: it records every typed word,
        // typos included, so it would block real fixes.)
        val spelling = LocalSpelling.shared
        val toProcess = LearnedRuleFilter.learnablePairs(
            original,
            corrected,
            dictionaryLoaded = spelling.isLoaded,
            isWord = spelling::isKnownWord
        )

        if (toProcess.isEmpty()) return

        // Read and write in one transaction, so a rule deleted on the learned-data screen
        // can't be written back from a stale read (#231 review 2, note 2).
        repository.learnCorrections(toProcess)
    }

    /**
     * Suggest quick replies (short, medium, and detailed variants)
     */
    private var replyContextValidator: (() -> Boolean)? = null

    fun setReplyContextValidator(validator: (() -> Boolean)?) {
        replyContextValidator = validator
    }

    private fun contextIsValid(ephemeralContext: Boolean): Boolean =
        !ephemeralContext || replyContextValidator?.invoke() == true

    fun suggestReplies(contextMessage: String, intent: String = "", bypassCache: Boolean = false, ephemeralContext: Boolean = false) {
        if (contextMessage.isBlank() || _isSensitiveField.value || !contextIsValid(ephemeralContext)) return
        aiSession.setRegenerateAction { suggestReplies(contextMessage, intent, bypassCache = true, ephemeralContext = ephemeralContext) }
        launchAi {
            try {
                val personalization = getPersonalizationContext()
                val result = if (_isOfflineMode.value) {
                    GeminiManager.offlineReplies(contextMessage, personalization, intent)
                } else {
                    GeminiManager.suggestReplies(contextMessage, personalization, intent, bypassCache, cacheResponse = !ephemeralContext)
                }
                if (!contextIsValid(ephemeralContext)) return@launchAi
                _aiPanelState.value = AiPanelState.Replies(result.suggestions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!contextIsValid(ephemeralContext)) return@launchAi
                _aiPanelState.value = AiPanelState.Replies(
                    ReplyIntents.offlineReplies(intent)
                        ?: listOf("Sounds good!", "Sure thing", "Let me check.")
                )
            }
        }
    }

    /**
     * First step of intent-directed replies: remember the message being replied
     * to and let the UI show intent chips (Accept/Decline/...) before generating.
     */
    fun requestReplyIdeas(contextMessage: String, ephemeralContext: Boolean = false) {
        if (contextMessage.isBlank() || _isSensitiveField.value) return
        dismissResults()
        if (!contextIsValid(ephemeralContext)) return
        _aiPanelState.value = AiPanelState.ReplyIntent(contextMessage, ephemeralContext)
    }

    /** Second step: generate replies steered by [intent], or unsteered when null. */
    fun chooseReplyIntent(intent: String?) {
        val panel = _aiPanelState.value as? AiPanelState.ReplyIntent ?: return
        suggestReplies(panel.contextMessage, intent ?: "", ephemeralContext = panel.ephemeralContext)
    }

    /**
     * Summarize long text
     */
    fun summarizeMessage(text: String, bypassCache: Boolean = false, ephemeralContext: Boolean = false) {
        if (text.isBlank() || _isSensitiveField.value || !contextIsValid(ephemeralContext)) return
        aiSession.setRegenerateAction { summarizeMessage(text, bypassCache = true, ephemeralContext = ephemeralContext) }
        launchAi(text) {
            try {
                val personalization = getPersonalizationContext()
                val result = if (_isOfflineMode.value) {
                    GeminiManager.offlineSummary(text)
                } else {
                    GeminiManager.summarizeMessage(text, personalization, bypassCache, cacheResponse = !ephemeralContext)
                }
                if (!contextIsValid(ephemeralContext)) return@launchAi
                _aiPanelState.value = AiPanelState.Summary(result, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!contextIsValid(ephemeralContext)) return@launchAi
                publishAiPanel(aiPanelError("Failed to summarize text", e))
            }
        }
    }

    /**
     * Translate text
     */
    fun translateText(text: String, bypassCache: Boolean = false, ephemeralContext: Boolean = false) {
        if (text.isBlank() || _isSensitiveField.value || !contextIsValid(ephemeralContext)) return
        aiSession.setRegenerateAction { translateText(text, bypassCache = true, ephemeralContext = ephemeralContext) }
        launchAi(text) {
            try {
                val personalization = getPersonalizationContext()
                val result = if (_isOfflineMode.value) {
                    "[Offline] $text"
                } else {
                    GeminiManager.translateText(text, _sourceLanguage.value, _targetLanguage.value, personalization, bypassCache, cacheResponse = !ephemeralContext)
                }
                if (!contextIsValid(ephemeralContext)) return@launchAi
                _aiPanelState.value = AiPanelState.Translation(result, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!contextIsValid(ephemeralContext)) return@launchAi
                publishAiPanel(aiPanelError("Translation error", e))
            }
        }
    }

    /**
     * Cleans a rewrite result and refuses one that is empty or, for tones that keep
     * the size, cut off. The heuristic placeholder ("[Offline: ...]") passes through
     * so the existing unavailable-state wording still shows.
     */
    private fun vetRewrite(input: String, instruction: String, raw: String): String? {
        if (raw.startsWith("[Offline:", ignoreCase = true)) return raw
        return AiResultGuard.vet(input, raw, AiResultGuard.expectationForRewrite(instruction))
    }

    /**
     * Rewrite text to match the selected style persona
     */
    fun rewriteTone(text: String, bypassCache: Boolean = false) {
        if (text.isBlank() || _isSensitiveField.value) return
        aiSession.setRegenerateAction { rewriteTone(text, bypassCache = true) }
        launchAi(text, draftBound = true) {
            try {
                val targetTone = effectivePersona()
                val raw = if (_isOfflineMode.value) {
                    GeminiManager.offlineRewrite(text, targetTone)
                } else {
                    GeminiManager.rewriteWithTone(text, targetTone, getPersonalizationContext(), _isVoiceLockEnabled.value, bypassCache)
                }
                if (draftChangedSinceRequest()) return@launchAi
                val result = vetRewrite(text, targetTone, raw)
                if (result == null) {
                    publishAiPanel(aiPanelNotice(INCOMPLETE_RESULT_MESSAGE))
                    return@launchAi
                }
                publishAiPanel(AiPanelState.Rewrite(result, text, targetTone))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publishAiPanel(aiPanelError("Rewrite error", e))
            }
        }
    }

    /**
     * Rewrite with an explicit style instruction (command palette, iterate
     * chips) instead of the selected persona.
     */
    fun rewriteWithStyle(
        text: String,
        styleInstruction: String,
        bypassCache: Boolean = false,
        // Draft the result will replace; a refinement keeps the original draft.
        source: String = text
    ) {
        if (text.isBlank() || _isSensitiveField.value) return
        aiSession.setRegenerateAction { rewriteWithStyle(text, styleInstruction, bypassCache = true, source = source) }
        launchAi(source, draftBound = true) {
            try {
                val raw = if (_isOfflineMode.value) {
                    GeminiManager.offlineRewrite(text, styleInstruction)
                } else {
                    GeminiManager.rewriteWithTone(text, styleInstruction, getPersonalizationContext(), _isVoiceLockEnabled.value, bypassCache)
                }
                if (draftChangedSinceRequest()) return@launchAi
                val result = vetRewrite(text, styleInstruction, raw)
                if (result == null) {
                    publishAiPanel(aiPanelNotice(INCOMPLETE_RESULT_MESSAGE))
                    return@launchAi
                }
                publishAiPanel(AiPanelState.Rewrite(result, source, styleInstruction))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publishAiPanel(aiPanelError("Rewrite error", e))
            }
        }
    }

    /**
     * Compose a full message from a typed instruction (e.g. "tell her I'll be
     * 20 minutes late, apologetic").
     */
    fun composeFromInstruction(instruction: String, bypassCache: Boolean = false) {
        if (instruction.isBlank() || _isSensitiveField.value) return
        aiSession.setRegenerateAction { composeFromInstruction(instruction, bypassCache = true) }
        launchAi(instruction) {
            try {
                val result = if (_isOfflineMode.value) {
                    GeminiManager.offlineCompose(instruction, effectivePersona(), getPersonalizationContext(), _isVoiceLockEnabled.value)
                } else {
                    GeminiManager.composeMessage(instruction, effectivePersona(), getPersonalizationContext(), _isVoiceLockEnabled.value, bypassCache)
                }
                publishAiPanel(AiPanelState.Compose(result))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publishAiPanel(aiPanelError("Compose error", e))
            }
        }
    }

    /**
     * Explain dense/jargon-heavy text (usually from the clipboard) in plain language.
     */
    fun explainText(text: String, bypassCache: Boolean = false, ephemeralContext: Boolean = false) {
        if (text.isBlank() || _isSensitiveField.value || !contextIsValid(ephemeralContext)) return
        aiSession.setRegenerateAction { explainText(text, bypassCache = true, ephemeralContext = ephemeralContext) }
        launchAi(text) {
            try {
                val result = if (_isOfflineMode.value) {
                    "[Offline: explanations need cloud mode]"
                } else {
                    GeminiManager.explainText(text, bypassCache, cacheResponse = !ephemeralContext)
                }
                if (!contextIsValid(ephemeralContext)) return@launchAi
                _aiPanelState.value = AiPanelState.Explanation(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!contextIsValid(ephemeralContext)) return@launchAi
                publishAiPanel(aiPanelError("Explanation error", e))
            }
        }
    }

    /**
     * Continue the user's draft mid-thought in their own voice.
     */
    fun continueDraft(text: String, bypassCache: Boolean = false) {
        if (text.isBlank() || _isSensitiveField.value) return
        aiSession.setRegenerateAction { continueDraft(text, bypassCache = true) }
        launchAi(text) {
            try {
                val result = if (_isOfflineMode.value) {
                    GeminiManager.offlineContinue(text, getPersonalizationContext(), _isVoiceLockEnabled.value)
                } else {
                    GeminiManager.continueText(text, getPersonalizationContext(), _isVoiceLockEnabled.value, bypassCache)
                }
                val panel = result.takeIf { it.isNotBlank() }
                    ?.let(AiPanelState::Continuation)
                    ?: AiPanelState.Idle
                publishAiPanel(panel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _aiPanelState.value = AiPanelState.Idle
            }
        }
    }

    /**
     * Analyze text sentiment & communication tone
     */
    /**
     * KEYBOARD-023: one-tap warmer/calmer suggestion for [draft] from the mood
     * badge. Shows a Rewrite result the user applies (⌫ undoes); never applied on
     * its own, never in sensitive fields, and nothing is logged or learned.
     * Online sends only the distilled [ToneMatch.Request]; offline stays on device.
     */
    fun matchTone(draft: String, badge: IncomingMoodSession.Badge) {
        if (_isSensitiveField.value) return
        val request = ToneMatch.request(draft, badge) ?: return
        aiSession.setRegenerateAction { matchTone(draft, badge) }
        launchAi(draft) {
            val result = try {
                if (_isOfflineMode.value) GeminiManager.offlineMatchTone(request)
                else GeminiManager.matchTone(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToneMatch.template(request)
            }
            publishAiPanel(AiPanelState.Rewrite(result, draft, request.target.label))
        }
    }

    fun analyzeTone(text: String) {
        if (text.isBlank() || _isSensitiveField.value) return
        launchAi(text) {
            try {
                val personalization = getPersonalizationContext()
                val result = if (_isOfflineMode.value) {
                    GeminiManager.offlineTone(text, personalization)
                } else {
                    GeminiManager.analyzeTone(text, personalization)
                }
                _aiPanelState.value = AiPanelState.Tone(result)

                // Record word usage of what was analyzed
                recordWordUsage(text)

                // Save log for personalized style insights (skipped while learning is paused)
                maybeSaveWritingLog(text, result.sentiment, result.toneScore)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publishAiPanel(aiPanelError("Tone analysis failed", e))
            }
        }
    }

    /** Emoji suggestions matching an analyzed tone — fully offline. */
    fun emojisForSentiment(sentiment: String): List<String> {
        val s = sentiment.lowercase()
        return when {
            "joy" in s || "happy" in s || "positive" in s -> listOf("😊", "🎉", "😄")
            "professional" in s || "formal" in s -> listOf("👍", "🤝", "📅")
            "urgent" in s -> listOf("⏰", "🚨", "❗")
            "apolog" in s -> listOf("🙏", "😔", "💐")
            "empath" in s || "love" in s -> listOf("❤️", "🤗", "💛")
            "aggress" in s || "anger" in s || "negative" in s -> listOf("😤", "🙂", "🌿")
            "sarcas" in s -> listOf("😏", "🙃", "😜")
            else -> listOf("🙂", "👍", "✨")
        }
    }

    // --- Shortcut & data management -----------------------------------------------

    fun addShortcut(shortcut: String, template: String) {
        if (shortcut.isBlank() || template.isBlank()) return
        viewModelScope.launch {
            repository.insertShortcut(ShortcutTemplate(shortcut = shortcut.lowercase().trim(), template = template.trim()))
        }
    }

    fun deleteShortcut(id: Int) {
        viewModelScope.launch {
            repository.deleteShortcutById(id)
        }
    }

    /** Saves a user-defined slash command; invalid tokens are silently ignored. */
    fun addCustomCommand(token: String, instruction: String) {
        val normalized = CommandPalette.normalizeToken(token) ?: return
        if (instruction.isBlank()) return
        viewModelScope.launch {
            repository.insertCustomCommand(
                CustomCommand(token = normalized, instruction = instruction.trim())
            )
        }
    }

    fun deleteCustomCommand(id: Int) {
        viewModelScope.launch {
            repository.deleteCustomCommandById(id)
        }
    }

    /**
     * Save an on-device spelling auto-correction rule
     */
    fun addCorrection(typo: String, correction: String) {
        if (typo.isBlank() || correction.isBlank()) return
        viewModelScope.launch {
            val cleanTypo = typo.lowercase().trim()
            val existing = repository.getCorrectionForTypo(cleanTypo)
            if (existing != null) {
                repository.insertCorrection(existing.copy(correction = correction.trim(), count = existing.count + 1))
            } else {
                repository.insertCorrection(LearnedCorrection(typo = cleanTypo, correction = correction.trim()))
            }
        }
    }

    fun deleteCorrection(id: Int) {
        viewModelScope.launch {
            repository.deleteCorrectionById(id)
        }
    }

    fun clearVocabulary() {
        viewModelScope.launch {
            repository.clearVocabulary()
            repository.clearBigrams()
            repository.clearProsody()
            clearProsodyTrail()
            io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor.shared.clearLearnedBigrams()
        }
    }

    fun clearCorrections() {
        viewModelScope.launch {
            repository.clearCorrections()
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            repository.clearLogs()
        }
    }

    /**
     * Imports a previously exported personalization payload (JSON or Base64),
     * merging counts with existing on-device data. Reports the number of records
     * imported, or -1 when the content is not a valid export.
     */
    fun importPersonalModel(content: String, onResult: (Int) -> Unit) {
        viewModelScope.launch {
            val model = PersonalModelSerializer.parseImport(content)
            if (model == null) {
                onResult(-1)
                return@launch
            }
            val vocabulary = model.typingPatterns?.vocabulary.orEmpty()
                .filter { it.word.isNotBlank() }
                .map { UserVocabulary(word = it.word, count = it.count, lastUsed = it.lastUsed) }
            val corrections = model.correctionHistory
                .filter { it.typo.isNotBlank() && it.correction.isNotBlank() }
                .map { LearnedCorrection(typo = it.typo.lowercase().trim(), correction = it.correction, count = it.count) }
            val logs = model.writingLogs
                .filter { it.text.isNotBlank() }
                .map { item ->
                    WritingLog(
                        originalText = item.text,
                        sentiment = item.sentiment,
                        toneScore = item.toneScore,
                        wordCount = item.text.wordCount(),
                        timestamp = if (item.timestamp > 0) item.timestamp else System.currentTimeMillis()
                    )
                }
            // Batched lookups and writes in one transaction, instead of a read
            // plus a write per record.
            repository.importPersonalModel(vocabulary, corrections, logs)
            val imported = vocabulary.size + corrections.size + logs.size
            model.exportMetadata?.userPersonaPreference?.let { persona ->
                if (persona in PERSONAS) setUserPersonaPreference(persona)
            }
            onResult(imported)
        }
    }

}

class KeyboardViewModelFactory(
    private val repository: KeyboardRepository,
    private val settings: KeyboardSettings? = null,
    private val contextClient: ContextClient? = null
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(KeyboardViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return KeyboardViewModel(repository, settings, contextClient) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
