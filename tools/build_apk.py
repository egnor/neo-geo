#!/usr/bin/env python3
"""Builds a small Java-only APK with plain SDK build-tools (no Gradle).

Usage: build_apk.py <app dir> [--set NAME=VALUE ...] [--platform-key]

The app dir holds AndroidManifest.xml and src/**/*.java. A generated
BuildDefaults class (in the manifest's package) holds VERSION plus each --set
constant as a String. Output goes to dev.tmp/<app dir name>/<app dir name>.apk.

Signing uses tools/dev-keystore.jks (throwaway, committed so all machines make
upgrade-compatible APKs), or with --platform-key the public AOSP platform test
key, which the MotoEye firmware uses for its system apps.
"""

import argparse
import logging
import os
import shutil
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

import aosp_keys
import ok_logging_setup
import ok_subprocess_runner

BUILD_TOOLS = "36.1.0"
PLATFORM = "android-36"
MIN_API = 26

TOOLS_DIR = Path(__file__).resolve().parent
REPO_DIR = TOOLS_DIR.parent
DEV_KEYSTORE = TOOLS_DIR / "dev-keystore.jks"

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app_dir", type=Path)
    parser.add_argument(
        "--set", action="append", default=[], metavar="NAME=VALUE"
    )
    parser.add_argument("--platform-key", action="store_true")
    args = parser.parse_args()

    sdk = Path(
        os.environ.get("ANDROID_HOME")
        or ok_logging_setup.exit("ANDROID_HOME not set")
    )
    tools = sdk / "build-tools" / BUILD_TOOLS
    android_jar = sdk / "platforms" / PLATFORM / "android.jar"
    for need in (tools, android_jar):
        if not need.exists():
            ok_logging_setup.exit(
                f"Missing {need}\n"
                f"  mise x -- android sdk install build-tools/{BUILD_TOOLS} platforms/{PLATFORM}"
            )

    app_dir = args.app_dir.resolve()
    manifest = app_dir / "AndroidManifest.xml"
    root = ET.parse(manifest).getroot()
    package = root.get("package", "?")
    version = root.get(f"{ANDROID_NS}versionName", "?")
    consts = {"VERSION": version}
    for item in args.set:
        name, sep, value = item.partition("=")
        if not sep:
            ok_logging_setup.exit(f"Bad --set {item!r} (want NAME=VALUE)")
        consts[name] = value
        if not value:
            logging.warning("⚠️ --set %s is empty", name)

    run = ok_subprocess_runner.SubprocessRunner()
    out = REPO_DIR / "dev.tmp" / app_dir.name
    shutil.rmtree(out, ignore_errors=True)
    gen_dir, class_dir, dex_dir = out / "gen", out / "classes", out / "dex"
    for d in (gen_dir, class_dir, dex_dir):
        d.mkdir(parents=True)

    gen_java = gen_dir / package.replace(".", "/") / "BuildDefaults.java"
    gen_java.parent.mkdir(parents=True)
    gen_java.write_text(
        f"package {package};\n"
        "final class BuildDefaults {\n"
        + "".join(
            f"    static final String {k} = {_java_str(v)};\n"
            for k, v in consts.items()
        )
        + "}\n"
    )

    unsigned = out / "unsigned.apk"
    run(
        *[tools / "aapt2", "link"],
        f"-o={unsigned}",
        f"-I={android_jar}",
        f"--manifest={manifest}",
    )

    java_files = sorted(app_dir.glob("src/**/*.java")) + [gen_java]
    run(
        *["javac", "--release", "11", "-Xlint:-options", "-nowarn"],
        *["-classpath", android_jar],
        *["-d", class_dir],
        *java_files,
    )
    run(
        *[tools / "d8", "--release"],
        *["--min-api", str(MIN_API)],
        *["--lib", android_jar],
        *["--output", dex_dir],
        *sorted(class_dir.glob("**/*.class")),
    )
    with zipfile.ZipFile(unsigned, "a") as z:
        z.write(dex_dir / "classes.dex", "classes.dex")

    aligned = out / "aligned.apk"
    run(tools / "zipalign", "-f", "-p", "4", unsigned, aligned)

    apk = out / f"{app_dir.name}.apk"
    if args.platform_key:
        pk8, pem = aosp_keys.fetch("platform")
        sign_args = ["--key", pk8, "--cert", pem]
    else:
        sign_args = [
            f"--ks={DEV_KEYSTORE}",
            "--ks-pass=pass:android",
            "--key-pass=pass:android",
        ]
    run(tools / "apksigner", "sign", *sign_args, "--out", apk, aligned)
    run(tools / "apksigner", "verify", "--print-certs", apk)
    logging.info(
        "✅ Built %s (%s)",
        apk,
        ", ".join(f"{k}={v[:40]}" for k, v in consts.items()),
    )


def _java_str(s: str) -> str:
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


if __name__ == "__main__":
    ok_logging_setup.install()
    main()
