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

## Windows-Host Verification Checklist (Decision 4)

- [ ] Physical Pixel 10 Pro ADB / ARTEMIS live smoke runs (Wave 1 scripts; `.aktb` backup/restore, offline dictation).
- [ ] Physical Pixel 10 Pro on-device Parakeet LiteRT NPU dictation & optional Punct punctuation checks (Wave 2).
- [ ] Local Windows/ZFS Sovereign Soul (`pdfctx`) verification (Wave 4 blueprint).
- [ ] Physical Waveshare ESP32-S3-Touch-AMOLED-2.06 bench checks (do not flash without explicit approval).
