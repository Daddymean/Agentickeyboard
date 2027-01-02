package io.github.daddymean.agentickeyboard.util

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent keyboard settings backed by SharedPreferences so preferences (most
 * importantly the offline privacy mode) survive process death and stay in sync
 * between the companion app and the IME service. Register a listener to observe
 * writes made by the other component.
 */
class KeyboardSettings(context: Context) {

    private val appContext: Context = context.applicationContext

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("keyboard_settings", Context.MODE_PRIVATE)

    companion object {
        const val KEY_OFFLINE_MODE = "offline_mode"
        const val KEY_SWIPE_ENABLED = "swipe_enabled"
        const val KEY_AUTO_CAPITALIZE = "auto_capitalize"
        const val KEY_AUTO_FIX = "auto_fix_on_space"
        const val KEY_AUTO_FIX_NEVER = "auto_fix_never_words"
        const val KEY_NUMBER_ROW = "number_row"
        /** Show the Esc / Tab / Ctrl / arrows row in every editor (terminals always show it). */
        const val KEY_TERMINAL_ROW = "terminal_key_row"
        const val KEY_KEY_HEIGHT_SCALE = "key_height_scale"

        /** Key-size presets offered in settings (label to key-height multiplier). */
        val KEY_SIZE_PRESETS = listOf("Normal" to 1.0f, "Large" to 1.15f, "Extra large" to 1.3f)
        const val DEFAULT_KEY_HEIGHT_SCALE = 1.15f
        const val KEY_PROOFREAD = "proofread_as_you_type"
        const val KEY_LEARNING_PAUSED = "learning_paused"
        /** LAB-015: learn typing rhythm (timing only). Opt-in, off by default. */
        const val KEY_PROSODY_CAPTURE = "prosody_capture"
        const val KEY_HAPTICS = "haptics_enabled"
        const val KEY_VOICE_LOCK = "voice_lock"
        const val KEY_SEND_GUARD = "send_guard"
        const val KEY_AI_APPLY_CONFIRM = "ai_apply_confirm"
        const val KEY_SYNC_NOTES_TO_CLOUD = "sync_notes_to_cloud"
        const val KEY_THEME_OVERRIDE = "theme_override"
        const val KEY_PERSONA = "persona"
        const val KEY_SOURCE_LANG = "source_lang"
        const val KEY_TARGET_LANG = "target_lang"
        const val KEY_LOG_RETENTION_DAYS = "log_retention_days"
        const val KEY_CLIPBOARD_HISTORY_ENABLED = "clipboard_history_enabled"
        const val KEY_CLIPBOARD_HISTORY_PAUSED = "clipboard_history_paused"
        const val KEY_CLIPBOARD_RETENTION_DAYS = "clipboard_retention_days"
        const val KEY_CLIPBOARD_CLEARED_AT = "clipboard_cleared_at"
        const val KEY_CLIPBOARD_SKIP_UNTIMESTAMPED = "clipboard_skip_untimestamped"
        const val KEY_STAT_AUTOCORRECTIONS = "stat_autocorrections"
        const val KEY_STAT_SWIPE_WORDS = "stat_swipe_words"
        const val KEY_STAT_AI_APPLIES = "stat_ai_applies"
        const val KEY_STAT_SHORTCUT_EXPANSIONS = "stat_shortcut_expansions"
        const val KEY_MASTERY_ENABLED = "mastery_enabled"
        const val KEY_MASTERY_STATE = "mastery_state"
        const val KEY_MASTERY_COMPANION_VISIBLE = "mastery_companion_visible"
        const val KEY_MASTERY_AURA = "mastery_aura"
        const val KEY_HAGGLE_MODE = "haggle_mode"
        const val KEY_PROOF_OF_THOUGHT = "proof_of_thought"
        const val KEY_HAGGLE_CACHE = "haggle_price_cache"
        const val KEY_TONE_MIRROR_OUTGOING = "tone_mirror_outgoing"
        const val KEY_TONE_MIRROR_INCOMING = "tone_mirror_incoming"
        const val KEY_PROJECT_GLOSSARY = "project_glossary"
        const val KEY_LOCAL_GEMMA_CELLULAR = "local_gemma_e2b_allow_cellular"
        const val KEY_LOCAL_GEMMA_SIZE_ACK = "local_gemma_e2b_size_ack"
        const val KEY_TOUCH_CALIBRATION = "touch_calibration_v1"
        const val KEY_CORRECTIONS_SEEDED = "starter_corrections_seeded"
        const val KEY_OFFLINE_DICTATION_ENABLED = "offline_dictation_enabled"
        const val KEY_DICTATION_PUNCTUATION_ENABLED = "dictation_punctuation_enabled"
        const val KEY_OFFLINE_BIGRAM_PREDICT_ENABLED = "offline_bigram_predict_enabled"
    }

    /** Single-engine on-device Parakeet LiteRT NPU dictation. Off until model weights are staged. */
    var isOfflineDictationEnabled: Boolean
        get() = prefs.getBoolean(KEY_OFFLINE_DICTATION_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_OFFLINE_DICTATION_ENABLED, value).apply()

    /** Optional non-generative Punct punctuation and casing restorer for offline dictation. */
    var isDictationPunctuationEnabled: Boolean
        get() = prefs.getBoolean(KEY_DICTATION_PUNCTUATION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_DICTATION_PUNCTUATION_ENABLED, value).apply()

    /** Offline sentence-opener + bigram next-word prediction and contextual glide rescoring (Wave 4B). Off by default (opt-in). */
    var isOfflineBigramPredictEnabled: Boolean
        get() = prefs.getBoolean(KEY_OFFLINE_BIGRAM_PREDICT_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_OFFLINE_BIGRAM_PREDICT_ENABLED, value).apply()

    /** Per-letter normalized tap offsets only; no typed text or raw touch history. */
    var touchCalibration: String
        get() = prefs.getString(KEY_TOUCH_CALIBRATION, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_TOUCH_CALIBRATION, value).apply()

    /**
     * True when this install was updated after it was first installed (not a fresh install).
     * The starter-rule seed uses it to tell an emptied old install from a new one (#231 nit 3).
     */
    val isUpgradedInstall: Boolean
        get() = runCatching {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            info.lastUpdateTime > info.firstInstallTime
        }.getOrDefault(false)

    /** The starter auto-correct rules were seeded once; never re-seed (KEYBOARD-047). */
    var isCorrectionsSeeded: Boolean
        get() = prefs.getBoolean(KEY_CORRECTIONS_SEEDED, false)
        set(value) = prefs.edit().putBoolean(KEY_CORRECTIONS_SEEDED, value).apply()

    var isOfflineMode: Boolean
        get() = prefs.getBoolean(KEY_OFFLINE_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_OFFLINE_MODE, value).apply()

    var isSwipeEnabled: Boolean
        get() = prefs.getBoolean(KEY_SWIPE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SWIPE_ENABLED, value).apply()

    var isAutoCapitalizeEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAPITALIZE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAPITALIZE, value).apply()

    /** KEYBOARD-011: fix clear typos on space. On by default (Keith, 2026-10-08 21:24 PT). */
    var isAutoFixOnSpace: Boolean
        get() = prefs.getBoolean(KEY_AUTO_FIX, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_FIX, value).apply()

    /** Words whose auto-fix the user undid twice; they are never auto-fixed again. */
    var autoFixNeverWords: Set<String>
        get() = prefs.getStringSet(KEY_AUTO_FIX_NEVER, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet(KEY_AUTO_FIX_NEVER, value.toSet()).apply()

    /**
     * Proof of Thought (docs/superpowers/specs/2026-11-28-proof-of-thought-design.md):
     * the keyboard keeps a memory-only record of where each character came from.
     * Off by default; never runs in sensitive fields.
     */
    var isProofOfThoughtEnabled: Boolean
        get() = prefs.getBoolean(KEY_PROOF_OF_THOUGHT, false)
        set(value) = prefs.edit().putBoolean(KEY_PROOF_OF_THOUGHT, value).apply()

    /** Haggle mode suggestions. Off by default; suggestions only, never inserts or sends. */
    var isHaggleModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAGGLE_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_HAGGLE_MODE, value).apply()

    /** Flip median-sold cache JSON imported by the user (see [HaggleAdvisor]). Never fetched. */
    var hagglePriceCache: String
        get() = prefs.getString(KEY_HAGGLE_CACHE, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_HAGGLE_CACHE, value).apply()
    /** Tone mirror hint on Keith's own drafts. Off by default (opt-in). */
    var isToneMirrorOutgoing: Boolean
        get() = prefs.getBoolean(KEY_TONE_MIRROR_OUTGOING, false)
        set(value) = prefs.edit().putBoolean(KEY_TONE_MIRROR_OUTGOING, value).apply()

    /** Pressure-language flags on incoming messages. Off by default; reads only already-gated incoming text. */
    var isToneMirrorIncoming: Boolean
        get() = prefs.getBoolean(KEY_TONE_MIRROR_INCOMING, false)
        set(value) = prefs.edit().putBoolean(KEY_TONE_MIRROR_INCOMING, value).apply()
    /** Curated project glossary text (one term per line); see [ProjectGlossary]. Never filled from typing. */
    var projectGlossary: String
        get() = prefs.getString(KEY_PROJECT_GLOSSARY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_PROJECT_GLOSSARY, value).apply()

    var isNumberRowEnabled: Boolean
        get() = prefs.getBoolean(KEY_NUMBER_ROW, true)
        set(value) = prefs.edit().putBoolean(KEY_NUMBER_ROW, value).apply()

    var isTerminalRowEnabled: Boolean
        get() = prefs.getBoolean(KEY_TERMINAL_ROW, false)
        set(value) = prefs.edit().putBoolean(KEY_TERMINAL_ROW, value).apply()

    /** Multiplier on the base key height; see KEY_SIZE_PRESETS. */
    var keyHeightScale: Float
        get() = prefs.getFloat(KEY_KEY_HEIGHT_SCALE, DEFAULT_KEY_HEIGHT_SCALE)
        set(value) = prefs.edit().putFloat(KEY_KEY_HEIGHT_SCALE, value).apply()

    /** Background grammar checking sends drafts to the cloud, so it is opt-in. */
    var isProofreadEnabled: Boolean
        get() = prefs.getBoolean(KEY_PROOFREAD, false)
        set(value) = prefs.edit().putBoolean(KEY_PROOFREAD, value).apply()

    var isLearningPaused: Boolean
        get() = prefs.getBoolean(KEY_LEARNING_PAUSED, false)
        set(value) = prefs.edit().putBoolean(KEY_LEARNING_PAUSED, value).apply()

    /** LAB-015: typing rhythm is behavioural data, so capture is opt-in (default false). */
    var isProsodyCaptureEnabled: Boolean
        get() = prefs.getBoolean(KEY_PROSODY_CAPTURE, false)
        set(value) = prefs.edit().putBoolean(KEY_PROSODY_CAPTURE, value).apply()

    var isHapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTICS, value).apply()

    /** Voice-lock: AI rewrite/compose/continue must preserve the user's own phrasing. */
    var isVoiceLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_VOICE_LOCK, value).apply()

    /** Send-guard: pause the Send action once when a draft reads hostile. Opt-in. */
    var isSendGuardEnabled: Boolean
        get() = prefs.getBoolean(KEY_SEND_GUARD, false)
        set(value) = prefs.edit().putBoolean(KEY_SEND_GUARD, value).apply()

    /** Show where/what and ask before an AI result is written into the field. Opt-in. */
    var isAiApplyConfirmEnabled: Boolean
        get() = prefs.getBoolean(KEY_AI_APPLY_CONFIRM, false)
        set(value) = prefs.edit().putBoolean(KEY_AI_APPLY_CONFIRM, value).apply()

    /** Allow the Gemma 4 E2B download over a metered (cellular) network. Default off (Wi-Fi only). */
    var isLocalGemmaCellularAllowed: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_GEMMA_CELLULAR, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCAL_GEMMA_CELLULAR, value).apply()

    /** User has been shown the model size and agreed to download it. */
    var isLocalGemmaSizeAcknowledged: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_GEMMA_SIZE_ACK, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCAL_GEMMA_SIZE_ACK, value).apply()

    /**
     * Whether notes saved from the keyboard may sync off the phone (to the
     * user's Supabase, via the context service). Off: notes are logged as
     * PRIVATE and never leave the device. Opt-in.
     */
    var isSyncNotesToCloud: Boolean
        get() = prefs.getBoolean(KEY_SYNC_NOTES_TO_CLOUD, false)
        set(value) = prefs.edit().putBoolean(KEY_SYNC_NOTES_TO_CLOUD, value).apply()

    /** "System", "Light", or "Dark" — pins the keyboard palette independent of the OS. */
    var themeOverride: String
        get() = prefs.getString(KEY_THEME_OVERRIDE, "System") ?: "System"
        set(value) = prefs.edit().putString(KEY_THEME_OVERRIDE, value).apply()

    var persona: String
        get() = prefs.getString(KEY_PERSONA, "Match my history") ?: "Match my history"
        set(value) = prefs.edit().putString(KEY_PERSONA, value).apply()

    var sourceLanguage: String
        get() = prefs.getString(KEY_SOURCE_LANG, "English") ?: "English"
        set(value) = prefs.edit().putString(KEY_SOURCE_LANG, value).apply()

    var targetLanguage: String
        get() = prefs.getString(KEY_TARGET_LANG, "Spanish") ?: "Spanish"
        set(value) = prefs.edit().putString(KEY_TARGET_LANG, value).apply()

    var logRetentionDays: Int
        get() = prefs.getInt(KEY_LOG_RETENTION_DAYS, 30)
        set(value) = prefs.edit().putInt(KEY_LOG_RETENTION_DAYS, value).apply()

    /** Clipboard history is disabled until the user explicitly opts in. */
    var isClipboardHistoryEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_HISTORY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_CLIPBOARD_HISTORY_ENABLED, value).apply()

    /** Pause preserves existing clips while blocking new foreground capture. */
    var isClipboardHistoryPaused: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_HISTORY_PAUSED, false)
        set(value) = prefs.edit().putBoolean(KEY_CLIPBOARD_HISTORY_PAUSED, value).apply()

    /**
     * When clipboard history was last deleted from or cleared (System.currentTimeMillis()).
     * Content-free: no text or hash of any clip. See ClipboardCutoff (#231 review).
     * Written with commit() so a delete's cutoff survives the process dying right after.
     */
    var clipboardClearedAt: Long
        get() = prefs.getLong(KEY_CLIPBOARD_CLEARED_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_CLIPBOARD_CLEARED_AT, value).commit() }

    /** After a clear, skip clips that carry no copy time until the system clipboard changes. */
    var clipboardSkipUntimestamped: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_SKIP_UNTIMESTAMPED, false)
        set(value) { prefs.edit().putBoolean(KEY_CLIPBOARD_SKIP_UNTIMESTAMPED, value).commit() }

    var clipboardRetentionDays: Int
        get() = prefs.getInt(
            KEY_CLIPBOARD_RETENTION_DAYS,
            ClipboardHistoryLimits.DEFAULT_RETENTION_DAYS
        ).coerceIn(
            ClipboardHistoryLimits.MIN_RETENTION_DAYS,
            ClipboardHistoryLimits.MAX_RETENTION_DAYS
        )
        set(value) = prefs.edit().putInt(
            KEY_CLIPBOARD_RETENTION_DAYS,
            value.coerceIn(
                ClipboardHistoryLimits.MIN_RETENTION_DAYS,
                ClipboardHistoryLimits.MAX_RETENTION_DAYS
            )
        ).apply()

    // --- Local usage statistics (never leave the device) ---

    var statAutoCorrections: Int
        get() = prefs.getInt(KEY_STAT_AUTOCORRECTIONS, 0)
        set(value) = prefs.edit().putInt(KEY_STAT_AUTOCORRECTIONS, value).apply()

    var statSwipeWords: Int
        get() = prefs.getInt(KEY_STAT_SWIPE_WORDS, 0)
        set(value) = prefs.edit().putInt(KEY_STAT_SWIPE_WORDS, value).apply()

    var statAiApplies: Int
        get() = prefs.getInt(KEY_STAT_AI_APPLIES, 0)
        set(value) = prefs.edit().putInt(KEY_STAT_AI_APPLIES, value).apply()

    var statShortcutExpansions: Int
        get() = prefs.getInt(KEY_STAT_SHORTCUT_EXPANSIONS, 0)
        set(value) = prefs.edit().putInt(KEY_STAT_SHORTCUT_EXPANSIONS, value).apply()

    var isMasteryEnabled: Boolean
        get() = prefs.getBoolean(KEY_MASTERY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MASTERY_ENABLED, value).apply()

    var masteryState: String
        get() = prefs.getString(KEY_MASTERY_STATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_MASTERY_STATE, value).apply()

    /** Companion-app-only cosmetic visibility; it has no effect on the IME. */
    var isMasteryCompanionVisible: Boolean
        get() = prefs.getBoolean(KEY_MASTERY_COMPANION_VISIBLE, true)
        set(value) = prefs.edit().putBoolean(KEY_MASTERY_COMPANION_VISIBLE, value).apply()

    /** Selected cosmetic aura. Locked or unknown IDs safely fall back in the UI. */
    var masteryAura: String
        get() = prefs.getString(KEY_MASTERY_AURA, "starlight") ?: "starlight"
        set(value) = prefs.edit().putString(KEY_MASTERY_AURA, value).apply()

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }
}
