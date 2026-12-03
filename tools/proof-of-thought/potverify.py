#!/usr/bin/env python3
"""Proof of Thought receipt verifier (spec: docs/superpowers/specs/2026-11-28-proof-of-thought-design.md).

Python standard library only: no dependency to install or vet. It only *verifies*
signatures (RSA PKCS#1 v1.5, ECDSA P-256/P-384), so the textbook math here has no
secret to leak through timing.

Checks, in order:
  1. The receipt token parses and its payload is canonical JSON (spec §6.1).
  2. The text hash: SHA-256(nonce || normalized text) equals `th` (spec §6.3).
  3. The key card's public key has the receipt's `kid`, and the ES256 signature verifies.
  4. The key card's attestation chain follows the supported Android profile and ends
     at a pinned Google hardware-attestation root key (google-attestation-roots.json).
  5. The root-nearest attestation is for the receipt key and says TEE or StrongBox,
     this app's package, and a signing digest listed in trusted-builds.json.
  6. Optional (--online): Google's attestation revocation list.

Offline by default. Nothing about the receipt or the text is ever sent anywhere; --online
only downloads Google's public revocation list.

The attestation challenge is a constant per key, so a chain proves the key's properties,
never freshness (spec §7.2). Results are evidence, not proof (spec §3).
"""

import argparse
import base64
import datetime
import hashlib
import json
import re
import sys
import unicodedata
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
APP_PACKAGE = "io.github.daddymean.agentickeyboard"
REVOCATION_URL = "https://android.googleapis.com/attestation/status"
KEY_DESCRIPTION_OID = "1.3.6.1.4.1.11129.2.1.17"
PROVISIONING_OID = "1.3.6.1.4.1.11129.2.1.30"
BASIC_CONSTRAINTS_OID = "2.5.29.19"
KEY_USAGE_OID = "2.5.29.15"
SHARE_FIELDS = ("ty", "sw", "as", "ai", "pa", "in", "uw")

TOKEN_RE = re.compile(r"⟦pot1\.([A-Za-z0-9_-]+)\.([A-Za-z0-9_-]+)⟧")
# Kotlin's `\s` (Java regex default): ASCII whitespace only.
TOKEN_STRIP_RE = re.compile(r"[ \t\n\x0b\x0c\r]*⟦pot1\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+⟧")

SECURITY_LEVELS = {0: "Software", 1: "TrustedEnvironment", 2: "StrongBox"}
BOOT_STATES = {0: "Verified", 1: "SelfSigned", 2: "Unverified", 3: "Failed"}
CAVEAT = "Evidence, not proof: see the spec's \"What a receipt can't prove\"."


# --- text normalization: must match ReceiptFormat.normalize byte for byte --------------

def _kotlin_whitespace(c):
    """Kotlin's Char.isWhitespace: Java isWhitespace or isSpaceChar."""
    return c in "\t\n\x0b\x0c\r\x1c\x1d\x1e\x1f" or unicodedata.category(c) in ("Zs", "Zl", "Zp")


def normalize(text):
    text = TOKEN_STRIP_RE.sub("", text)
    text = unicodedata.normalize("NFC", text)
    lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    trimmed = []
    for line in lines:
        end = len(line)
        while end > 0 and _kotlin_whitespace(line[end - 1]):
            end -= 1
        trimmed.append(line[:end])
    nonempty = [i for i, l in enumerate(trimmed) if l]
    if not nonempty:
        return ""
    return "\n".join(trimmed[nonempty[0]:nonempty[-1] + 1])


def text_hash(nonce, text):
    return b64url(hashlib.sha256(nonce + normalize(text).encode("utf-8")).digest())


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def b64url_decode(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def canonical_json(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


# --- DER -------------------------------------------------------------------------------

class Der:
    """One DER element: tag class/number, constructed flag, and its content bytes."""

    def __init__(self, data, start, tag_class, constructed, number, content_start, end):
        self.data, self.start, self.cls, self.constructed = data, start, tag_class, constructed
        self.number, self.content_start, self.end = number, content_start, end

    @property
    def content(self):
        return self.data[self.content_start:self.end]

    @property
    def raw(self):
        return self.data[self.start:self.end]

    def children(self):
        out, i = [], self.content_start
        while i < self.end:
            child = der_read(self.data, i)
            out.append(child)
            i = child.end
        if i != self.end:
            raise ValueError("DER: children overrun")
        return out


def der_read(data, i):
    start = i
    if i >= len(data):
        raise ValueError("DER: truncated")
    b = data[i]
    i += 1
    cls, constructed, number = b >> 6, bool(b & 0x20), b & 0x1F
    if number == 0x1F:  # high tag number (e.g. [704], [709] in the attestation extension)
        number = 0
        while True:
            b = data[i]
            i += 1
            number = (number << 7) | (b & 0x7F)
            if not b & 0x80:
                break
    length = data[i]
    i += 1
    if length & 0x80:
        n = length & 0x7F
        if n == 0 or n > 4:
            raise ValueError("DER: unsupported length")
        length = int.from_bytes(data[i:i + n], "big")
        i += n
    end = i + length
    if end > len(data):
        raise ValueError("DER: length past end")
    return Der(data, start, cls, constructed, number, i, end)


def der_oid(content):
    first = content[0]
    parts = [str(min(first // 40, 2)), str(first - 40 * min(first // 40, 2))]
    value = 0
    for b in content[1:]:
        value = (value << 7) | (b & 0x7F)
        if not b & 0x80:
            parts.append(str(value))
            value = 0
    return ".".join(parts)


def der_int(content):
    return int.from_bytes(content, "big", signed=True)


# --- curves and signatures (verification only) -----------------------------------------

class Curve:
    def __init__(self, name, p, b, gx, gy, n):
        self.name, self.p, self.a, self.b, self.g, self.n = name, p, p - 3, b, (gx, gy), n
        self.size = (n.bit_length() + 7) // 8

    def on_curve(self, pt):
        x, y = pt
        return 0 <= x < self.p and 0 <= y < self.p and (y * y - (x * x * x + self.a * x + self.b)) % self.p == 0

    def add(self, p1, p2):
        if p1 is None:
            return p2
        if p2 is None:
            return p1
        (x1, y1), (x2, y2), p = p1, p2, self.p
        if x1 == x2:
            if (y1 + y2) % p == 0:
                return None
            lam = (3 * x1 * x1 + self.a) * pow(2 * y1, -1, p) % p
        else:
            lam = (y2 - y1) * pow(x2 - x1, -1, p) % p
        x3 = (lam * lam - x1 - x2) % p
        return x3, (lam * (x1 - x3) - y1) % p

    def mul(self, k, pt):
        result = None
        while k:
            if k & 1:
                result = self.add(result, pt)
            pt = self.add(pt, pt)
            k >>= 1
        return result


P256 = Curve(
    "P-256",
    2**256 - 2**224 + 2**192 + 2**96 - 1,
    0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B,
    0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296,
    0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5,
    0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551,
)
P384 = Curve(
    "P-384",
    2**384 - 2**128 - 2**96 + 2**32 - 1,
    0xB3312FA7E23EE7E4988E056BE3F82D19181D9C6EFE8141120314088F5013875AC656398D8A2ED19D2A85C8EDD3EC2AEF,
    0xAA87CA22BE8B05378EB1C71EF320AD746E1D3B628BA79B9859F741E082542A385502F25DBF55296C3A545E3872760AB7,
    0x3617DE4A96262C6F5D9E98BF9292DC29F8F41DBD289A147CE9DA3113B5F0B8C00A60B1CE1D7E819D7A431D7C90EA0E5F,
    0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFC7634D81F4372DDF581A0DB248B0A77AECEC196ACCC52973,
)
CURVES = {"1.2.840.10045.3.1.7": P256, "1.3.132.0.34": P384}
HASHES = {
    "1.2.840.10045.4.3.2": ("ecdsa", "sha256"),
    "1.2.840.10045.4.3.3": ("ecdsa", "sha384"),
    "1.2.840.113549.1.1.11": ("rsa", "sha256"),
    "1.2.840.113549.1.1.12": ("rsa", "sha384"),
    "1.2.840.113549.1.1.13": ("rsa", "sha512"),
}
DIGEST_INFO = {  # DER DigestInfo prefixes for PKCS#1 v1.5 (RFC 8017 §9.2)
    "sha256": bytes.fromhex("3031300d060960864801650304020105000420"),
    "sha384": bytes.fromhex("3041300d060960864801650304020205000430"),
    "sha512": bytes.fromhex("3051300d060960864801650304020305000440"),
}


class PublicKey:
    """An RSA or EC public key from a DER SubjectPublicKeyInfo."""

    def __init__(self, spki_der):
        self.der = spki_der
        spki = der_read(spki_der, 0)
        alg, bits = spki.children()
        alg_parts = alg.children()
        alg_oid = der_oid(alg_parts[0].content)
        key = bits.content[1:]  # skip the BIT STRING's unused-bits byte
        if alg_oid == "1.2.840.10045.2.1":
            self.kind = "ec"
            self.curve = CURVES.get(der_oid(alg_parts[1].content))
            if self.curve is None:
                raise ValueError("unsupported EC curve")
            size = self.curve.size
            if len(key) != 1 + 2 * size or key[0] != 4:
                raise ValueError("EC key is not an uncompressed point")
            self.point = (int.from_bytes(key[1:1 + size], "big"), int.from_bytes(key[1 + size:], "big"))
            if not self.curve.on_curve(self.point):
                raise ValueError("EC key not on its curve")
        elif alg_oid == "1.2.840.113549.1.1.1":
            self.kind = "rsa"
            n, e = der_read(key, 0).children()
            self.n, self.e = der_int(n.content), der_int(e.content)
        else:
            raise ValueError("unsupported key algorithm " + alg_oid)

    def verify_ecdsa(self, hash_name, message, r, s):
        if self.kind != "ec":
            return False
        c = self.curve
        if not (0 < r < c.n and 0 < s < c.n):
            return False
        digest = hashlib.new(hash_name, message).digest()
        e = int.from_bytes(digest, "big")
        excess = len(digest) * 8 - c.n.bit_length()
        if excess > 0:
            e >>= excess
        w = pow(s, -1, c.n)
        pt = c.add(c.mul(e * w % c.n, c.g), c.mul(r * w % c.n, self.point))
        return pt is not None and pt[0] % c.n == r

    def verify_der_ecdsa(self, hash_name, message, der_sig):
        try:
            r, s = (der_int(x.content) for x in der_read(der_sig, 0).children())
        except (ValueError, IndexError):
            return False
        return self.verify_ecdsa(hash_name, message, r, s)

    def verify_rsa(self, hash_name, message, sig):
        if self.kind != "rsa":
            return False
        k = (self.n.bit_length() + 7) // 8
        if len(sig) != k:
            return False
        em = pow(int.from_bytes(sig, "big"), self.e, self.n).to_bytes(k, "big")
        t = DIGEST_INFO[hash_name] + hashlib.new(hash_name, message).digest()
        expected = b"\x00\x01" + b"\xff" * (k - len(t) - 3) + b"\x00" + t
        return em == expected


# --- X.509 and the key attestation extension -------------------------------------------

def cert_time(value):
    text = value.content.decode("ascii")
    if value.number == 23 and re.fullmatch(r"[0-9]{12}Z", text):
        text = ("19" if text[:2] >= "50" else "20") + text
    elif value.number != 24 or not re.fullmatch(r"[0-9]{14}Z", text):
        raise ValueError("unsupported certificate time")
    return datetime.datetime.strptime(text, "%Y%m%d%H%M%SZ").replace(tzinfo=datetime.timezone.utc)


class Cert:
    def __init__(self, der):
        self.der = der
        cert = der_read(der, 0)
        if cert.end != len(der):
            raise ValueError("trailing certificate bytes")
        tbs, sig_alg, sig = cert.children()
        self.tbs = tbs.raw
        self.sig_alg = der_oid(sig_alg.children()[0].content)
        self.signature = sig.content[1:]
        fields = tbs.children()
        idx = 1 if fields[0].cls == 2 and fields[0].number == 0 else 0
        if fields[idx + 1].raw != sig_alg.raw or not sig.content or sig.content[0] != 0:
            raise ValueError("inconsistent certificate signature")
        self.serial = der_int(fields[idx].content)
        self.issuer = fields[idx + 2].raw
        self.not_before, self.not_after = map(cert_time, fields[idx + 3].children())
        self.subject = fields[idx + 4].raw
        self.spki = fields[idx + 5].raw
        self.extensions = {}
        self.critical = set()
        for f in fields[idx + 6:]:
            if f.cls == 2 and f.number == 3:
                for ext in f.children()[0].children():
                    parts = ext.children()
                    oid = der_oid(parts[0].content)
                    if oid in self.extensions or len(parts) not in (2, 3):
                        raise ValueError("invalid certificate extension")
                    self.extensions[oid] = parts[-1].content
                    if len(parts) == 3:
                        if parts[1].content != b"\xff":
                            raise ValueError("invalid extension critical flag")
                        self.critical.add(oid)

    def permits_issuing(self, ca_below):
        constraints = self.extensions.get(BASIC_CONSTRAINTS_OID)
        if constraints is None:
            return False
        fields = der_read(constraints, 0).children()
        if not fields or len(fields) > 2 or fields[0].number != 1 or fields[0].content != b"\xff":
            return False
        if len(fields) == 2 and (fields[1].number != 2 or not 0 <= ca_below <= der_int(fields[1].content)):
            return False
        usage = self.extensions.get(KEY_USAGE_OID)
        if usage is None:
            return True
        bits = der_read(usage, 0)
        return bits.number == 3 and len(bits.content) >= 2 and bool(bits.content[1] & 0x04)

    def signed_by(self, issuer_key):
        scheme = HASHES.get(self.sig_alg)
        if scheme is None:
            return False
        kind, hash_name = scheme
        if kind == "ecdsa":
            return issuer_key.verify_der_ecdsa(hash_name, self.tbs, self.signature)
        return issuer_key.verify_rsa(hash_name, self.tbs, self.signature)


def parse_key_description(ext_value):
    """KeyDescription (Android key attestation): the fields the verifier needs."""
    seq = der_read(ext_value, 0).children()
    out = {
        "attestation_version": der_int(seq[0].content),
        "security_level": SECURITY_LEVELS.get(der_int(seq[1].content), "Unknown"),
        "challenge": seq[4].content,
        "packages": [],
        "signature_digests": [],
        "verified_boot": None,
        "device_locked": None,
    }
    for auth_list in (seq[6], seq[7]):  # softwareEnforced, hardwareEnforced
        for item in auth_list.children():
            if item.cls != 2:
                continue
            inner = item.children()[0]
            if item.number == 709:  # attestationApplicationId: OCTET STRING wrapping a SEQUENCE
                infos, digests = der_read(inner.content, 0).children()
                for info in infos.children():
                    name = info.children()[0].content.decode("utf-8", "replace")
                    out["packages"].append(name)
                out["signature_digests"] = [d.content.hex() for d in digests.children()]
            elif item.number == 704:  # rootOfTrust
                rot = inner.children()
                out["device_locked"] = rot[1].content != b"\x00"
                out["verified_boot"] = BOOT_STATES.get(der_int(rot[2].content), "Unknown")
    return out


# --- verification ----------------------------------------------------------------------

def load_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def default_roots():
    return {k["spki_sha256"]: k["name"] for k in load_json(HERE / "google-attestation-roots.json")["keys"]}


def default_builds():
    return load_json(HERE / "trusted-builds.json")


def find_token(text):
    m = TOKEN_RE.search(text)
    return (m.group(1), m.group(2)) if m else None


def verify(text, token=None, key_cards=(), roots=None, builds=None, revocations=None):
    """Returns a dict: `verdict` ("valid" | "valid-with-warnings" | "invalid"), the
    receipt's claims, and `problems` / `warnings` as plain sentences."""
    roots = default_roots() if roots is None else roots
    builds = default_builds() if builds is None else builds
    problems, warnings = [], []
    result = {"verdict": "invalid", "problems": problems, "warnings": warnings, "caveat": CAVEAT}

    parts = find_token(token) if token else find_token(text)
    if not parts:
        problems.append("No Proof of Thought receipt (⟦pot1.…⟧) found.")
        return result
    try:
        payload_bytes = b64url_decode(parts[0])
        signature = b64url_decode(parts[1])
        payload = json.loads(payload_bytes.decode("utf-8"))
    except (ValueError, RecursionError):
        problems.append("The receipt is damaged and can't be read.")
        return result
    if not isinstance(payload, dict) or type(payload.get("v")) is not int or payload["v"] != 1:
        problems.append("Unknown receipt version.")
        return result
    try:
        canonical = canonical_json(payload).encode("utf-8") == payload_bytes
    except (UnicodeError, RecursionError):
        canonical = False
    if not canonical:
        problems.append("The receipt's payload isn't in canonical form.")
        return result
    try:
        nonce = payload_nonce(payload)
    except (TypeError, ValueError):
        problems.append("The receipt's payload fields are invalid.")
        return result
    result["receipt"] = payload
    result["human_input"] = payload["ty"] + payload["sw"]

    if text_hash(nonce, text) != payload.get("th"):
        problems.append("The text doesn't match the receipt: it was changed after signing, or the receipt belongs to other text.")

    card = next((c for c in key_cards if isinstance(c, dict) and c.get("kid") == payload["kid"]), None)
    if card is None:
        problems.append("No key card for key " + str(payload.get("kid")) + ". Ask the sender to share it once.")
        return _finish(result)
    try:
        pub_der = base64.b64decode(card["pub"], validate=True)
        pub = PublicKey(pub_der)
    except (KeyError, ValueError, TypeError, IndexError):
        problems.append("The key card's public key can't be read.")
        return _finish(result)
    if hashlib.sha256(pub_der).digest()[:8].hex() != payload["kid"]:
        problems.append("The key card's key doesn't have the receipt's key id.")
        return _finish(result)
    if len(signature) != 64 or getattr(pub, "curve", None) is not P256 or not pub.verify_ecdsa(
        "sha256", payload_bytes, int.from_bytes(signature[:32], "big"), int.from_bytes(signature[32:], "big")
    ):
        problems.append("The signature doesn't verify: the receipt was forged or altered.")

    result["attestation"] = _check_chain(card, pub_der, roots, builds, revocations, problems, warnings)
    return _finish(result)


def payload_nonce(payload):
    shares = [payload.get(k) for k in SHARE_FIELDS]
    if any(type(n) is not int or not 0 <= n <= 100 for n in shares) or sum(shares) not in (0, 100):
        raise ValueError("invalid shares")
    if not isinstance(payload.get("kid"), str) or not re.fullmatch(r"[0-9a-f]{16}", payload["kid"]):
        raise ValueError("invalid key ID")
    if not isinstance(payload.get("t"), str) or type(payload.get("stats_v")) is not int:
        raise ValueError("invalid date or stats version")
    stats = payload.get("st")
    if not isinstance(stats, dict) or any(not isinstance(v, str) for v in stats.values()):
        raise ValueError("invalid stats")
    values = []
    for key, size in (("n", 12), ("th", 32)):
        encoded = payload.get(key)
        if not isinstance(encoded, str) or not re.fullmatch(r"[A-Za-z0-9_-]+", encoded):
            raise ValueError("invalid base64url field")
        value = b64url_decode(encoded)
        if len(value) != size or b64url(value) != encoded:
            raise ValueError("invalid base64url length or padding bits")
        values.append(value)
    return values[0]


def verification_time():
    return datetime.datetime.now(datetime.timezone.utc)


def _check_chain(card, pub_der, roots, builds, revocations, problems, warnings):
    info = {"root": None}
    try:
        encoded = card.get("chain", [])
        if not isinstance(encoded, list) or len(encoded) > 12 or any(
            not isinstance(c, str) or len(c) > 32768 for c in encoded
        ):
            raise ValueError("unexpected chain shape")
        chain = [Cert(base64.b64decode(c, validate=True)) for c in encoded]
    except (ValueError, IndexError):
        problems.append("The key card's attestation chain can't be read.")
        return info
    if len(chain) < 2:
        problems.append("The key card has no complete attestation chain.")
        return info
    root_name = roots.get(hashlib.sha256(chain[-1].spki).hexdigest())
    if root_name is None:
        problems.append("The attestation chain doesn't end at a Google hardware-attestation root key.")
        return info
    root = chain[-1]
    try:
        root_ok = root.issuer == root.subject and root.signed_by(PublicKey(root.spki))
    except (ValueError, IndexError):
        root_ok = False
    if not root_ok:
        problems.append("The pinned root certificate is not self-signed.")
        return info
    info["root"] = root_name
    now = verification_time()
    supported_critical = {BASIC_CONSTRAINTS_OID, KEY_USAGE_OID}
    ca_below = 0
    for index, (child, parent) in enumerate(zip(chain, chain[1:])):
        try:
            ok = (child.issuer == parent.subject and child.not_before <= now <= child.not_after
                  and not (child.critical - supported_critical) and parent.permits_issuing(ca_below)
                  and child.signed_by(PublicKey(parent.spki)))
        except (ValueError, IndexError):
            ok = False
        if not ok:
            problems.append("The attestation chain is broken or outside the supported Android certificate profile.")
            return info
        if parent.issuer != parent.subject and index + 1 < len(chain) - 1:
            ca_below += 1

    # Android specifies the first attestation extension when walking from the root.
    attest_index = next((i for i in range(len(chain) - 2, -1, -1)
                         if KEY_DESCRIPTION_OID in chain[i].extensions), None)
    provision_index = next((i for i in range(len(chain) - 2, -1, -1)
                            if PROVISIONING_OID in chain[i].extensions), None)
    if attest_index is None:
        problems.append("The certificate chain has no key attestation data.")
        return info
    if provision_index is not None and attest_index != provision_index - 1:
        problems.append("The key attestation doesn't follow the provisioning certificate.")
        return info
    attestation = chain[attest_index]
    if attestation.spki != pub_der:
        problems.append("The attestation chain is for a different key than the key card's.")
        return info
    ext = attestation.extensions[KEY_DESCRIPTION_OID]
    try:
        kd = parse_key_description(ext)
    except (ValueError, IndexError):
        problems.append("The key attestation data can't be read.")
        return info
    info.update({k: v for k, v in kd.items() if k != "challenge"})
    if kd["security_level"] not in ("TrustedEnvironment", "StrongBox"):
        problems.append("The key isn't in secure hardware (" + kd["security_level"] + ").")
    if APP_PACKAGE not in kd["packages"]:
        problems.append("The key belongs to another app (" + ", ".join(kd["packages"]) + "), not Agentickeyboard.")

    trusted = {d.lower().replace(":", "") for d in (b["sha256"] for b in builds.get("trusted", []))}
    untrusted = {b["sha256"].lower().replace(":", ""): b["name"] for b in builds.get("untrusted", [])}
    digests = set(kd["signature_digests"])
    if digests & trusted:
        info["build"] = "trusted"
    elif digests & set(untrusted):
        info["build"] = "untrusted: " + untrusted[next(iter(digests & set(untrusted)))]
        problems.append("Debug or unknown build: not trustworthy (" + info["build"] + ").")
    else:
        info["build"] = "unknown"
        problems.append("Debug or unknown build: its signing key isn't in trusted-builds.json.")

    if kd["verified_boot"] != "Verified":
        warnings.append("The phone's verified boot state is " + str(kd["verified_boot"]) + ", not Verified.")
    if revocations is None:
        info["revocation"] = "not checked (offline)"
        warnings.append("Revocation not checked (offline). Use --online to check Google's list.")
    else:
        revoked = [c for c in chain if format(c.serial, "x") in revocations]
        info["revocation"] = "revoked" if revoked else "ok"
        if revoked:
            problems.append("A certificate in the attestation chain has been revoked by Google.")
    return info


def _finish(result):
    if not result["problems"]:
        result["verdict"] = "valid-with-warnings" if result["warnings"] else "valid"
    return result


def fetch_revocations():
    """Google's public revocation list. Sends nothing about the receipt."""
    with urllib.request.urlopen(REVOCATION_URL, timeout=20) as resp:
        return {k.lower(): v for k, v in json.load(resp).get("entries", {}).items()}


def summary(result):
    lines = []
    verdict = {"valid": "✅ VALID", "valid-with-warnings": "✅ VALID (with warnings)", "invalid": "❌ NOT VALID"}[result["verdict"]]
    lines.append(verdict)
    r = result.get("receipt")
    if r:
        mix = [str(result["human_input"]) + "% human-input (typed " + str(r.get("ty", 0)) + "%, swiped " + str(r.get("sw", 0)) + "%)"]
        for k, label in (("as", "assisted"), ("ai", "AI"), ("pa", "pasted"), ("in", "inserted"), ("uw", "unwitnessed")):
            if r.get(k):
                mix.append(str(r[k]) + "% " + label)
        lines.append("Origin: " + " · ".join(mix))
        st = r.get("st", {})
        if st:
            lines.append("Composition: " + ", ".join(k + "=" + v for k, v in sorted(st.items())) + " (stats v" + str(r.get("stats_v")) + ")")
        lines.append("Signed on: " + str(r.get("t")) + "   key: " + str(r.get("kid")))
    a = result.get("attestation") or {}
    if a.get("root"):
        lines.append("Attestation: " + a["root"] + " · " + str(a.get("security_level")) + " · boot " + str(a.get("verified_boot")) + " · build " + str(a.get("build")) + " · revocation " + str(a.get("revocation")))
    for p in result["problems"]:
        lines.append("✗ " + p)
    for w in result["warnings"]:
        lines.append("⚠ " + w)
    lines.append(result["caveat"])
    return "\n".join(lines)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Verify a Proof of Thought receipt against the text it came with.")
    ap.add_argument("text", help="file with the received message (may include the receipt), or - for stdin")
    ap.add_argument("--token", help="the receipt, if it isn't in the text")
    ap.add_argument("--key-card", action="append", default=[], help="key card JSON file (repeatable)")
    ap.add_argument("--online", action="store_true", help="also check Google's revocation list (downloads it; sends nothing)")
    ap.add_argument("--json", action="store_true", help="print the full result as JSON")
    ap.add_argument("--roots", help=argparse.SUPPRESS)  # tests: extra roots file
    ap.add_argument("--builds", help=argparse.SUPPRESS)  # tests: alternative trusted-builds file
    args = ap.parse_args(argv)

    text = sys.stdin.read() if args.text == "-" else Path(args.text).read_text(encoding="utf-8")
    try:
        cards = [load_json(p) for p in args.key_card]
    except (OSError, ValueError, RecursionError):
        result = {"verdict": "invalid", "problems": ["A key card file is unreadable or isn't valid JSON."],
                  "warnings": [], "caveat": CAVEAT}
    else:
        roots = default_roots()
        if args.roots:
            roots.update({k["spki_sha256"]: k["name"] for k in load_json(args.roots)["keys"]})
        builds = load_json(args.builds) if args.builds else default_builds()
        revocations = fetch_revocations() if args.online else None
        result = verify(text, args.token, cards, roots, builds, revocations)
    if args.json:
        print(json.dumps(result, indent=2, ensure_ascii=False, default=str))
    else:
        print(summary(result))
    return 0 if result["verdict"] != "invalid" else 1


if __name__ == "__main__":
    sys.exit(main())
