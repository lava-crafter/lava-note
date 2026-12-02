#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0
"""Check or add SPDX license headers on tracked source files.

Usage:
    python3 tools/license_headers.py --check   # list files without a header, exit 1 if any
    python3 tools/license_headers.py --fix     # add missing headers in place

Covered: .kt .kts .gradle .py .sh .xml tracked by git, except the Gradle wrapper.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from pathlib import Path

COPYRIGHT = "SPDX-FileCopyrightText: 2026 The Lava Note Authors"
LICENSE_ID = "SPDX-License-Identifier: Apache-2.0"

SLASH = {".kt", ".kts", ".gradle"}
HASH = {".py", ".sh"}
XML = {".xml"}
EXCLUDED = {"gradlew", "gradlew.bat"}
EXCLUDED_DIRS = ("gradle/wrapper/",)

# The long-form header the project used before switching to SPDX.
LEGACY = re.compile(
    r"(?:^[ \t]*(?:/\*+|<!--)[ \t]*\n)?"
    r"^Copyright 2026 Muchen Jiang \(lava-crafter\)[ \t]*\n"
    r".*?^limitations under the License\.[ \t]*\n"
    r"(?:^[ \t]*(?:\*+/|-->)[ \t]*\n)?",
    re.MULTILINE | re.DOTALL,
)


def repo_root() -> Path:
    out = subprocess.run(
        ["git", "rev-parse", "--show-toplevel"], check=True, capture_output=True, text=True
    )
    return Path(out.stdout.strip())


def tracked(root: Path) -> list[str]:
    out = subprocess.run(
        ["git", "ls-files", "-z"], cwd=root, check=True, capture_output=True, text=True
    )
    return [p for p in out.stdout.split("\0") if p]


def is_target(path: str) -> bool:
    if Path(path).name in EXCLUDED or path.startswith(EXCLUDED_DIRS):
        return False
    return Path(path).suffix in SLASH | HASH | XML


def header_for(suffix: str) -> str:
    if suffix in SLASH:
        return f"// {COPYRIGHT}\n// {LICENSE_ID}\n"
    if suffix in HASH:
        return f"# {COPYRIGHT}\n# {LICENSE_ID}\n"
    return f"<!-- {COPYRIGHT} -->\n<!-- {LICENSE_ID} -->\n"


def has_header(text: str) -> bool:
    head = "\n".join(text.splitlines()[:10])
    return LICENSE_ID in head


def strip_legacy(text: str) -> str:
    match = LEGACY.search(text)
    if match is None:
        return text
    before = text[: match.start()]
    after = text[match.end() :]
    # Drop the blank lines that separated the block from its neighbours, keeping
    # one blank line between them, or none at the start of the file.
    before = before.rstrip("\n")
    after = after.lstrip("\n")
    if before.strip("﻿"):
        return before + "\n\n" + after
    return before + after


def add_header(text: str, suffix: str) -> str:
    bom = "﻿" if text.startswith("﻿") else ""
    body = text[len(bom):]
    lines = body.splitlines(keepends=True)
    keep = 0
    if suffix in HASH:
        if lines and lines[0].startswith("#!"):
            keep = 1
        if suffix == ".py" and len(lines) > keep and re.match(r"^#.*coding[:=]", lines[keep]):
            keep += 1
    elif suffix in XML:
        if lines and lines[0].lstrip().startswith("<?xml"):
            keep = 1
    prefix = "".join(lines[:keep])
    rest = "".join(lines[keep:]).lstrip("\n")
    return bom + prefix + header_for(suffix) + "\n" + rest


def main() -> int:
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true")
    mode.add_argument("--fix", action="store_true")
    args = parser.parse_args()

    root = repo_root()
    missing: list[str] = []
    changed = 0
    for rel in tracked(root):
        path = root / rel
        if rel == "LICENSE" or not path.is_file():
            continue
        target = is_target(rel)
        if not target and path.suffix != ".md":
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue
        new = text
        if args.fix:
            new = strip_legacy(new)
        if target and not has_header(new):
            if args.check:
                missing.append(rel)
                continue
            new = add_header(new, path.suffix)
        if new != text:
            path.write_text(new, encoding="utf-8")
            changed += 1

    if args.check:
        for rel in missing:
            print(rel)
        if missing:
            print(f"{len(missing)} file(s) without an SPDX header", file=sys.stderr)
            return 1
        return 0
    print(f"updated {changed} file(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
