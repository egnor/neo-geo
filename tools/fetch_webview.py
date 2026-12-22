#!/usr/bin/env python3
"""Fetches a newer Android System WebView and re-signs it for the MotoEye HUD.

The HUD ships Chromium 66 as com.android.webview, signed with the public AOSP
testkey. Chromium 138 is the last release line that runs on Android 9, so this
takes LineageOS's prebuilt 138 (same package name, arm64 + arm) and re-signs it
with testkey so it installs as an update to the system package:

    adb install -r dev.tmp/webview/webview-138-testkey.apk
    adb uninstall com.android.webview    # back to the stock Chromium 66

Output: dev.tmp/webview/webview-<major>-testkey.apk
"""

import argparse
import hashlib
import json
import logging
import os
import urllib.request
from pathlib import Path

import aosp_keys
import ok_logging_setup
import ok_subprocess_runner

BUILD_TOOLS = "36.1.0"
REPO_DIR = Path(__file__).resolve().parent.parent

# LineageOS/android_external_chromium-webview_prebuilt_arm64 @ f6f994f (2025-07-07),
# "Update Chromium Webview arm64 to 138.0.7204.63"; webview.apk is a git-lfs object
VERSION = "138.0.7204.63"
LFS_URL = (
    "https://review.lineageos.org/LineageOS/"
    "android_external_chromium-webview_prebuilt_arm64.git/"
    "info/lfs/objects/batch"
)
LFS_OID = "446ead71292578830d99e690fd8dded73bc63d85df80f0cfba37762ccb330326"
LFS_SIZE = 243509357


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.parse_args()

    sdk = Path(
        os.environ.get("ANDROID_HOME")
        or ok_logging_setup.exit("ANDROID_HOME not set")
    )
    tools = sdk / "build-tools" / BUILD_TOOLS
    if not tools.exists():
        ok_logging_setup.exit(f"Missing {tools} (run: mise install)")

    out = REPO_DIR / "dev.tmp" / "webview"
    out.mkdir(parents=True, exist_ok=True)
    orig = out / f"webview-{VERSION}-lineage.apk"
    if not (orig.exists() and _sha256(orig) == LFS_OID):
        _download(orig)
        if _sha256(orig) != LFS_OID:
            ok_logging_setup.exit(f"Bad SHA-256 for {orig}")

    run = ok_subprocess_runner.SubprocessRunner()
    pk8, pem = aosp_keys.fetch("testkey")
    signed = out / f"webview-{VERSION.split('.')[0]}-testkey.apk"
    run(
        tools / "apksigner",
        "sign",
        f"--key={pk8}",
        f"--cert={pem}",
        "--min-sdk-version=26",
        "--v4-signing-enabled=false",
        f"--out={signed}",
        orig,
    )
    # extractNativeLibs=false: the .so files must stay stored and page-aligned
    run(tools / "zipalign", "-c", "-p", "4", signed)
    run(
        tools / "apksigner",
        "verify",
        "--min-sdk-version=26",
        "--print-certs",
        signed,
    )
    logging.info("✅ %s (Chromium %s)", signed, VERSION)


def _download(dest: Path):
    body = {
        "operation": "download",
        "transfers": ["basic"],
        "objects": [{"oid": LFS_OID, "size": LFS_SIZE}],
    }
    lfs_json = "application/vnd.git-lfs+json"
    req = urllib.request.Request(
        LFS_URL,
        data=json.dumps(body).encode(),
        headers={"Accept": lfs_json, "Content-Type": lfs_json},
    )
    with urllib.request.urlopen(req) as resp:
        href = json.load(resp)["objects"][0]["actions"]["download"]["href"]

    logging.info(
        "⬇️ WebView %s (%d MB) from LineageOS", VERSION, LFS_SIZE // 1_000_000
    )
    tmp = dest.with_suffix(".partial")
    with urllib.request.urlopen(href) as resp, open(tmp, "wb") as f:
        while chunk := resp.read(1 << 20):
            f.write(chunk)
    tmp.replace(dest)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


if __name__ == "__main__":
    ok_logging_setup.install()
    main()
