"""Proof of Thought verifier tests (standard library only; Node for the browser engine).

The golden vectors were signed by the app's own Kotlin ReceiptIssuer
(tools/proof-of-thought/testdata/SignVectors.kt), so these tests pin the real format.
"""

import base64
import datetime
import hashlib
import importlib.util
import io
import json
import re
import shutil
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
POT = ROOT / "tools" / "proof-of-thought"
DATA = POT / "testdata"

spec = importlib.util.spec_from_file_location("potverify", POT / "potverify.py")
pv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pv)


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


VECTORS = load(DATA / "vectors.json")["vectors"]
CARDS = list(load(DATA / "keycards.json").values())
TEST_ROOTS = {**pv.default_roots(), **{k["spki_sha256"]: k["name"] for k in load(DATA / "test-roots.json")["keys"]}}
TEST_BUILDS = load(DATA / "test-builds.json")


def vector(vid):
    return next(v for v in VECTORS if v["id"] == vid)


def check(text, token=None, cards=CARDS, revocations=None, roots=TEST_ROOTS, builds=TEST_BUILDS):
    return pv.verify(text, token, cards, roots, builds, {} if revocations is None else revocations)


class GoldenVectorTest(unittest.TestCase):
    def test_every_vector_gets_its_expected_verdict(self):
        self.assertGreaterEqual(len(VECTORS), 10)
        for v in VECTORS:
            with self.subTest(v["id"]):
                self.assertEqual(v["expect"], check(v["text"])["verdict"], check(v["text"])["problems"])

    def test_mixed_receipt_reports_ai_and_human_shares(self):
        r = check(vector("mixed_strongbox")["text"])
        self.assertEqual("StrongBox", r["attestation"]["security_level"])
        self.assertGreater(r["receipt"]["ai"], 0)
        self.assertEqual(r["receipt"]["ty"] + r["receipt"]["sw"], r["human_input"])
        self.assertEqual(100, sum(r["receipt"][k] for k in ("ty", "sw", "as", "ai", "pa", "in", "uw")))

    def test_offline_by_default_is_a_warning_not_a_failure(self):
        v = vector("typed_valid")
        r = pv.verify(v["text"], None, CARDS, TEST_ROOTS, TEST_BUILDS, None)
        self.assertEqual("valid-with-warnings", r["verdict"])
        self.assertIn("not checked", r["attestation"]["revocation"])

    def test_production_trust_rejects_the_test_chain(self):
        r = pv.verify(vector("typed_valid")["text"], None, CARDS, None, None, None)
        self.assertEqual("invalid", r["verdict"])
        self.assertIn("Google hardware-attestation root", r["problems"][0])

    def test_a_revoked_certificate_fails(self):
        card = next(c for c in CARDS if c["kid"] == check(vector("typed_valid")["text"])["receipt"]["kid"])
        leaf = pv.Cert(base64.b64decode(card["chain"][0]))
        r = check(vector("typed_valid")["text"], revocations={format(leaf.serial, "x"): {"status": "REVOKED"}})
        self.assertEqual("invalid", r["verdict"])
        self.assertEqual("revoked", r["attestation"]["revocation"])

    def test_malformed_payload_is_invalid_without_exposing_claims(self):
        for payload in ({"v": 1}, {"v": 1, "ty": "bad", "sw": 0}):
            with self.subTest(payload=payload):
                encoded = pv.b64url(pv.canonical_json(payload).encode("utf-8"))
                result = check("message", token=f"⟦pot1.{encoded}.AA⟧")
                self.assertEqual("invalid", result["verdict"])
                self.assertNotIn("receipt", result)
                self.assertIn("payload", " ".join(result["problems"]).lower())

    def test_malformed_key_cards_are_ignored_or_rejected(self):
        v = vector("typed_valid")
        self.assertEqual("invalid", check(v["text"], cards=[None, 42])["verdict"])

    def test_non_list_attestation_chain_returns_invalid(self):
        v = vector("typed_valid")
        cards = [dict(card, chain=42) for card in CARDS]
        self.assertEqual("invalid", check(v["text"], cards=cards)["verdict"])

    def test_expired_attestation_chain_is_invalid(self):
        with patch.object(pv, "verification_time", return_value=datetime.datetime(2040, 1, 1, tzinfo=datetime.timezone.utc)):
            result = check(vector("typed_valid")["text"])
        self.assertEqual("invalid", result["verdict"])
        self.assertIn("certificate profile", " ".join(result["problems"]))

    def test_cli_reports_bad_key_card_json_without_a_traceback(self):
        with tempfile.TemporaryDirectory() as tmp:
            card = Path(tmp) / "card.json"
            card.write_text("{", encoding="utf-8")
            output = io.StringIO()
            with patch.object(pv.sys, "stdin", io.StringIO(vector("typed_valid")["text"])), redirect_stdout(output):
                code = pv.main(["-", "--key-card", str(card), "--json"])
        self.assertEqual(1, code)
        self.assertEqual("invalid", json.loads(output.getvalue())["verdict"])
        self.assertIn("key card", " ".join(json.loads(output.getvalue())["problems"]))

    def test_missing_or_wrong_key_card(self):
        text = vector("typed_valid")["text"]
        self.assertIn("No key card", check(text, cards=[])["problems"][0])
        other = [c for c in CARDS if c["kid"] != check(text)["receipt"]["kid"]]
        self.assertIn("No key card", check(text, cards=other)["problems"][0])

    def test_the_receipt_can_travel_apart_from_the_text(self):
        v = vector("typed_valid")
        text_only = pv.TOKEN_STRIP_RE.sub("", v["text"])
        self.assertEqual("valid", check(text_only, token=v["token"])["verdict"])


class TamperTest(unittest.TestCase):
    def setUp(self):
        self.v = vector("typed_valid")
        self.payload_b64, self.sig_b64 = pv.find_token(self.v["token"])
        self.payload = json.loads(pv.b64url_decode(self.payload_b64))

    def token(self, payload_bytes, sig_b64=None):
        return "⟦pot1." + pv.b64url(payload_bytes) + "." + (sig_b64 or self.sig_b64) + "⟧"

    def test_changed_shares_break_the_signature(self):
        forged = dict(self.payload, ty=self.payload["ty"] - 50, ai=50)
        r = check("see you at 6", token=self.token(pv.canonical_json(forged).encode()))
        self.assertEqual("invalid", r["verdict"])
        self.assertTrue(any("signature" in p for p in r["problems"]))

    def test_non_canonical_payload_is_refused(self):
        r = check("see you at 6", token=self.token(json.dumps(self.payload, indent=1).encode()))
        self.assertIn("canonical", r["problems"][0])

    def test_garbage_and_absent_receipts(self):
        self.assertIn("No Proof of Thought receipt", check("hello")["problems"][0])
        self.assertIn("damaged", check("x ⟦pot1.!!!!.@@@@⟧", token="⟦pot1.AAAA.AAAA⟧")["problems"][0])

    def test_a_flipped_signature_bit_fails(self):
        sig = bytearray(pv.b64url_decode(self.sig_b64))
        sig[10] ^= 1
        r = check("see you at 6", token=self.token(pv.b64url_decode(self.payload_b64), pv.b64url(bytes(sig))))
        self.assertTrue(any("signature" in p for p in r["problems"]))


class NormalizationTest(unittest.TestCase):
    def test_matches_the_kotlin_rules(self):
        self.assertEqual("Hello\nworld", pv.normalize("Hello  \r\nworld\r\n\r\n"))
        self.assertEqual("Hello\nworld", pv.normalize("\n\nHello\nworld ⟦pot1.abc_-.def⟧"))
        self.assertEqual("a", pv.normalize("a   "))  # Kotlin trimEnd strips no-break spaces too
        self.assertEqual("a\u0085", pv.normalize("a\u0085"))  # ...but not NEL (not whitespace in Java)
        self.assertEqual(pv.normalize("café"), pv.normalize("café"))
        self.assertNotEqual(pv.normalize('"hi"'), pv.normalize("“hi”"))


class TrustAnchorTest(unittest.TestCase):
    def test_pinned_roots_match_their_certificates_and_self_verify(self):
        """Google's real root certificates, checked with this file's own RSA and P-384 code."""
        doc = load(POT / "google-attestation-roots.json")
        self.assertEqual(2, len(doc["keys"]))
        for k in doc["keys"]:
            with self.subTest(k["name"]):
                b64 = "".join(l for l in k["certificate_pem"].splitlines() if "CERTIFICATE" not in l)
                cert = pv.Cert(base64.b64decode(b64))
                self.assertEqual(k["spki_sha256"], hashlib.sha256(cert.spki).hexdigest())
                self.assertTrue(cert.signed_by(pv.PublicKey(cert.spki)))

    def test_curve_generators_are_on_their_curves(self):
        for curve in (pv.P256, pv.P384):
            self.assertTrue(curve.on_curve(curve.g))
            self.assertIsNone(curve.mul(curve.n, curve.g))

    def test_trusted_builds_start_empty_and_name_the_debug_key(self):
        builds = load(POT / "trusted-builds.json")
        self.assertEqual([], builds["trusted"])
        self.assertIn("4334534dd5a8a6e953bcd28bee2e3f8d97c862992f549f54029d8f38c7b43414", [b["sha256"] for b in builds["untrusted"]])

    def test_the_page_embeds_exactly_the_trust_files(self):
        html = (POT / "verifier.html").read_text(encoding="utf-8")
        for block_id, name in (("pot-roots", "google-attestation-roots.json"), ("pot-builds", "trusted-builds.json")):
            m = re.search(r'<script type="application/json" id="' + block_id + r'">(.*?)</script>', html, re.S)
            self.assertIsNotNone(m, block_id)
            self.assertEqual(load(POT / name), json.loads(m.group(1)), name + " drifted from verifier.html")

    def test_the_page_makes_no_network_requests(self):
        html = (POT / "verifier.html").read_text(encoding="utf-8")
        self.assertIn("connect-src 'none'", html)
        for s in (POT / "pot-verify.js").read_text(encoding="utf-8"), html:
            self.assertNotRegex(s, r"\bfetch\(|XMLHttpRequest|WebSocket|sendBeacon")


class CliTest(unittest.TestCase):
    def test_exit_codes_and_summary(self):
        with tempfile.TemporaryDirectory() as d:
            text = Path(d) / "msg.txt"
            text.write_text(vector("typed_valid")["text"], encoding="utf-8")
            card = Path(d) / "card.json"
            kid = check(vector("typed_valid")["text"])["receipt"]["kid"]
            card.write_text(json.dumps(next(c for c in CARDS if c["kid"] == kid)), encoding="utf-8")
            args = [str(text), "--key-card", str(card), "--roots", str(DATA / "test-roots.json"), "--builds", str(DATA / "test-builds.json")]
            buf = io.StringIO()
            with redirect_stdout(buf):
                self.assertEqual(0, pv.main(args))
            self.assertIn("100% human-input", buf.getvalue())
            self.assertIn("Revocation not checked", buf.getvalue())
            with redirect_stdout(io.StringIO()):
                self.assertEqual(1, pv.main([str(text), "--key-card", str(card)]))  # production trust


@unittest.skipUnless(shutil.which("node"), "node not installed")
class BrowserEngineTest(unittest.TestCase):
    def test_js_engine_matches_every_vector(self):
        out = subprocess.run(["node", str(POT / "test_vectors.cjs")], capture_output=True, text=True, timeout=120)
        self.assertEqual(0, out.returncode, out.stderr)
        results = {r["id"]: r for r in json.loads(out.stdout)}
        for v in VECTORS:
            with self.subTest(v["id"]):
                self.assertEqual(v["expect"], results[v["id"]]["verdict"], results[v["id"]]["problems"])
                if v["expect"] != "invalid":
                    self.assertEqual(check(v["text"])["human_input"], results[v["id"]]["human_input"])
        self.assertEqual("invalid", results["production_trust"]["verdict"])


if __name__ == "__main__":
    unittest.main()
