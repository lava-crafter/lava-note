#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Extract the STORAGE_BASELINE lines of one run.py run from its logcat.txt, one JSON object per line.

Lines longer than logcat's ~4 KB limit arrive as `~<id>:<part>/<parts>:<text>` pieces (see
StorageBaselineDeviceTest.emit) and are joined back together here.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import re

TAG_LINE = re.compile(r"^\S+\s+\S+\s+\d+\s+\d+\s+[VDIWEF]\s+STORAGE_BASELINE\s*: (.*)$")
PIECE = re.compile(r"^~(\d+):(\d+)/(\d+):(.*)$")


def extract(logcat: str) -> list[str]:
    """Return the measurements in `logcat -v threadtime` text in the order they were completed.

    A line with a lost piece is reported as a `truncated-line` object instead of being joined wrongly.
    The test starts its ids from the clock in every method, so they do not repeat; for logs of older
    versions, whose ids restart at 0, a first piece, a different piece count or a repeated piece
    starts a new line under the same id and reports the unfinished one.
    """
    lines: list[str] = []
    pieces: dict[str, tuple[int, dict[int, str]]] = {}

    def truncated(line_id: str) -> str:
        return json.dumps({"kind": "truncated-line", "id": int(line_id)})

    for raw in logcat.splitlines():
        tagged = TAG_LINE.match(raw)
        if not tagged:
            continue
        piece = PIECE.match(tagged[1])
        if not piece:
            lines.append(tagged[1])
            continue
        line_id, index, count, text = piece[1], int(piece[2]), int(piece[3]), piece[4]
        pending = pieces.get(line_id)
        if pending is not None and (index == 0 or pending[0] != count or index in pending[1]):
            lines.append(truncated(line_id))
            pending = None
        if pending is None:
            pending = pieces[line_id] = (count, {})
        parts = pending[1]
        parts[index] = text
        if len(parts) == count:
            lines.append("".join(parts[i] for i in range(count)))
            del pieces[line_id]
    lines += [truncated(line_id) for line_id in pieces]
    return lines


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("logcat", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    lines = extract(args.logcat.read_text(encoding="utf-8", errors="replace"))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("".join(line + "\n" for line in lines), encoding="utf-8")
    print(f"wrote {len(lines)} lines to {args.output}")
    return 0 if lines else 1


if __name__ == "__main__":
    raise SystemExit(main())
