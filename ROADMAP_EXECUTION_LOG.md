# Roadmap Execution Log — Cross-Project Roadmap (Dec 29, 2026)

- **Repository:** `Daddymean/Agentickeyboard`
- **Branch:** `roadmap/cross-project-dec29`
- **Base `origin/main` SHA:** `9a5056fb5517d21227cf03635083866f69a5800d`
- **Initialized (UTC):** `2026-12-29T20:38:30Z`

## Pre-Settled Architectural Decisions & Guardrails

1. **Decision 1 — Watch Radio Boundary:** Keep `Alterego/firmware/watch-esp32s3` BLE-only by default (preserving LE SC single-bond + NVS scope-hold guards in `ble_gatt_server.c` and `firmware/watch-esp32s3/README.md`). Gate Wi-Fi/IP features (`openai-live-esp32` WebRTC peer, `slate` HTTP/WS direct push) behind explicit Kconfig flags defaulting to `=n`, and feed `slate` declarative JSON cards over the existing encrypted BLE downlink (`7b6a0003`) as the default watch transport.
2. **Decision 2 — License Boundary:** Strict OSI MIT / Apache-2.0 / BSD-3-Clause only. Do not copy `bellbird/app/` (PolyForm Noncommercial 1.0.0), do not link `espressif/esp_audio_codec` (Espressif Modified MIT field-of-use restriction), skip `Sylkron/wifi_wx.c` (Open-Meteo CC BY 4.0), and verify font licenses (SIL OFL 1.1) before copying any font files.
3. **Decision 3 — Alterego TTS Mode:** Keep offline local TTS as the default zero-cloud voice output engine in `TtsManager.kt` (no automatic cloud Gemini TTS calls in offline/default mode); keep Android `TextToSpeech` fallback behind a clean interface until `.bbpack` Ming 3.0 weights are staged on device.
4. **Decision 4 — VM vs. Windows-Host Scope:** Execute everything buildable/verifiable in this Linux VM (Gradle builds/unit tests, `gcc` host tests, Linux LVGL sim, pinned ESP-IDF `v5.5.2` builds + `idf.py size-components`, Python/Rust CLI hooks, and ARTEMIS script authoring). Do not fake physical Pixel 10 Pro ADB runs, physical Waveshare bench flashing, or local Windows/ZFS Sovereign Soul (`pdfctx`) runs — emit ready-to-run scripts and a Windows verification checklist below.

### Hard Guardrails
- Zero commits, pushes, or force-pushes to `main`/`master`.
- One roadmap item per atomic commit with provenance (`THIRD_PARTY_NOTICES.md` / `NOTICE` + commit message URL, SHA, license). Every `Agentickeyboard` commit ends with `Agent: antigravity (remote-vm)`.
- One engine per role (one on-device ASR = Parakeet LiteRT NPU, strictly no Whisper; one local TTS = Bellbird Ming 3.0 NPU / system fallback; one SQLite memory engine; one LVGL 9 stack).
- Privacy: never learn from or store text from password, incognito/`noPersonalizedLearning`, or sensitive fields; AI twin data on-device only; zero telemetry.
- No autonomous prompt self-rewriting on Gemini Nano or unattended agent skill self-installation.

## Wave 0 — Workspace, Toolchain & Baseline Verification

### Mounted Repositories
| Repository | Local Path | Status | Branch | Base `origin/main` SHA |
| --- | --- | --- | --- | --- |
| `Daddymean/Alterego` | `/home/antigravity/Daddymean/Alterego` | mounted, writable | `roadmap/cross-project-dec29` | `a154a853a9b30ae538c3fb77e0ec22b787400a97` |
| `Daddymean/Agentickeyboard` | `/home/antigravity/Daddymean/Agentickeyboard` | mounted, writable | `roadmap/cross-project-dec29` | `9a5056fb5517d21227cf03635083866f69a5800d` |
| `Daddymean/keithpod-flasher` | `/home/antigravity/Daddymean/keithpod-flasher` | mounted, writable | `roadmap/cross-project-dec29` | `96ffae29d97112923b37213748d6c36a5e43e402` |
| `Daddymean/Nexus-Bridge` | `/home/antigravity/Daddymean/Nexus-Bridge` | mounted, writable | `roadmap/cross-project-dec29` | `59d11caa884d68f45c32c3c3ca30da6e8b847e63` |

*(Also mounted in workspace, untouched: `Daddymean/Agentickeyboard-lab`, `Daddymean/cross-platform-llm-client`.)*

### Toolchain Audit (Linux VM)
- **Installed & verified:** JDK `21.0.13.0.3`, Android SDK (`/opt/android-sdk`: `platforms;android-34`, `35`, `36`, `36.1`, `37.2`; `build-tools;33.0.2`, `34.0.0`, `35.0.0`, `36.0.0`, `37.0.0`; `platform-tools` `37.0.1`), GCC `13.3.0`, CMake, Ninja, `ccache`, Python `3.12.16`, `uv`, `pytest`, Rust `1.100.0` (`x86_64-unknown-linux-gnu`), Node 22, `gh` (`Daddymean`), `libpng-dev`, ~85 GB free disk.
- **Deferred prerequisites (install before later waves):**
  - **Before Wave 2 (`Alterego` Bellbird Rust/C++ NPU):** Android NDK (`ndk;27.2.12479018`) + Rust `aarch64-linux-android` target (`rustup target add aarch64-linux-android`).
  - **Before Wave 3 (`Alterego` ESP32-S3 Watch):** Pinned ESP-IDF `v5.5.2` (commit `30aaf64524299d3bde422ca9a2848090d1bc5d0f`, matching `.github/workflows/watch-hold-verification.yml`) + `esp32s3` toolchain, and `libsdl2-dev` for Linux LVGL desktop/CI simulator (`tools/watch-hud-sim` and `beecord` virtual sim).
- **Non-blocking notes:** `kotlinc` not on `PATH`; Slack `#agent-board` plugin not connected in this VM; `pio` absent.

### Baseline Verification (`Daddymean/Agentickeyboard`)

| UTC Timestamp | Command | Exit Code | Result Summary |
| --- | --- | --- | --- |
| `2026-12-29T20:38:30Z` | `python3 -m unittest discover -s tools/tests -v` | `0` | `Ran 41 tests in 10.427s` — `OK` |
| `2026-12-29T21:09:08Z`–`21:15:49Z` | `CLOUD_GRADLE_ATTEMPTS=5 bash tools/cloud-gradle.sh --no-daemon assembleDebug` | `0` | `BUILD SUCCESSFUL in 6m 36s` (`:app`, `:core`, `:context-app`, `:callscreen`; 141 actionable tasks: 132 executed, 9 from cache) |
| `2026-12-29T21:15:57Z`–`21:25:47Z` | `CLOUD_GRADLE_ATTEMPTS=1 bash tools/cloud-gradle.sh --no-daemon testDebugUnitTest --continue` | `-1` (10m wall timeout in `:app:testDebugUnitTest`) | `:callscreen`: **10/10 passed**; `:core`: **32/34 passed** (2 failed on SDK 14 Robolectric HTTP 429); `:context-app`: **106/112 passed** (6 failed on SDK 14 Robolectric HTTP 429); `:app`: compiled and hit Robolectric HTTP 429 on 9 visible classes (`AppStartupOffMainThreadTest`, `ExampleRobolectricTest`, `KeystrokePathBenchmark`, `Lab023BreakdownBenchmark`, `Lab023NextWordsProbe`, `LearningWriteBenchmark`, `AppDatabaseMigrationTest`, `KeyboardSensitiveGuardTest`, `HaggleAdvisorTest`) before 10m wall timeout (XMLs not flushed). |

### External VM Blocker Note — Robolectric Android SDK Jars
- Maven Central (`repo1.maven.org`) is returning `HTTP 429` (`Retry-After: 76087`s, ~21h) on `org.robolectric:android-all-instrumented:14-robolectric-10818077-i7.jar` and `15-robolectric-14663667-2-i7.jar` (used by Robolectric 4.18 in `Agentickeyboard`) due to shared cloud egress IP quota.
- `maven-central.storage-download.googleapis.com` returns `HTTP 403` (`Forbidden by Agent Access Policy`).
- Exact base SHA `9a5056fb5517d21227cf03635083866f69a5800d` is confirmed green on GitHub Actions (`android-build.yml`, run `52171571967`). No test `@Config` annotations were modified.

## Wave 2B — P1 Android (Agentickeyboard: Single-Engine Parakeet Dictation + Punct + Tensor G5 Dispatch)

### Atomic Commit (`roadmap/cross-project-dec29`)
- **`03e9a333e1c701755cf3537f2e2056dcda40a847`** — `feat(dictation): add single-engine Parakeet LiteRT NPU dictation and Punct restorer`
  - Upstreams:
    - `https://github.com/getdictus/dictus-android` @ `991a2c60f6db7fcf39c83eda9df1f6d9c170858c` (`MIT`; strictly `core/`, `service/`, `asr/ParakeetWindows.kt` — zero `whisper/`).
    - `https://github.com/ultrapg/OpenFlow` @ `e5a8b3e53c2766a66c6c783e17470693965f8368` (`Apache-2.0`; Tensor G5 `SDK_INT >= 37` gate with Android 16 SDK 36 fallback, non-generative Punct punctuation/casing restorer — zero Qualcomm QNN/Hexagon, `ai.desertant:*`, ONNX Runtime, or Whisper).
  - Google Maven deps (`implementation` under Kotlin `2.4.21`): `com.google.ai.edge.litert:litert:2.4.2`, `com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.4.2` alongside existing `litertlm-android:0.19.1`; R8 keep rules added in `app/proguard-rules.pro`.
  - Guardrails enforced: `EditorPrivacy.isSensitiveEditor`, `privateImeOptions` `nm`/`noMicrophoneKey`, call guard, permission check, staged model check, zeroed PCM buffers, `SafeLog`-only logging, zero new Android permissions (`RECORD_AUDIO` stays declared once and requested only in `JournalActivity`), zero telemetry, `TwinCloudIsolationTest` intact.
  - Settings default: `KEY_OFFLINE_DICTATION_ENABLED = false` until Parakeet weights are staged; `KEY_DICTATION_PUNCTUATION_ENABLED = true`.
  - Recorded in `NOTICE`, `docs/DECISIONS.md`, and `docs/REPO_MAP.md`.

### Verification Log (Wave 2B)

| UTC Timestamp | Command | Exit Code | Result Summary |
| --- | --- | --- | --- |
| `2026-12-30T02:53:19Z`–`02:53:31Z` | `python3 -m unittest discover -s tools/tests -v` | `0` | `Ran 41 tests in 11.425s` — `OK` |
| `2026-12-30T02:53:04Z`–`02:58:18Z` | `CLOUD_GRADLE_ATTEMPTS=5 bash tools/cloud-gradle.sh --no-daemon assembleDebug` + `unzip -l app/build/outputs/apk/debug/app-debug.apk \| rg 'libLiteRt\|liblitert'` | `0` | `BUILD SUCCESSFUL in 5m 13s` (`:app`, `:core`, `:context-app`, `:callscreen`; 141 actionable tasks); APK packages `libLiteRt.so`, `libLiteRtCompilerPlugin_google_tensor.so`, `libLiteRtDispatch_GoogleTensor.so`, `liblitert_jni.so`, `liblitertlm_jni.so` |
| `2026-12-30T02:58:24Z`–`03:00:28Z` | Targeted `:app:testDebugUnitTest` (`dictation.*`, `LiteRtWrappersTest`, `TwinCloudIsolationTest`, `JournalManifestGuardTest`, `SafeLogGuardTest`, `EditorPrivacyTest`, `EditorPrivacyTerminalTest`) + `:callscreen:testDebugUnitTest` | `1` | `33/34` passed; `1` comment false-positive in `DictationPrivacyAndLifecycleTest` (matched exclusion comment in `TensorNpuDispatch.kt`) — fixed by stripping comments before scanning |
| `2026-12-30T03:00:50Z`–`03:01:17Z` | Re-run targeted `:app:testDebugUnitTest` + `:callscreen:testDebugUnitTest` | `0` | `BUILD SUCCESSFUL in 26s`; `:app` `34/34` (`DictationPrivacyAndLifecycleTest` `4/4`, `ParakeetAndPunctuationTest` `3/3`, `LiteRtWrappersTest` `3/3`, `JournalManifestGuardTest` `3/3`, `TwinCloudIsolationTest` `4/4`, `EditorPrivacyTerminalTest` `7/7`, `EditorPrivacyTest` `7/7`, `SafeLogGuardTest` `3/3`), `:callscreen` `10/10` (`0 skipped, 0 failures, 0 errors`) |

*(Deferred per user confirmation `1`: full Robolectric SDK 34/35 test classes blocked by external Maven Central HTTP 429 in this VM; run on CI or after quota window.)*

## Wave 4B — P2 Offline Prediction & Contextual Glide Rescoring (`wasi-master/wmkeyboard`)

- **Atomic Commit:**
  - `977c33f94a1b77dbafe7b3bf18ce46e2fb66738f` — `feat(predict): add privacy-gated offline bigram prediction and glide rescoring`
    - Upstream: `https://github.com/wasi-master/wmkeyboard` @ `27134bd877074e843522bd6e678c75bf05fda596` (`MIT`; strictly zero `futo-swipe` weights, dictionaries, or code copied).
    - Added `app/.../util/OfflineNextWordPredictor.kt` (sentence openers, compact offline English bigrams, bounded LRU in-memory personal bigram transitions, and gesture turning-point inflection + bigram-prior glide shortlist rescoring) + non-breaking `SwipeToTypeEngine.getContextualSwipeMatches` / `getBestContextualSwipeWord` + `OfflineNextWordPredictorTest.kt`.
    - Privacy & invariants: every call re-checks `EditorPrivacy.isSensitiveEditor` (password, OTP/card hints, `IME_FLAG_NO_PERSONALIZED_LEARNING`, `privateImeOptions` `noPersonalizedLearning`, `TYPE_NULL` / terminal packages), `observePair` honours `learningPaused` and token hygiene (pure alphabetic or contraction words only), legacy `SwipeToTypeEngine` equivalence stays intact, logging routes strictly through `SafeLog`, and `NOTICE`, `docs/DECISIONS.md`, and `docs/REPO_MAP.md` are updated.

### Verification Log (Wave 4B)

| UTC Timestamp | Command | Exit Code | Result Summary |
| --- | --- | --- | --- |
| `2026-12-30T18:38:04Z`–`18:38:14Z` | `python3 -m unittest discover -s tools/tests -v` | `0` | `Ran 41 tests in 10.161s` — `OK` |
| `2026-12-30T18:39:51Z`–`18:40:58Z` | `CLOUD_GRADLE_ATTEMPTS=5 bash tools/cloud-gradle.sh --no-daemon assembleDebug :app:testDebugUnitTest --tests 'io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictorTest' --tests 'io.github.daddymean.agentickeyboard.util.SwipeScoringEquivalenceTest' --tests 'io.github.daddymean.agentickeyboard.util.SwipeBestWordTest' --tests '*SafeLogGuardTest' --tests '*JournalManifestGuardTest' --tests '*TwinCloudIsolationTest' --tests '*PrivacyScrubGuardTest' --tests 'io.github.daddymean.agentickeyboard.dictation.*'` | `0` | `BUILD SUCCESSFUL in 1m 3s` (`154 actionable tasks`; `OfflineNextWordPredictorTest` `7/7`, `SwipeScoringEquivalenceTest`, `SwipeBestWordTest`, `SafeLogGuardTest`, `JournalManifestGuardTest`, `TwinCloudIsolationTest`, `PrivacyScrubGuardTest`, and `dictation.*` all green) |
| `2026-12-30T18:42:28Z`–`18:46:44Z` | `CLOUD_GRADLE_ATTEMPTS=5 bash tools/cloud-gradle.sh --no-daemon :app:lintDebug` | `0` | `BUILD SUCCESSFUL in 4m 15s` (`68 actionable tasks`) |

## Windows-Host Verification Checklist (Decision 4)

- [ ] Physical Pixel 10 Pro ADB / ARTEMIS live smoke runs (Wave 1 scripts; `.aktb` backup/restore, offline dictation, offline bigram/opener prediction & glide rescoring).
- [ ] Physical Pixel 10 Pro on-device Parakeet LiteRT NPU dictation & optional Punct punctuation checks (Wave 2):
  1. Stage single quantized `parakeet_tdt_0.6b_v3_int8.tflite` model (no Whisper weights) into app-private storage, enable `offline_dictation_enabled`, and verify `TensorNpuDispatch.resolveDispatch("laguna", Build.VERSION.SDK_INT)` selects SDK 36 non-precompiled JIT/AoT or GPU/CPU fallback (vs SDK 37+ precompiled).
  2. Verify `DictationPrivacyGate` refuses microphone capture in password, incognito/`noPersonalizedLearning`, OTP, terminal (`com.termux` / `TYPE_NULL`), and `nm`/`noMicrophoneKey` fields, and verify zero disk persistence of raw PCM audio.
  3. Verify `dictation_punctuation_enabled` preserves spoken word count while restoring punctuation and reconciling mid-sentence false periods.
- [ ] Local Windows/ZFS Sovereign Soul (`pdfctx`) verification (Wave 4 blueprint).
- [ ] Physical Waveshare ESP32-S3-Touch-AMOLED-2.06 bench checks (do not flash without explicit approval).
