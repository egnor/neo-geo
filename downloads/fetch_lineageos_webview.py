#!/usr/bin/env python3
"""Pluck a specific version of webview.apk from LineageOS github."""

import logging
import pathlib
import re
import shutil

import ok_logging_setup
import ok_subprocess_runner

# Chromium 138 Webview is the last version to support Android 9 (SDK 28).
# This commit: "Update Chromium Webview arm64 to 138.0.7204.63"
REPO_URL = "https://github.com/LineageOS/android_external_chromium-webview_prebuilt_arm64"
COMMIT_SHA = "f6f994f9912b26d1dffd100f6de959f9dfd31414"

ok_logging_setup.install()

top_dir = pathlib.Path(__file__).parent.parent
repo_dir = top_dir / "dev.tmp" / "lineageos_webview"
if repo_dir.exists():
    logging.warning("exists, skipping clone: %s", repo_dir)
else:
    logging.info("\n🌐 %s", REPO_URL)
    ok_subprocess_runner.run("git", "clone", REPO_URL, repo_dir)

ok_subprocess_runner.run("git", "checkout", COMMIT_SHA, cwd=repo_dir)
ok_subprocess_runner.run("git", "lfs", "pull", cwd=repo_dir)
source_path = repo_dir / "webview.apk"

logging.info("\n📦 %s", source_path)
aapt_args = ["aapt2", "dump", "badging", source_path]
for line in ok_subprocess_runner.stdout_lines(*aapt_args):
    if m := re.match(r"^package:.* versionName='([^']*)'", line):
        apk_ver = m.group(1)
        break
else:
    ok_logging_setup.exit("No package version in aapt2 output")

out_path = top_dir / "downloads" / f"lineageos_webview_{apk_ver}.apk"
if out_path.exists():
    logging.warning("exists, skipping copy: %s", out_path)
    raise SystemExit(0)

shutil.copyfile(source_path, out_path)
logging.info("✅ %s", out_path)
