#!/usr/bin/env python3
"""Builds the HUD WebView shell APK with plain SDK build-tools (no Gradle).

Output: dev.tmp/hud-shell/hud-shell.apk
Server URL default: --url, else $HUD_SERVER_URL, else DEFAULT_URL below.
"""

import argparse
import logging
import os
import shutil
import zipfile
from pathlib import Path

import ok_logging_setup
import ok_subprocess_runner

DEFAULT_URL = "http://192.168.4.1:8080/"
BUILD_TOOLS = "36.1.0"
PLATFORM = "android-36"
MIN_API = 26

SRC_DIR = Path(__file__).resolve().parent
REPO_DIR = SRC_DIR.parent
KEYSTORE = SRC_DIR / "dev-keystore.jks"  # throwaway dev key, committed on purpose


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default=os.environ.get("HUD_SERVER_URL", DEFAULT_URL))
    parser.add_argument("--out", type=Path, default=REPO_DIR / "dev.tmp" / "hud-shell")
    args = parser.parse_args()

    sdk = Path(os.environ.get("ANDROID_HOME") or ok_logging_setup.exit("ANDROID_HOME not set"))
    tools = sdk / "build-tools" / BUILD_TOOLS
    android_jar = sdk / "platforms" / PLATFORM / "android.jar"
    for need in (tools, android_jar):
        if not need.exists():
            ok_logging_setup.exit(
                f"Missing {need}\n"
                f"  mise x -- android sdk install build-tools/{BUILD_TOOLS} platforms/{PLATFORM}"
            )

    run = ok_subprocess_runner.SubprocessRunner()
    out = args.out
    shutil.rmtree(out, ignore_errors=True)
    gen_dir, class_dir, dex_dir = out / "gen", out / "classes", out / "dex"
    for d in (gen_dir, class_dir, dex_dir):
        d.mkdir(parents=True)

    version = _manifest_version_name()
    gen_java = gen_dir / "io/github/egnor/neogeo/hudshell/BuildDefaults.java"
    gen_java.parent.mkdir(parents=True)
    gen_java.write_text(
        "package io.github.egnor.neogeo.hudshell;\n"
        "final class BuildDefaults {\n"
        f"    static final String SERVER_URL = {_java_str(args.url)};\n"
        f"    static final String VERSION = {_java_str(version)};\n"
        "}\n"
    )

    unsigned = out / "unsigned.apk"
    run(
        tools / "aapt2", "link", "-o", unsigned,
        "-I", android_jar, "--manifest", SRC_DIR / "AndroidManifest.xml",
    )

    java_files = sorted(SRC_DIR.glob("src/**/*.java")) + [gen_java]
    run(
        "javac", "--release", "11", "-Xlint:-options", "-nowarn",
        "-classpath", android_jar, "-d", class_dir, *java_files,
    )
    run(
        tools / "d8", "--release", "--min-api", str(MIN_API),
        "--lib", android_jar, "--output", dex_dir, *sorted(class_dir.glob("**/*.class")),
    )
    with zipfile.ZipFile(unsigned, "a") as z:
        z.write(dex_dir / "classes.dex", "classes.dex")

    aligned = out / "aligned.apk"
    run(tools / "zipalign", "-f", "-p", "4", unsigned, aligned)

    apk = out / "hud-shell.apk"
    run(
        tools / "apksigner", "sign", "--ks", KEYSTORE,
        "--ks-pass", "pass:android", "--key-pass", "pass:android",
        "--out", apk, aligned,
    )
    run(tools / "apksigner", "verify", apk)
    logging.info("✅ Built %s (server URL %s)", apk, args.url)


def _manifest_version_name() -> str:
    import xml.etree.ElementTree as ET

    root = ET.parse(SRC_DIR / "AndroidManifest.xml").getroot()
    return root.get("{http://schemas.android.com/apk/res/android}versionName", "?")


def _java_str(s: str) -> str:
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


if __name__ == "__main__":
    ok_logging_setup.install()
    main()
