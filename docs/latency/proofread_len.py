"""Gemma 4 E2B proofread (20 DISTINCT sentences: repeated sentences make the model drop the repeats) latency vs input length, box CPU (x86_64, 4 threads), NOT a phone.
Uses the app's exact proofread prompt (GemmaLitertEngine.promptForProofread) and sampler
(top_k 10, top_p 0.9, temperature 0.2, seed 0). One Engine (as the app keeps one), a fresh
Conversation per request, blocking send like the app. Synthetic text only."""
import json, sys, time, statistics, os, litert_lm
MODEL = "/workspace/hax/models/files/gemma-4-E2B-it.litertlm"
S = [
 "I recieve the mesage from Dana yesterday and replyed to it right away.",
 "We was thinking about moving the meating to thursday becuase of the dentist.",
 "Their going to bring there own snaks to the park on saturday.",
 "Please let me know if you can make it, I dont want to book untill I know.",
 "The kids has soccer practise at five thirty so we will need to leave erly.",
 "Thanks for sending the photoes of the garden, they look grate.",
 "Im not shure wether the hardware store is open on sunday, so I will call frist.",
 "Can you pick up some milk, eggs and bread on you're way home tonight?",
 "My sister Maria are comming to visit next month with her two dogs.",
 "The plumber said he would of fixed the leak by now but he ran out of parts.",
 "Its been a long week and I realy need a quite weekend at home.",
 "Grandma's birthday dinner is at seven, dont forget to bring the cake from the bakery.",
 "He dont like the new schedual because it start so early in the morning.",
 "We recieved the invoice for the roof repair and it was higher then expected.",
 "Could you please send me the adress of the restraunt before friday afternoon?",
 "The train was delayed by forty minutes so I missed the begining of the movie.",
 "She has less friends at the new school but she seems much more happier.",
 "I seen the notice about the parking changes on the community board yesterday.",
 "Tell Jordan that the laptop charger is in the top drawer of the desk.",
 "Next week we should definately plan the trip to the lake before it get cold.",
]
def draft(n): return " ".join(S[i % len(S)] for i in range(n))
def prompt(t): return ("Proofread the following English text. Fix grammar and spelling only. "
    "Return only the corrected text, with no quotes or commentary.\n\n" + t)
SAMPLER = litert_lm.SamplerConfig(top_k=10, top_p=0.9, temperature=0.2, seed=0)
reps = int(sys.argv[2]) if len(sys.argv) > 2 else 3
t0 = time.perf_counter()
eng = litert_lm.Engine(MODEL, backend=litert_lm.Backend.CPU(thread_count=4),
    cache_dir=os.environ.get("BAKEOFF_CACHE", "/tmp/litert-cache-latency"), enable_benchmark=True)
print("engine init s", round(time.perf_counter() - t0, 2), flush=True)
def run(text):
    conv = eng.create_conversation(sampler_config=SAMPLER)
    s = time.perf_counter(); first = None; parts = []
    for msg in conv.send_message_async(prompt(text), max_output_tokens=1024):
        for c in (msg.get("content") or []) if isinstance(msg, dict) else []:
            if c.get("type") == "text" and c.get("text"):
                if first is None: first = time.perf_counter()
                parts.append(c["text"])
    end = time.perf_counter()
    try: bi = conv.get_benchmark_info().__dict__
    except Exception: bi = {}
    out = "".join(parts); conv.close()
    return dict(ttft=first - s if first else None, total=end - s, out_chars=len(out),
                prefill_tok=bi.get("last_prefill_token_count"), decode_tok=bi.get("last_decode_token_count"),
                decode_tps=bi.get("last_decode_tokens_per_second"))
run(draft(1))  # warm-up
rows = []
for n in [int(x) for x in os.environ.get("NS","1,2,4,8,16").split(",")]:
    t = draft(n); rs = [run(t) for _ in range(reps)]
    row = dict(sentences=n, in_chars=len(t), out_chars=rs[0]["out_chars"], ttft_med=statistics.median(r["ttft"] for r in rs),
               total_med=statistics.median(r["total"] for r in rs), total_min=min(r["total"] for r in rs),
               total_max=max(r["total"] for r in rs), prefill_tok=rs[0]["prefill_tok"], decode_tok=rs[0]["decode_tok"],
               decode_tps=statistics.median(r["decode_tps"] or 0 for r in rs))
    rows.append(row); print(json.dumps(row), flush=True)
json.dump(rows, open(sys.argv[1], "w"), indent=1)
