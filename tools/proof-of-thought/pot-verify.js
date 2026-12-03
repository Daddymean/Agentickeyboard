// Proof of Thought receipt verifier for browsers and Node (WebCrypto). Same checks and
// verdicts as potverify.py; both run the golden vectors in testdata/. No network access
// unless the caller passes a revocation list it fetched itself. No dependencies.
// Spec: docs/superpowers/specs/2026-11-28-proof-of-thought-design.md
(function (root) {
  "use strict";

  const APP_PACKAGE = "io.github.daddymean.agentickeyboard";
  const KEY_DESCRIPTION_OID = "1.3.6.1.4.1.11129.2.1.17";
  const PROVISIONING_OID = "1.3.6.1.4.1.11129.2.1.30";
  const BASIC_CONSTRAINTS_OID = "2.5.29.19";
  const KEY_USAGE_OID = "2.5.29.15";
  const SHARE_FIELDS = ["ty", "sw", "as", "ai", "pa", "in", "uw"];
  const TOKEN_RE = /⟦pot1\.([A-Za-z0-9_-]+)\.([A-Za-z0-9_-]+)⟧/;
  const TOKEN_STRIP_RE = /[ \t\n\x0B\f\r]*⟦pot1\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+⟧/g;
  // Kotlin's Char.isWhitespace: Java isWhitespace or isSpaceChar.
  const TRAILING_WS = /[\p{Zs}\p{Zl}\p{Zp}\t\n\x0B\f\r\x1C-\x1F]+$/u;
  const SECURITY_LEVELS = { 0: "Software", 1: "TrustedEnvironment", 2: "StrongBox" };
  const BOOT_STATES = { 0: "Verified", 1: "SelfSigned", 2: "Unverified", 3: "Failed" };
  const CAVEAT = "Evidence, not proof: see the spec's \"What a receipt can't prove\".";
  const subtle = (root.crypto || globalThis.crypto).subtle;

  // --- text ---------------------------------------------------------------------------
  function normalize(text) {
    const nfc = text.replace(TOKEN_STRIP_RE, "").normalize("NFC");
    const lines = nfc.replace(/\r\n/g, "\n").replace(/\r/g, "\n").split("\n").map((l) => l.replace(TRAILING_WS, ""));
    const first = lines.findIndex((l) => l.length > 0);
    if (first < 0) return "";
    let last = lines.length - 1;
    while (lines[last].length === 0) last--;
    return lines.slice(first, last + 1).join("\n");
  }

  const enc = new TextEncoder();
  const hex = (b) => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
  const b64urlDecode = (s) => b64Decode(s.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (s.length % 4)) % 4));
  function b64Decode(s) {
    const bin = atob(s);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }
  function b64url(bytes) {
    let bin = "";
    bytes.forEach((b) => (bin += String.fromCharCode(b)));
    return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  }
  const sha256 = async (bytes) => new Uint8Array(await subtle.digest("SHA-256", bytes));
  function concat(a, b) {
    const out = new Uint8Array(a.length + b.length);
    out.set(a, 0);
    out.set(b, a.length);
    return out;
  }
  const equal = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);

  async function textHash(nonce, text) {
    return b64url(await sha256(concat(nonce, enc.encode(normalize(text)))));
  }

  function canonicalJson(v) {
    if (Array.isArray(v)) return "[" + v.map(canonicalJson).join(",") + "]";
    if (v !== null && typeof v === "object")
      return "{" + Object.keys(v).sort().map((k) => JSON.stringify(k) + ":" + canonicalJson(v[k])).join(",") + "}";
    return JSON.stringify(v);
  }

  // --- DER ----------------------------------------------------------------------------
  function derRead(data, i) {
    const start = i;
    if (i >= data.length) throw new Error("DER truncated");
    let b = data[i++];
    const cls = b >> 6, constructed = !!(b & 0x20);
    let number = b & 0x1f;
    if (number === 0x1f) {
      number = 0;
      do { b = data[i++]; number = number * 128 + (b & 0x7f); } while (b & 0x80);
    }
    let len = data[i++];
    if (len & 0x80) {
      const n = len & 0x7f;
      if (n === 0 || n > 4) throw new Error("DER length");
      len = 0;
      for (let k = 0; k < n; k++) len = len * 256 + data[i++];
    }
    const end = i + len;
    if (!Number.isSafeInteger(end) || end > data.length) throw new Error("DER truncated");
    return { data, start, cls, constructed, number, cs: i, end,
      content() { return data.subarray(i, end); }, raw() { return data.subarray(start, end); },
      children() { const out = []; let j = i; while (j < end) { const c = derRead(data, j); out.push(c); j = c.end; } if (j !== end) throw new Error("DER children overrun"); return out; } };
  }
  function derOid(c) {
    const first = Math.min(Math.floor(c[0] / 40), 2);
    const parts = [first, c[0] - 40 * first];
    let v = 0;
    for (let k = 1; k < c.length; k++) { v = v * 128 + (c[k] & 0x7f); if (!(c[k] & 0x80)) { parts.push(v); v = 0; } }
    return parts.join(".");
  }
  function derSmallInt(c) { let v = 0; for (const b of c) v = v * 256 + b; return v; }
  function derIntBytes(c) { let k = 0; while (k < c.length - 1 && c[k] === 0) k++; return c.subarray(k); }

  // --- keys and certificates ----------------------------------------------------------
  const CURVES = { "1.2.840.10045.3.1.7": ["P-256", 32], "1.3.132.0.34": ["P-384", 48] };
  const SIG_ALGS = {
    "1.2.840.10045.4.3.2": ["ecdsa", "SHA-256"], "1.2.840.10045.4.3.3": ["ecdsa", "SHA-384"],
    "1.2.840.113549.1.1.11": ["rsa", "SHA-256"], "1.2.840.113549.1.1.12": ["rsa", "SHA-384"], "1.2.840.113549.1.1.13": ["rsa", "SHA-512"],
  };

  function spkiInfo(spki) {
    const [alg] = derRead(spki, 0).children();
    const parts = alg.children();
    const oid = derOid(parts[0].content());
    if (oid === "1.2.840.10045.2.1") {
      const curve = CURVES[derOid(parts[1].content())];
      if (!curve) throw new Error("curve");
      return { kind: "ec", curve: curve[0], size: curve[1] };
    }
    if (oid === "1.2.840.113549.1.1.1") return { kind: "rsa" };
    throw new Error("key algorithm");
  }

  async function verifyWith(spki, sigAlg, data, signature) {
    const scheme = SIG_ALGS[sigAlg];
    if (!scheme) return false;
    const info = spkiInfo(spki);
    if (scheme[0] === "ecdsa") {
      if (info.kind !== "ec") return false;
      const key = await subtle.importKey("spki", spki, { name: "ECDSA", namedCurve: info.curve }, false, ["verify"]);
      const [r, s] = derRead(signature, 0).children().map((x) => derIntBytes(x.content()));
      if (r.length > info.size || s.length > info.size) return false;
      const raw = new Uint8Array(2 * info.size);
      raw.set(r, info.size - r.length);
      raw.set(s, 2 * info.size - s.length);
      return subtle.verify({ name: "ECDSA", hash: scheme[1] }, key, raw, data);
    }
    if (info.kind !== "rsa") return false;
    const key = await subtle.importKey("spki", spki, { name: "RSASSA-PKCS1-v1_5", hash: scheme[1] }, false, ["verify"]);
    return subtle.verify("RSASSA-PKCS1-v1_5", key, signature, data);
  }

  function certTime(value) {
    let s = new TextDecoder("ascii", { fatal: true }).decode(value.content());
    if (value.number === 23 && /^[0-9]{12}Z$/.test(s)) {
      s = (s.slice(0, 2) >= "50" ? "19" : "20") + s;
    } else if (value.number !== 24 || !/^[0-9]{14}Z$/.test(s)) {
      throw new Error("certificate time");
    }
    const iso = s.slice(0, 4) + "-" + s.slice(4, 6) + "-" + s.slice(6, 8) + "T" +
      s.slice(8, 10) + ":" + s.slice(10, 12) + ":" + s.slice(12, 14) + ".000Z";
    const millis = Date.parse(iso);
    if (!Number.isFinite(millis) || new Date(millis).toISOString() !== iso) throw new Error("certificate time");
    return millis;
  }

  function parseCert(der) {
    const cert = derRead(der, 0);
    const certFields = cert.children();
    if (cert.end !== der.length || certFields.length !== 3) throw new Error("certificate shape");
    const [tbs, sigAlg, sig] = certFields;
    const fields = tbs.children();
    const idx = fields[0].cls === 2 && fields[0].number === 0 ? 1 : 0;
    if (!equal(fields[idx + 1].raw(), sigAlg.raw()) || sig.content()[0] !== 0)
      throw new Error("inconsistent certificate signature");
    const validity = fields[idx + 3].children();
    if (validity.length !== 2) throw new Error("certificate validity");
    const [notBefore, notAfter] = validity.map(certTime);
    const extensions = {};
    const critical = new Set();
    for (const f of fields.slice(idx + 6)) {
      if (f.cls === 2 && f.number === 3) {
        for (const ext of f.children()[0].children()) {
          const parts = ext.children();
          const oid = derOid(parts[0].content());
          if (Object.hasOwn(extensions, oid) || (parts.length !== 2 && parts.length !== 3))
            throw new Error("invalid certificate extension");
          extensions[oid] = parts[parts.length - 1].content();
          if (parts.length === 3) {
            const flag = parts[1].content();
            if (flag.length !== 1 || flag[0] !== 255) throw new Error("invalid extension critical flag");
            critical.add(oid);
          }
        }
      }
    }
    const serial = derIntBytes(fields[idx].content());
    return { tbs: tbs.raw(), sigAlg: derOid(sigAlg.children()[0].content()), signature: sig.content().subarray(1),
      issuer: fields[idx + 2].raw(), subject: fields[idx + 4].raw(), notBefore, notAfter,
      spki: fields[idx + 5].raw(), extensions, critical, serialHex: BigInt("0x" + (hex(serial) || "0")).toString(16) };
  }

  function permitsIssuing(cert, caBelow) {
    const constraints = cert.extensions[BASIC_CONSTRAINTS_OID];
    if (!constraints) return false;
    const fields = derRead(constraints, 0).children();
    if (!fields.length || fields.length > 2 || fields[0].number !== 1 ||
        fields[0].content().length !== 1 || fields[0].content()[0] !== 255) return false;
    if (fields.length === 2) {
      const limit = fields[1].content();
      if (fields[1].number !== 2 || !limit.length || (limit[0] & 0x80) || caBelow > derSmallInt(limit)) return false;
    }
    const usage = cert.extensions[KEY_USAGE_OID];
    if (!usage) return true;
    const bits = derRead(usage, 0);
    return bits.number === 3 && bits.content().length >= 2 && !!(bits.content()[1] & 0x04);
  }

  function parseKeyDescription(ext) {
    const seq = derRead(ext, 0).children();
    const out = { attestation_version: derSmallInt(seq[0].content()), security_level: SECURITY_LEVELS[derSmallInt(seq[1].content())] || "Unknown",
      packages: [], signature_digests: [], verified_boot: null, device_locked: null };
    for (const list of [seq[6], seq[7]]) {
      for (const item of list.children()) {
        if (item.cls !== 2) continue;
        const inner = item.children()[0];
        if (item.number === 709) {
          const [infos, digests] = derRead(inner.content(), 0).children();
          for (const info of infos.children()) out.packages.push(new TextDecoder().decode(info.children()[0].content()));
          out.signature_digests = digests.children().map((d) => hex(d.content()));
        } else if (item.number === 704) {
          const rot = inner.children();
          out.device_locked = rot[1].content()[0] !== 0;
          out.verified_boot = BOOT_STATES[derSmallInt(rot[2].content())] || "Unknown";
        }
      }
    }
    return out;
  }

  // --- verification -------------------------------------------------------------------
  const clean = (d) => d.toLowerCase().replace(/:/g, "");

  function payloadNonce(payload) {
    const shares = SHARE_FIELDS.map((k) => payload[k]);
    if (shares.some((n) => !Number.isInteger(n) || n < 0 || n > 100) ||
        ![0, 100].includes(shares.reduce((a, b) => a + b, 0))) throw new Error("invalid shares");
    if (typeof payload.kid !== "string" || !/^[0-9a-f]{16}$/.test(payload.kid))
      throw new Error("invalid key ID");
    if (typeof payload.t !== "string" || !Number.isInteger(payload.stats_v))
      throw new Error("invalid date or stats version");
    const stats = payload.st;
    if (!stats || typeof stats !== "object" || Array.isArray(stats) ||
        Object.values(stats).some((v) => typeof v !== "string")) throw new Error("invalid stats");
    return [["n", 12], ["th", 32]].map(([key, size]) => {
      const encoded = payload[key];
      if (typeof encoded !== "string" || !/^[A-Za-z0-9_-]+$/.test(encoded)) throw new Error("invalid base64url field");
      const value = b64urlDecode(encoded);
      if (value.length !== size || b64url(value) !== encoded) throw new Error("invalid base64url length or padding bits");
      return value;
    })[0];
  }

  async function verify(text, { token = null, keyCards = [], roots, builds, revocations = null } = {}) {
    const problems = [], warnings = [];
    const result = { verdict: "invalid", problems, warnings, caveat: CAVEAT };
    const m = TOKEN_RE.exec(token || text);
    if (!m) { problems.push("No Proof of Thought receipt (⟦pot1.…⟧) found."); return result; }
    let payloadBytes, signature, payload;
    try {
      payloadBytes = b64urlDecode(m[1]);
      signature = b64urlDecode(m[2]);
      payload = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(payloadBytes));
    } catch (e) { problems.push("The receipt is damaged and can't be read."); return result; }
    if (!payload || typeof payload !== "object" || payload.v !== 1) { problems.push("Unknown receipt version."); return result; }
    let canonical = false;
    try { canonical = equal(enc.encode(canonicalJson(payload)), payloadBytes); } catch (e) { /* invalid */ }
    if (!canonical) { problems.push("The receipt's payload isn't in canonical form."); return result; }
    let nonce;
    try { nonce = payloadNonce(payload); } catch (e) { problems.push("The receipt's payload fields are invalid."); return result; }
    result.receipt = payload;
    result.human_input = payload.ty + payload.sw;
    if ((await textHash(nonce, text)) !== payload.th)
      problems.push("The text doesn't match the receipt: it was changed after signing, or the receipt belongs to other text.");

    const card = keyCards.find((c) => c && c.kid === payload.kid);
    if (!card) { problems.push("No key card for key " + payload.kid + ". Ask the sender to share it once."); return finish(result); }
    let pub;
    try { pub = b64Decode(card.pub); spkiInfo(pub); } catch (e) { problems.push("The key card's public key can't be read."); return finish(result); }
    if (hex((await sha256(pub)).subarray(0, 8)) !== payload.kid) { problems.push("The key card's key doesn't have the receipt's key id."); return finish(result); }
    let sigOk = false;
    try {
      const key = await subtle.importKey("spki", pub, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
      sigOk = signature.length === 64 && (await subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, signature, payloadBytes));
    } catch (e) { sigOk = false; }
    if (!sigOk) problems.push("The signature doesn't verify: the receipt was forged or altered.");

    result.attestation = await checkChain(card, pub, roots, builds, revocations, problems, warnings);
    return finish(result);
  }

  async function checkChain(card, pub, roots, builds, revocations, problems, warnings) {
    const info = { root: null };
    let chain;
    try {
      const encoded = card.chain ?? [];
      if (!Array.isArray(encoded) || encoded.length > 12 ||
          encoded.some((c) => typeof c !== "string" || c.length > 32768)) throw new Error("unexpected chain shape");
      chain = encoded.map((c) => parseCert(b64Decode(c)));
    } catch (e) { problems.push("The key card's attestation chain can't be read."); return info; }
    if (chain.length < 2) { problems.push("The key card has no complete attestation chain."); return info; }
    const rootName = roots[hex(await sha256(chain[chain.length - 1].spki))];
    if (!rootName) { problems.push("The attestation chain doesn't end at a Google hardware-attestation root key."); return info; }
    const rootCert = chain[chain.length - 1];
    let rootOk;
    try {
      rootOk = equal(rootCert.issuer, rootCert.subject) &&
        await verifyWith(rootCert.spki, rootCert.sigAlg, rootCert.tbs, rootCert.signature);
    } catch (e) { rootOk = false; }
    if (!rootOk) { problems.push("The pinned root certificate is not self-signed."); return info; }
    info.root = rootName;
    const now = Date.now();
    const supportedCritical = new Set([BASIC_CONSTRAINTS_OID, KEY_USAGE_OID]);
    let caBelow = 0;
    for (let i = 0; i + 1 < chain.length; i++) {
      const [child, parent] = [chain[i], chain[i + 1]];
      let ok;
      try {
        ok = equal(child.issuer, parent.subject) && child.notBefore <= now && now <= child.notAfter &&
          [...child.critical].every((oid) => supportedCritical.has(oid)) && permitsIssuing(parent, caBelow) &&
          await verifyWith(parent.spki, child.sigAlg, child.tbs, child.signature);
      } catch (e) { ok = false; }
      if (!ok) { problems.push("The attestation chain is broken or outside the supported Android certificate profile."); return info; }
      if (!equal(parent.issuer, parent.subject) && i + 1 < chain.length - 1) caBelow++;
    }

    // Android specifies the first attestation extension when walking from the root.
    let attestIndex = -1, provisionIndex = -1;
    for (let i = chain.length - 2; i >= 0; i--) {
      if (attestIndex < 0 && chain[i].extensions[KEY_DESCRIPTION_OID]) attestIndex = i;
      if (provisionIndex < 0 && chain[i].extensions[PROVISIONING_OID]) provisionIndex = i;
    }
    if (attestIndex < 0) { problems.push("The certificate chain has no key attestation data."); return info; }
    if (provisionIndex >= 0 && attestIndex !== provisionIndex - 1) {
      problems.push("The key attestation doesn't follow the provisioning certificate."); return info;
    }
    const attestation = chain[attestIndex];
    if (!equal(attestation.spki, pub)) {
      problems.push("The attestation chain is for a different key than the key card's."); return info;
    }
    const ext = attestation.extensions[KEY_DESCRIPTION_OID];
    let kd;
    try { kd = parseKeyDescription(ext); } catch (e) { problems.push("The key attestation data can't be read."); return info; }
    Object.assign(info, kd);
    if (kd.security_level !== "TrustedEnvironment" && kd.security_level !== "StrongBox")
      problems.push("The key isn't in secure hardware (" + kd.security_level + ").");
    if (!kd.packages.includes(APP_PACKAGE))
      problems.push("The key belongs to another app (" + kd.packages.join(", ") + "), not Agentickeyboard.");

    const trusted = new Set((builds.trusted || []).map((b) => clean(b.sha256)));
    const untrusted = new Map((builds.untrusted || []).map((b) => [clean(b.sha256), b.name]));
    const hitTrusted = kd.signature_digests.find((d) => trusted.has(d));
    const hitUntrusted = kd.signature_digests.find((d) => untrusted.has(d));
    if (hitTrusted) info.build = "trusted";
    else if (hitUntrusted) {
      info.build = "untrusted: " + untrusted.get(hitUntrusted);
      problems.push("Debug or unknown build: not trustworthy (" + info.build + ").");
    } else {
      info.build = "unknown";
      problems.push("Debug or unknown build: its signing key isn't in trusted-builds.json.");
    }
    if (kd.verified_boot !== "Verified") warnings.push("The phone's verified boot state is " + kd.verified_boot + ", not Verified.");
    if (revocations === null) {
      info.revocation = "not checked (offline)";
      warnings.push("Revocation not checked (offline). Use --online to check Google's list.");
    } else {
      const revoked = chain.some((c) => Object.prototype.hasOwnProperty.call(revocations, c.serialHex));
      info.revocation = revoked ? "revoked" : "ok";
      if (revoked) problems.push("A certificate in the attestation chain has been revoked by Google.");
    }
    return info;
  }

  function finish(result) {
    if (!result.problems.length) result.verdict = result.warnings.length ? "valid-with-warnings" : "valid";
    return result;
  }

  function rootsFrom(doc) {
    const out = {};
    for (const k of doc.keys) out[k.spki_sha256] = k.name;
    return out;
  }

  const api = { verify, normalize, textHash, canonicalJson, rootsFrom, parseCert, CAVEAT };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.PotVerify = api;
})(typeof window !== "undefined" ? window : globalThis);
