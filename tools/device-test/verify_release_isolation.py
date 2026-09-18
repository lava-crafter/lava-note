#!/usr/bin/env python3
"""Fails when debug automation markers leak into a release-like APK."""

from pathlib import Path
import sys
import zipfile


APK = Path(sys.argv[1])
FORBIDDEN = (
    b"DebugTestDiagnostics",
    b"LavaTest",
    b"test-artifacts",
    b"reading-enter",
    b"workspace-tab-close:",
    b"note-card:",
    b"folder-item:",
)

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
