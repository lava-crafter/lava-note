# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Read profile artifacts over ADB using bounded, read-only compression."""

import gzip
import io
import os
import tarfile
from pathlib import Path


MAX_COMPRESSED_BYTES = 64 * 1024 * 1024
MAX_DECODED_BYTES = 64 * 1024 * 1024
MAX_JOURNAL_BYTES = 512 * 1024 * 1024
MAX_PART_BYTES = 64 * 1024 * 1024


def _checked_output(result, operation):
    if result.returncode != 0 or result.stderr:
        stderr = result.stderr
        if isinstance(stderr, bytes):
            stderr = stderr.decode("utf-8", errors="replace")
        raise RuntimeError(f"{operation} failed (exit {result.returncode}): {stderr or ''}")
    if not isinstance(result.stdout, (bytes, bytearray)):
        raise RuntimeError(f"{operation} failed: expected byte output")
    if len(result.stdout) > MAX_COMPRESSED_BYTES:
        raise RuntimeError(f"{operation} failed: compressed output exceeds {MAX_COMPRESSED_BYTES} bytes")
    return bytes(result.stdout)


def read_gzip_file(command, adb, serial, path, *, timeout):
    result = command(adb, serial, "exec-out", "gzip", "-c", path,
                     check=False, text=False, timeout=timeout)
    packed = _checked_output(result, "gzip read")
    try:
        with gzip.GzipFile(fileobj=io.BytesIO(packed)) as stream:
            raw = stream.read(MAX_DECODED_BYTES + 1)
            if len(raw) > MAX_DECODED_BYTES or stream.read(1):
                raise RuntimeError(f"gzip read failed: decoded output exceeds {MAX_DECODED_BYTES} bytes")
    except (OSError, EOFError) as exc:
        raise RuntimeError(f"gzip read failed: invalid gzip data: {exc}") from exc
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise RuntimeError(f"gzip read failed: output is not UTF-8: {exc}") from exc


JOURNAL_BATCH_PARTS = 32


def journal_batches(count, size=JOURNAL_BATCH_PARTS):
    """Split parts 1..count into the index lists that one tar command each reads."""
    if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= 10000:
        raise ValueError("count must be an integer from 1 through 10000")
    return [list(range(first, min(first + size, count + 1))) for first in range(1, count + 1, size)]


def pull_gzip_journal(command, adb, serial, path, indexes, destination: Path, *, timeout):
    """Read the given journal parts with one bounded tar command and write them to destination.

    One command names at most JOURNAL_BATCH_PARTS parts: a single command naming a few hundred
    parts dropped a remote-lab device, while batches of this size were read without trouble.
    Returns the number of compressed bytes read.
    """
    indexes = list(indexes)
    if (not 1 <= len(indexes) <= JOURNAL_BATCH_PARTS or len(set(indexes)) != len(indexes)
            or any(isinstance(i, bool) or not isinstance(i, int) or not 1 <= i <= 10000 for i in indexes)):
        raise ValueError(f"indexes must be 1 through {JOURNAL_BATCH_PARTS} distinct parts from 1 through 10000")
    name = os.path.basename(path)
    if not name.endswith(".json") or name in ("", ".json"):
        raise ValueError("path must name a .json journal")
    stem = name[:-5]
    expected = {f"{stem}-part-{i:05d}.json" for i in indexes}
    parent = os.path.dirname(path) or "."
    result = command(adb, serial, "exec-out", "tar", "-czf", "-", "-C", parent,
                     *sorted(expected), check=False, text=False, timeout=timeout)
    packed = _checked_output(result, "journal tar read")
    files = decode_gzip_journal(packed, expected)
    destination = Path(destination)
    destination.mkdir(parents=True, exist_ok=True)
    for basename, data in files.items():
        (destination / basename).write_bytes(data)
    return len(packed)


def decode_gzip_journal(packed, expected):
    """Validate the entire bounded archive before exposing any member bytes."""
    if not isinstance(packed, bytes) or len(packed) > MAX_COMPRESSED_BYTES:
        raise RuntimeError("journal tar failed: invalid or oversized packed data")
    files = {}
    total = 0
    try:
        with tarfile.open(fileobj=io.BytesIO(packed), mode="r:gz") as archive:
            for member in archive:
                if member.name not in expected:
                    raise RuntimeError(f"journal tar failed: unexpected member {member.name!r}")
                if member.name in files:
                    raise RuntimeError(f"journal tar failed: duplicate member {member.name!r}")
                if not member.isfile():
                    raise RuntimeError(f"journal tar failed: non-regular member {member.name!r}")
                if member.size > MAX_PART_BYTES:
                    raise RuntimeError(f"journal tar failed: part exceeds {MAX_PART_BYTES} bytes")
                total += member.size
                if total > MAX_JOURNAL_BYTES:
                    raise RuntimeError(f"journal tar failed: decoded journal exceeds {MAX_JOURNAL_BYTES} bytes")
                source = archive.extractfile(member)
                if source is None:
                    raise RuntimeError(f"journal tar failed: unreadable member {member.name!r}")
                with source:
                    data = source.read(MAX_PART_BYTES + 1)
                if len(data) != member.size or len(data) > MAX_PART_BYTES:
                    raise RuntimeError(f"journal tar failed: invalid size for {member.name!r}")
                files[member.name] = data
    except (tarfile.TarError, OSError, EOFError) as exc:
        raise RuntimeError(f"journal tar failed: invalid gzip tar: {exc}") from exc
    missing = expected - files.keys()
    if missing:
        raise RuntimeError(f"journal tar failed: missing parts: {', '.join(sorted(missing))}")
    return files
