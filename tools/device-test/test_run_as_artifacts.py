# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
import io
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from unittest.mock import patch


MODULE_PATH = Path(__file__).with_name("run.py")
SPEC = importlib.util.spec_from_file_location("device_test_run_as_artifacts", MODULE_PATH)
run = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(run)


def result(output=b"", code=0, stderr=b""):
    return subprocess.CompletedProcess([], code, output, stderr)


def valid_tar():
    stream = io.BytesIO()
    with tarfile.open(fileobj=stream, mode="w") as archive:
        info = tarfile.TarInfo("files/test-artifacts/events.jsonl")
        info.size = 2
        archive.addfile(info, io.BytesIO(b"{}"))
    return stream.getvalue()


class CollectRunAsArtifactsTest(unittest.TestCase):
    def collect(self, directory, outputs):
        with patch.object(run, "command", side_effect=outputs) as command:
            run.collect_run_as_artifacts("adb", "serial", Path(directory))
        return command

    def test_profile_skips_adb_and_marks_unsupported(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "APP_PACKAGE", run.PROFILE_APP_PACKAGE), patch.object(run, "command") as command:
            run.collect_run_as_artifacts("adb", "serial", Path(directory))
            command.assert_not_called()
            import json
            status = json.loads((Path(directory) / "collection-status.json").read_text())
            self.assertEqual(status["status"], "unsupported_profile_non_debuggable")

    def test_valid_tar_and_sqlite_are_saved(self):
        database = b"SQLite format 3\x00" + b"x" * 20
        with tempfile.TemporaryDirectory() as directory:
            self.collect(directory, [result(b"{}\n"), result(), result(valid_tar()), result(database)])
            self.assertEqual((Path(directory) / "app-test-artifacts.tar").read_bytes(), valid_tar())
            self.assertEqual((Path(directory) / "lava_note_database.sqlite").read_bytes(), database)

    def test_rejects_run_as_error_even_with_success_exit_and_fake_tar_or_sqlite(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(RuntimeError):
                self.collect(directory, [result(b"run-as: package not debuggable"), result(), result(valid_tar()), result()])
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(RuntimeError):
                self.collect(directory, [result(), result(), result(b"run-as: package not debuggable"), result()])
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(RuntimeError):
                self.collect(directory, [result(), result(), result(valid_tar()), result(b"run-as error text")])

    def test_nonzero_and_stderr_errors_fail(self):
        with tempfile.TemporaryDirectory() as directory, self.assertRaises(RuntimeError):
            self.collect(directory, [result(code=1, stderr=b"permission denied")])

    def test_debug_suites_without_optional_files_report_missing_not_fake_artifacts(self):
        import json
        with tempfile.TemporaryDirectory() as directory:
            self.collect(directory, [result(code=1, stderr=b"cat: No such file or directory")] * 4)
            self.assertFalse((Path(directory) / "app-test-artifacts.tar").exists())
            status = json.loads((Path(directory) / "collection-status.json").read_text())
            self.assertEqual("partial_missing_optional", status["status"])
            self.assertEqual(4, len(status["missingOptionalArtifacts"]))

    def test_exec_out_zero_exit_missing_directory_is_not_an_archive(self):
        import json
        with tempfile.TemporaryDirectory() as directory:
            self.collect(directory, [result(), result(),
                result(b"tar: files/test-artifacts: No such file or directory\n" + b"\0" * 1024),
                result(b"cat: databases/lava_note_database: No such file or directory\n")])
            self.assertFalse((Path(directory) / "app-test-artifacts.tar").exists())
            self.assertFalse((Path(directory) / "lava_note_database.sqlite").exists())
            status = json.loads((Path(directory) / "collection-status.json").read_text())
            self.assertEqual(["artifact archive", "database"], status["missingOptionalArtifacts"])


if __name__ == "__main__":
    unittest.main()
