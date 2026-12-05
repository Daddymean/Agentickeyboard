// Runs pot-verify.js (the browser verifier's engine) against the golden vectors under Node.
// Invoked by tools/tests/test_proof_of_thought.py; prints one JSON result per vector.
"use strict";
const fs = require("fs");
const path = require("path");

const dir = __dirname;
const pv = require(path.join(dir, "pot-verify.js"));
const read = (f) => JSON.parse(fs.readFileSync(path.join(dir, f), "utf8"));

(async () => {
  const roots = Object.assign(pv.rootsFrom(read("google-attestation-roots.json")), pv.rootsFrom(read("testdata/test-roots.json")));
  const builds = read("testdata/test-builds.json");
  const cards = Object.values(read("testdata/keycards.json"));
  const out = [];
  for (const v of read("testdata/vectors.json").vectors) {
    const r = await pv.verify(v.text, { keyCards: cards, roots, builds, revocations: {} });
    out.push({ id: v.id, verdict: r.verdict, human_input: r.human_input ?? null, problems: r.problems });
  }
  // Production trust (the page's defaults): the test chain must be rejected.
  const prod = await pv.verify(read("testdata/vectors.json").vectors[0].text, {
    keyCards: cards, roots: pv.rootsFrom(read("google-attestation-roots.json")), builds: read("trusted-builds.json"), revocations: null,
  });
  out.push({ id: "production_trust", verdict: prod.verdict, problems: prod.problems });
  for (const payload of [{ v: 1 }, { v: 1, ty: "bad", sw: 0 }]) {
    const encoded = Buffer.from(pv.canonicalJson(payload)).toString("base64url");
    const r = await pv.verify("message", { token: `⟦pot1.${encoded}.AA⟧`, keyCards: cards, roots, builds });
    if (r.verdict !== "invalid" || r.receipt || !r.problems.some((p) => p.includes("payload")))
      throw new Error("Malformed payload must be rejected before showing claims");
  }
  const realNow = Date.now;
  try {
    Date.now = () => Date.UTC(2040, 0, 1);
    const r = await pv.verify(read("testdata/vectors.json").vectors[0].text, { keyCards: cards, roots, builds });
    if (r.verdict !== "invalid" || !r.problems.some((p) => p.includes("certificate profile")))
      throw new Error("Expired attestation path must be rejected");
  } finally { Date.now = realNow; }
  process.stdout.write(JSON.stringify(out));
})().catch((e) => { process.stderr.write(String(e && e.stack || e)); process.exit(1); });
