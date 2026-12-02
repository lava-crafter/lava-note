# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import copy
import unittest

from closed_memory_policy import (CONTRACT, POLICY, REVISION, PURGEABLE_ACCOUNTING,
                                  INTERVAL, audit_closed_stability)
from test_analyze_phase41c_memory import lifecycle_batch, m, M


def stable_batch(initial_drop=False):
    data = lifecycle_batch()
    data.update(closedMeasurementPolicy=POLICY, closedStabilityContract=CONTRACT,
                acceptanceRevision=REVISION, hwuiPurgeableAccounting=PURGEABLE_ACCOUNTING, purgeableDeductedBytes=0)
    records, captures, now = [], [], 10_000_000_000
    for row in data["records"]:
        row.update(atNanos=now, collectionStartedAtNanos=now - 1, collectionEndedAtNanos=now + 1)
        if row["kind"] == "checkpoint":
            row["requestedAtNanos"] = now - 3
            row["commonFrame"].update(drawnAtNanos=now - 2, committedAtNanos=now - 1)
        records.append(row)
        if row["kind"] == "checkpoint" and row["stage"] == "closed":
            close, start = now - 2, now + 2
            row["closeRequestedAtNanos"] = close
            count = 9 if initial_drop else 5
            for seq in range(count):
                sample = copy.deepcopy(row)
                at = start + seq * INTERVAL
                sample.update(kind="closed-stability-sample", stabilitySequence=seq, graphicsKb=0,
                              collectionStartedAtNanos=at, atNanos=at + 1,
                              collectionEndedAtNanos=at + 1_000_000)
                if initial_drop:
                    sample["nativeHeapAllocatedBytes"] = (120 if seq < 4 else 100) * M
                records.append(sample)
                if initial_drop:
                    # The production 50ms sampler keeps running during the hold. A >2s
                    # synthetic hold must not accidentally model a stopped sampler.
                    periodic = copy.deepcopy(sample)
                    periodic.update(kind="sample", atNanos=sample["collectionEndedAtNanos"] + 2,
                                    collectionStartedAtNanos=sample["collectionEndedAtNanos"] + 1,
                                    collectionEndedAtNanos=sample["collectionEndedAtNanos"] + 3)
                    periodic.pop("stabilitySequence")
                    records.append(periodic)
            now = records[-1]["collectionEndedAtNanos"]
            captures.append(dict(cycle=row["cycle"], closeRequestedAtNanos=close, startedAtNanos=start,
                                 deadlineAtNanos=close + 5_000_000_000, endedAtNanos=now,
                                 sampleCount=count, stable=True, failureReason=None,
                                 windowFirstSequence=4 if initial_drop else 0, selectedSequence=count - 1))
        now += 100_000_000
    data["records"] = records
    data["closedStabilityFinal"] = dict(contract=CONTRACT, captures=captures)
    return data


class ClosedPolicyTest(unittest.TestCase):
    def assert_invalid(self, data):
        errors, selected = audit_closed_stability(data)
        self.assertTrue(errors)
        self.assertEqual([], selected)
        self.assertFalse(m.analyze(data)["assessments"]["phase41cLifecycle"]["passed"])

    def test_complete_positive_and_legacy_unchanged(self):
        data = stable_batch()
        errors, rows = audit_closed_stability(data)
        self.assertEqual([], errors)
        self.assertEqual(32, len(rows))
        self.assertTrue(m.analyze(data)["passed"], m.analyze(data))
        self.assertTrue(m.analyze(lifecycle_batch())["passed"])

    def test_real_fall_then_later_stable_window_is_valid_without_dropping_early_samples(self):
        data = stable_batch(initial_drop=True)
        errors, rows = audit_closed_stability(data)
        self.assertEqual([], errors)
        self.assertEqual(32, len(rows))
        self.assertEqual(100 * M, rows[0]["nativeHeapAllocatedBytes"])
        self.assertEqual(120 * M, m.analyze(data)["metrics"]["observedMax"]["nativeHeapAllocatedBytes"])
        self.assertTrue(m.analyze(data)["passed"], m.analyze(data))

    def test_growth_uses_last_actual_stable_sample_not_lowest_or_immediate(self):
        data = stable_batch()
        for row in data["records"]:
            if row["kind"] == "checkpoint" and row["stage"] == "closed" and row["cycle"] >= 25:
                row["nativeHeapAllocatedBytes"] += 20 * M
                row["pssKb"] += 20 * 1024
        result = m.analyze(data)
        self.assertTrue(result["passed"], result)
        self.assertEqual(0, result["metrics"]["nativeGrowthBytes"])
        for row in data["records"]:
            if row["kind"] == "closed-stability-sample" and row["cycle"] >= 25:
                row["nativeHeapAllocatedBytes"] += 9 * M + row["stabilitySequence"] * M
        result = m.analyze(data)
        self.assertFalse(result["assessments"]["phase41cLifecycle"]["passed"])
        self.assertEqual(13 * M, result["metrics"]["nativeGrowthBytes"])

    def test_missing_or_unknown_version_never_falls_back(self):
        for key, value in (("closedMeasurementPolicy", "immediate"), ("closedMeasurementPolicy", "v0"),
                           ("closedMeasurementPolicy", True), ("closedStabilityContract", None),
                           ("acceptanceRevision", "phase41c-lifecycle-v3"),
                           ("hwuiPurgeableAccounting", "deduct-purgeable"), ("purgeableDeductedBytes", 1),
                           ("purgeableDeductedBytes", False)):
            data = stable_batch(); data[key] = value
            self.assertFalse(m.analyze(data)["passed"])
        data = stable_batch(); data.pop("closedMeasurementPolicy")
        self.assertFalse(m.analyze(data)["passed"])
        data = lifecycle_batch(); data["acceptanceRevision"] = REVISION
        self.assertFalse(m.analyze(data)["passed"])

    def test_missing_duplicate_or_reordered_cycles(self):
        for action in (lambda c: c.pop(), lambda c: c.append(copy.deepcopy(c[-1])), lambda c: c.reverse()):
            data = stable_batch(); action(data["closedStabilityFinal"]["captures"])
            self.assert_invalid(data)

    def test_each_metric_requires_full_window_range_not_adjacent_deltas(self):
        for key, step in (("nativeHeapAllocatedBytes", 2 * M), ("pssKb", 2048), ("graphicsKb", 2048)):
            data = stable_batch()
            for row in data["records"]:
                if row["kind"] == "closed-stability-sample" and row["cycle"] == 0:
                    row[key] += row["stabilitySequence"] * step
            self.assert_invalid(data)

    def test_invalid_fields_bool_missing_or_negative(self):
        for key, value in (("nativeHeapAllocatedBytes", True), ("pssKb", None), ("graphicsKb", -1),
                           ("stabilitySequence", False), ("closeRequestedAtNanos", "1"),
                           ("collectionStartedAtNanos", None), ("accountingCoherent", False),
                           ("pendingPersistenceJobs", 1), ("persistenceFailureEvents", 1),
                           ("persistenceCancellationEvents", 1), ("measurementOverflowCount", 1)):
            data = stable_batch()
            sample = next(r for r in data["records"] if r["kind"] == "closed-stability-sample")
            sample[key] = value
            self.assert_invalid(data)

    def test_resource_or_accounting_change_is_not_allowed_during_hold(self):
        for object_name, key, value in (("allocator", "grantedBytes", 1), ("allocator", "leaseCount", True),
                                        ("allocator", "generation", 1),
                                        ("allocationLifetime", "actualAllocatedBytes", 1),
                                        ("allocationLifetime", "physicalReleaseCount", 1)):
            data = stable_batch()
            sample = next(r for r in data["records"] if r["kind"] == "closed-stability-sample")
            sample[object_name][key] = value
            self.assert_invalid(data)

    def test_result_flags_do_not_override_raw_or_allow_cherry_picking(self):
        for key, value in (("selectedSequence", 0), ("selectedSequence", True), ("windowFirstSequence", 1),
                           ("sampleCount", 4), ("stable", False), ("failureReason", "timeout"),
                           ("endedAtNanos", 1), ("deadlineAtNanos", 1)):
            data = stable_batch(); data["closedStabilityFinal"]["captures"][0][key] = value
            self.assert_invalid(data)
        data = stable_batch()
        sample = next(r for r in data["records"] if r["kind"] == "closed-stability-sample")
        data["records"].remove(sample)
        self.assert_invalid(data)

    def test_short_window_cadence_overlap_and_deadline_rejected(self):
        for change in ("late", "overlap", "short", "deadline", "overrun"):
            data = stable_batch()
            rows = [r for r in data["records"] if r["kind"] == "closed-stability-sample" and r["cycle"] == -2]
            if change == "late": rows[1]["collectionStartedAtNanos"] += 126_000_000
            if change == "overlap": rows[0]["collectionEndedAtNanos"] = rows[1]["collectionStartedAtNanos"]
            if change == "short": rows[-1]["collectionEndedAtNanos"] -= 2_000_000
            if change == "deadline": data["closedStabilityFinal"]["captures"][0]["closeRequestedAtNanos"] -= 5_000_000_000
            if change == "overrun": rows[1]["collectionEndedAtNanos"] += INTERVAL
            self.assert_invalid(data)

    def test_immediate_resources_and_all_absolute_peaks_still_count(self):
        data = stable_batch()
        immediate = next(r for r in data["records"] if r["kind"] == "checkpoint" and r["stage"] == "closed")
        immediate["pendingPersistenceJobs"] = 1
        self.assertFalse(m.analyze(data)["assessments"]["phase41cLifecycle"]["passed"])
        data = stable_batch()
        data["records"][0]["pssKb"] = 1024 * 1024
        result = m.analyze(data)
        self.assertFalse(result["assessments"]["phase41dSystemBudget"]["passed"])
        self.assertEqual(1024 * 1024, result["metrics"]["observedMax"]["pssKb"])
        self.assertEqual(PURGEABLE_ACCOUNTING, result["hwuiPurgeableAccounting"])

    def test_diagnostic_or_debuggable_still_rejected(self):
        for key in ("profileAppDebuggable", "closedSettleDiagnostics", "screenVectorForcePathRendering"):
            data = stable_batch(); data[key] = True
            self.assertFalse(m.analyze(data)["assessments"]["phase41cLifecycle"]["passed"])

    def test_rss_old_gate_is_not_silently_changed(self):
        data = stable_batch(); data["records"][0]["rssHighWaterKb"] += 1
        result = m.analyze(data)
        self.assertFalse(result["assessments"]["measurementValidity"]["passed"])

    def test_matrix_cannot_mix_immediate_and_stable(self):
        result = m.analyze_matrix([lifecycle_batch(), stable_batch()])
        self.assertIn("schema: matrix closed measurement policies must not be mixed", result["reasons"])

    def test_samples_after_next_cycle_or_after_first_qualifying_window_rejected(self):
        data = stable_batch()
        sample = next(r for r in data["records"] if r["kind"] == "closed-stability-sample")
        data["records"].remove(sample); data["records"].append(sample)
        self.assert_invalid(data)
        data = stable_batch()
        samples = [r for r in data["records"] if r["kind"] == "closed-stability-sample" and r["cycle"] == -2]
        extra = copy.deepcopy(samples[-1])
        extra.update(stabilitySequence=5, atNanos=extra["atNanos"] + INTERVAL,
                     collectionStartedAtNanos=extra["collectionStartedAtNanos"] + INTERVAL,
                     collectionEndedAtNanos=extra["collectionEndedAtNanos"] + INTERVAL)
        data["records"].insert(data["records"].index(samples[-1]) + 1, extra)
        data["closedStabilityFinal"]["captures"][0].update(sampleCount=6, selectedSequence=5,
            windowFirstSequence=1, endedAtNanos=extra["collectionEndedAtNanos"])
        self.assert_invalid(data)


if __name__ == "__main__":
    unittest.main()
