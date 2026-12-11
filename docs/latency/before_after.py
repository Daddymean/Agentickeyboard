"""Real Gemma 4 E2B, box CPU 4 threads: proofread the whole 6-sentence draft vs only the last sentence
(what the app sends before / after LAT-001 at the sixth pause). App prompt and sampler."""
import json, time, statistics, os, litert_lm
MODEL = "/workspace/hax/models/files/gemma-4-E2B-it.litertlm"
sent = [
 "I received the message yesterday and replied to it right away.",
 "We were thinking about moving the meeting to Thursday because of the appointment.",
 "They're going to bring their own snacks, which is definitely a good idea.",
 "Please let me know if you can make it, I don't want to book until I know.",
 "The kids have soccer practice at five thirty so we will need to leave early.",
 "Thanks for sending the photos, they look grate and the family loved them.",
]
whole = " ".join(sent); last = sent[-1]
def prompt(t): return ("Proofread the following English text. Fix grammar and spelling only. "
    "Return only the corrected text, with no quotes or commentary.\n\n" + t)
S = litert_lm.SamplerConfig(top_k=10, top_p=0.9, temperature=0.2, seed=0)
eng = litert_lm.Engine(MODEL, backend=litert_lm.Backend.CPU(thread_count=4), cache_dir="/tmp/litert-cache-latency")
def run(t):
    conv = eng.create_conversation(sampler_config=S); s = time.perf_counter(); parts = []
    for m in conv.send_message_async(prompt(t), max_output_tokens=1024):
        for c in (m.get("content") or []) if isinstance(m, dict) else []:
            if c.get("type") == "text" and c.get("text"): parts.append(c["text"])
    e = time.perf_counter(); conv.close(); return e - s, "".join(parts)
run(last)
res = {}
for name, t in (("whole", whole), ("last_sentence", last)):
    rs = [run(t) for _ in range(5)]
    res[name] = dict(chars=len(t), total_s=[round(r[0], 2) for r in rs], median_s=round(statistics.median(r[0] for r in rs), 2), out=rs[0][1])
print(json.dumps(res, indent=1))
json.dump(res, open("before-after-gemma.json", "w"), indent=1)
