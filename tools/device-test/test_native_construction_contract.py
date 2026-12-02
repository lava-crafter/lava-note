# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import unittest
import analyze_phase41c_memory as formal
import test_analyze_phase41c_memory as fixtures


class NativeConstructionFormalExclusionTest(unittest.TestCase):
    def test_each_marker_independently_rejected(self):
        for field, value in (("nativeConstructionDiagnostics", True),
                             ("nativeConstructionDiagnosticContract", "page-rebuild-renderer-v1"),
                             ("nativeConstructionDiagnosticFinal", {"pageStarts": 1})):
            raw = fixtures.lifecycle_batch()
            raw[field] = value
            result = formal._analyze(raw, include_all_reasons=True)
            self.assertFalse(result["passed"])
            self.assertTrue(any("nativeConstruction" in reason or "native construction" in reason
                                for reason in result["reasons"]), result["reasons"])

    def test_record_only_diagnostic_cannot_pass(self):
        raw = fixtures.lifecycle_batch()
        raw["records"][0]["nativeConstructionDiagnostic"] = {"rebuiltStrokes": 5000}
        result = formal._analyze(raw, include_all_reasons=True)
        self.assertFalse(result["passed"])
        self.assertTrue(any("nativeConstructionDiagnostic" in reason for reason in result["reasons"]))

    def test_empty_disabled_fields_do_not_change_original_verdict(self):
        raw = fixtures.lifecycle_batch()
        expected = formal.analyze(raw)
        raw["nativeConstructionDiagnostics"] = False
        raw["nativeConstructionDiagnosticContract"] = None
        raw["nativeConstructionDiagnosticFinal"] = None
        for record in raw["records"]: record["nativeConstructionDiagnostic"] = None
        self.assertEqual(expected, formal.analyze(raw))

    def test_nonboolean_flag_is_not_coerced(self):
        raw = fixtures.lifecycle_batch(); raw["nativeConstructionDiagnostics"] = 1
        self.assertIn("schema: nativeConstructionDiagnostics", formal._analyze(raw, include_all_reasons=True)["reasons"])


if __name__ == "__main__": unittest.main()
