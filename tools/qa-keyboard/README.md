# QA-ART-03A: real IME baseline (synthetic emulator only)

This is a QA-only pilot, not an ARTEMIS task, a release artifact, or proof of Pixel typing performance. It preserves the known-good Grim memory test as a separate independent baseline. No app source, existing signing keys, model, privacy logic or Android permissions are changed.

## Evidence identities

- Source `9a5056fb5517d21227cf03635083866f69a5800d`, [push run 52171571967](https://github.com/Daddymean/Agentickeyboard/actions/runs/52171571967), APK artifact 18001402531.
- ZIP SHA-256 `127aba35150cbd491a1a51fdf9ec3c20acd39d98bbd926c9cd10bea9e9d16b42`; embedded manifest commit and APK digest independently checked. APK SHA-256 `9b1fc91bac17499c2cb69c72a5cabd4c0df2e8ed1f5bdc1b7ef161b20ea8a257`, 120,415,122 bytes; native x86_64 libraries confirmed. Never substitute an artifact silently.
- Fixture app `com.ghost.keyboardlab.synthetic` is built with API 35 SDK tools, Java and the platform instrumentation API, without Gradle/third-party testing frameworks; signed with a freshly generated throwaway fixture key. It is not shipped, installed on a real phone, or persisted. No context-app APK is needed because its wider collection/sync surface is unrelated to this synthetic input test.

## One independent real device test

The standard public Ubuntu runner creates a fresh API35 AOSP x86_64 emulator in its own network namespace (loopback only, no provider keys/remote ADB); verify serial, AVD identity, kernel and API, zero third-party packages, exact seed and fixture digests after install, exact IME selection, and only the two expected packages. The instrumentation fixture opens a native EditText containing fixed prefix `x ` to avoid sentence capitalization. It finds exact semantic key labels only inside the installed IME's accessibility window and injects touchscreen down/up events at their bounds. It checks the actual EditText value on the main thread, not a model's answer or keyboard suggestion text:

1. `x ` is ready, exact IME visible.
2. Tap e,y,b,o,a,r,d; verify each prefix and final `x eyboard`. Negative control: no correction before Space.
3. Tap Space and independently verify `x keyboard `.
4. Negative control: without backspace, original typo has not been restored.
5. Tap backspace and independently verify `x eyboard ` (the implementation intentionally preserves the trailing space).

The observer uses the fixture's buffer as ground truth; no adb input-text bypass, screenshots, editor content, hierarchy or raw instrumentation output are uploaded. Enabling an IME occurs only on the disposable AVD. No model, new cloud service, real user data, physical device or new runtime dependency.

CI success requires the exact ordered instrumentation assertions and result code. Failure is reported by stage and exception class only; no app or security gate is relaxed to make a result pass. A positive result is limited to x86 emulator behavior; battery, real-world speed, layout variants, sensitive editors, clipboard and AICore are still separate. ARTEMIS full engine remains HOLD pending read-only import/capture security review. Use this deterministic oracle as the independent checker for any later ARTEMIS run. Do not merge or release on this pilot alone.

## Finding keys in the pinned keyboard

With the pinned APK's Compose 1.12.1, a key's clickable parent is exposed as
android.view.View; the Button role is moved to a separate empty child.
The keyboard's enlarged letter touch targets also cause Compose accessibility
pruning to remove most letter labels from the accessibility tree. When an exact
label lookup fails, the fixture recognizes the pinned QWERTY layout from the
live IME accessibility nodes: three letter rows, the Shift and Backspace
anchors, and the command row containing ?123, Space, and Enter. It checks
every remaining letter label, rejects uppercase layouts for lowercase input,
and derives tap centers from the live rows. Missing or inconsistent layouts
fail closed, and duplicate matches remain ambiguous. Every tap is still checked
against the independent editor buffer. This fallback is for the pinned APK;
fixing the keyboard's own accessibility labels is a separate app change.

The pinned keyboard's bottom command row overlaps the system navigation
controls. The disposable emulator enables and verifies gesture navigation
before selecting the IME, so the center of the Space key does not hit a
three-button Home control. The fixture also gives the keyboard time to load
its dictionary before typing. This setup applies only to the disposable AVD.
