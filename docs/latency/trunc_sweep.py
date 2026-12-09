"""Where does Gemma 4 E2B proofread output stop short? Box CPU, app prompt/sampler. Prints in/out chars, decode tokens, whether the last words survive."""
import json, sys, time, os, litert_lm
exec(open("proofread_len.py").read().split("SAMPLER =")[0].split("t0 =")[0].replace("import json, sys, time, statistics, os, litert_lm","import json, sys, time, statistics, os"))
POOL = [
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
def draft(n): return " ".join(POOL[i % len(POOL)] for i in range(n))
S2 = litert_lm.SamplerConfig(top_k=10, top_p=0.9, temperature=0.2, seed=0)
eng = litert_lm.Engine(MODEL, backend=litert_lm.Backend.CPU(thread_count=4), cache_dir="/tmp/litert-cache-latency", enable_benchmark=True)
def run(text, maxtok):
    conv = eng.create_conversation(sampler_config=S2); s=time.perf_counter(); parts=[]
    for m in conv.send_message_async(prompt(text), max_output_tokens=maxtok):
        for c in (m.get("content") or []) if isinstance(m, dict) else []:
            if c.get("type")=="text" and c.get("text"): parts.append(c["text"])
    e=time.perf_counter()
    try: bi=conv.get_benchmark_info().__dict__
    except Exception: bi={}
    conv.close(); return "".join(parts), e-s, bi
rows=[]
for n in [int(x) for x in os.environ.get("NS","4,6,8,10,12,14,16,20").split(",")]:
    t=draft(n); out,sec,bi=run(t, 1024)
    tail=t.split()[-3:]
    row=dict(sentences=n,in_chars=len(t),out_chars=len(out),ratio=round(len(out)/len(t),2),decode_tok=bi.get("last_decode_token_count"),prefill_tok=bi.get("last_prefill_token_count"),secs=round(sec,2),ends_with_input_tail=all(w.strip('.,') [:4] in out for w in tail))
    rows.append(row); print(json.dumps(row),flush=True)
json.dump(rows,open("trunc-sweep.json","w"),indent=1)
