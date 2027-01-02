# Agentic Keyboard (Lumina AI Keyboard)

An Android custom keyboard (IME) built with Jetpack Compose that pairs a
standard QWERTY layout with Gemini-powered writing assistance and a fully
on-device personalization engine.

## Features

### AI writing tools (Gemini)
- **Fix Grammar** — corrects spelling/grammar and explains what changed; one tap to apply.
- **Proofread as you type** (opt-in) — a debounced background grammar check surfaces a one-tap fix chip while you write.
- **Compose** — type an instruction ("tell her I'll be 20 min late, apologetic") and get the actual message drafted in your voice.
- **Rewrite** — restyles your draft to match your selected persona; long-press the chip to cycle personas from the keyboard.
- **Continue** — extends your draft mid-thought in your own style.
- **Summarize** — condenses long text into 1–2 sentences.
- **Translate** — translates between configurable source/target languages.
- **Analyze Tone** — detects sentiment/tone with actionable tips plus tone-matched emoji you can insert with a tap.
- **Smart Replies** — three context-aware responses at three lengths (short / medium / detailed).
- **Clipboard intelligence** — tap 📋 to paste, translate, summarize, explain in plain language, or generate replies to whatever you just copied (e.g. the message you're answering).

Every request is enriched with a locally computed personalization context
(your dominant tone and most-used vocabulary), repeated identical requests are
served from an in-memory cache, and starting a new action cancels the one in
flight.

### On-device intelligence (works offline)
- **Swipe-to-type** backed by a 10,000-word frequency-ranked dictionary plus your personal vocabulary, with a live gesture trail and word preview.
- **Smart space bar** — committing a word with space expands shortcut templates (`omw` → "On my way! Running late."), applies learned typo corrections, and feeds vocabulary learning. Double-tap space inserts a period.
- **Auto-correction undo** — backspace right after a correction restores what you typed; reverting the same rule twice deletes it.
- **Learned auto-corrections** — typo→fix rules are extracted automatically whenever the AI corrects your grammar, then applied locally as you type.
- **Next-word prediction** — an on-device bigram model learns your word pairs and predicts the next word after each space.
- **Prefix predictions** built from your own most-frequent words.
- **Per-app personas** — the keyboard remembers which persona you use in each app (Professional in email, Casual in chat).
- **Shortcut templates** — user-defined abbreviations that expand to full phrases.
- **Command gestures** — diagonal swipes over the keyboard trigger Translate / Summarize / Tone / Expand; horizontal swipes are Space/Backspace.
- **Typing mechanics** — auto-capitalization at sentence starts, one-shot shift with double-tap caps lock, long-press accents (é, ñ, ü…) and punctuation variants, hold-to-repeat backspace, slide-on-space cursor control, optional number row, and a mic key that hands off to your voice IME.

### Privacy
- **Password fields are detected automatically** — AI features, logging, and learning all shut off in secure fields.
- **Offline mode toggle** blocks all cloud calls; local fallbacks keep the tools functional. The toggle (and all settings) persist across restarts.
- **Always-on cloud request redaction** — every string value in the outgoing Gemini request is sanitized immediately before transmission (the JSON stays valid), replacing labelled secrets (`password=`, `api_key:`) and bare credential tokens (private keys, `Bearer`, JWT, Google API/OAuth, GitHub classic and fine-grained, GitLab, Slack, Stripe, OpenAI and AWS keys), emails, phone numbers, financial identifiers, SSNs, IP addresses, URLs, and long numeric IDs with neutral markers.
- **Pause learning** — an incognito switch for the personalization engine: stops vocabulary, word-pair and correction learning, and stops grammar fix and tone check from saving to the writing log.
- **Data retention** — writing logs auto-expire after 7/30/90 days (your choice).
- **Cloud backup and device transfer disabled** — your typing history never leaves the device via Android cloud backup or phone-to-phone transfer (all data domains are excluded in `data_extraction_rules.xml` and `backup_rules.xml`).
- **No request logging in release builds**; the API key is sent as a header and redacted from debug logs.
- **Style Hub export & import** — serialize your personalization model to JSON (or Base64) with optional redaction of emails, phone numbers, financial numbers, IPs, URLs, and numeric IDs, then restore it on another device.
- **Usage dashboard** — on-device stats for auto-fixes, swipes, AI applies, and shortcut expansions.

## Project layout

```
app/src/main/java/io/github/daddymean/agentickeyboard/
├── AgenticKeyboardApplication.kt   # App singleton exposing the Room repository
├── MainActivity.kt                 # Companion app host; its tabs are in PlaygroundTab.kt,
│                                   #   ShortcutsTab.kt, ExportTab.kt (Style Hub) and SetupTab.kt
├── service/AgenticKeyboardService.kt  # The InputMethodService hosting the Compose keyboard
├── ui/
│   ├── AgenticKeyboardLayout.kt    # Keyboard UI: keys, AI shelf, gestures, swipe-to-type
│   └── KeyboardViewModel.kt        # State + AI orchestration + on-device learning
├── network/
│   ├── RetrofitClient.kt           # Gemini API client
│   └── CloudRedactionInterceptor.kt # Last-mile outbound privacy guard
├── db/DatabaseModels.kt            # Room entities, DAOs, repository
└── util/
    ├── CloudTextSanitizer.kt        # Pure-JVM sensitive-value redaction
    ├── SwipeToTypeEngine.kt        # Path-matching swipe decoder
    └── PersonalModelSerializer.kt  # Privacy-aware personalization export
```

## Run locally

**Prerequisites:** [Android Studio](https://developer.android.com/studio)

1. Open the project directory in Android Studio.
2. Run the `app` configuration on an emulator or device.
3. For the cloud AI actions, paste your
   [Gemini API key](https://aistudio.google.com/apikey) into the key card in the
   app. It is stored encrypted with the Android Keystore on the device. No key is
   ever read from a file or compiled into the app; without one the app uses its
   offline fallbacks.

Without Android Studio (Linux, cloud sessions): `tools/cloud-gradle.sh assembleDebug`
installs the Android SDK on first use and builds the APK.

### Enable the keyboard
1. In the app, open the **Setup Guide** tab and tap *Open System Keyboards*
   (or go to Settings → System → Languages & input → On-screen keyboard).
2. Enable **Agentic Keyboard**, then switch to it via the input-method picker.

### Install a beta build without Android Studio

Every **Android Build** run uploads an installable debug APK, so a build can be
tested on a real device without a local toolchain:

1. Open the [Actions tab](https://github.com/Daddymean/Agentickeyboard/actions),
   pick the latest green **Android Build** run, and download the `app-debug`
   artifact (or `app-release` from a run on `main`, once release signing is set
   up below).
2. Unzip it, then either `adb install -r app-debug.apk` or copy the APK to the
   device and open it (allow installs from unknown sources).
3. Enable the keyboard as above.

An `app-release-unsigned` artifact cannot be installed: Android rejects
unsigned APKs. It only proves the R8 release build compiles.

### CI signing keys (repository secrets)

Add these under **Settings → Secrets and variables → Actions → New repository
secret**. Without them CI still builds an unsigned release APK.

**Debug key**: `debug.keystore` is committed at the repo root (public default
passwords `android`, alias `androiddebugkey`; SHA-256
`43:34:53:4D:…:B4:34:14`), so every `app-debug` — CI or local — is signed with
the same key and installs over the previous one. It is a debug key, not a
secret: anyone with the repo can sign a build that updates a debug install,
never a release install. To use a different key, set a `DEBUG_KEYSTORE_BASE64`
secret (`base64 -w0 debug.keystore`); CI then overwrites the committed file.

**Release (upload) key**: makes runs on `main` publish a signed `app-release`
artifact. It is never exposed to pull-request builds, because those run the
PR branch's own build scripts; PR runs keep producing `app-release-unsigned`.

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | `base64 -w0 my-upload-key.jks` |
| `RELEASE_STORE_PASSWORD` | keystore password |
| `RELEASE_KEY_PASSWORD` | key password |
| `RELEASE_KEY_ALIAS` | key alias (optional; defaults to `upload`) |

Each run's **Show APK signing certificates** step prints the SHA-256 of the
key that signed each APK. A build installs over an earlier one only if the
digests match. An APK signed with the upload key will not update a copy
installed from Google Play, which re-signs with Google's app signing key.

No build carries a Gemini API key. Until one is entered in the app, cloud AI
actions fall back to their offline equivalents.

## Testing

Unit tests (Robolectric, Roborazzi screenshots, and plain JUnit) live in
`app/src/test`:

```bash
./gradlew testDebugUnitTest
```

Covered areas: cloud request redaction, privacy-aware export, JSON integrity,
swipe-to-type decoding, keyboard layout screenshots, and how the keyboard sizes
itself to portrait, landscape and split-screen windows.

## License

Licensed under [Apache-2.0](LICENSE), except for third-party and separately marked components described in [NOTICE](NOTICE).
