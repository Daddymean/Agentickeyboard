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
