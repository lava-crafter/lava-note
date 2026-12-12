# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import gzip
import io
import subprocess
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import profile_artifact_transport as transport


def tar_bytes(entries):
    output = io.BytesIO()
    with tarfile.open(fileobj=output, mode="w:gz") as archive:
        for name, data, kind in entries:
            info = tarfile.TarInfo(name)
            if kind == "file":
                info.size = len(data)
                archive.addfile(info, io.BytesIO(data))
            else:
                info.type = tarfile.SYMTYPE
                info.linkname = "target"
                archive.addfile(info)
    return output.getvalue()


class TransportTest(unittest.TestCase):
    def command_for(self, stdout, returncode=0, stderr=b""):
        calls = []
        def command(*args, **kwargs):
            calls.append((args, kwargs))
            return subprocess.CompletedProcess(args, returncode, stdout, stderr)
        return command, calls

    def test_gzip_preserves_exact_text_and_invocation(self):
        raw = b'{"text":"\xc3\xa9\\n"}\r\n'
        command, calls = self.command_for(gzip.compress(raw))
        self.assertEqual(transport.read_gzip_file(command, "adb", "serial", "/device/raw", timeout=7), raw.decode())
        args, kwargs = calls[0]
        self.assertEqual(args, ("adb", "serial", "exec-out", "gzip", "-c", "/device/raw"))
        self.assertEqual(kwargs, {"check": False, "text": False, "timeout": 7})

    def test_non_gzip_even_with_exit_zero(self):
        command, _ = self.command_for(b"not gzip")
        with self.assertRaisesRegex(RuntimeError, "invalid gzip"):
            transport.read_gzip_file(command, "adb", "s", "p", timeout=1)

    def test_return_code_and_timeout(self):
        command, _ = self.command_for(b"", 1, b"device error")
        with self.assertRaisesRegex(RuntimeError, "device error"):
            transport.read_gzip_file(command, "adb", "s", "p", timeout=3)
        def timeout(*args, **kwargs):
            raise subprocess.TimeoutExpired(args, kwargs["timeout"])
        with self.assertRaises(subprocess.TimeoutExpired):
            transport.read_gzip_file(timeout, "adb", "s", "p", timeout=4)

    def test_one_batch_roundtrip_names_only_its_parts(self):
        base = "joint-measurement-run-iter.json"
        indexes = range(33, 65)
        entries = [(f"{base[:-5]}-part-{n:05d}.json", f"part-{n}".encode(), "file") for n in indexes]
        packed = tar_bytes(entries)
        command, calls = self.command_for(packed)
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp)
            decoded = sum(len(f"part-{n}") for n in indexes)
            self.assertEqual(transport.pull_gzip_journal(command, "adb", "s", "/device/" + base, indexes, dest, timeout=9),
                             (len(packed), decoded))
            for n in indexes:
                self.assertEqual((dest / f"{base[:-5]}-part-{n:05d}.json").read_bytes(), f"part-{n}".encode())
        args, kwargs = calls[0]
        self.assertEqual(args[:8], ("adb", "s", "exec-out", "tar", "-czf", "-", "-C", "/device"))
        self.assertEqual(args[8:], tuple(f"{base[:-5]}-part-{n:05d}.json" for n in indexes))
        self.assertEqual(kwargs, {"check": False, "text": False, "timeout": 9})

    def test_batches_cover_every_part_once_and_stay_within_the_batch_size(self):
        self.assertEqual(transport.journal_batches(1), [[1]])
        self.assertEqual(transport.journal_batches(32), [list(range(1, 33))])
        batches = transport.journal_batches(248)
        self.assertEqual(8, len(batches))
        self.assertEqual(list(range(1, 249)), [index for batch in batches for index in batch])
        self.assertTrue(all(len(batch) <= transport.JOURNAL_BATCH_PARTS for batch in batches))
        for count in (True, 0, 10001, 1.5):
            with self.assertRaises(ValueError):
                transport.journal_batches(count)

    def test_allowances_left_by_earlier_batches_bound_this_batch_without_writing(self):
        base = "journal.json"
        packed = tar_bytes([("journal-part-00001.json", b"12345", "file")])
        for allowances, message in (({"decoded_allowance": 4}, "decoded journal exceeds 4"),
                                    ({"compressed_allowance": len(packed) - 1}, "compressed")):
            command, _ = self.command_for(packed)
            with tempfile.TemporaryDirectory() as tmp:
                dest = Path(tmp)
                with self.assertRaisesRegex(RuntimeError, message):
                    transport.pull_gzip_journal(command, "adb", "s", "/d/" + base, [1], dest, timeout=1, **allowances)
                self.assertEqual(list(dest.iterdir()), [])
        command, _ = self.command_for(packed)
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual((len(packed), 5), transport.pull_gzip_journal(
                command, "adb", "s", "/d/" + base, [1], Path(tmp), timeout=1,
                compressed_allowance=len(packed), decoded_allowance=5))

    def test_rejects_bad_members_without_writing(self):
        base = "journal.json"
        cases = [
            [("unexpected", b"x", "file")],
            [("journal-part-00001.json", b"x", "file"), ("journal-part-00001.json", b"y", "file")],
            [("journal-part-00001.json", b"x", "file")],
            [("journal-part-00001.json", b"", "link"), ("journal-part-00002.json", b"x", "file")],
        ]
        for entries in cases:
            command, _ = self.command_for(tar_bytes(entries))
            with tempfile.TemporaryDirectory() as tmp:
                dest = Path(tmp)
                with self.assertRaises(RuntimeError):
                    transport.pull_gzip_journal(command, "adb", "s", "/d/" + base, [1, 2], dest, timeout=1)
                self.assertEqual(list(dest.iterdir()), [])

    def test_stderr_error_even_with_zero_exit_is_rejected(self):
        command, _ = self.command_for(gzip.compress(b"{}"), stderr=b"error")
        with self.assertRaisesRegex(RuntimeError, "error"):
            transport.read_gzip_file(command, "adb", "s", "p", timeout=1)

    def test_overlimits_and_invalid_count(self):
        with patch.object(transport, "MAX_COMPRESSED_BYTES", 2):
            command, _ = self.command_for(gzip.compress(b"text"))
            with self.assertRaisesRegex(RuntimeError, "compressed"):
                transport.read_gzip_file(command, "a", "s", "p", timeout=1)
        with patch.object(transport, "MAX_DECODED_BYTES", 2):
            command, _ = self.command_for(gzip.compress(b"long"))
            with self.assertRaisesRegex(RuntimeError, "decoded"):
                transport.read_gzip_file(command, "a", "s", "p", timeout=1)
        for indexes in ([], [True], [0], [10001], [1.5], [1, 1], list(range(1, transport.JOURNAL_BATCH_PARTS + 2))):
            with self.assertRaises(ValueError):
                transport.pull_gzip_journal(None, "a", "s", "/d/j.json", indexes, Path("."), timeout=1)


if __name__ == "__main__":
    unittest.main()
