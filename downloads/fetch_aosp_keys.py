#!/usr/bin/env python
"""Fetch test keys from the Android Open Source Project (which MotoEye uses)."""

import logging
import pathlib
import shutil

import ok_logging_setup
import ok_subprocess_runner

# Test keys stay the same across time, but use the Android 9 tag for stability
REPO_URL = "https://android.googlesource.com/platform/build"
REPO_TAG = "android-9.0.0_r61"

ok_logging_setup.install()

top_dir = pathlib.Path(__file__).parent.parent
repo_dir = top_dir / "dev.tmp" / "aosp_platform_build"
if repo_dir.exists():
    logging.warning("exists, skipping clone: %s", repo_dir)
else:
    logging.info("\n🌐 %s (%s)", REPO_URL, REPO_TAG)
    repo_dir.parent.mkdir(parents=True, exist_ok=True)
    ok_subprocess_runner.run(
        *["git", "clone", "--depth=1", f"--branch={REPO_TAG}"],
        *[REPO_URL, repo_dir],
    )

key_dir = repo_dir / "target" / "product" / "security"
logging.info("\n🔑 %s", key_dir)
for key in ("platform", "testkey"):
    for filename in (f"{key}.pk8", f"{key}.x509.pem"):
        out_path = top_dir / "downloads" / f"aosp_{filename}"
        shutil.copyfile(key_dir / filename, out_path)
        logging.info("✅ %s", out_path)
