#!/usr/bin/env python3
"""Developer-only: regenerates the Proof of Thought golden vectors. Not run in CI.

Needs the `cryptography` package (Apache-2.0/BSD) to mint throwaway test chains; the
verifier itself needs nothing beyond the standard library.

  1. python3 make_testdata.py chains KEYS_DIR
     Writes test key cards here and their leaf private keys to KEYS_DIR (keep that outside
     the repo; the keys are throwaway, but nothing that looks like a key gets committed).
  2. Run SignVectors.kt (see its header) against KEYS_DIR: the app's own Kotlin
     ReceiptIssuer signs the receipts, so the vectors pin the real format.
  3. python3 make_testdata.py assemble KEYS_DIR
     Writes vectors.json from the Kotlin output.
"""

import base64
import datetime
import hashlib
import json
import sys
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa
from cryptography.x509.oid import NameOID

HERE = Path(__file__).resolve().parent
APP = "io.github.daddymean.agentickeyboard"
TEST_RELEASE_DIGEST = hashlib.sha256(b"pot test release signing cert").hexdigest()
DEBUG_DIGEST = "4334534dd5a8a6e953bcd28bee2e3f8d97c862992f549f54029d8f38c7b43414"


def tlv(tag, content):
    n = len(content)
    if n < 0x80:
        length = bytes([n])
    else:
        b = n.to_bytes((n.bit_length() + 7) // 8, "big")
        length = bytes([0x80 | len(b)]) + b
    return tag + length + content


def seq(*items):
    return tlv(b"\x30", b"".join(items))


def setof(*items):
    return tlv(b"\x31", b"".join(sorted(items)))


def integer(v):
    return tlv(b"\x02", v.to_bytes((v.bit_length() + 8) // 8 or 1, "big", signed=True))


def enum(v):
    return tlv(b"\x0a", bytes([v]))


def octets(b):
    return tlv(b"\x04", b)


def boolean(v):
    return tlv(b"\x01", b"\xff" if v else b"\x00")


def ctx(number, content):  # [number] EXPLICIT, high tag number form
    enc = []
    while True:
        enc.insert(0, number & 0x7F)
        number >>= 7
        if not number:
            break
    tag = bytes([0xBF]) + bytes([b | 0x80 for b in enc[:-1]] + [enc[-1]])
    return tlv(tag, content)


def key_description(security_level, package, digest_hex, boot_state):
    app_id = seq(setof(seq(octets(package.encode()), integer(1))), setof(octets(bytes.fromhex(digest_hex))))
    software = seq(ctx(709, octets(app_id)))
    hardware = seq(ctx(704, seq(octets(b"\x11" * 32), boolean(True), enum(boot_state), octets(b"\x22" * 32))))
    challenge = hashlib.sha256(b"pot1-keycard|pot1_test").digest()
    return seq(integer(300), enum(security_level), integer(300), enum(security_level),
               octets(challenge), octets(b""), software, hardware)


def name(cn):
    return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, cn)])


def cert(subject, issuer, pub, issuer_key, serial, extra_ext=None, ca=False):
    now = datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc)
    b = (x509.CertificateBuilder().subject_name(name(subject)).issuer_name(name(issuer))
         .public_key(pub).serial_number(serial).not_valid_before(now)
         .not_valid_after(now + datetime.timedelta(days=3650)))
    if ca:
        b = b.add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
    if extra_ext is not None:
        b = b.add_extension(x509.UnrecognizedExtension(x509.ObjectIdentifier("1.3.6.1.4.1.11129.2.1.17"), extra_ext), critical=False)
    alg = hashes.SHA384() if isinstance(issuer_key, ec.EllipticCurvePrivateKey) else hashes.SHA256()
    return b.sign(issuer_key, alg)


def der(c):
    return c.public_bytes(serialization.Encoding.DER)


def spki(k):
    return k.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def key_card(pub_der, chain):
    return {"chain": [base64.b64encode(der(c)).decode() for c in chain], "kid": hashlib.sha256(pub_der).digest()[:8].hex(),
            "pub": base64.b64encode(pub_der).decode(), "type": "pot-keycard", "v": 1}


VARIANTS = {
    # name: (security level, package, signing digest, verified boot state, chain fault)
    "valid": (1, APP, TEST_RELEASE_DIGEST, 0, None),
    "strongbox": (2, APP, TEST_RELEASE_DIGEST, 0, None),
    "debug_build": (1, APP, DEBUG_DIGEST, 0, None),
    "software_key": (0, APP, TEST_RELEASE_DIGEST, 0, None),
    "other_app": (1, "com.example.other", TEST_RELEASE_DIGEST, 0, None),
    "unverified_boot": (1, APP, TEST_RELEASE_DIGEST, 2, None),
    "broken_chain": (1, APP, TEST_RELEASE_DIGEST, 0, "broken"),
    "unknown_root": (1, APP, TEST_RELEASE_DIGEST, 0, "unknown_root"),
}


def chains(keys_dir):
    keys_dir = Path(keys_dir)
    keys_dir.mkdir(parents=True, exist_ok=True)
    root_key = ec.generate_private_key(ec.SECP384R1())
    root = cert("POT TEST ROOT (not Google)", "POT TEST ROOT (not Google)", root_key.public_key(), root_key, 1, ca=True)
    inter_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    inter = cert("POT TEST INTERMEDIATE", "POT TEST ROOT (not Google)", inter_key.public_key(), root_key, 2, ca=True)
    stray_root_key = ec.generate_private_key(ec.SECP384R1())
    stray_root = cert("POT STRAY ROOT", "POT STRAY ROOT", stray_root_key.public_key(), stray_root_key, 3, ca=True)
    stray_inter_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    stray_inter = cert("POT TEST INTERMEDIATE", "POT STRAY ROOT", stray_inter_key.public_key(), stray_root_key, 4, ca=True)

    cards, secrets = {}, {}
    for i, (vname, (level, pkg, digest, boot, fault)) in enumerate(VARIANTS.items()):
        leaf_key = ec.generate_private_key(ec.SECP256R1())
        ext = key_description(level, pkg, digest, boot)
        signer = stray_inter_key if fault == "broken" else (stray_inter_key if fault == "unknown_root" else inter_key)
        leaf = cert("Android Keystore Key", "POT TEST INTERMEDIATE", leaf_key.public_key(), signer, 100 + i, ext)
        chain = [leaf, stray_inter, stray_root] if fault == "unknown_root" else [leaf, inter, root]
        cards[vname] = key_card(spki(leaf_key.public_key()), chain)
        secrets[vname] = base64.b64encode(leaf_key.private_bytes(
            serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())).decode()

    (HERE / "keycards.json").write_text(json.dumps(cards, indent=2, sort_keys=True) + "\n")
    (HERE / "test-roots.json").write_text(json.dumps({
        "_comment": "Test-only root for the golden vectors. Never a production trust anchor.",
        "keys": [{"name": "POT TEST ROOT (not Google)", "spki_sha256": hashlib.sha256(spki(root_key.public_key())).hexdigest()}]
    }, indent=2) + "\n")
    (HERE / "test-builds.json").write_text(json.dumps({
        "_comment": "Test-only: a made-up release digest the vectors treat as trusted.",
        "trusted": [{"name": "POT test release", "sha256": TEST_RELEASE_DIGEST}],
        "untrusted": [{"name": "committed debug.keystore (public key: anyone can sign as this build)", "sha256": DEBUG_DIGEST}],
    }, indent=2) + "\n")
    (keys_dir / "leaf-keys.json").write_text(json.dumps(secrets))
    print("wrote keycards.json, test-roots.json, test-builds.json; leaf keys in", keys_dir)


def assemble(keys_dir):
    signed = json.loads((Path(keys_dir) / "signed.json").read_text(encoding="utf-8"))
    (HERE / "vectors.json").write_text(json.dumps({
        "_comment": "Receipts signed by the app's Kotlin ReceiptIssuer (SignVectors.kt) with throwaway test keys. "
                    "Verified by potverify.py, pot-verify.js and ReceiptVectorTest. Regenerate with make_testdata.py.",
        "vectors": signed,
    }, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print("wrote vectors.json with", len(signed), "vectors")


if __name__ == "__main__":
    {"chains": chains, "assemble": assemble}[sys.argv[1]](sys.argv[2])
