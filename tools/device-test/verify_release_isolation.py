#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Fails when debug automation markers leak into a release-like APK."""

from pathlib import Path
import argparse
import zipfile


parser = argparse.ArgumentParser()
parser.add_argument("apk", type=Path)
parser.add_argument("--release", action="store_true", help="Also reject the profile-only automation activities")
args = parser.parse_args()
APK = args.apk
FORBIDDEN = (
    b"DebugTestDiagnostics",
    b"LavaTest",
    b"test-artifacts",
    b"reading-surface",
    b"workspace-tab-close:",
    b"note-card:",
    b"folder-item:",
    # Release pairs with the release Lava Connect only.
    b"com.lavacrafter.connect.debug",
)
if args.release:
    # The profile variant ships these activities; release must not.
    FORBIDDEN += (b"ProfileBaselineActivity", b"ProfileCanvasPerformanceActivity", b"ProfilePerformanceActivity")

if not APK.is_file():
    raise SystemExit(f"Release-like APK not found: {APK}")

with zipfile.ZipFile(APK) as archive:
    dex_payload = b"".join(
        archive.read(name)
        for name in archive.namelist()
        if name.startswith("classes") and name.endswith(".dex")
    )

leaks = [marker.decode("ascii") for marker in FORBIDDEN if marker in dex_payload]
if leaks:
    raise SystemExit(f"Debug automation markers leaked into release-like APK: {leaks}")

print(f"Release-like isolation verified: {APK}")
