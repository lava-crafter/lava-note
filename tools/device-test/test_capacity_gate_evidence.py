import copy
import unittest

import analyze_phase41c_memory as m
from capacity_gate_evidence import CONTRACT
from test_analyze_phase41c_memory import lifecycle_batch

MIB = 1024 * 1024
SCREEN = 2560 * 1600 * 4
S = 1_000_000_000


def event(level, pss_kb, callback=None, at=100 * S, restore_ms=120, cache_bytes=40 * MIB):
    callback = callback if callback is not None else (20 if level == "UI_HIDDEN" else 40)
    return {"level": level, "callbackLevel": callback, "callbackAtNanos": at,
            "pssReadings": [{"atNanos": at + S, "pssKb": 10 ** 7, "allocatorGrantedBytes": 10 ** 12},
                            {"atNanos": at + 4_500_000_000, "pssKb": pss_kb, "allocatorGrantedBytes": cache_bytes}],
            "restore": {"requestedAtNanos": at + 9 * S, "highAtNanos": at + 9 * S + restore_ms * 1_000_000,
                        "fullHighQuality": True}}


def evidence(data, gpu_bytes=200 * MIB, ui_hidden_kb=60000, background_kb=1000, ui_hidden_cache=40 * MIB):
    return {"contract": CONTRACT, "runId": data["runId"], "processId": data["processId"],
            "processStartTicks": data["processStartTicks"], "display": {"widthPx": 2560, "heightPx": 1600},
            "gpu": {"source": "perfetto-gpu-mem-total-v1", "droppedPackets": 0, "truncated": False,
                    "deviceFingerprint": "fp", "buildIdentity": "apk",
                    "baseline": {"method": "b1-same-batch-v1", "bGpuBytes": 100 * MIB, "deviceFingerprint": "fp",
                                 "buildIdentity": "apk"},
                    "samples": [{"atNanos": 1, "bytes": 50 * MIB}, {"atNanos": 3000, "bytes": gpu_bytes}]},
            "background": {"source": "host-home-and-am-send-trim-memory-v1",
                           "events": [event("UI_HIDDEN", ui_hidden_kb, cache_bytes=ui_hidden_cache),
                                      event("BACKGROUND", background_kb, at=200 * S)]}}


class CapacityEvidenceTest(unittest.TestCase):
    def gates(self, data, ev):
        return m.analyze(data, ev)["assessments"]["capacityV1"]

    def test_complete_evidence_passes_gpu_and_background_but_pressure_keeps_the_gate_open(self):
        data = lifecycle_batch()
        result = self.gates(data, evidence(data))
        self.assertEqual("pass", result["gates"]["gpu"]["status"], result["reasons"])
        self.assertEqual("pass", result["gates"]["background"]["status"], result["reasons"])
        self.assertEqual("evidence-insufficient", result["gates"]["pressure"]["status"])
        self.assertFalse(result["passed"])
        self.assertAlmostEqual(100 + 15 * SCREEN / MIB, result["gates"]["gpu"]["limitMiB"])

    def test_without_the_side_file_nothing_changes(self):
        data = lifecycle_batch()
        for gate in ("gpu", "background"):
            self.assertEqual("evidence-insufficient", self.gates(data, None)["gates"][gate]["status"])

    def test_gpu_limit_is_inclusive_and_exceeding_it_fails(self):
        data = lifecycle_batch()
        limit = 100 * MIB + 15 * SCREEN
        self.assertEqual("pass", self.gates(data, evidence(data, gpu_bytes=limit))["gates"]["gpu"]["status"])
        result = self.gates(data, evidence(data, gpu_bytes=limit + 1))
        self.assertEqual("fail", result["gates"]["gpu"]["status"])
        self.assertTrue(any(r.startswith("hardlimitfail: capacity gpu") for r in result["reasons"]))

    def test_gpu_counterexamples_are_insufficient_never_a_pass(self):
        def drop_baseline(ev): ev["gpu"].pop("baseline")
        def other_device(ev): ev["gpu"]["baseline"]["deviceFingerprint"] = "other"
        def other_build(ev): ev["gpu"]["baseline"]["buildIdentity"] = "older-apk"
        def other_method(ev): ev["gpu"]["baseline"]["method"] = "closed-process"
        def truncated(ev): ev["gpu"]["truncated"] = True
        def dropped(ev): ev["gpu"]["droppedPackets"] = 1
        def unsorted(ev): ev["gpu"]["samples"].reverse()
        def bool_bytes(ev): ev["gpu"]["samples"][0]["bytes"] = True
        def no_samples(ev): ev["gpu"]["samples"] = []
        def wrong_source(ev): ev["gpu"]["source"] = "dumpsys"
        def no_display(ev): ev.pop("display")
        def other_process(ev): ev["processId"] += 1
        def other_ticks(ev): ev["processStartTicks"] = "9"
        def other_run(ev): ev["runId"] = "another"
        def zero_baseline(ev): ev["gpu"]["baseline"]["bGpuBytes"] = 0
        for mutate in (drop_baseline, other_device, other_build, other_method, truncated, dropped, unsorted, bool_bytes,
                       no_samples, wrong_source, no_display, other_process, other_ticks, other_run, zero_baseline):
            with self.subTest(mutate=mutate.__name__):
                data = lifecycle_batch()
                ev = evidence(data)
                mutate(ev)
                gate = self.gates(data, ev)["gates"]["gpu"]
                self.assertEqual("evidence-insufficient", gate["status"])

    def test_stale_counter_is_not_carried_forward(self):
        data = lifecycle_batch()
        data["records"][-1]["atNanos"] = 3000 + 100_000_001  # latest counter would be 100.000001ms old
        self.assertEqual("evidence-insufficient", self.gates(data, evidence(data))["gates"]["gpu"]["status"])
        data["records"][-1]["atNanos"] = 3000 + 100_000_000
        self.assertEqual("pass", self.gates(data, evidence(data))["gates"]["gpu"]["status"])

    def test_counter_that_starts_after_the_first_record_is_insufficient(self):
        data = lifecycle_batch()
        ev = evidence(data)
        ev["gpu"]["samples"][0]["atNanos"] = data["records"][0]["atNanos"] + 1
        ev["gpu"]["samples"][1]["atNanos"] = data["records"][0]["atNanos"] + 2
        self.assertEqual("evidence-insufficient", self.gates(data, ev)["gates"]["gpu"]["status"])

    def test_peak_before_the_first_record_still_counts_through_the_carried_value(self):
        data = lifecycle_batch()
        ev = evidence(data, gpu_bytes=100 * MIB)
        ev["gpu"]["samples"] = [{"atNanos": 1, "bytes": 400 * MIB}]  # value in force at the first record
        self.assertEqual("fail", self.gates(data, ev)["gates"]["gpu"]["status"])

    def test_background_limits_ui_hidden_caches_to_4f_and_background_pss_to_closed(self):
        data = lifecycle_batch()
        closed_kb = 1000
        # UI_HIDDEN PSS is recorded only (record 99): far above closed + 4F, it still passes.
        ok = self.gates(data, evidence(data, ui_hidden_kb=10 ** 7, ui_hidden_cache=4 * SCREEN, background_kb=closed_kb))
        self.assertEqual("pass", ok["gates"]["background"]["status"], ok["reasons"])
        ui_hidden = ok["gates"]["background"]["events"][0]
        self.assertEqual(("record-only", 10 ** 7, 4 * SCREEN), (ui_hidden["pssScope"], ui_hidden["pssKb"],
                                                                 ui_hidden["renderCacheLimitBytes"]))
        self.assertEqual("app-render-allocator-granted-bytes-v1", ok["gates"]["background"]["uiHiddenMeasure"])
        for kwargs in ({"ui_hidden_cache": 4 * SCREEN + 1}, {"background_kb": closed_kb + 1}):
            with self.subTest(kwargs=kwargs):
                result = self.gates(data, evidence(data, **kwargs))
                self.assertEqual("fail", result["gates"]["background"]["status"])
                self.assertTrue(any(r.startswith("hardlimitfail: capacity background") for r in result["reasons"]))

    def test_background_counterexamples(self):
        def no_settle_reading(ev): ev["background"]["events"][0]["pssReadings"].pop()
        def early_dip_only(ev):
            ev["background"]["events"][0]["pssReadings"] = [{"atNanos": 100 * S + 3 * S, "pssKb": 1}]
        def wrong_callback(ev): ev["background"]["events"][0]["callbackLevel"] = 40
        def background_weak(ev): ev["background"]["events"][1]["callbackLevel"] = 20
        def missing_background(ev): ev["background"]["events"].pop()
        def missing_ui_hidden(ev): ev["background"]["events"].pop(0)
        def not_full_high(ev): ev["background"]["events"][0]["restore"]["fullHighQuality"] = False
        def wrong_source(ev): ev["background"]["source"] = "in-process-trim"
        def bool_pss(ev): ev["background"]["events"][0]["pssReadings"][-1]["pssKb"] = True
        def no_cache(ev): ev["background"]["events"][0]["pssReadings"][-1].pop("allocatorGrantedBytes")
        def bool_cache(ev): ev["background"]["events"][0]["pssReadings"][-1]["allocatorGrantedBytes"] = False
        def negative_cache(ev): ev["background"]["events"][0]["pssReadings"][-1]["allocatorGrantedBytes"] = -1
        def cache_missing_elsewhere(ev): ev["background"]["events"][0]["pssReadings"][0].pop("allocatorGrantedBytes")
        for mutate in (no_settle_reading, early_dip_only, wrong_callback, background_weak, missing_background,
                       missing_ui_hidden, not_full_high, wrong_source, bool_pss, no_cache, bool_cache,
                       negative_cache, cache_missing_elsewhere):
            with self.subTest(mutate=mutate.__name__):
                data = lifecycle_batch()
                ev = evidence(data)
                mutate(ev)
                self.assertEqual("evidence-insufficient", self.gates(data, ev)["gates"]["background"]["status"])

    def test_slow_restore_fails_the_background_gate_at_each_levels_limit(self):
        data = lifecycle_batch()
        for index, level, kb, limit_ms in ((0, "UI_HIDDEN", 60000, 500), (1, "BACKGROUND", 1000, 1000)):
            ev = evidence(data)
            at = ev["background"]["events"][index]["callbackAtNanos"]
            ev["background"]["events"][index] = event(level, kb, at=at, restore_ms=limit_ms + 1)
            self.assertEqual("fail", self.gates(data, ev)["gates"]["background"]["status"])
            ev["background"]["events"][index] = event(level, kb, at=at, restore_ms=limit_ms)
            self.assertEqual("pass", self.gates(data, ev)["gates"]["background"]["status"])

    def test_background_needs_the_thirty_closed_endpoints(self):
        data = lifecycle_batch()
        for row in data["records"]:
            if row["kind"] == "checkpoint" and row["stage"] == "closed" and row["cycle"] == 7:
                row["pssKb"] = None
        self.assertEqual("evidence-insufficient", self.gates(data, evidence(data))["gates"]["background"]["status"])

    def test_evidence_cannot_override_shared_raw_failures_or_existing_assessments(self):
        data = lifecycle_batch()
        data["profileAppDebuggable"] = True
        plain = m.analyze(copy.deepcopy(data))
        withev = m.analyze(data, evidence(data))
        self.assertIn("evidenceInsufficient: debuggable Profile clone is not acceptance evidence",
                      withev["assessments"]["capacityV1"]["reasons"])
        for name in ("measurementValidity", "phase41cLifecycle", "phase41dSystemBudget", "fullHighQuality"):
            self.assertEqual(plain["assessments"][name], withev["assessments"][name])
        self.assertEqual(plain["reasons"], withev["reasons"])

    def test_malformed_evidence_never_raises(self):
        data = lifecycle_batch()
        for value in ([], {}, "x", {"contract": CONTRACT}, {"contract": CONTRACT, "gpu": 1, "background": []}):
            with self.subTest(value=value):
                result = m.analyze(data, value)
                self.assertFalse(result["assessments"]["capacityV1"]["passed"])
                self.assertEqual("evidence-insufficient", result["assessments"]["capacityV1"]["gates"]["gpu"]["status"])


if __name__ == "__main__":
    unittest.main()
