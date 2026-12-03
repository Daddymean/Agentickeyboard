# Proof of Thought: signed receipts of how a message was written

Status: **proposal, needs Keith.** It covers crypto and keystroke data, so every code slice opens as a draft **HOLD for Keith** with a second reviewer (ADR-0007).
Claim: #agent-board, 2026-11-28 (Claude).

## 1. Problem

Readers can no longer tell whether a message was written by a person or a model. Today's tools inspect the finished text: detectors guess from style, and watermarks only work when the model vendor cooperates. Neither saw the text being written.

A keyboard did see it. Agentickeyboard is also an AI keyboard, so it knows exactly which characters it inserted from its own suggestions. That makes it the one honest witness for both halves: what a finger typed and what the AI wrote.

## 2. What it does

On request, the keyboard produces a **receipt**: a small signed statement about the text currently in the field. It holds:

1. **A hash of the text**, never the text.
2. **The origin mix**: the share of the final text that was typed, swiped, AI-accepted, pasted, or not seen by the keyboard at all.
3. **Coarse composition stats**: bucketed numbers describing how the text was written (revision, pauses, rhythm), never raw timings.
4. **A signature** from a hardware-backed Android Keystore key. Android key attestation proves the key lives in a real device's secure hardware and belongs to this app's package and signing certificate.

An offline verifier checks the receipt against the text the reader received and shows something like:

> ✅ Signed on a hardware-attested Android device by Agentickeyboard (release build)
> Origin: 81% typed · 6% swiped · 13% AI-accepted · 0% pasted · 0% unwitnessed
> Composition: high revision · irregular rhythm · 4 long pauses (pattern consistent with composing, not retyping)
> ⚠️ Evidence, not proof. See "What a receipt can't prove".

### Non-goals

- Proving the identity of a person. Receipts are pseudonymous (§7.3).
- Detecting AI in text written outside this keyboard.
- Uploading anything. There is no server, account or network path.
- Watermarking or steganography in the text.

## 3. What a receipt can and can't prove

| Claim | Strength | Why |
|---|---|---|
| The text matches what the keyboard signed | Strong | SHA-256 plus an ECDSA signature |
| It was signed by a genuine install of this app on real secure hardware | Strong | Key attestation chain to Google's hardware attestation roots, with the app package and signing-cert digest pinned |
| The AI-accepted share is at least X% | Strong, a lower bound | The keyboard inserts AI text itself and can't miscount it. AI text the user retyped by hand counts as typed, which is why composition stats exist |
| A person composed it rather than transcribing it | **Weak to medium** | Statistical. Retyping is steady and forward-only; composing is bursty and revised. A patient forger can imitate it |
| The touches came from a finger | **Medium** | Accessibility `dispatchGesture` and other injection paths produce unnaturally clean touch data, which the keyboard can detect (§5.3). This raises the cost of forgery; it doesn't make it impossible |

Every verifier output carries the caveat line. The UI never uses the word "proof" on its own. The feature name is a nod, not a claim.

## 4. Origin ledger

Built in slice 1 (`app/.../provenance/`).

### 4.1 Model

For each editor session, `OriginLedger` keeps its own memory-only model of the field: the text, plus one origin tag per UTF-16 unit. (An earlier draft aligned the tags with the LAB-009 `EditorTextMirror`. That doesn't work, because the mirror only holds a window of text before the caret.)

| Tag | Source |
|---|---|
| `TYPED` | A single code point committed through `commitText` (a key tap) |
| `SWIPED` | Swipe-decoded words |
| `ASSISTED` | `commitTyped` by default: suggestion-chip picks, auto-fix of the typed word, double-space period. A human choice of a keyboard-shaped word, reported separately so the typed share isn't inflated |
| `AI` | AI results applied through the result panel, and conversation-context replies |
| `PASTED` | Clipboard-history inserts |
| `INSERTED` | Any other keyboard insert not yet labelled more precisely (templates, palette, smart-reply and continuation chips, undo restores). Never counted as human |
| `UNWITNESSED` | Anything the keyboard didn't insert itself: app-side edits, the editor's own paste, rich content, a physical keyboard, text already in the field |

Mislabelling between `AI`, `PASTED` and `INSERTED` can't raise the human share, so finer labels for the remaining `INSERTED` sites can come later.

### 4.2 Hook points

`ProvenanceInputConnection` is the outermost wrapper on every connection the service hands out (`getCurrentInputConnection` and `trackedInputConnection`), so each edit is recorded exactly once. It applies an edit to the ledger only after the editor accepted it. The twin's connection is wrapped, not changed. Known paths sharpen the default label with `InputConnection.withOrigin(origin) { … }`, which runs the block unchanged when the ledger is off.

Edits whose text the keyboard can't see (the editor's paste, `commitContent`) mark the selection as an unknown insert. The next caret reported by `onUpdateSelection` gives the inserted length, and the resync fills in the real text as `UNWITNESSED` without shifting the text after it.

### 4.3 Self-checks

- **Every `onUpdateSelection`**: the service already reads the text before the caret. The ledger compares its model with that read (`resyncBefore`), which costs no extra binder call.
- **Before a receipt** (slice 2): a fresh read of the whole field (`reconcile`).

Both trim the common prefix and suffix and retag the differing middle `UNWITNESSED`. **Invariant:** a resync never creates a tag, so no origin's count can exceed the characters the keyboard inserted with it. This is checked by a randomized test over 400 edit sequences that include app-side edits.

**Known limitation:** an app-side insert in the middle of the text, away from where the keyboard last edited (rare), misaligns the model until the caret returns. The result under-claims: typed text gets counted as unwitnessed, never the reverse.

Fields over 20,000 characters stop recording, drop the model, and are flagged `overflowed`: no receipt.

### 4.4 Lifetime

The ledger lives in memory only. It is reset in `onFinishInput`, on every new field, and when a restarted field turns sensitive. It is never written to Room, writing logs, the twin or backups. It is off unless `KeyboardSettings.isProofOfThoughtEnabled` is set (default false; the settings toggle arrives in slice 2), and it never runs in sensitive fields (`EditorPrivacy`).

## 5. Composition stats

### 5.1 Collected (in memory, per session)

These come from timestamps of the keyboard's own key events. Only the derived values below are kept, as rolling counters.

- `revision_ratio`: characters deleted ÷ final characters.
- `nonlinear_edits`: edits made away from the end of the text, per 100 final characters.
- `long_pauses`: gaps over 2 s between keystrokes, per 100 characters.
- `rhythm_cv`: coefficient of variation of the gaps between keystrokes, computed online with Welford's algorithm. No intervals are stored.
- `session_minutes`.

### 5.2 Signed (bucketed)

Each value is signed only as a 3–4 level bucket (`low`, `mid`, `high`, `very_high`). Bucketing is the privacy mechanism: precise typing-rhythm numbers act as a biometric fingerprint, and buckets don't. The thresholds are versioned in the receipt (`stats_v`) so they can be retuned.

### 5.3 Touch-authenticity signal

For key taps, the keyboard tracks the spread of `MotionEvent` contact size, pressure and the offset of the touch point from the key's centre. Injected gestures tend to report constant size and pressure and land on near-perfect centres. Only one signed field comes out of this: `touch: natural | uniform | n/a`. `uniform` doesn't block a receipt; the verifier shows it as a warning.

## 6. Receipt format

### 6.1 Payload

The payload is canonical JSON: keys sorted, no whitespace, UTF-8, integers and strings only. It uses no new dependencies. Built in slice 2 (`ReceiptFormat`, `ReceiptIssuer`).

```json
{"ai":13,"as":0,"in":0,"kid":"3f9a…(16 hex)","n":"<96-bit nonce, b64url>","pa":0,"st":{"lp":"mid","nl":"high","rc":"high","rv":"high","sm":"low"},"stats_v":1,"sw":6,"t":"2026-11-28","th":"<SHA-256 b64url>","ty":81,"uw":0,"v":1}
```

- The share keys are `ty` typed, `sw` swiped, `as` assisted, `ai` AI, `pa` pasted, `in` inserted (any other keyboard insert) and `uw` unwitnessed.
- `st.rc` (rhythm) is left out when too few keys were typed to say. `st.touch` arrives with slice 4.

- `th` is the SHA-256 of the receipt's nonce bytes followed by the normalized text (§6.3). The nonce is public. It prevents identical normalized text from producing identical hashes across receipts, but does not conceal a short or guessable message from someone who has its receipt.
- Shares are integer percentages of final characters, rounded so they sum to 100.
- `t` is the date by default. Minute precision is an opt-in setting, because exact times reveal when someone was typing.
- `kid` is the first 8 bytes of SHA-256(public key).

### 6.2 Token

```
⟦pot1.<b64url payload>.<b64url raw r‖s signature>⟧
```

The signature is ES256 (ECDSA P-256 / SHA-256) over the payload bytes. A token is roughly 300 characters. The verifier strips any `⟦pot1.…⟧` token from the text before hashing, so a token can be appended to the message it covers.

### 6.3 Text normalization

Messengers rewrite text, so the hash is taken over normalized text: Unicode NFC, `\r\n` and `\r` turned into `\n`, trailing whitespace stripped from each line, and leading and trailing blank lines removed. Smart quotes and markdown are **not** normalized: if a messenger changes them, the verifier reports "text changed" rather than guessing. Known messenger rewrites go in a verifier compatibility table later, not in the signed format.

### 6.4 Key card

The attestation chain is 3–5 KB, too big for every message. It travels separately as a **key card**: the public key, the attestation certificate chain and `kid`. The user shares it once (as a file or QR code, or on a profile). The verifier caches key cards by `kid`. There is also a **self-contained** export (token plus key card as a `.pot` file) for one-off verification.

## 7. Keys

### 7.1 Generation

Keys are EC P-256 keys from `KeyGenParameterSpec` with `PURPOSE_SIGN`, `setAttestationChallenge(kid-binding nonce)`, StrongBox where available (otherwise TEE) and `setUserAuthenticationRequired(false)`. Signing a receipt is already an explicit action. The keys are non-exportable and excluded from backups, following the existing `GeminiKeyStore` pattern.

**Device IDs are not requested.** Without ID attestation, the chain reveals security level, OS version and patch level, verified-boot state, and the app package and signing digest. It doesn't reveal the model, serial number or IMEI. The key-card share sheet says this.

### 7.2 What the verifier pins

- The chain ends at a published Google hardware attestation root.
- `attestationApplicationId` is `io.github.daddymean.agentickeyboard` with a signing-cert digest listed in `tools/proof-of-thought/trusted-builds.json`. **Decided 2026-11-30:** CI builds release unsigned today, so the list starts empty. The committed `debug.keystore` is public, so its digest is listed as untrusted by name. Any other signature shows "debug or unknown build: not trustworthy". A signed release adds its digest in the same PR as the signing change.
- Security level is `StrongBox` or `TrustedEnvironment`. `Software` is rejected.
- Verified boot is `Verified`. Anything else shows a warning, not a failure.
- Revocation is checked against Google's attestation status list only when the verifier is online. Offline, it says "revocation not checked".
- The attestation challenge is a constant derived from the key alias. The chain proves the key's properties, **not** freshness, and the verifier must not present it as a live challenge.

### 7.3 Linkability

One long-lived key would link every receipt a person ever shares, and that is a tracking risk. **Decided (2026-11-30): one key per destination app**, plus a "new identity" button that rotates them all. Linkability within one app is usually what people want there (reputation in a community). Linking across apps is opt-in. Key aliases are `pot1_` plus a hash of the package name, so the Keystore's alias list doesn't spell out which apps were used.

## 8. User experience

- The feature is **off by default**: Settings → Proof of Thought.
- When it's on, a **🧾 Receipt** action appears in the AI tools row. (The slim toolbar has no room in its height budget.)
  - **Tap**: reconciles the field (§4.3), signs, copies the token, and shows the mix ("81% human-input · 13% AI · 6% unwitnessed").
  - **Long-press**: copies this app's key card.
  - The keyboard never inserts a receipt into the field itself. The user pastes it where they want it, so nothing is ever added without their own action.
- The headline is **human-input = typed + swiped**. Assisted text is shown on its own and never in the headline (decided 2026-11-30).
- Sensitive fields (`EditorPrivacy.isSensitiveEditor`, which covers passwords, incognito, OTP, card and ID fields) get no 🧾 action, and the ledger doesn't run there at all.
- The Trust Prism banner gets no new state. Receipts are a separate, explicit action.
- Companion app, Settings → Proof of Thought: the toggle, a description of what is recorded, and **New identity**, which replaces all receipt keys. The key card is copied from the keyboard (long-press 🧾), per app.
- Signing runs off the main thread, because Keystore key generation can take about a second on first use. The ledger is read and reconciled on the main thread first.

## 9. Verifier

Built in slice 3 (`tools/proof-of-thought/`, see its README).

- `potverify.py`: the CLI and reference implementation. It uses **only the Python standard library**, which changed from the earlier `cryptography` plan so that nothing needs installing in CI or on a reviewer's machine. It only verifies (RSA PKCS#1 v1.5, ECDSA P-256 and P-384), so the plain modular math has no secret to leak.
  - Inputs: the received text plus the token (or the token inside the text), and key cards.
  - Output: a human-readable summary or JSON. Exit code 0 means valid.
- `pot-verify.js` + `verifier.html`: the same checks with WebCrypto and a small DER parser, opened from disk.
  - The page embeds the two trust files (a test keeps them identical) and its CSP sets `connect-src 'none'`.
  - It never touches the network. **Revocation is checked only by the CLI with `--online`**, which downloads Google's public list and sends nothing.
- Trust anchors: Google's hardware-attestation root **public keys** are pinned in `google-attestation-roots.json`: the RSA-4096 root, re-issued several times with the same key, and the EC P-384 "Key Attestation CA1".
- Verdicts are `valid`, `valid-with-warnings` (offline revocation, or a boot state other than Verified) and `invalid`, each with plain-sentence reasons and the caveat line.
- All three implementations run the same golden vectors. The receipts are signed by the Kotlin `ReceiptIssuer` with throwaway test chains (`testdata/`). Python and Node verify them in CI's existing `unittest` step, and `ReceiptVectorTest` re-checks them from Kotlin.

## 10. Testing

- **Ledger (JVM)**: property tests over random sequences of mixed insert, delete, replace and external edits, asserting that the origin array always has the same length as the mirror text, that only keyboard paths can produce non-`UNWITNESSED` tags, and that reconciliation never raises a share.
- **Canonical serialization**: golden vectors for payload bytes, normalization (CRLF, NFC, emoji, RTL) and token parsing.
- **Signing**: a JVM software EC key plus a test CA chain for the format. A Robolectric smoke test for the Keystore wiring where it's supported. The real StrongBox path is checked on Keith's phone (smoke checklist item).
- **Cross-verifier**: vectors produced by the Kotlin side must verify in Python and in the HTML verifier (headless Chromium in CI).
- **Privacy**: an extension of `TwinCloudIsolationTest`-style guards asserting that the ledger and stats classes hold no reference to Room, writing logs, the twin or network code.
- Per AGENTS.md: `tools/cloud-gradle.sh testDebugUnitTest lintDebug` before every review.

## 11. Slices (one PR each)

1. **Origin ledger and composition counters** (built). Pure Kotlin, wired into the service behind an off-by-default flag. No crypto, nothing persisted. HOLD, because it touches the input-connection path next to the twin wrapper. The debug overlay of the live mix moves to slice 2, which adds the settings toggle that makes it reachable.
2. **Receipt, keys and UI** (built). Keystore attestation, signing, the 🧾 action (tap: receipt, long-press: key card), the settings toggle and New identity. HOLD, second reviewer (crypto). The debug overlay was dropped: the 🧾 result line shows the same mix.
3. **Verifier** (built). Standard-library Python CLI, offline HTML + WebCrypto engine, pinned Google root keys, `trusted-builds.json`, and golden vectors signed by the Kotlin code and verified by all three. Normal review (off-device tooling, no app data). It also includes a fix to `KeystoreReceiptSigner`: the lock is now shared by every instance (second review on #250).
4. **Touch-authenticity signal and stats tuning.** Recalibrate bucket thresholds against Keith's own on-device runs (counts only, kept on the phone).

## 12. Privacy rules: how this meets each

| Rule | How |
|---|---|
| Never learn from sensitive fields | The ledger is disabled there and no receipt action is shown |
| No user data in logs | The ledger and signing log exception class names only |
| On-device only | No network in the app. The verifier is offline by default |
| Keys in Keystore, never in the repo | Non-exportable Keystore keys, excluded from backup |
| Open-source dependencies only | App: platform APIs only. Verifier: Python standard library and browser WebCrypto |
| Twin isolation | The ledger never feeds the twin. The twin's tracked connection is not modified |

## 13. Decisions (2026-11-30)

Keith left these to the agent. They are recorded in `docs/DECISIONS.md`.

1. **Go.** It ships in the main flavor behind the settings toggle, off by default.
2. **Key scope: one key per destination app**, plus New identity (§7.3).
3. **Human-input = typed + swiped.** Assisted is reported on its own and never in the headline (§8).
4. **Release digest:** `trusted-builds.json`, starting empty because there's no signed release yet. The public debug key is listed as untrusted (§7.2).

## 14. Rejected alternatives

- **Zero-width-character watermarks**: many apps strip them, and they would carry hidden data the sender can't see.
- **Server-side registry of receipts**: breaks the on-device rule and creates a honeypot of who wrote what and when.
- **Signing raw keystroke timings**: a biometric fingerprint. Bucketed stats keep the signal without one.
- **Making "humanness" a model score**: opaque and gameable. The ledger records facts; only §5 is statistical, and it's labelled that way.
