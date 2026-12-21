"""Fetches the public AOSP test signing keys, which the MotoEye firmware uses."""

import base64
import hashlib
import logging
import ssl
import urllib.request
from pathlib import Path

import ok_logging_setup

REPO_DIR = Path(__file__).resolve().parent.parent
KEY_URL = (
    "https://android.googlesource.com/platform/build/+/refs/tags/android-9.0.0_r61"
    "/target/product/security/{name}.{ext}?format=TEXT"
)

# SHA-256 of each cert, as found on the device:
# platform = system apps (e.g. Settings.apk); testkey = webview.apk and OTA packages
CERT_SHA256 = {
    "platform": "c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8",
    "testkey": "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc",
}


def fetch(name: str) -> tuple[Path, Path]:
    """Returns (pk8, x509.pem) paths for 'platform' or 'testkey', downloading once."""
    key_dir = REPO_DIR / "dev.tmp" / "aosp-keys"
    pk8, pem = key_dir / f"{name}.pk8", key_dir / f"{name}.x509.pem"
    if not (pk8.exists() and pem.exists()):
        key_dir.mkdir(parents=True, exist_ok=True)
        for ext, path in (("pk8", pk8), ("x509.pem", pem)):
            url = KEY_URL.format(name=name, ext=ext)
            logging.info("⬇️ %s", url)
            with urllib.request.urlopen(url) as resp:
                path.write_bytes(base64.b64decode(resp.read()))

    der = ssl.PEM_cert_to_DER_cert(pem.read_text())
    if hashlib.sha256(der).hexdigest() != CERT_SHA256[name]:
        ok_logging_setup.exit(f"Unexpected {name} cert in {pem}")
    return pk8, pem
