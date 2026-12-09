# As-you-type proofread latency (LAT-001, Dec 8, 2026)

Hax, Tuesday, December 8, 2026 (Pacific Time). **Box numbers are box CPU (x86_64, 4 threads), not a phone.** Phone cells are `not_run` until the keyboard runs on Keith's phone. All text is synthetic.

## Where the time goes (keystroke to suggestion)

| Part | Cost | How measured |
|---|---:|---|
| Work per keystroke on the main thread (`setInputText`: cancel the old job, plan, launch) | 0.05 to 0.25 ms median at 60 to 4,000 characters | `ProofreadLatencyBenchmark` (Robolectric, box JVM) |
| Recomposition per key | already cut by LAB-008 | `KeystrokeRecompositionBenchmark` |
| Pipeline overhead after the last key (hops, engine planning), instant model | about 20 ms on top of the debounce | same benchmark, looper clock |
| Debounce after the last key | 700 ms Nano, 2,500 ms Gemma | `ProofreadPolicy` |
| **Model call** | **about 0.35 s plus 9 ms per character sent**: 0.8 s for 60 characters, 1.4 s for 148, 3.0 s for 303, 5.8 s for 600 | real Gemma 4 E2B (LiteRT-LM 0.19.1), the app's proofread prompt and sampler, `proofread_len.py` |
| Long input | the same line holds out to 1,465 characters (13.3 s) and the answer is not cut off (output about 1.02 times the input at 283 to 1,465 characters), `trunc_sweep.py`. Correction: an earlier note here said a 1,201-character input came back cut off at 611 characters. That was an artefact of a test draft that repeated eight sentences, which the model de-duplicated. | `proofread_len.py`, `trunc_sweep.py` |

Before this change every pause sent the **whole draft**, so the model call grew with everything written so far and was the biggest cost by far (4.1 s of a 4.8 s Nano wait for a six-sentence message). The per-keystroke work and the pipeline hops are not a problem.

## What changed

After a check finds nothing to fix, the next check sends only the sentences that changed since (`ProofreadWindow`). The answer is put back into the whole draft, so the hint, Apply and every gate behave as before. Also: spacing-only edits and a draft that returns to the last clean text ask nothing, and a draft that becomes exactly the offered correction counts as clean.

## Before and after

Six sentences typed at about 10 characters a second, a pause after each, the correction taken (`ProofreadLatencyBenchmark`, deterministic):

| | Before | After |
|---|---:|---:|
| Model calls | 12 | 6 |
| Characters sent to the model | 3,006 | 430 |
| Longest call | 437 chars | 74 chars |
| Estimated Gemma time for the whole session | 31.3 s | 6.0 s |

Real Gemma on the box, the sixth pause (`before_after.py`, median of 5): whole draft (443 characters) **4.09 s**, last sentence (73 characters) **0.84 s**. Keystroke to hint with Nano is the 0.7 s debounce plus that: about 4.8 s before, 1.5 s after (box CPU).

`not_run`: any measurement on a phone (Gemini Nano timing, Gemma on the phone GPU), battery.

## Phone measurement (LAT-002)

The dashboard (companion app, usage tab) now has an "As-you-type proofread, on-device" row: **Model call** (one on-device proofread call) and **Key to hint** (last keystroke to the result, debounce included), each as typical / slow milliseconds. Durations only, in memory, on-device answers only. To get phone numbers: turn on as-you-type proofread, type a few paragraphs with pauses, read the row. The debounce constants (Nano 0.7 s, Gemma 2.5 s) are **not** changed until those numbers exist; with the windowed check a Gemma call on a short window may justify a shorter Gemma debounce.

## Long first check in chunks (LAT-003)

Measured premise, corrected: Gemma does **not** cut off a long proofread (see the correction above), so the aim is not to dodge truncated answers. What a long draft costs is one long, uninterruptible call: time is linear in what is sent (0.35 s + 9 ms per character), the native call cannot be aborted so typing during it keeps the engine busy for all of it, and Gemma's `GemmaGenerateGuard` timeout is 20 s. A phone at half the box speed (an assumption: phone speed is `not_run`; the vendor card lists a Pixel 8a at about 15 decode tokens/s against about 25 here) reaches 20 s at about 1,070 characters.

`ProofreadChunks` splits text over 600 characters into chunks of about 300 characters (closing at sentence edges, then spaces; a short last chunk is joined to the one before). The view model sends them one after another, checks every gate again between chunks (a closed gate stops the rest), joins the answers, and treats one chunk with no answer as no answer, so nothing unchecked is marked clean. The cloud fallback still gets the whole draft.

| 1,168-character first check | One call | Chunks (283, 287, 291, 226, 77) |
|---|---:|---:|
| Model calls | 1 | 5 |
| Longest uninterruptible call, real Gemma on the box (`chunked.py`, 3 runs) | 10.8 to 11.6 s | 3.0 to 3.1 s |
| Total model time, same runs | 10.8 to 11.6 s | 11.3 to 11.7 s (about 4% more: 0.35 s fixed cost per call) |
| Output | 1,194 chars | 1,188 chars (not byte-identical; 6 characters shorter; not scored for quality) |
| Benchmark (`ProofreadLatencyBenchmark`, call sizes) | [1168] | [283, 287, 291, 226, 77] |
