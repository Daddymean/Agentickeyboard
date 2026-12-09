"""Real Gemma 4 E2B, box CPU 4 threads: proofread a 1,168-char draft in one call vs in the chunks ProofreadChunks.split makes
(a Python port of the same rule: close at the last sentence edge once a chunk reaches 300 chars). App prompt and sampler."""
import json, time, statistics, os, re, litert_lm
src = open("trunc_sweep.py").read()
POOL = eval("[" + src.split("POOL = [")[1].split("]\ndef draft")[0] + "]")
text = " ".join(POOL[:16])
MODEL = "/workspace/hax/models/files/gemma-4-E2B-it.litertlm"
def split(t, target=300, min_last=40):
    spans=[]; start=0; last=-1; i=0
    while i < len(t):
        c=t[i]
        if c=="\n" or (c in ".!?" and (i+1==len(t) or t[i+1].isspace())): last=i+1
        if i+1-start >= target:
            cut = last if last>start else (t.rfind(" ", start+1, i+1)+1 or i+1)
            spans.append((start,cut)); start=cut; last=-1; i=cut; continue
        i+=1
    spans.append((start,len(t)))
    spans=[(a+len(t[a:b])-len(t[a:b].lstrip()), b-(len(t[a:b])-len(t[a:b].rstrip()))) for a,b in spans]
    spans=[s for s in spans if s[0]<s[1]]
    if len(spans)>1 and spans[-1][1]-spans[-1][0]<min_last:
        l=spans.pop(); b=spans.pop(); spans.append((b[0],l[1]))
    return spans
def prompt(t): return ("Proofread the following English text. Fix grammar and spelling only. "
    "Return only the corrected text, with no quotes or commentary.\n\n" + t)
S = litert_lm.SamplerConfig(top_k=10, top_p=0.9, temperature=0.2, seed=0)
eng = litert_lm.Engine(MODEL, backend=litert_lm.Backend.CPU(thread_count=4), cache_dir="/tmp/litert-cache-latency")
def run(t):
    conv = eng.create_conversation(sampler_config=S); s=time.perf_counter(); parts=[]
    for m in conv.send_message_async(prompt(t), max_output_tokens=1024):
        for c in (m.get("content") or []) if isinstance(m, dict) else []:
            if c.get("type")=="text" and c.get("text"): parts.append(c["text"])
    e=time.perf_counter(); conv.close(); return e-s, "".join(parts).strip()
run(POOL[0])
spans = split(text)
res = dict(in_chars=len(text), chunk_sizes=[b-a for a,b in spans], whole_s=[], chunked_s=[], longest_chunk_s=[])
for _ in range(3):
    t,out_whole = run(text); res["whole_s"].append(round(t,2))
    parts=[]; times=[]
    for a,b in spans:
        tt,o=run(text[a:b]); times.append(tt); parts.append(o)
    res["chunked_s"].append(round(sum(times),2)); res["longest_chunk_s"].append(round(max(times),2))
    out_chunk=text; 
    for (a,b),o in reversed(list(zip(spans,parts))): out_chunk=out_chunk[:a]+o+out_chunk[b:]
res["whole_out_chars"]=len(out_whole); res["chunked_out_chars"]=len(out_chunk)
res["identical_output"]= out_whole==out_chunk
print(json.dumps(res,indent=1)); json.dump(res,open("chunked-gemma.json","w"),indent=1)
