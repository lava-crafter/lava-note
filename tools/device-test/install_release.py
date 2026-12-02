#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""
Builds and installs the release pair, lava_note and the math plugin, on a real device (P8-4).

    tools/device-test/install_release.py --confirm-release              build from committed trees, check, install
    tools/device-test/install_release.py --confirm-release --no-build   install the release APKs already built

release_guard.py refuses every device command that touches the Release package, because the user's phone
once held real notes in it. This script is the one deliberate exception, for when the user has asked for the
release pair on the device: only its `install -r` bypasses the guard, and only with --confirm-release. It
reports whether the Release package was already installed (and when it was last updated) before installing.

Before installing it checks that both release APKs are signed with one certificate (the host's
signature-level BIND_LAVA_PLUGIN requires it) and, when building, that the three repositories have no
uncommitted changes (the plugin shows the commits it was built from). The host is installed first: it
defines the permission the plugin's service requires. An existing install is upgraded in place (`install
-r`); nothing is uninstalled. Afterwards the installed version names and certificate digests are read back.
Writes build/device-test/release-install/<time>/results.json.
"""
from __future__ import annotations

import argparse
import datetime as dt
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys

spec = importlib.util.spec_from_file_location("device_run_e2e", Path(__file__).with_name("run_e2e.py"))
e2e = importlib.util.module_from_spec(spec)
spec.loader.exec_module(e2e)
runner = e2e.runner

HOST = runner.ROOT
PLUGIN = HOST.parent / "lava_math_plugin"
API = HOST.parent / "lava_plugin_api"
PAIR = [  # install order
    ("com.lavacrafter.notes", HOST / "app/build/outputs/apk/release/app-release.apk", HOST),
    ("com.lavacrafter.math.plugin", PLUGIN / "app/build/outputs/apk/release/app-release.apk", PLUGIN),
]


def apksigner() -> Path:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        props = (HOST / "local.properties").read_text(encoding="utf-8")
        sdk = re.search(r"^sdk\.dir=(.*)$", props, re.M).group(1).strip()
    tools = sorted((Path(sdk) / "build-tools").glob("*/apksigner"))
    if not tools:
        raise SystemExit(f"no apksigner under {sdk}/build-tools")
    return tools[-1]


def certificate(apk: Path) -> str:
    out = subprocess.run([str(apksigner()), "verify", "--print-certs", str(apk)], capture_output=True, text=True)
    match = re.search(r"certificate SHA-256 digest: ([0-9a-f]+)", out.stdout)
    if out.returncode != 0 or not match:
        raise SystemExit(f"{apk} is not a verifiable signed APK:\n{out.stdout}{out.stderr}")
    return match.group(1)


def git(repo: Path, *args: str) -> str:
    return subprocess.run(["git", "-C", str(repo), *args], check=True, capture_output=True, text=True).stdout.strip()


def build() -> None:
    dirty = [repo.name for repo in (API, PLUGIN, HOST) if git(repo, "status", "--porcelain")]
    if dirty:
        raise SystemExit("uncommitted changes in " + ", ".join(dirty) + "; commit them so the build names its source")
    for repo in (PLUGIN, HOST):  # each composite-builds lava_plugin_api from source
        print(f"building {repo.name} release ...", flush=True)
        subprocess.run(["./gradlew", "--console=plain", "-q", "assembleRelease"], cwd=repo, check=True)


def installed(adb: str, serial: str, package: str) -> dict:
    dump = runner.command(adb, serial, "shell", "dumpsys", "package", package, check=False, timeout=60).stdout
    found = {key: re.search(key + r"=(\S+(?: \d\d:\d\d:\d\d)?)", dump) for key in ("versionName", "versionCode", "lastUpdateTime")}
    return {key: match.group(1) if match else None for key, match in found.items()} | {"installed": "versionName=" in dump}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial")
    parser.add_argument("--no-build", action="store_true")
    parser.add_argument("--confirm-release", action="store_true", help="the user asked for the release pair on this device")
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    args = parser.parse_args()

    if not args.confirm_release:
        raise SystemExit("installing Release com.lavacrafter.notes needs --confirm-release (see release_guard.py)")
    if not args.no_build:
        build()
    certs = {}
    for package, apk, _ in PAIR:
        if not apk.exists():
            raise SystemExit(f"missing {apk} (signed release APK; is ~/.android/release-signing.properties present?)")
        certs[package] = certificate(apk)
    if len(set(certs.values())) != 1:
        raise SystemExit(f"host and plugin are signed with different certificates: {certs}")

    adb = args.adb
    serial = args.serial or e2e.default_serial(adb)
    if not e2e.responsive(adb, serial):
        print(f"device {serial} does not answer adb shell; reconnect it", file=sys.stderr)
        return 2
    out = HOST / "build/device-test/release-install" / dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    out.mkdir(parents=True, exist_ok=True)
    report = {"device": runner.device_metadata(adb, serial), "certificateSha256": next(iter(certs.values())),
              "commits": {repo.name: git(repo, "rev-parse", "HEAD") for repo in (API, PLUGIN, HOST)}, "apps": {}}
    ok = True
    for package, apk, _ in PAIR:
        before = installed(adb, serial, package)
        print(f"installing {package} ({apk.stat().st_size // 1024} KiB) ...", flush=True)
        # The one command sent past release_guard (see the module docstring).
        result = subprocess.run([adb, "-s", serial, "install", "-r", str(apk)], capture_output=True, text=True, timeout=300)
        success = result.returncode == 0 and "Success" in result.stdout
        ok &= success
        report["apps"][package] = {"apk": str(apk), "before": before, "after": installed(adb, serial, package),
                                   "install": (result.stdout + result.stderr).strip()}
        print(f"  {'ok' if success else 'FAILED'}: {report['apps'][package]['install']}", flush=True)
        if not success:
            break
    (out / "results.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({p: a["after"] for p, a in report["apps"].items()}, indent=2))
    print(f"results: {out / 'results.json'}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
