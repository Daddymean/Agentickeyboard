# Proof of Thought verifier

Checks an Agentickeyboard receipt (`⟦pot1.…⟧`) against the message it came with.
Spec: [docs/superpowers/specs/2026-11-28-proof-of-thought-design.md](../../docs/superpowers/specs/2026-11-28-proof-of-thought-design.md).

## Use it

**Command line** (Python 3.8+, standard library only):

```sh
python3 tools/proof-of-thought/potverify.py message.txt --key-card card.json
python3 tools/proof-of-thought/potverify.py message.txt --key-card card.json --online   # also checks Google's revocation list
python3 tools/proof-of-thought/potverify.py - --token '⟦pot1.…⟧' --key-card card.json --json < message.txt
```

- Exit code 0 means valid; 1 means not valid.
- `--online` downloads Google's public revocation list. Nothing about the receipt or the message is sent anywhere.

**Browser**: open `verifier.html` from disk (keep `pot-verify.js` next to it). It runs offline, and its Content-Security-Policy blocks all network access. It doesn't check revocation; use the CLI with `--online` for that.

The sender shares a **key card** once per app: in the keyboard, long-press 🧾.

## What it checks

1. The receipt parses and its payload is canonical JSON.
2. The text hash: SHA-256(nonce ‖ normalized text) matches `th`.
3. The key card's key has the receipt's `kid`, and the ES256 signature verifies.
4. The attestation chain: each certificate is signed by the next, ending at a pinned Google hardware-attestation **root key** (`google-attestation-roots.json`).
5. The attested key is the key card's key, and its KeyDescription says:
   - TEE or StrongBox,
   - package `io.github.daddymean.agentickeyboard`,
   - a signing digest listed in `trusted-builds.json` (empty until a signed release exists; the public debug key is listed as untrusted).
   - A boot state other than Verified is a warning, not a failure.
6. With `--online` (CLI only), Google's revocation list.

The attestation challenge is constant per key, so a chain proves the key's properties, never freshness. Every verdict is **evidence, not proof**; see spec §3.

## Files

| File | What |
|---|---|
| `potverify.py` | CLI and reference implementation. DER, X.509, RSA PKCS#1 v1.5 and ECDSA P-256/P-384 verification in plain Python. |
| `pot-verify.js`, `verifier.html` | The same checks in WebCrypto. The page embeds the two trust files; a test keeps them in sync. |
| `google-attestation-roots.json` | Pinned root public keys (SPKI SHA-256), with the certificates kept for reference. Fetched from `android.googleapis.com/attestation/root` and cross-checked against the Android key-attestation docs. |
| `trusted-builds.json` | Signing-certificate digests: trusted (none yet) and untrusted (the committed debug key). Add a release's digest in the same PR as the signing change. |
| `testdata/` | Golden vectors signed by the app's Kotlin `ReceiptIssuer` with throwaway test chains. Regenerate them with `make_testdata.py` + `SignVectors.kt` (instructions in each file). |
| `test_vectors.cjs` | Runs `pot-verify.js` against the vectors under Node. Called from `tools/tests/test_proof_of_thought.py`. |

Tests: `python3 -m unittest discover -s tools/tests -v` (CI runs this). The Kotlin side is checked by `ReceiptVectorTest` against the same vectors.
