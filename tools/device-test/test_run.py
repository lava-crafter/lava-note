# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
import copy
import io
import sys
import json
import os
import re
import subprocess
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import call, patch


MODULE_PATH = Path(__file__).with_name("run.py")
SPEC = importlib.util.spec_from_file_location("device_test_run", MODULE_PATH)
assert SPEC is not None and SPEC.loader is not None
run = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(run)


class TaskDraftRecoveryRunnerTest(unittest.TestCase):
    def test_suite_dispatches_exact_steps_and_requires_distinct_pids(self):
        with tempfile.TemporaryDirectory() as directory:
            artifacts = Path(directory)
            calls = []

            def instrument(_adb, _serial, _run_id, suite, output, extra=None):
                calls.append((suite, extra))
                output.write_text("OK (1 test)\n" + (
                    "PHASE3_DRAFT_PREPARED pid=101" if extra["draftRecoveryStep"] == "prepare"
                    else "PHASE3_DRAFT_RECOVERED pid=202"
                ))
                return True

            with patch.object(run, "run_instrumentation", side_effect=instrument), patch.object(run, "command", return_value=SimpleNamespace(returncode=0)) as command:
                self.assertTrue(run.run_task_draft_recovery_suite("adb", "serial", "run-1", artifacts))
            self.assertEqual([item[0].split("#")[-1] for item in calls[:2]], [
                "prepareDraftBeforeHostTerminatesProcess", "assertDraftAfterHostRestartsProcess",
            ])
            self.assertEqual(calls[0][1]["draftRunId"], calls[1][1]["draftRunId"])
            command.assert_called_once()
            report = json.loads((artifacts / "draft-recovery.json").read_text())
            self.assertFalse(report["clearBetweenSteps"])

    def test_same_pid_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            def instrument(_adb, _serial, _run_id, _suite, output, extra=None):
                marker = "PREPARED" if extra["draftRecoveryStep"] == "prepare" else "RECOVERED"
                output.write_text(f"OK (1 test) PHASE3_DRAFT_{marker} pid=101")
                return True

            with patch.object(run, "run_instrumentation", side_effect=instrument), patch.object(run, "command", return_value=SimpleNamespace(returncode=0)):
                self.assertFalse(run.run_task_draft_recovery_suite("adb", "serial", "run-1", Path(directory)))

    def test_partial_prepare_failure_still_cleans_up(self):
        with tempfile.TemporaryDirectory() as directory:
            steps = []
            def instrument(_adb, _serial, _run_id, _suite, output, extra=None):
                steps.append(extra["draftRecoveryStep"])
                output.write_text("FAILURES!!!" if extra["draftRecoveryStep"] == "prepare" else "OK (1 test)")
                return extra["draftRecoveryStep"] == "cleanup"
            with patch.object(run, "run_instrumentation", side_effect=instrument), patch.object(run, "command", return_value=SimpleNamespace(returncode=0)) as command:
                self.assertFalse(run.run_task_draft_recovery_suite("adb", "serial", "run-1", Path(directory)))
            self.assertEqual(steps, ["prepare", "cleanup"])
            command.assert_not_called()

    def test_force_stop_and_cleanup_failures_fail_suite(self):
        for fail_command, fail_cleanup in ((True, False), (False, True)):
            with self.subTest(fail_command=fail_command, fail_cleanup=fail_cleanup), tempfile.TemporaryDirectory() as directory:
                def instrument(_adb, _serial, _run_id, _suite, output, extra=None):
                    step = extra["draftRecoveryStep"]
                    output.write_text("FAILURES!!!" if step == "cleanup" and fail_cleanup else
                                      "OK (1 test) PHASE3_DRAFT_PREPARED pid=1" if step == "prepare" else
                                      "OK (1 test) PHASE3_DRAFT_RECOVERED pid=2")
                    return not (step == "cleanup" and fail_cleanup)
                rc = 1 if fail_command else 0
                with patch.object(run, "run_instrumentation", side_effect=instrument), patch.object(run, "command", return_value=SimpleNamespace(returncode=rc)):
                    self.assertFalse(run.run_task_draft_recovery_suite("adb", "serial", "run-1", Path(directory)))

    def test_missing_pid_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            def instrument(_adb, _serial, _run_id, _suite, output, extra=None):
                output.write_text("OK (1 test)")
                return True
            with patch.object(run, "run_instrumentation", side_effect=instrument), patch.object(run, "command", return_value=SimpleNamespace(returncode=0)):
                self.assertFalse(run.run_task_draft_recovery_suite("adb", "serial", "run-1", Path(directory)))


class PdfPerformanceParserTest(unittest.TestCase):
    def test_sampler_stop_detects_join_failure_and_preserves_error(self):
        from unittest.mock import Mock
        sampler = run.DeviceStatsSampler("adb", "serial")
        sampler._thread = Mock()
        sampler._thread.is_alive.return_value = True
        with self.assertRaisesRegex(RuntimeError, "did not stop"):
            sampler.stop()
        sampler._thread.join.assert_called_once_with(timeout=run.DeviceStatsSampler.STOP_TIMEOUT_SECONDS)
        sampler._thread.is_alive.return_value = False
        sampler.error = "sampler command failed"
        with self.assertRaisesRegex(RuntimeError, "command failed"):
            sampler.stop()

    def test_sampler_timeout_is_reported_and_does_not_start_the_next_command(self):
        sampler = run.DeviceStatsSampler("adb", "serial")
        with patch.object(run, "command", side_effect=run.subprocess.TimeoutExpired("adb", 5)) as cmd:
            sampler._run()
            self.assertEqual(1, cmd.call_count)
            self.assertEqual(5.0, cmd.call_args.kwargs["timeout"])
        with self.assertRaisesRegex(RuntimeError, "sampler command failed"):
            sampler.stop()

    def test_sampler_stop_between_commands_prevents_second_command(self):
        sampler = run.DeviceStatsSampler("adb", "serial")
        def stop_in_command(*args, **kwargs):
            sampler._stop.set()
            return run.subprocess.CompletedProcess(args, 0, "frames", "")
        with patch.object(run, "command", side_effect=stop_in_command) as cmd:
            sampler._run()
        self.assertEqual(1, cmd.call_count)
        self.assertEqual([], sampler.memory_samples())

    @staticmethod
    def demand(
        *,
        revision=1,
        page=2,
        visible=100,
        published=0,
        cached=10,
        missing=90,
        phase="plan",
        observed=None,
        effective_scale=6.75,
        motion="SETTLED",
        pressure_replan_count=0,
        pressure_replan_awaiting_republish=False,
        coordinator_missing_visible_count=0,
    ):
        timestamp_key = "demandPublishedUptimeMs" if phase == "plan" else "observedUptimeMs"
        timestamp = published if phase == "plan" else observed
        return (
            "D/PageBackgroundRenderer(1): pdfDemand "
            f"phase={phase} noteId=1 pageIndex={page} viewportId=1 viewportGeneration={revision} "
            f"motionState={motion} demandRevision={revision} {timestamp_key}={timestamp} "
            f"targetScale=6.75 effectiveScale={effective_scale} "
            f"visibleTileCount={visible} cachedVisibleTileCount={cached} "
            f"missingVisibleTileCount={missing} guardTileCount=0 "
            f"pressureReplanCount={pressure_replan_count} "
            "pressureReplanAwaitingRepublish="
            f"{str(pressure_replan_awaiting_republish).lower()} "
            f"coordinatorMissingVisibleCount={coordinator_missing_visible_count}"
        )

    @staticmethod
    def workload_events(
        actual_scale=6.75,
        within=True,
        *,
        revision=1,
        page=2,
        visible=100,
        cached=10,
        missing=90,
        motion="SETTLED",
        effective_scale=None,
        pressure_replan_count=0,
        pressure_replan_awaiting_republish=False,
        coordinator_missing_visible_count=0,
    ):
        settled_start = {
            "step": "pdf-viewport-performance",
            "event": "high-zoom-settled-start",
            "elapsedRealtimeMs": 1000,
            "targetScale": 6.75,
            "persistentViewportScale": actual_scale,
            "noteId": 1,
            "pageIndex": page,
            "viewportId": 1,
            "viewportGeneration": revision,
            "demandRevision": revision,
            "motionState": motion,
            "effectiveScale": actual_scale if effective_scale is None else effective_scale,
            "visibleTileCount": visible,
            "cachedVisibleTileCount": cached,
            "missingVisibleTileCount": missing,
        }
        settled_start.update({
            "pressureReplanCount": pressure_replan_count,
            "pressureReplanAwaitingRepublish": pressure_replan_awaiting_republish,
            "coordinatorVisibleRequiredCount": visible,
            "coordinatorMissingVisibleCount": coordinator_missing_visible_count,
        })
        return "\n".join(
            json.dumps(payload)
            for payload in (
                {
                    "step": "pdf-viewport-performance",
                    "event": "high-zoom-final-scale",
                    "elapsedRealtimeMs": 900,
                    "targetScale": 6.75,
                    "actualScale": actual_scale,
                    "withinTolerance": within,
                },
                settled_start,
                {
                    "step": "pdf-viewport-performance",
                    "event": "high-zoom-settled-end",
                    "elapsedRealtimeMs": 16000,
                    "observationWindowMs": 15000,
                    "targetScale": 6.75,
                    "persistentViewportScale": actual_scale,
                },
            )
        )

    def test_missing_and_malformed_lines_are_safe(self):
        parsed = run.parse_pdf_performance_log(
            "D/PageBackgroundRenderer(1): pdfDrawResult drawDurationMs=bad visibleTileCount=2 "
            "cachedVisibleTileCount=1 missingVisibleTileCount=1 guardTileCount=0\n"
            "D/PageBackgroundRenderer(1): pdfDrawResult drawDurationMs=3 visibleTileCount=2 "
            "cachedVisibleTileCount=2 missingVisibleTileCount=0 guardTileCount=1\n"
            "D/PdfRenderCoordinator(1): pdfRasterEvent malformed\n"
            "not a structured line\n"
        )

        self.assertEqual(2, parsed["metrics"]["demand"]["visibleTileCount"])
        self.assertEqual(1, parsed["metrics"]["demand"]["guardTileCount"])
        self.assertEqual(2, parsed["metrics"]["draw"]["drawCount"])
        self.assertEqual(3, parsed["metrics"]["draw"]["drawDurationP50Ms"])
        self.assertEqual(1, parsed["malformedLogLineCount"])

    def test_case_a_trivial_complete_demands_do_not_hide_representative_timeout(self):
        logcat = "\n".join((
            self.demand(revision=1, visible=1, published=1100, cached=0, missing=1),
            self.demand(revision=1, visible=1, published=1100, cached=1, missing=0, phase="progress", observed=1110),
            self.demand(revision=2, visible=4, published=1200, cached=0, missing=4),
            self.demand(revision=2, visible=4, published=1200, cached=4, missing=0, phase="progress", observed=1220),
            self.demand(revision=54, visible=135, published=1300, cached=20, missing=115),
            self.demand(revision=54, visible=135, published=1300, cached=90, missing=45, phase="progress", observed=8000),
            self.demand(revision=54, visible=135, published=1300, cached=100, missing=35, phase="progress", observed=16000),
        ))
        parsed = run.parse_pdf_performance_log(logcat)
        benchmark = run.parse_pdf_performance_events(
            self.workload_events(revision=54, visible=135, cached=20, missing=115)
        )
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        representative = validity["representative"]
        self.assertEqual(135, representative["visibleTileCount"])
        self.assertEqual("timeout", representative["status"])
        self.assertIsNone(representative["timeTo100PercentHighMs"])
        self.assertIsNone(parsed["metrics"]["convergence"]["timeTo100PercentHighMs"])
        self.assertTrue(validity["benchmarkValid"])

    def test_case_b_normal_convergence_uses_new_high_and_ceil_milestones(self):
        logcat = "\n".join((
            self.demand(published=0, cached=10, missing=90),
            self.demand(published=0, cached=11, missing=89, phase="progress", observed=100),
            self.demand(published=0, cached=50, missing=50, phase="progress", observed=1000),
            self.demand(published=0, cached=80, missing=20, phase="progress", observed=2000),
            self.demand(published=0, cached=100, missing=0, phase="progress", observed=3000),
        ))
        parsed = run.parse_pdf_performance_log(logcat)
        convergence = run._convergence_metrics(parsed["_demandStates"], 0, 15000)
        representative = convergence["representative"]["highZoomSettled"]
        self.assertEqual(100, representative["timeToFirstNewHighMs"])
        self.assertEqual(1000, representative["timeTo50PercentHighMs"])
        self.assertEqual(2000, representative["timeTo80PercentHighMs"])
        self.assertEqual(3000, representative["timeTo100PercentHighMs"])
        self.assertEqual("complete", representative["status"])

    def test_case_c_same_revision_different_pages_are_independent(self):
        parsed = run.parse_pdf_performance_log("\n".join((
            self.demand(revision=50, page=1, visible=70, published=100),
            self.demand(revision=50, page=2, visible=42, published=100),
        )))
        self.assertEqual(2, parsed["benchmarkDiagnostics"]["demandIdentityCount"])
        self.assertEqual(
            {1, 2},
            {item["pageIndex"] for item in parsed["metrics"]["convergence"]["allDemandRevisions"]},
        )

    def test_case_d_wrong_zoom_invalidates_benchmark(self):
        parsed = run.parse_pdf_performance_log(self.demand())
        benchmark = run.parse_pdf_performance_events(self.workload_events(actual_scale=10.0, within=False))
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        self.assertFalse(validity["benchmarkValid"])
        self.assertEqual("representative_scale_out_of_range", validity["reason"])

    def test_case_e_timeout_is_valid_when_workload_is_complete(self):
        parsed = run.parse_pdf_performance_log("\n".join((
            self.demand(published=1300, cached=10, missing=90),
            self.demand(published=1300, cached=90, missing=10, phase="progress", observed=16000),
        )))
        benchmark = run.parse_pdf_performance_events(self.workload_events())
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        representative = validity["representative"]
        self.assertTrue(validity["benchmarkValid"])
        self.assertEqual("timeout", representative["status"])
        self.assertIsNone(representative["timeTo100PercentHighMs"])
        self.assertEqual(10, representative["missingAtObservationEnd"])
        self.assertEqual(0.9, representative["completionRatioAtObservationEnd"])

    def test_case_f_inconsistent_denominator_invalidates_benchmark(self):
        parsed = run.parse_pdf_performance_log("\n".join((
            self.demand(visible=100, published=1300),
            self.demand(visible=80, published=1300, cached=40, missing=40, phase="progress", observed=2000),
        )))
        benchmark = run.parse_pdf_performance_events(self.workload_events())
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        self.assertFalse(validity["benchmarkValid"])
        self.assertIn("inconsistent_visible_demand", validity["reasons"])

    def test_case_g_unrelated_malformed_line_is_safe_but_required_line_is_not(self):
        parsed = run.parse_pdf_performance_log("\n".join((
            "unrelated DEBUG malformed line",
            self.demand(visible=10, published=1300, cached=0, missing=10),
        )))
        benchmark = run.parse_pdf_performance_events(self.workload_events())
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        self.assertTrue(run.validate_pdf_benchmark(parsed, benchmark)["benchmarkValid"])

        malformed = run.parse_pdf_performance_log("D/PageBackgroundRenderer(1): pdfDemand phase=plan malformed")
        self.assertIn("malformed_benchmark_required_log_event", run.validate_pdf_benchmark(malformed, benchmark)["reasons"])

    def test_case_h_pre_cached_viewport_measures_first_new_high(self):
        parsed = run.parse_pdf_performance_log("\n".join((
            self.demand(published=0, cached=40, missing=60),
            self.demand(published=0, cached=40, missing=60, phase="progress", observed=50),
            self.demand(published=0, cached=41, missing=59, phase="progress", observed=100),
        )))
        representative = run._convergence_metrics(parsed["_demandStates"], 0, 15000)["representative"]["highZoomSettled"]
        self.assertEqual(100, representative["timeToFirstNewHighMs"])

    def test_case_i_settled_after_observation_cannot_make_benchmark_valid(self):
        logcat = "\n".join((
            self.demand(revision=54, visible=264, published=1100, cached=0, missing=264, motion="MEDIUM_MOVE"),
            self.demand(revision=54, visible=264, published=1100, cached=0, missing=264, phase="progress", observed=5000, motion="FAR_OR_FAST_MOVE"),
            self.demand(revision=54, visible=264, published=1100, cached=0, missing=264, phase="progress", observed=15900, motion="FAR_OR_FAST_MOVE"),
            self.demand(revision=54, visible=264, published=1100, cached=8, missing=256, phase="progress", observed=16080, motion="SETTLED"),
        ))
        parsed = run.parse_pdf_performance_log(logcat)
        benchmark = run.parse_pdf_performance_events(
            self.workload_events(
                revision=54,
                visible=264,
                cached=0,
                missing=264,
                motion="MEDIUM_MOVE",
            )
        )
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        representative = validity["representative"]
        self.assertFalse(validity["benchmarkValid"])
        self.assertIn("settled_start_not_settled", validity["reasons"])
        self.assertIsNone(representative)
        self.assertIsNone(parsed["metrics"]["convergence"]["timeToFirstNewHighMs"])

    def test_case_j_settled_start_binds_normal_representative(self):
        logcat = "\n".join((
            self.demand(revision=54, visible=100, published=900, cached=10, missing=90),
            self.demand(revision=54, visible=100, published=900, cached=11, missing=89, phase="progress", observed=1100),
            self.demand(revision=54, visible=100, published=900, cached=50, missing=50, phase="progress", observed=2000),
            self.demand(revision=54, visible=100, published=900, cached=80, missing=20, phase="progress", observed=3000),
            self.demand(revision=54, visible=100, published=900, cached=100, missing=0, phase="progress", observed=4000),
        ))
        parsed = run.parse_pdf_performance_log(logcat)
        benchmark = run.parse_pdf_performance_events(
            self.workload_events(revision=54, visible=100, cached=10, missing=90)
        )
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        representative = validity["representative"]
        self.assertTrue(validity["benchmarkValid"])
        self.assertEqual(54, representative["demandRevision"])
        self.assertEqual(100, representative["timeToFirstNewHighMs"])
        self.assertEqual(1000, representative["timeTo50PercentHighMs"])
        self.assertEqual(2000, representative["timeTo80PercentHighMs"])
        self.assertEqual(3000, representative["timeTo100PercentHighMs"])

    def test_case_k_timeout_uses_last_sample_inside_strict_window(self):
        logcat = "\n".join((
            self.demand(revision=54, visible=100, published=1000, cached=10, missing=90),
            self.demand(revision=54, visible=100, published=1000, cached=40, missing=60, phase="progress", observed=5000),
            self.demand(revision=54, visible=100, published=1000, cached=70, missing=30, phase="progress", observed=10000),
            self.demand(revision=54, visible=100, published=1000, cached=90, missing=10, phase="progress", observed=15900),
            self.demand(revision=54, visible=100, published=1000, cached=100, missing=0, phase="progress", observed=16050),
        ))
        parsed = run.parse_pdf_performance_log(logcat)
        benchmark = run.parse_pdf_performance_events(
            self.workload_events(revision=54, visible=100, cached=10, missing=90)
        )
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        representative = validity["representative"]
        self.assertTrue(validity["benchmarkValid"])
        self.assertEqual("timeout", representative["status"])
        self.assertIsNone(representative["timeTo100PercentHighMs"])
        self.assertEqual(90, representative["cachedAtObservationEnd"])
        self.assertEqual(10, representative["missingAtObservationEnd"])
        self.assertEqual(0.9, representative["completionRatioAtObservationEnd"])

    def test_case_l_milestone_at_sample_after_end_is_excluded(self):
        logcat = "\n".join((
            self.demand(revision=54, visible=100, published=1000, cached=10, missing=90),
            self.demand(revision=54, visible=100, published=1000, cached=100, missing=0, phase="progress", observed=16001),
        ))
        parsed = run.parse_pdf_performance_log(logcat)
        benchmark = run.parse_pdf_performance_events(
            self.workload_events(revision=54, visible=100, cached=10, missing=90)
        )
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        representative = validity["representative"]
        self.assertTrue(validity["benchmarkValid"])
        self.assertEqual("timeout", representative["status"])
        self.assertIsNone(representative["timeTo100PercentHighMs"])

    def test_case_m_representative_revision_mismatch_is_not_replaced(self):
        parsed = run.parse_pdf_performance_log(
            self.demand(revision=55, visible=100, published=1100, cached=10, missing=90)
        )
        benchmark = run.parse_pdf_performance_events(
            self.workload_events(revision=54, visible=100, cached=10, missing=90)
        )
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        self.assertFalse(validity["benchmarkValid"])
        self.assertEqual("representative_identity_mismatch", validity["reason"])
        self.assertIsNone(validity["representative"])

    def test_renderer_settled_timeout_event_preserves_invalid_reason(self):
        events = self.workload_events(revision=54, visible=100, cached=10, missing=90)
        events += "\n" + json.dumps({
            "step": "pdf-viewport-performance",
            "event": "benchmark-invalid",
            "benchmarkValid": False,
            "reason": "renderer_did_not_enter_settled",
            "waitedMs": 5000,
        })
        benchmark = run.parse_pdf_performance_events(events)
        parsed = run.parse_pdf_performance_log(
            self.demand(revision=54, visible=100, published=1000, cached=10, missing=90)
        )
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        self.assertFalse(validity["benchmarkValid"])
        self.assertEqual("renderer_did_not_enter_settled", validity["reason"])

    def test_completed_single_pressure_replan_accepts_lower_effective_scale(self):
        logcat = "\n".join((
            self.demand(
                revision=54, published=1000, cached=10, missing=90, effective_scale=4.76,
                pressure_replan_count=1,
                pressure_replan_awaiting_republish=False, coordinator_missing_visible_count=0,
            ),
            self.demand(
                revision=54, published=1000, cached=100, missing=0, phase="complete", observed=3000,
                effective_scale=4.76, pressure_replan_count=1,
                pressure_replan_awaiting_republish=False, coordinator_missing_visible_count=0,
            ),
        ))
        parsed = run.parse_pdf_performance_log(logcat)
        benchmark = run.parse_pdf_performance_events(self.workload_events(
            revision=54, effective_scale=4.76, pressure_replan_count=1,
            pressure_replan_awaiting_republish=False, coordinator_missing_visible_count=0,
        ))
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        self.assertTrue(validity["benchmarkValid"])
        self.assertTrue(validity["representative"]["scaleValid"])

    def test_awaiting_or_multiple_pressure_replans_reject_lower_effective_scale(self):
        for count, awaiting in ((1, True), (2, False)):
            with self.subTest(count=count, awaiting=awaiting):
                parsed = run.parse_pdf_performance_log(self.demand(
                    revision=54, published=1000, effective_scale=4.76,
                    pressure_replan_count=count, pressure_replan_awaiting_republish=awaiting,
                    coordinator_missing_visible_count=0,
                ))
                benchmark = run.parse_pdf_performance_events(self.workload_events(
                    revision=54, effective_scale=4.76,
                    pressure_replan_count=count, pressure_replan_awaiting_republish=awaiting,
                    coordinator_missing_visible_count=0,
                ))
                benchmark.pop("baseSamples", None)
                benchmark.pop("tileRasterSamples", None)
                validity = run.validate_pdf_benchmark(parsed, benchmark)
                self.assertFalse(validity["benchmarkValid"])
                self.assertIn("settled_start_scale_out_of_range", validity["reasons"])

    def test_lower_effective_scale_without_completed_pressure_replan_is_invalid(self):
        parsed = run.parse_pdf_performance_log(self.demand(revision=54, published=1000, effective_scale=4.76))
        benchmark = run.parse_pdf_performance_events(self.workload_events(revision=54, actual_scale=6.75))
        start = benchmark["workload"]["highZoomSettledStart"]
        start["effectiveScale"] = 4.76
        benchmark.pop("baseSamples", None)
        benchmark.pop("tileRasterSamples", None)
        validity = run.validate_pdf_benchmark(parsed, benchmark)
        self.assertFalse(validity["benchmarkValid"])
        self.assertIn("settled_start_scale_out_of_range", validity["reasons"])

    def test_missing_pressure_fields_are_malformed(self):
        logcat = self.demand().replace(" pressureReplanCount=0", "").replace(
            " pressureReplanAwaitingRepublish=false", ""
        )
        parsed = run.parse_pdf_performance_log(logcat)
        self.assertEqual(1, parsed["malformedBenchmarkLogLineCount"])

        events = self.workload_events()
        payloads = [json.loads(line) for line in events.splitlines()]
        settled_start = payloads[1]
        settled_start.pop("pressureReplanCount")
        settled_start.pop("pressureReplanAwaitingRepublish")
        parsed_events = run.parse_pdf_performance_events(
            "\n".join(json.dumps(payload) for payload in payloads)
        )
        self.assertEqual(1, parsed_events["malformedRequiredEventLineCount"])

    def test_raster_draw_cache_and_frame_metrics_aggregate(self):
        logcat = "\n".join((
            "D/PdfRenderCoordinator(1): pdfRasterEvent quality=HIGH outcome=completed "
            "durationMs=4 bytes=100 nativeCall=true canceledBeforeStart=false",
            "D/PdfRenderCoordinator(1): pdfRasterEvent quality=HIGH outcome=failed "
            "durationMs=8 bytes=0 nativeCall=true canceledBeforeStart=false",
            "D/PdfRenderCoordinator(1): pdfRasterEvent quality=HIGH outcome=canceled "
            "durationMs=0 bytes=0 nativeCall=false canceledBeforeStart=true",
            "D/PageBackgroundRenderer(1): pdfState "
            "highCacheEntries=2 highCacheBytes=1000 highCacheHitCount=4 highCacheMissCount=5 "
            "highCacheEvictionCount=6 protectedEvictionAttemptCount=0",
            "D/PageBackgroundRenderer(1): pdfDrawResult highTileDrawCount=2 "
            "drawDurationMs=18 visibleTileCount=2 cachedVisibleTileCount=2 missingVisibleTileCount=0 guardTileCount=1",
            "I/Choreographer(1): Skipped 3 frames!",
        ))

        parsed = run.parse_pdf_performance_log(logcat)
        self.assertNotIn("frame", parsed)
        metrics = parsed["metrics"]
        self.assertNotIn("memory", parsed)
        self.assertIn("memory", metrics)

        self.assertEqual(2, metrics["raster"]["rasterRequestCount"])
        self.assertEqual(1, metrics["raster"]["rasterCompletedCount"])
        self.assertEqual(1, metrics["raster"]["rasterFailedCount"])
        self.assertEqual(1, metrics["raster"]["rasterCanceledBeforeStartCount"])
        self.assertEqual(100, metrics["raster"]["rasterBytes"])
        self.assertEqual(4, metrics["cache"]["cacheHitCount"])
        self.assertEqual(5, metrics["cache"]["cacheMissCount"])
        self.assertEqual(6, metrics["cache"]["evictionCount"])
        self.assertEqual(3, metrics["frame"]["skippedFrames"])
        self.assertEqual(18, metrics["draw"]["drawDurationP50Ms"])
        self.assertNotIn("baseDrawCount", metrics["draw"])
        self.assertNotIn("baseCacheEntries", metrics["cache"])

    def test_pdf_log_from_a_build_with_canvas_base_is_refused_not_zero_filled(self):
        old = ("D/PageBackgroundRenderer(1): pdfDrawResult baseDrawCount=1 highTileDrawCount=2 "
               "drawDurationMs=18 visibleTileCount=2 cachedVisibleTileCount=2 missingVisibleTileCount=0 guardTileCount=1")
        with self.assertRaises(ValueError):
            run.parse_pdf_performance_log(old)

    def test_gfxinfo_and_meminfo_parsers_read_live_dump_formats(self):
        gfx = run.parse_gfxinfo("Total frames rendered: 372\nJanky frames: 197 (52.9%)\n")
        mem = run.parse_meminfo("Native Heap    67496    67408\n            TOTAL PSS:   271583            TOTAL RSS: 415976\n")
        self.assertEqual({"jankyFrames": 197, "totalFrames": 372}, gfx)
        self.assertEqual({"totalPssKb": 271583, "nativeHeapKb": 67496}, mem)

    def test_render_memory_uses_live_stats_without_enabling_unrelated_suites(self):
        for suite in ("render-memory", "pdf-performance", *run.PROFILE_SUITES):
            self.assertTrue(run.should_sample_device_stats(suite))
        for suite in ("smoke", "all", "pdf-regression"):
            self.assertFalse(run.should_sample_device_stats(suite))

    def test_sampler_keeps_live_memory_evidence_after_process_exit(self):
        sampler = run.DeviceStatsSampler("adb", "serial")
        class Result:
            returncode = 0
            stderr = ""
            def __init__(self, stdout):
                self.stdout = stdout
        live = "Native Heap    1234    1200\nTOTAL PSS: 5678\n"
        with patch.object(run, "command", side_effect=[Result("frames"), Result(live)]), \
                patch.object(sampler._stop, "wait", side_effect=lambda _: sampler._stop.set()):
            sampler._run()
        self.assertEqual({"totalPssKb": None, "nativeHeapKb": None}, sampler.peak_memory())
        samples = sampler.memory_samples()
        self.assertEqual(1, len(samples))
        self.assertEqual(5678, samples[0]["totalPssKb"])
        self.assertGreaterEqual(samples[0]["elapsedSeconds"], 0)
        samples[0]["totalPssKb"] = 0
        sampler._stop.clear()
        with patch.object(run, "command", return_value=Result("No process found for: package")), \
                patch.object(sampler._stop, "wait", side_effect=lambda _: sampler._stop.set()):
            sampler._run()
        self.assertEqual(live, sampler.last_valid("meminfo.txt"))
        self.assertEqual(5678, sampler.memory_samples()[0]["totalPssKb"])
        self.assertEqual(1, len(sampler.memory_samples()))

    def test_sampler_freezes_the_selected_workload_package_not_the_import_default(self):
        for package in (run.DEBUG_APP_PACKAGE, run.PROFILE_APP_PACKAGE):
            with self.subTest(package=package):
                with patch.object(run, "APP_PACKAGE", package):
                    sampler = run.DeviceStatsSampler("adb", "serial")
                other = run.PROFILE_APP_PACKAGE if package == run.DEBUG_APP_PACKAGE else run.DEBUG_APP_PACKAGE
                result = type("Result", (), {"returncode": 0, "stdout": "No process found", "stderr": ""})()
                with patch.object(run, "APP_PACKAGE", other), \
                        patch.object(run, "command", return_value=result) as command, \
                        patch.object(sampler._stop, "wait", side_effect=lambda _: sampler._stop.set()):
                    sampler._run()
                self.assertEqual([
                    call("adb", "serial", "shell", "dumpsys", "gfxinfo", package, check=False, timeout=5.0),
                    call("adb", "serial", "shell", "dumpsys", "meminfo", "--local", package, check=False, timeout=5.0),
                ], command.call_args_list)

    def test_meminfo_collection_never_enters_the_measured_app_gc_path(self):
        self.assertEqual(("shell", "dumpsys", "meminfo", "--local"), run.MEMINFO_DUMP_ARGS)
        self.assertEqual(run.MEMINFO_DUMP_ARGS, run.DeviceStatsSampler._COMMANDS["meminfo.txt"])
        # Final collection must use the same guarded mode as periodic sampling.
        source = Path(run.__file__).read_text(encoding="utf-8")
        self.assertIn('"meminfo.txt": (*MEMINFO_DUMP_ARGS, APP_PACKAGE)', source)
        self.assertNotIn('("shell", "dumpsys", "meminfo", APP_PACKAGE)', source)

    def test_local_meminfo_preserves_pss_without_treating_unavailable_heap_as_zero(self):
        local = "Native Heap 70777 70752 8 10 74104 0 0 0\nTOTAL PSS: 222882 TOTAL RSS: 372904\n"
        self.assertEqual({"totalPssKb": 222882, "nativeHeapKb": 70777}, run.parse_meminfo(local))

    def _local_attribution_dump(self, package=None):
        package = package or run.PROFILE_APP_PACKAGE
        return ("Applications Memory Usage (in Kilobytes):\nUptime: 2000 Realtime: 3000\n"
                f"** MEMINFO in pid 123 [{package}] **\n"
                "Native Heap 70777 70752 8 10 74104 0 0 0\n"
                "\n App Summary\n Pss(KB) Rss(KB)\n"
                "Java Heap: 300 400\nNative Heap: 70752 74104\nCode: 10 20\n"
                "Stack: 5 6\nGraphics: 200 200\nPrivate Other: 100\nSystem: 90\n"
                "TOTAL PSS: 71457 TOTAL RSS: 74830 TOTAL SWAP PSS: 0\n")

    def test_local_attribution_preserves_identity_elapsed_realtime_categories_and_zero_swap(self):
        parsed = run.parse_local_meminfo_attribution(self._local_attribution_dump(), run.PROFILE_APP_PACKAGE)
        self.assertTrue(parsed["identityAndClockValid"])
        self.assertEqual((123, run.PROFILE_APP_PACKAGE, 2000, 3000), tuple(parsed[k] for k in
            ("processId", "package", "deviceUptimeMillis", "deviceElapsedRealtimeMillis")))
        self.assertEqual({"javaHeapPssKb": 300, "nativeHeapSummaryPssKb": 70752,
            "codePssKb": 10, "stackPssKb": 5, "graphicsPssKb": 200,
            "privateOtherPssKb": 100, "systemPssKb": 90, "totalPssKb": 71457,
            "totalSwapPssKb": 0}, parsed["categories"])
        self.assertEqual([], parsed["missingCategories"])
        self.assertNotIn("nativeHeapAllocatedBytes", parsed)

    def test_local_attribution_missing_identity_clock_and_categories_are_not_zero(self):
        parsed = run.parse_local_meminfo_attribution("Native Heap 1 0 0\nTOTAL PSS: 2\n", run.PROFILE_APP_PACKAGE)
        self.assertFalse(parsed["identityAndClockValid"])
        self.assertIsNone(parsed["processId"])
        self.assertIsNone(parsed["deviceElapsedRealtimeMillis"])
        self.assertTrue(all(value is None for value in parsed["categories"].values()))

    def test_local_attribution_rejects_wrong_package_multiple_processes_and_invalid_clock(self):
        text = self._local_attribution_dump()
        for changed in (text.replace(run.PROFILE_APP_PACKAGE, run.DEBUG_APP_PACKAGE),
                        text + f"** MEMINFO in pid 124 [{run.PROFILE_APP_PACKAGE}] **\n",
                        text.replace("Realtime: 3000", "Realtime: 1"),
                        text + "Uptime: 2000 Realtime: 3000\n"):
            with self.subTest(changed=changed):
                parsed = run.parse_local_meminfo_attribution(changed, run.PROFILE_APP_PACKAGE)
                self.assertFalse(parsed["identityAndClockValid"])

    def test_local_attribution_never_uses_native_table_pss_as_summary_or_missing_swap(self):
        text = self._local_attribution_dump().replace("Native Heap: 70752 74104\n", "")
        text = text.replace(" TOTAL SWAP PSS: 0", "")
        parsed = run.parse_local_meminfo_attribution(text, run.PROFILE_APP_PACKAGE)
        self.assertIsNone(parsed["categories"]["nativeHeapSummaryPssKb"])
        self.assertIsNone(parsed["categories"]["totalSwapPssKb"])
        self.assertEqual(71457, parsed["categories"]["totalPssKb"])

    def test_sampler_adds_local_attribution_without_extra_commands_and_returns_isolated_copy(self):
        with patch.object(run, "APP_PACKAGE", run.PROFILE_APP_PACKAGE):
            sampler = run.DeviceStatsSampler("adb", "serial")
        results = [type("Result", (), {"returncode": 0, "stdout": value, "stderr": ""})()
                   for value in ("frames", self._local_attribution_dump())]
        with patch.object(run, "command", side_effect=results) as command, \
                patch.object(sampler._stop, "wait", side_effect=lambda _: sampler._stop.set()):
            sampler._run()
        self.assertEqual(2, command.call_count)
        self.assertEqual(call("adb", "serial", "shell", "dumpsys", "meminfo", "--local",
                              run.PROFILE_APP_PACKAGE, check=False, timeout=5.0), command.call_args_list[-1])
        samples = sampler.memory_samples()
        self.assertGreaterEqual(samples[0]["hostCommandDurationSeconds"], 0)
        self.assertEqual(123, samples[0]["attribution"]["processId"])
        samples[0]["attribution"]["categories"]["totalPssKb"] = 0
        self.assertEqual(71457, sampler.memory_samples()[0]["attribution"]["categories"]["totalPssKb"])
        self.assertEqual({"totalPssKb": 71457, "nativeHeapKb": 70777}, sampler.peak_memory())

    def test_event_parser_aggregates_benchmark_samples_and_selects_policy(self):
        lines = []
        for edge, wall in ((512, 100), (768, 80), (1024, 84), (384, 40)):
            for fixture in ("TEXT_VECTOR", "SCAN_LIKE", "MIXED"):
                lines.append(
                    '{"step":"pdf-tile-raster-benchmark","event":"tile-sample",'
                    f'"fixture":"{fixture}","tileEdge":{edge},"scale":6.75,'
                    f'"visibleTileCount":{120 if edge == 384 else 40},"totalRasterWallMs":{wall},'
                    '"rasterFailedCount":0,"nativeRenderFailureCount":0,"maxSingleBitmapBytes":4194304,'
                    '"oomCount":0,"coverageScope":"VIEWPORT"}'
                )
        lines.append(
            '{"step":"pdf-tile-raster-benchmark","event":"base-sample",'
            '"scale":1.0,"readabilityPass":true}'
        )

        parsed = run.parse_pdf_performance_events("\n".join(lines))

        self.assertEqual(384, parsed["selectedHighTileEdge"])
        self.assertEqual(1.0, parsed["selectedBaseScale"])
        self.assertEqual(12, len(parsed["tileRasterSamples"]))

    def test_incomplete_benchmark_sample_cannot_make_a_tile_decision(self):
        sample = {
            "fixture": "TEXT_VECTOR",
            "tileEdge": 512,
            "scale": 6.75,
            "visibleTileCount": 40,
            "totalRasterWallMs": 20,
            "rasterFailedCount": 0,
            "nativeRenderFailureCount": 0,
        }
        self.assertIsNone(run.select_high_tile_edge([sample]))

    def test_instrumentation_suite_mapping_and_log_tag_restore(self):
        performance_args = run.instrumentation_args("run", "pdf-performance")
        regression_args = run.instrumentation_args("run", "pdf-regression")
        render_memory_args = run.instrumentation_args("run", "render-memory")
        self.assertIn("pdfPerformance", performance_args)
        self.assertTrue(any("PdfTileRasterBenchmarkDeviceTest" in value for value in performance_args))
        self.assertIn("PdfiumBackendDeviceIntegrationTest", regression_args[-1])
        self.assertIn("PdfCoordinatorDeviceIntegrationTest", regression_args[-1])
        self.assertIn("PdfStationaryConvergenceDeviceTest", regression_args[-1])
        self.assertIn("PdfFastScrollTapStopConvergenceDeviceTest", regression_args[-1])
        self.assertIn("Pdfium203CompatibilityDeviceTest", regression_args[-1])
        self.assertIn("RenderMemoryAllocatorMultiPaneDeviceTest", render_memory_args[-1])
        self.assertIn("RenderBitmapLifetimeDeviceTest", render_memory_args[-1])

        class Result:
            returncode = 0
            stdout = ""
            stderr = ""

        with patch.object(run, "command", return_value=Result()) as command:
            self.assertTrue(run.restore_log_tags("adb", "serial", {"PageBackgroundRenderer": "INFO"}))
            command.assert_called_once()


class DeviceEnvironmentTest(unittest.TestCase):
    def test_phase8_navigation_exercises_shared_editor_with_compact_large_font_dark_theme(self):
        args = run.instrumentation_args("run-visual", "tasks-navigation-phase8")
        self.assertEqual("com.lavacrafter.notes.tasks.TaskNavigationDeviceTest", args[args.index("class") + 1])
        for key, value in {"taskWindow": "compact", "taskFontScale": "1.8", "taskTheme": "dark", "taskVisualRun": "run-visual"}.items():
            self.assertEqual(value, args[args.index(key) + 1])

    def test_task_timezone_restoration_is_verified_even_after_test_process_failure(self):
        original = {"timezone": "Asia/Seoul", "autoTimeZone": "1"}
        with patch.object(run, "command", return_value=SimpleNamespace(returncode=0)), \
                patch.object(run, "snapshot_task_timezone", return_value=original):
            self.assertEqual({"timezoneRestored": True, "autoTimeZoneRestored": True}, run.restore_task_timezone("adb", "serial", original))
        with patch.object(run, "command", return_value=SimpleNamespace(returncode=1)), \
                patch.object(run, "snapshot_task_timezone", return_value=original):
            self.assertFalse(all(run.restore_task_timezone("adb", "serial", original).values()))
        with patch.object(run, "command", return_value=SimpleNamespace(returncode=0)), \
                patch.object(run, "snapshot_task_timezone", return_value={"timezone": "UTC", "autoTimeZone": "0"}):
            self.assertFalse(all(run.restore_task_timezone("adb", "serial", original).values()))

    def test_phase8_tasks_suite_selects_real_scale_tests_and_opts_into_timezone_changes(self):
        args = run.instrumentation_args("run", "tasks-phase8")
        self.assertIn("com.lavacrafter.notes.tasks.TaskPhase8DeviceTest", args[args.index("class") + 1])
        self.assertIn("com.lavacrafter.notes.tasks.TaskScaleBoardDeviceTest", args[args.index("class") + 1])
        self.assertEqual("true", args[args.index("phase8DeviceSettings") + 1])
        self.assertNotIn("clearPackageData", args)

    def test_task_reminder_suites_run_the_warm_class_and_the_cold_halves_in_two_processes(self):
        args = run.instrumentation_args("run", "task-reminders")
        self.assertEqual(["-e", "class", "com.lavacrafter.notes.tasks.TaskReminderDeviceTest"], args[-3:])
        prepare, assert_class, argument = run.COLD_START_SUITES["task-reminders-cold"]
        self.assertEqual("com.lavacrafter.notes.tasks.TaskReminderColdDeviceTest#prepare", prepare)
        self.assertEqual("com.lavacrafter.notes.tasks.TaskReminderColdDeviceTest#assertAfterRestart", assert_class)
        self.assertEqual("taskReminderColdAssert", argument)
        # Its prepare half leaves a fixture behind, so a run of every class must skip it.
        self.assertIn("com.lavacrafter.notes.tasks.TaskReminderColdDeviceTest", run.PREPARE_TEST_CLASSES)
        with patch.object(run, "run_instrumentation", return_value=True) as instrument, \
                patch.object(run, "command") as command:
            self.assertTrue(run.run_cold_start_suite("adb", "serial", "run", Path("/artifacts"), prepare, assert_class, argument))
        self.assertEqual(prepare, instrument.call_args_list[0].args[3])
        self.assertEqual(assert_class, instrument.call_args_list[1].args[3])
        self.assertEqual({argument: "true"}, instrument.call_args_list[1].args[5])
        command.assert_called_once_with("adb", "serial", "shell", "am", "force-stop", run.APP_PACKAGE, check=False)

    def test_sync_state_restart_runs_its_halves_in_two_processes_and_only_there(self):
        prepare, assert_class, argument = run.COLD_START_SUITES["sync-state-restart"]
        test_class = "com.lavacrafter.notes.data.sync.SyncStateRestartDeviceTest"
        self.assertEqual(f"{test_class}#prepare", prepare)
        self.assertEqual(f"{test_class}#assertAfterRestart", assert_class)
        self.assertEqual("syncStateRestartAssert", argument)
        # Its prepare half leaves a transaction open, so neither a run of every class nor the data
        # package suite, which holds the class, may run it.
        self.assertIn(test_class, run.PREPARE_TEST_CLASSES)
        data_args = run.instrumentation_args("run", "data")
        self.assertEqual("com.lavacrafter.notes.data", data_args[data_args.index("package") + 1])
        self.assertIn(test_class, data_args[data_args.index("notClass") + 1].split(","))
        with patch.object(run, "run_instrumentation", return_value=True) as instrument, \
                patch.object(run, "command") as command:
            self.assertTrue(run.run_cold_start_suite("adb", "serial", "run", Path("/artifacts"), prepare, assert_class, argument))
        self.assertEqual([prepare, assert_class], [call.args[3] for call in instrument.call_args_list])
        self.assertEqual({argument: "true"}, instrument.call_args_list[1].args[5])
        command.assert_called_once_with("adb", "serial", "shell", "am", "force-stop", run.APP_PACKAGE, check=False)

    def test_phase3_upgrade_suite_upgrades_then_verifies_in_a_new_process(self):
        prepare, assert_class, argument = run.COLD_START_SUITES["task-phase3-upgrade"]
        test_class = "com.lavacrafter.notes.tasks.TaskPhase3UpgradeDeviceTest"
        self.assertEqual(f"{test_class}#upgradeVersion9AndPreserveHiddenMaterialsOnReopen", prepare)
        self.assertEqual(f"{test_class}#verifyUpgradedDatabaseInNewProcess", assert_class)
        self.assertEqual("phase3UpgradeVerify", argument)
        # Its verify half skips itself without the argument, so a run of every class keeps the class.
        self.assertNotIn(test_class, run.PREPARE_TEST_CLASSES)
        with patch.object(run, "run_instrumentation", return_value=True) as instrument, \
                patch.object(run, "command") as command:
            self.assertTrue(run.run_cold_start_suite("adb", "serial", "run", Path("/artifacts"), prepare, assert_class, argument))
        self.assertEqual([prepare, assert_class], [call.args[3] for call in instrument.call_args_list])
        self.assertEqual({argument: "true"}, instrument.call_args_list[1].args[5])
        command.assert_called_once_with("adb", "serial", "shell", "am", "force-stop", run.APP_PACKAGE, check=False)

    def test_suite_orientation_defaults_and_landscape_mapping(self):
        self.assertEqual("portrait", run.orientation_for_suite("all"))
        self.assertEqual("portrait", run.orientation_for_suite("smoke"))
        self.assertEqual("landscape", run.orientation_for_suite("landscape"))
        self.assertEqual("landscape", run.orientation_for_suite("SomeTest", "landscape"))
        self.assertEqual("portrait", run.parse_display_orientation("mRotation=ROTATION_0"))
        self.assertEqual("landscape", run.parse_display_orientation("mRotation=ROTATION_1"))
        # ROTATION_270 (user_rotation=3) was read as ROTATION_2/portrait.
        for text, expected in (("mRotation=ROTATION_270", "landscape"), ("mRotation=ROTATION_3", "landscape"),
                               ("mRotation=ROTATION_90", "landscape"), ("mRotation=ROTATION_180", "portrait"),
                               ("mCurrentOrientation=ROTATION_270", "landscape"), ("rotation=270", "landscape"),
                               ("current_rotation: 180", "portrait"), ("mDisplayRotation=3", "landscape")):
            self.assertEqual(expected, run.parse_display_orientation(text), text)
        with patch.object(run, "read_display_orientation", side_effect=["portrait", "landscape"]), \
                patch.object(run.time, "sleep"):
            run.wait_for_orientation("adb", "serial", "landscape")

        all_args = run.instrumentation_args("run", "all")
        home_args = run.instrumentation_args("run", "home")
        landscape_args = run.instrumentation_args("run", "landscape")
        self.assertNotIn("landscape", all_args)
        self.assertEqual(["-e", "notClass", ",".join(run.PREPARE_TEST_CLASSES)], all_args[-3:])
        self.assertEqual(["-e", "class", ",".join(run.HOME_TEST_CLASSES)], home_args[-3:])
        self.assertNotIn("package", home_args)
        self.assertIn("-e", landscape_args)
        self.assertIn("class", landscape_args)
        landscape_classes = landscape_args[-1]
        for test_class in run.LANDSCAPE_TEST_CLASSES:
            self.assertIn(test_class, landscape_classes)

    def test_snapshot_apply_verify_and_restore_all_device_settings(self):
        values = {
            ("system", "accelerometer_rotation"): "1",
            ("system", "user_rotation"): "3",
            ("global", "stay_on_while_plugged_in"): "0",
            ("secure", "screensaver_enabled"): "1",
            ("system", "screen_off_timeout"): "600000",
        }
        calls = []

        def fake_command(adb, serial, *args, **kwargs):
            calls.append(args)
            if args[:3] == ("shell", "settings", "get"):
                return SimpleNamespace(
                    returncode=0,
                    stdout=values.get((args[3], args[4]), "null"),
                    stderr="",
                )
            if args[:3] == ("shell", "settings", "put"):
                values[(args[3], args[4])] = args[5]
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            if args[:3] == ("shell", "settings", "delete"):
                values.pop((args[3], args[4]), None)
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            if args[:4] == ("shell", "dumpsys", "window", "displays"):
                return SimpleNamespace(returncode=0, stdout="mRotation=ROTATION_1", stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with patch.object(run, "command", side_effect=fake_command):
            original = run.snapshot_device_settings("adb", "serial")
            portrait_requested = run.apply_device_settings(
                "adb", "serial", "portrait", keep_screen_awake=True
            )
            self.assertEqual("0", portrait_requested["user_rotation"])
            requested = run.apply_device_settings("adb", "serial", "landscape", keep_screen_awake=True)
            self.assertEqual("0", requested["accelerometer_rotation"])
            self.assertEqual("1", requested["user_rotation"])
            self.assertEqual("7", requested["stay_on_while_plugged_in"])
            self.assertEqual("0", requested["screensaver_enabled"])
            self.assertEqual("1800000", requested["screen_off_timeout"])
            self.assertTrue(run.verify_device_settings("adb", "serial", requested))

            restored = {}
            self.assertTrue(run.restore_device_settings("adb", "serial", original, restored))

        expected_values = {
            run.DEVICE_SETTING_SPECS[name]: value
            for name, value in original.items()
        }
        self.assertEqual(expected_values, values)
        self.assertEqual(set(run.DEVICE_SETTING_NAMES), set(restored))
        self.assertTrue(all(restored.values()))
        self.assertTrue(any(call == ("shell", "settings", "put", "system", "user_rotation", "1") for call in calls))

    def test_restore_attempts_each_setting_and_reports_one_failure(self):
        original = {
            "accelerometer_rotation": "1",
            "user_rotation": "0",
            "stay_on_while_plugged_in": "0",
            "screensaver_enabled": "1",
            "screen_off_timeout": "600000",
        }
        original_by_setting = {
            run.DEVICE_SETTING_SPECS[name]: value
            for name, value in original.items()
        }
        restore_calls = []

        def fake_command(adb, serial, *args, **kwargs):
            if args[:3] == ("shell", "settings", "put"):
                restore_calls.append((args[3], args[4]))
                if (args[3], args[4]) == ("system", "user_rotation"):
                    return SimpleNamespace(returncode=1, stdout="", stderr="denied")
            if args[:3] == ("shell", "settings", "get"):
                return SimpleNamespace(
                    returncode=0,
                    stdout=original_by_setting.get((args[3], args[4]), "null"),
                    stderr="",
                )
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        statuses = {}
        with patch.object(run, "command", side_effect=fake_command):
            self.assertFalse(run.restore_device_settings("adb", "serial", original, statuses))

        self.assertEqual(
            {run.DEVICE_SETTING_SPECS[name] for name in run.DEVICE_SETTING_NAMES},
            set(restore_calls),
        )
        self.assertFalse(statuses["user_rotation"])
        self.assertTrue(all(statuses[name] for name in run.DEVICE_SETTING_NAMES if name != "user_rotation"))

    def test_main_restores_after_instrumentation_and_artifact_failure(self):
        original = {name: str(index) for index, name in enumerate(run.DEVICE_SETTING_NAMES)}
        args = SimpleNamespace(
            adb="adb",
            serial="serial",
            suite="all",
            orientation=None,
            artifacts=None,
            guided_stylus=False,
            screenshot_on_failure=False,
        )

        class FakeProcess:
            def terminate(self):
                pass

            def wait(self, timeout=None):
                return 0

        def fake_restore(adb, serial, settings, restored_status=None):
            assert restored_status is not None
            restored_status.update({name: name != "user_rotation" for name in run.DEVICE_SETTING_NAMES})
            return False

        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "parse_args", return_value=args), \
                patch.object(run.shutil, "which", return_value="/usr/bin/adb"), \
                patch.object(run, "select_serial", return_value="serial"), \
                patch.object(run, "snapshot_device_settings", return_value=original), \
                patch.object(run, "device_metadata", return_value={}), \
                patch.object(run, "install_debug_apks"), \
                patch.object(run, "prepare_device"), \
                patch.object(run, "resolve_uid", return_value=None), \
                patch.object(run, "run_instrumentation", return_value=False), \
                patch.object(run, "capture_text", side_effect=RuntimeError("artifact failed")), \
                patch.object(run, "collect_run_as_artifacts", side_effect=RuntimeError("archive failed")), \
                patch.object(run, "restore_device_settings", side_effect=fake_restore) as restore_mock, \
                patch.object(run.subprocess, "Popen", return_value=FakeProcess()), \
                patch.object(
                    run,
                    "command",
                    return_value=SimpleNamespace(returncode=0, stdout="", stderr=""),
                ):
            args.artifacts = temp_dir
            self.assertEqual(1, run.main())
            restore_mock.assert_called_once()
            report = json.loads((Path(temp_dir) / "report.json").read_text(encoding="utf-8"))
            settings_artifact = json.loads(
                (Path(temp_dir) / "device-settings.json").read_text(encoding="utf-8")
            )
            self.assertFalse(report["passed"])
            self.assertFalse(report["deviceSettingsRestored"])
            self.assertFalse(settings_artifact["deviceSettingsRestored"])
            self.assertFalse(settings_artifact["restored"]["user_rotation"])

    def test_main_names_the_artifact_directory_before_a_late_failure(self):
        args = SimpleNamespace(
            adb="adb",
            serial="serial",
            suite="all",
            orientation=None,
            artifacts=None,
            guided_stylus=False,
            screenshot_on_failure=False,
        )

        class FakeProcess:
            def terminate(self):
                pass

            def wait(self, timeout=None):
                return 0

        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "parse_args", return_value=args), \
                patch.object(run.shutil, "which", return_value="/usr/bin/adb"), \
                patch.object(run, "select_serial", return_value="serial"), \
                patch.object(run, "snapshot_device_settings", return_value={}), \
                patch.object(run, "device_metadata", return_value={}), \
                patch.object(run, "install_debug_apks"), \
                patch.object(run, "prepare_device"), \
                patch.object(run, "resolve_uid", return_value=None), \
                patch.object(run, "run_instrumentation", return_value=True), \
                patch.object(run, "capture_text"), \
                patch.object(run, "collect_run_as_artifacts"), \
                patch.object(run, "restore_device_settings", return_value=True), \
                patch.object(run, "current_commit", side_effect=RuntimeError("report failed")), \
                patch.object(run.subprocess, "Popen", return_value=FakeProcess()), \
                patch.object(
                    run,
                    "command",
                    return_value=SimpleNamespace(returncode=0, stdout="", stderr=""),
                ), \
                patch("sys.stdout", new=io.StringIO()) as stdout:
            args.artifacts = temp_dir
            with self.assertRaisesRegex(RuntimeError, "report failed"):
                run.main()
            self.assertIn(f"Artifacts: {temp_dir}\n", stdout.getvalue())


class ProfilePerformanceParserTest(unittest.TestCase):
    def test_requires_all_profile_scenarios_and_expected_cardinality(self):
        scenarios = [
            {"scenario": "frame-pacing"},
            {"scenario": "strokes-50k"},
            {"scenario": "math-graph-zoom"},
            *[{"scenario": "pdf-cold-open-scroll", "pageCount": pages} for pages in (100, 300, 1000)],
            *[{"scenario": "pdf-export", "dpi": dpi} for dpi in (300, 600, 1200)],
            *[{"scenario": "pdf-pane-resident", "paneCount": panes} for panes in (1, 2, 3)],
            {"scenario": "reading-idle-power"},
        ]
        events = [
            {"step": "profile-performance", "event": "scenario-result", **scenario}
            for scenario in scenarios
        ]
        events.append({
            "step": "profile-performance",
            "event": "profile-performance-complete",
            "buildType": "profile",
            "profileable": True,
        })

        parsed = run.parse_profile_performance_events("\n".join(json.dumps(event) for event in events))

        self.assertTrue(parsed["valid"])
        self.assertEqual(13, parsed["scenarioCount"])


class ProfileCanvasPerformanceParserTest(unittest.TestCase):
    def motion_fixture(self):
        events = [json.loads(line) for line in self.events(iterations=1).splitlines()]
        complete = next(e for e in events if e["event"] == "profile-canvas-performance-complete")
        complete.update(event="measurement-focused-complete", baselineEligible=False, focusedKind="motion", refreshRateHz=120.0)
        raw_event = next(e for e in events if e["event"] == "joint-measurement")
        raw = raw_event.pop("measurement")
        identity = next(e for e in events if e["event"] == "device-identity")
        events.append({**identity, "phase": "baseline", "iteration": 0})
        stop = raw["stops"][0]
        stop.update(status="timeout", stoppedAtNanos=1_000_000_000, terminalAtNanos=1_000_000_000,
                    demandPublishedAtNanos=1_000_000_001, firstDemandPublishedAtNanos=1_000_000_001)
        raw["stops"] = []
        template = raw["workloads"][0]
        trajectories = ("ordinary-pan", "fling-natural", "fling-brake", "scrollbar-medium", "scrollbar-cancel", "pinch-6.75-to10", "rebound-top")
        raw["workloads"] = []
        for trajectory in trajectories:
            for cache in ("cold-raster", "warm-raster"):
                pinch = trajectory == "pinch-6.75-to10"
                stop_id = len(raw["stops"]) + 1
                target = {**stop["target"], "liveScale": 10.0 if pinch else 1.0}
                sample_stop = {**stop, "stopId": stop_id, "target": target,
                    "operationGeneration": stop_id,
                    "source": "scrollbar" if trajectory.startswith("scrollbar") else "fling" if trajectory.startswith("fling") else "touch",
                    "finalDemandPublications": [{"layer": layer, "status": "matched"} for layer in ("pdf", "ink")],
                    "firstFinalDemandPublications": [{"ownerId": target["ownerId"], "layer": layer,
                        "status": "matched", "identity": target, "expectedRevision": 1, "publishedRevision": 1,
                        "publishedAtNanos": 1_000_000_001} for layer in ("pdf", "ink")],
                    "expectedTargets": [target], "expectedOwners": [target["ownerId"]]}
                raw["stops"].append(sample_stop)
                observations = []
                source = "Scrollbar" if trajectory.startswith("scrollbar") else "Fling" if trajectory.startswith("fling") else "ManualPan"
                for observed_at in (1_000_000_002, 1_250_000_002):
                    observations.append({"observedAtNanos": observed_at, "stopId": stop_id,
                        "navigationActive": False, "touchNavigationAccepted": False, "scrollbarAccepted": False,
                        "motion": {"ownerId": target["ownerId"], "operationGeneration": stop_id,
                            "contactActive": False, "animationActive": False, "realtimeInk": False, "renderingActive": True,
                            "layers": {layer: {"viewport": target["viewport"], "operationGeneration": stop_id,
                                "state": "Settled", "phase": "Idle", "source": source,
                                **{k: target["liveScale"] for k in ("liveScale", "requestedScale", "appliedScale", "stableScale", "rasterTargetScale")}}
                                for layer in ("pdf", "ink")}}})
                raw["workloads"].append({**template, "fixtureId": "joint-v1:fine:dense", "paneCount": 1,
                    "trajectoryId": "input-v1:" + trajectory, "cacheState": cache,
                    "requestedScale": 10.0 if pinch else 1.0, "actualScale": 10.0 if pinch else 1.0,
                    "observedStopId": stop_id, "failureReason": None,
                    "motionStopObservations": observations,
                    "input": {"inputAccepted": True, "version": "input-v1", "source": trajectory,
                        "trajectoryId": "input-v1:" + trajectory, "inputDispatchCount": 4,
                        "navigationFinished": True, "durationMs": 10.0, "startedAtNanos": 1,
                        "finishedAtNanos": 2, "requestedStartScale": 6.75 if pinch else None,
                        "afterFinalInputSnapshot": {"touchNavigationAccepted": True},
                        "finalProgressApplied": True, "reboundObserved": True,
                        "remainingPointerSnapshots": [{"acceptedTouchPointerCount": 1, "navigationActive": True,
                            "stopBeforePointerUp": 1, "stopAfterPointerUp": 1}] if pinch else [],
                        "noPrematurePointerStop": True, "terminalAction": "CANCEL" if trajectory == "scrollbar-cancel" else "UP"}})
        return events, raw, raw_event

    def test_control_journal_reference_loads_one_raw_owner_and_fails_closed(self):
        events = [json.loads(line) for line in self.events(iterations=1).splitlines()]
        event = next(item for item in events if item["event"] == "joint-measurement")
        raw = event.pop("measurement")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "joint-measurement-1.json"
            path.write_text(json.dumps(raw), encoding="utf-8")
            event.update({"measurementFile": path.name, "measurementSha256": run._file_sha256(path)})
            text = "\n".join(json.dumps(item) for item in events)
            parsed = run.parse_profile_canvas_performance_events(text, 1, root)
            self.assertTrue(parsed["valid"], parsed["reasons"])
            self.assertEqual(raw, parsed["perRunMeasurements"][0]["measurement"])
            self.assertNotIn("measurement", parsed["runs"][0])
            self.assertTrue(all("measurement" not in item for item in parsed["events"]))
            self.assertNotIn("rawFrames", parsed["measurement"])
            self.assertEqual(1, parsed["measurement"]["sampleCounts"][0]["frames"])
            path.write_text("{}", encoding="utf-8")
            invalid = run.parse_profile_canvas_performance_events(text, 1, root)
            self.assertFalse(invalid["valid"])
            self.assertFalse(invalid["perRunMeasurements"][0]["valid"])
            self.assertIsNone(invalid["perRunMeasurements"][0]["measurement"])
            self.assertTrue(any("hash_mismatch" in error for error in invalid["measurementErrors"]))
            path.unlink()
            self.assertFalse(run.parse_profile_canvas_performance_events(text, 1, root)["valid"])
            self.assertFalse(run.parse_profile_canvas_performance_events(text, 1)["valid"])

    @staticmethod
    def measurement(iteration=1):
        identity = {
            "ownerId": "owner-1", "paneId": "pane-1", "noteId": 1, "branchId": "main",
            "contentRevision": 1, "pdfRevision": 1, "geometryRevision": 1,
            "viewportGeneration": 1, "viewport": [0, 0, 100, 100], "liveScale": 1.0,
            "pdfDemandRevision": 1, "inkDemandRevision": 1,
        }
        layer = {
            "layer": "pdf", "applicability": "applicable", "denominator": "visible-page",
            "requiredArea": 100.0, "missingArea": 0.0, "lowArea": 0.0, "nearHighArea": 0.0,
            "highArea": 100.0, "vectorArea": 100.0, "invalidContentArea": 0.0,
            "allHighTilesComplete": True, "contentValid": True,
            "capacity": {key: 1 for key in run._measurement_contract().CAPACITY_KEYS},
        }
        ink = {**layer, "layer": "ink", "denominator": "content-bounds"}
        return {
            "schemaVersion": 1, "fixtureVersion": "joint-v1", "trajectoryVersion": "input-v1",
            "thresholdVersion": "baseline-v1", "clock": "elapsedRealtimeNanos",
            "completionSignal": "frameCommit", "minimumStopSamples": 20,
            "thresholds": dict(run._measurement_contract().THRESHOLDS),
            "stops": [{"stopId": iteration, "ownerId": "owner-1", "paneId": "pane-1", "noteId": 1,
                       "branchId": "main", "reason": "test", "source": "test", "cacheState": "first-open",
                       "status": "timeout", "stoppedAtNanos": 1, "terminalAtNanos": 2,
                       "firstContentFrameAtNanos": None, "firstNoMissingFrameAtNanos": None, "missingUntilNanos": None,
                       "demandPublishedAtNanos": 1, "frameCommittedAtNanos": 3, "frameToken": iteration,
                        "failureReason": "test-timeout", "target": identity, "expectedOwners": ["owner-1"], "expectedTargets": [identity], "progress": {}}],
             "coldViews": [],
             "frames": [{"frameToken": iteration, "drawnAtNanos": 2, "committedAtNanos": 3,
                        "panes": [{"identity": identity, "layers": [layer, ink]}]}],
            "tasks": [{"layer": "pdf", "ownerId": "owner-1", "demandRevision": 1,
                       "taskId": iteration, "stage": "demand", "timestampNanos": 1}],
            "workloads": [{"startedAtNanos": 1, "finishedAtNanos": 2, "fixtureId": "fixture", "pdfKind": "none", "inkKind": "none", "paneCount": 1,
                            "noteId": 1, "ownerId": "owner-1", "fixture": {"name": "fixture"},
                            "requestedScale": 1.0, "actualScale": 1.0, "cacheState": "first-open",
                            "processState": "foreground", "documentState": "open", "nativeHandleState": "valid",
                             "expectedVisibleContent": {"strokeCount": 0, "pageCount": 0, "policy": "fixture", "pageIds": [], "materializedPageIds": []},
                             "observedVisibleContent": {"strokeCount": 0, "pageCount": 0, "policy": "observed", "pageIds": [], "materializedPageIds": []}, "trajectoryId": "t"}],
            "overflowCount": 0,
            "measurementCost": {"sampleCount": 1, "totalNanos": 1, "maxNanos": 1, "retainedBytesEstimate": 1},
        }

    @staticmethod
    def events(iterations=5, exact_high=True):
        events = []
        counters = {field: 2 for field in run.CANVAS_COUNTER_FIELDS}
        counters.update({
            "pdfDrawSourceFileChecks": 0,
            "pdfDrawSourceRevisions": 0,
            "pdfDrawTilePlans": 0,
            "suspendedQueueEvents": 0,
            "suspendedRasterEvents": 0,
            "suspendedRetryEvents": 0,
        })
        process = {
            "elapsedMs": 3000,
            "processCpuTimeMs": 12,
            "processCpuPercent": 0.4,
            "wakeups": None,
            "energyCounterNwh": None,
            "chargeCounterUah": -1,
            "thermalStatusStart": 0,
            "thermalStatusEnd": 0,
        }
        for iteration in range(1, iterations + 1):
            base = {
                "runId": "run",
                "step": "profile-canvas-performance",
                "iteration": iteration,
            }
            events.append({
                **base,
                "event": "profile-canvas-performance-start",
                "buildType": "profile",
                "profileable": True,
                "refreshRateHz": 120.0,
                "thermalStatus": 0,
            })
            scenarios = [
                *[
                    {
                        "scenario": "canvas-strokes",
                        "strokeCount": count,
                        "persistedStrokeCount": count,
                        "documentPageCount": max(1, count // 500),
                        "openMs": count / 1000 + iteration,
                        "handoffMissingStrokeCount": 0,
                        "process": process,
                    }
                    for count in (1_000, 10_000, 50_000)
                ],
                {"scenario": "history-handoff", "blankFrameCount": 0, "handoffMissingStrokeCount": 0},
                *[
                    {
                        "scenario": "canvas-pdf",
                        "pageCount": pages,
                        "exactHighConverged": exact_high,
                        "exactHighSettleMs": pages + iteration,
                    }
                    for pages in (100, 300, 1_000)
                ],
                {"scenario": "canvas-mixed", "pdfImageMathHistoryPathHit": True},
                {"scenario": "canvas-reading-idle", "process": process},
                {"scenario": "canvas-hidden-idle", "suspended": True, "resumed": True, "process": process},
                {
                    "scenario": "canvas-background-idle",
                    "suspended": True,
                    "resumed": True,
                    "activityStopped": True,
                    "activityResumed": True,
                    "canvasRuntimeActiveWhileStopped": True,
                    "canvasRuntimeResumed": True,
                    "process": process,
                },
                *[
                    {
                        "scenario": "canvas-panes",
                        "paneCount": panes,
                        "runtimeActiveSessionCount": panes,
                    }
                    for panes in (1, 2, 3)
                ],
            ]
            events.extend({**base, "event": "scenario-result", **scenario} for scenario in scenarios)
            identity = {"physicalDeviceSerial": "TESTSERIAL01", "buildFingerprint": "fingerprint/test"}
            events.extend(
                {**base, "event": "device-identity", "phase": phase, "expected": identity,
                 "observed": identity, "identityValid": True, "identityError": None}
                for phase in ("before", "after")
            )
            events.append({
                **base,
                "event": "profile-canvas-performance-complete",
                "buildType": "profile",
                "profileable": True,
                "scenarioCount": 14,
                "productionPathHit": True,
                "counters": counters,
            })
            events.append({**base, "event": "joint-measurement", "measurement": ProfileCanvasPerformanceParserTest.measurement(iteration)})
        return "\n".join(json.dumps(event) for event in events)

    def test_requires_five_structurally_complete_production_runs(self):
        parsed = run.parse_profile_canvas_performance_events(self.events())

        self.assertTrue(parsed["valid"])
        self.assertTrue(parsed["structurallyStable"])
        self.assertTrue(parsed["environmentConsistent"])
        self.assertEqual(5, parsed["iterationCount"])
        self.assertEqual(70, parsed["scenarioCount"])
        stroke_10k = next(
            item for item in parsed["scenarioDistributions"]
            if item.get("scenario") == "canvas-strokes" and item.get("strokeCount") == 10_000
        )
        self.assertEqual(5, stroke_10k["sampleCount"])
        self.assertEqual(13, stroke_10k["metrics"]["openMs"]["median"])
        self.assertEqual(15, parsed["measurementAvailability"]["chargeCounterUah"])
        self.assertEqual(0, parsed["measurementAvailability"]["energyCounterNwh"])

    def test_optional_history_worker_counters_do_not_turn_absent_samples_into_zero_work(self):
        legacy = run.parse_profile_canvas_performance_events(self.events())
        self.assertTrue(legacy["valid"])
        self.assertEqual(0, legacy["counterDistributions"]["historyHighRasterStarts"]["count"])

        events = [json.loads(line) for line in self.events().splitlines()]
        for event in events:
            if event.get("event") == "profile-canvas-performance-complete":
                event["counters"].update({field: 8 for field in run.CANVAS_OPTIONAL_COUNTER_FIELDS})
            if event.get("scenario") == "history-handoff":
                event["counters"] = {"historyHighRasterStarts": event["iteration"]}
        parsed = run.parse_profile_canvas_performance_events("\n".join(json.dumps(event) for event in events))
        self.assertTrue(parsed["valid"])
        self.assertEqual(5, parsed["counterDistributions"]["historyHighRasterStarts"]["count"])
        handoff = next(s for s in parsed["scenarioDistributions"] if s["scenario"] == "history-handoff")
        self.assertEqual(3, handoff["metrics"]["counters.historyHighRasterStarts"]["median"])

    def test_rejects_insufficient_runs_but_keeps_phase_one_timeout_baseline(self):
        insufficient = run.parse_profile_canvas_performance_events(self.events(iterations=4))
        self.assertFalse(insufficient["valid"])
        self.assertIn("insufficient_iterations", insufficient["reasons"])

        missing_high = run.parse_profile_canvas_performance_events(self.events(exact_high=False))
        self.assertTrue(missing_high["valid"])
        self.assertNotIn("pdf_exact_high_not_converged", missing_high["runs"][0]["reasons"])

    def test_rejects_idle_transition_failures(self):
        events = [json.loads(line) for line in self.events().splitlines()]
        hidden = next(
            event for event in events
            if event.get("iteration") == 1 and event.get("scenario") == "canvas-hidden-idle"
        )
        background = next(
            event for event in events
            if event.get("iteration") == 1 and event.get("scenario") == "canvas-background-idle"
        )
        hidden["resumed"] = False
        background["suspended"] = False

        parsed = run.parse_profile_canvas_performance_events(
            "\n".join(json.dumps(event) for event in events)
        )

        self.assertFalse(parsed["valid"])
        self.assertIn("hidden_resume_failed", parsed["runs"][0]["reasons"])
        self.assertIn("background_suspend_failed", parsed["runs"][0]["reasons"])

    def test_rejects_pdf_draw_phase_file_source_or_tile_planning(self):
        for field in run.CANVAS_REQUIRED_ZERO_COUNTERS:
            with self.subTest(field=field):
                events = [json.loads(line) for line in self.events().splitlines()]
                complete = next(
                    event for event in events
                    if event.get("iteration") == 1 and event.get("event") == "profile-canvas-performance-complete"
                )
                complete["counters"][field] = 1

                parsed = run.parse_profile_canvas_performance_events(
                    "\n".join(json.dumps(event) for event in events)
                )

                self.assertFalse(parsed["valid"])
                self.assertIn("pdf_draw_path_not_cache_only", parsed["runs"][0]["reasons"])

    def test_rejects_process_recreation_failure_event(self):
        events = [json.loads(line) for line in self.events().splitlines()]
        events.append({
            "runId": "run",
            "step": "profile-canvas-performance",
            "iteration": 1,
            "event": "profile-canvas-performance-failed",
            "error": "Activity process was recreated during background resume",
        })

        parsed = run.parse_profile_canvas_performance_events(
            "\n".join(json.dumps(event) for event in events)
        )

        self.assertFalse(parsed["valid"])
        self.assertIn("failure_event", parsed["runs"][0]["reasons"])


class CanvasScenarioFilterTest(unittest.TestCase):
    @staticmethod
    def limited_events(iterations=2, names=("canvas-strokes",)):
        events = []
        for event in map(json.loads, ProfileCanvasPerformanceParserTest.events(iterations).splitlines()):
            if event["event"] == "profile-canvas-performance-start":
                event["scenarioFilter"] = list(names)
            if event["event"] == "profile-canvas-performance-complete":
                event["scenarioCount"] = sum(run.CANVAS_SCENARIO_RESULT_COUNTS[name] for name in names)
            if event["event"] == "scenario-result" and event["scenario"] not in names:
                continue
            events.append(event)
        return events

    def test_filter_is_in_workload_order_and_refuses_what_cannot_run(self):
        self.assertIsNone(run.parse_canvas_scenario_filter(None))
        self.assertIsNone(run.parse_canvas_scenario_filter(" "))
        self.assertIsNone(run.parse_canvas_scenario_filter(",".join(reversed(run.CANVAS_SCENARIO_RESULT_COUNTS))))
        self.assertEqual(("canvas-strokes", "canvas-mixed"), run.parse_canvas_scenario_filter("canvas-mixed, canvas-strokes,canvas-mixed"))
        for value in ("canvas-stroke", " , ", "history-handoff"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                run.parse_canvas_scenario_filter(value)
        self.assertEqual(14, sum(run.CANVAS_SCENARIO_RESULT_COUNTS.values()))

    def test_app_filter_matches_host_filter(self):
        source = (run.ROOT / "app/src/profileShared/java/com/lavacrafter/notes/automation/ProfileCanvasScenarioFilter.kt").read_text(encoding="utf-8")
        pairs = re.findall(r'"([a-z-]+)" to (\d+)', source)
        self.assertEqual(run.CANVAS_SCENARIO_RESULT_COUNTS, {name: int(count) for name, count in pairs})

    def test_limited_runs_are_checked_for_their_scenarios_and_reported_partial(self):
        report = run.parse_profile_canvas_performance_events("\n".join(json.dumps(e) for e in self.limited_events()), 2)
        self.assertEqual([], [reason for item in report["runs"] for reason in item["reasons"]])
        self.assertFalse(report["valid"])
        self.assertEqual(["partial_scenario_set"], report["reasons"])
        self.assertEqual(["canvas-strokes"], report["scenarioFilter"])
        stroke_10k = next(
            item for item in report["scenarioDistributions"]
            if item.get("scenario") == "canvas-strokes" and item.get("strokeCount") == 10_000
        )
        self.assertEqual(2, stroke_10k["sampleCount"])

        extra = self.limited_events()
        extra.insert(1, {**extra[1], "scenario": "canvas-mixed", "pdfImageMathHistoryPathHit": True})
        report = run.parse_profile_canvas_performance_events("\n".join(json.dumps(e) for e in extra), 2)
        self.assertIn("scenario_count_mismatch", report["runs"][0]["reasons"])
        self.assertIn("canvas-mixed_cardinality_mismatch", report["runs"][0]["reasons"])

        changed = self.limited_events()
        next(e for e in changed if e["event"] == "profile-canvas-performance-start" and e["iteration"] == 2)["scenarioFilter"] = None
        report = run.parse_profile_canvas_performance_events("\n".join(json.dumps(e) for e in changed), 2)
        self.assertIn("scenario_filter_changed", report["reasons"])

        unknown = self.limited_events()
        unknown[0]["scenarioFilter"] = ["strokes"]
        report = run.parse_profile_canvas_performance_events("\n".join(json.dumps(e) for e in unknown), 2)
        self.assertIn("invalid_scenario_filter", report["runs"][0]["reasons"])

    def test_whole_workload_report_is_unchanged(self):
        report = run.parse_profile_canvas_performance_events(ProfileCanvasPerformanceParserTest.events())
        self.assertTrue(report["valid"], report["reasons"])
        self.assertIsNone(report["scenarioFilter"])

    def workload(self, measurement_errors, scenarios=("canvas-strokes",), iterations=3):
        calls = []
        state = {"iteration": 0}

        def command(_adb, _serial, *args, **_kwargs):
            calls.append(args)
            if args[:3] == ("shell", "am", "start") and "resumeExisting" not in args:
                state["iteration"] = int(args[args.index("iteration") + 1])
            if args[:3] == ("shell", "logcat", "-d"):
                base = {"runId": "r", "step": "profile-canvas-performance", "iteration": state["iteration"]}
                lines = [
                    {**base, "event": "measurement-file", "measurementPath": "/sdcard/m.json"},
                    {**base, "event": "profile-canvas-performance-complete"},
                ]
                return SimpleNamespace(returncode=0, stdout="\n".join(json.dumps(line) for line in lines), stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        def retrieve(_adb, _serial, _event, _run_id, iteration, artifact, _seconds):
            artifact.write_text("{}", encoding="utf-8")
            return {}, measurement_errors[iteration - 1]

        identity = {"physicalDeviceSerial": "S", "buildFingerprint": "F"}
        with tempfile.TemporaryDirectory() as directory, \
                patch.object(run, "command", side_effect=command), \
                patch.object(run, "snapshot_device_identity", return_value=identity), \
                patch.object(run, "verify_device_identity", return_value=(identity, None)), \
                patch.object(run, "_retrieve_profile_measurement", side_effect=retrieve), \
                patch.object(run.time, "sleep"):
            passed = run.run_profile_workload(
                "adb", "S", "r", Path(directory) / "profile-canvas-performance.txt",
                "profile-canvas-performance", iterations=iterations, scenarios=scenarios,
            )
        starts = [args for args in calls if args[:3] == ("shell", "am", "start")]
        return passed, starts, calls

    def test_limited_workload_sends_the_filter_and_needs_no_background_step(self):
        passed, starts, calls = self.workload([None, None, None])
        self.assertTrue(passed)
        self.assertEqual(3, len(starts))
        self.assertTrue(all(args[-2:] == ("scenarios", "canvas-strokes") and args[-3] == "--es" for args in starts))
        self.assertFalse(any("KEYCODE_HOME" in args for args in calls))

    def test_whole_workload_still_needs_the_background_step(self):
        passed, starts, _ = self.workload([None], scenarios=None, iterations=1)
        self.assertFalse(passed)
        self.assertNotIn("scenarios", starts[0])

    def test_contract_failure_does_not_stop_later_iterations_but_other_failures_do(self):
        passed, starts, _ = self.workload(["invalid_measurement:coldViews[1] lacks a target", None, None])
        self.assertFalse(passed)
        self.assertEqual(3, len(starts))
        passed, starts, _ = self.workload(["missing_measurement_part_00002", None, None])
        self.assertFalse(passed)
        self.assertEqual(1, len(starts))

    def test_filter_is_refused_for_other_suites(self):
        with self.assertRaises(ValueError):
            run.run_profile_workload("adb", "S", "r", Path("unused.txt"), "profile-performance", scenarios=("canvas-strokes",))


class GuidedStylusDriverTest(unittest.TestCase):
    def test_uiautomator_parser_ignores_trailing_diagnostics(self):
        root = run._parse_uiautomator_hierarchy(
            "noise<?xml version='1.0'?><hierarchy><node text='target'/></hierarchy>UI hierarchy dumped"
        )

        self.assertIsNotNone(root)
        self.assertEqual("target", next(root.iter("node")).attrib["text"])

    def test_guided_session_starts_explicit_activity(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            artifacts = Path(temp_dir)
            log_file = artifacts / "logcat.txt"
            log_file.write_text("", encoding="utf-8")
            completed = SimpleNamespace(returncode=0, stdout="", stderr="")

            with (
                patch.object(run, "command", return_value=completed) as command_mock,
                patch.object(run, "tap_text", return_value=True),
                patch("builtins.input", side_effect=["", "n"]),
                patch("builtins.print"),
            ):
                run.guided_session("adb", "serial", artifacts, log_file)

            command_mock.assert_called_once_with(
                "adb", "serial", "shell", "am", "start", "-W", "-n",
                f"{run.APP_PACKAGE}/com.lavacrafter.notes.MainActivity", check=False,
            )
            result = json.loads((artifacts / "guided-result.json").read_text(encoding="utf-8"))
            self.assertEqual("n", result["physicalStylusVisualResult"])


class ProfileDeviceIdentityGuardTest(unittest.TestCase):
    def test_same_device_identity_is_accepted(self):
        responses = [
            SimpleNamespace(returncode=0, stdout="TESTSERIAL01\n", stderr=""),
            SimpleNamespace(returncode=0, stdout="fingerprint/test\n", stderr=""),
            SimpleNamespace(returncode=0, stdout="TESTSERIAL01\n", stderr=""),
            SimpleNamespace(returncode=0, stdout="fingerprint/test\n", stderr=""),
        ]
        with patch.object(run, "command", side_effect=responses):
            expected = run.snapshot_device_identity("adb", "47102")
            observed, error = run.verify_device_identity("adb", "47102", expected)
        self.assertEqual(expected, observed)
        self.assertIsNone(error)

    def test_changed_device_identity_fails_closed(self):
        responses = [
            SimpleNamespace(returncode=0, stdout="TESTSERIAL01\n", stderr=""),
            SimpleNamespace(returncode=0, stdout="fingerprint/test\n", stderr=""),
            SimpleNamespace(returncode=0, stdout="TESTSERIAL02\n", stderr=""),
            SimpleNamespace(returncode=0, stdout="fingerprint/test\n", stderr=""),
        ]
        with patch.object(run, "command", side_effect=responses):
            expected = run.snapshot_device_identity("adb", "47102")
            observed, error = run.verify_device_identity("adb", "47102", expected)
        self.assertEqual("TESTSERIAL02", observed["physicalDeviceSerial"])
        self.assertIn("device identity changed", error)

    def test_unavailable_identity_fails_closed_with_reason(self):
        response = SimpleNamespace(returncode=0, stdout="\n", stderr="")
        with patch.object(run, "command", return_value=response):
            observed, error = run.verify_device_identity(
                "adb", "47102", {"physicalDeviceSerial": "TESTSERIAL01", "buildFingerprint": "fp"}
            )
        self.assertIsNone(observed)
        self.assertIn("device identity unavailable", error)


class ProfileMeasurementJournalTest(unittest.TestCase):
    def test_partial_pull_keeps_valid_downloaded_parts_and_does_not_reuse_stale_parts(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        calls = []
        def collect(_adb, _serial, *args, **kwargs):
            calls.append(args)
            self.assertIn("timeout", kwargs)
            self.assertLessEqual(kwargs["timeout"], 30)
            if args[0] == "shell": self.assertLessEqual(kwargs["timeout"], 15)
            if args == ("shell", "cat", source):
                return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 2}), stderr="")
            if args[0] == "pull":
                (Path(args[-1]) / source.replace(".json", "-part-00001.json").rsplit("/", 1)[-1]).write_text(json.dumps(original))
                return SimpleNamespace(returncode=1, stdout="one copied", stderr="device disconnected")
            self.assertEqual(source.replace(".json", "-part-00002.json"), args[-1])
            return SimpleNamespace(returncode=1, stdout="", stderr="device offline")
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect):
            artifact = Path(directory) / "measurement.json"
            journal = artifact.with_name("measurement-journal"); journal.mkdir()
            (journal / source.replace(".json", "-part-00002.json").rsplit("/", 1)[-1]).write_text(json.dumps(original))
            merged, error = run._retrieve_profile_measurement("adb", "serial", {"measurementPath": source}, "r", 1, artifact)
            self.assertEqual("missing_measurement_part_00002", error)
            self.assertEqual(original["frames"], merged["frames"])
            self.assertTrue(artifact.with_name("measurement-part-00001.json").is_file())

    def test_mixed_schema_versions_cannot_be_merged_into_one_measurement(self):
        first = ProfileCanvasPerformanceParserTest.measurement()
        second = json.loads(json.dumps(first)); second["schemaVersion"] = 2
        with tempfile.TemporaryDirectory() as directory:
            _, error = run._merge_measurement_segments([first, second], Path(directory) / "measurement.json", None)
        self.assertEqual("incompatible_measurement_segment_header", error)

    def test_invalid_earlier_checkpoint_cost_cannot_be_hidden_by_a_later_valid_cost(self):
        valid = ProfileCanvasPerformanceParserTest.measurement()
        for bad in (1.5, True, 2**64):
            malformed = json.loads(json.dumps(valid)); malformed["measurementCost"]["totalNanos"] = bad
            with tempfile.TemporaryDirectory() as directory:
                _, error = run._merge_measurement_segments([malformed, valid], Path(directory) / "measurement.json", None)
            self.assertEqual("malformed_measurement_segment_cost", error)
    def test_manifest_parts_use_batched_sync_transport_and_strict_merged_contract(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = "/storage/emulated/0/Android/data/com.lavacrafter.notes.profile/files/joint-measurement-r-1.json"
        def collect(_adb, _serial, *args, **_kwargs):
            if args[:2] == ("shell", "cat"):
                self.assertEqual(source, args[2])
                return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 2}), stderr="")
            self.assertEqual("pull", args[0])
            target = Path(args[-1])
            for remote in args[1:-1]:
                (target / remote.rsplit("/", 1)[-1]).write_text(json.dumps(original))
            return SimpleNamespace(returncode=0, stdout="copied", stderr="")
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect):
            merged, error = run._retrieve_profile_measurement("adb", "serial", {"measurementPath": source}, "r", 1, Path(directory) / "measurement.json")
            self.assertIsNone(error)
            self.assertEqual(original["stops"], merged["stops"])
    def test_rolling_logcat_window_retains_start_and_measurement_event_without_replay_duplicates(self):
        retained, seen = [], {}
        start = {"event": "start", "elapsedRealtimeMs": 1}
        measurement = {"event": "measurement-file", "elapsedRealtimeMs": 2}
        scenario = {"event": "scenario", "elapsedRealtimeMs": 3}
        complete = {"event": "complete", "elapsedRealtimeMs": 4}
        for window in ([start, measurement], [measurement, scenario], [scenario, complete]):
            run._merge_profile_event_window(retained, seen, window)
        self.assertEqual([start, measurement, scenario, complete], retained)

    def test_true_identical_duplicates_are_not_hidden_by_window_deduplication(self):
        retained, seen = [], {}
        event = {"event": "measurement-file", "elapsedRealtimeMs": 1}
        run._merge_profile_event_window(retained, seen, [event])
        run._merge_profile_event_window(retained, seen, [event, event])
        run._merge_profile_event_window(retained, seen, [event, event])
        self.assertEqual([event, event], retained)
    def test_segments_replace_snapshots_append_tasks_and_keep_latest_cost(self):
        first = {"stops": [{"stopId": 1, "status": "pending"}], "frames": [{"frameToken": 2, "state": "awaiting"}],
                 "workloads": [{"startedAtNanos": 3, "state": "first"}], "coldViews": [{"coldViewId": 4, "state": "pending"}],
                 "tasks": [{"taskId": 1}], "measurementCost": {"totalNanos": 10}}
        second = {"stops": [{"stopId": 1, "status": "terminal"}], "frames": [{"frameToken": 2, "state": "committed"}],
                  "workloads": [{"startedAtNanos": 3, "state": "last"}], "coldViews": [{"coldViewId": 4, "state": "done"}],
                  "tasks": [{"taskId": 2}], "measurementCost": {"totalNanos": 20}}
        for segment in (first, second):
            segment.update(run._measurement_contract().SCHEMA)
            segment["thresholds"] = dict(run._measurement_contract().THRESHOLDS)
            segment["measurementCost"].update(sampleCount=1, maxNanos=10, retainedBytesEstimate=1)
        with tempfile.TemporaryDirectory() as directory:
            merged, error = run._merge_measurement_segments([first, second], Path(directory) / "report.json", None)
        self.assertIsNone(error)
        self.assertEqual("terminal", merged["stops"][0]["status"])
        self.assertEqual("committed", merged["frames"][0]["state"])
        self.assertEqual([1, 2], [task["taskId"] for task in merged["tasks"]])
        self.assertEqual(20, merged["measurementCost"]["totalNanos"])
        self.assertNotIn("pageDemands", merged)

        first["pageDemands"], first["pageDemandOverflowCount"] = [{"outcome": "cancelled"}], 1
        second["pageDemands"], second["pageDemandOverflowCount"] = [{"outcome": "applied"}], 0
        with tempfile.TemporaryDirectory() as directory:
            merged, error = run._merge_measurement_segments([first, second], Path(directory) / "report.json", None)
        self.assertIsNone(error)
        self.assertEqual(["cancelled", "applied"], [item["outcome"] for item in merged["pageDemands"]])
        self.assertEqual(1, merged["pageDemandOverflowCount"])
        self.assertNotIn("residencyEvents", merged)

        first["residencyEvents"], first["residencyOverflowCount"] = [{"event": "admitted"}], 2
        second["residencyEvents"], second["residencyOverflowCount"] = [{"event": "removed"}], 1
        with tempfile.TemporaryDirectory() as directory:
            merged, error = run._merge_measurement_segments([first, second], Path(directory) / "report.json", None)
        self.assertIsNone(error)
        self.assertEqual(["admitted", "removed"], [item["event"] for item in merged["residencyEvents"]])
        self.assertEqual(3, merged["residencyOverflowCount"])

    def test_duplicate_ids_and_earlier_incompatible_header_cannot_be_hidden(self):
        first = ProfileCanvasPerformanceParserTest.measurement()
        second = copy.deepcopy(first)
        with tempfile.TemporaryDirectory() as directory:
            first["stops"].append(copy.deepcopy(first["stops"][0]))
            _, error = run._merge_measurement_segments([first, second], Path(directory) / "report.json", None)
            self.assertEqual("duplicate_or_invalid_measurement_stops_id", error)
            first = ProfileCanvasPerformanceParserTest.measurement(); first["schemaVersion"] = 0
            _, error = run._merge_measurement_segments([first, second], Path(directory) / "report.json", None)
            self.assertEqual("incompatible_measurement_segment_header", error)

    def test_manifest_count_is_strictly_bounded(self):
        event = {"measurementPath": f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"}
        for count in (True, 0, "2"):
            response = SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": count}))
            with patch.object(run, "command", return_value=response):
                value, error = run._retrieve_profile_measurement(
                    "adb", "serial", event, "r", 1, Path(tempfile.gettempdir()) / "journal-test.json"
                )
            self.assertIsNone(value)
            self.assertEqual("malformed_measurement_manifest", error)

    def test_manifest_timeout_is_explicit_and_bounded(self):
        event = {"measurementPath": f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"}
        def timeout(*_args, **kwargs):
            self.assertEqual(15, kwargs["timeout"])
            raise subprocess.TimeoutExpired("adb", kwargs["timeout"])
        with patch.object(run, "command", side_effect=timeout):
            value, error = run._retrieve_profile_measurement("adb", "serial", event, "r", 1, Path(tempfile.gettempdir()) / "timeout.json")
        self.assertIsNone(value)
        self.assertEqual("measurement_manifest_retrieval_timeout", error)

    def test_pull_timeout_preserves_arrived_parts_and_stops_further_commands(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        calls = []
        def collect(_adb, _serial, *args, **kwargs):
            calls.append(args)
            if args[0] == "shell":
                return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 2}), stderr="")
            self.assertEqual(30, kwargs["timeout"])
            (Path(args[-1]) / source.replace(".json", "-part-00001.json").rsplit("/", 1)[-1]).write_text(json.dumps(original))
            raise subprocess.TimeoutExpired("adb", kwargs["timeout"])
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect):
            artifact = Path(directory) / "timeout.json"
            value, error = run._retrieve_profile_measurement("adb", "serial", {"measurementPath": source}, "r", 1, artifact)
            self.assertEqual("measurement_part_00002_retrieval_timeout", error)
            self.assertEqual(original["frames"], value["frames"])
            self.assertTrue(artifact.is_file())
        self.assertEqual(2, len(calls))

    def test_total_budget_exhaustion_prevents_next_adb_command(self):
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        response = SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 2}), stderr="")
        with tempfile.TemporaryDirectory() as directory, \
                patch.object(run, "command", return_value=response) as command, \
                patch.object(run.time, "monotonic", side_effect=[0, 1, 121]):
            value, error = run._retrieve_profile_measurement("adb", "serial", {"measurementPath": source}, "r", 1, Path(directory) / "timeout.json")
            self.assertIsNone(value)
            self.assertEqual("measurement_part_00001_retrieval_timeout", error)
            self.assertEqual(1, command.call_count)

    def test_pull_timeout_is_not_success_even_when_all_parts_arrive(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        def collect(_adb, _serial, *args, **kwargs):
            if args[0] == "shell":
                return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 1}), stderr="")
            (Path(args[-1]) / source.replace(".json", "-part-00001.json").rsplit("/", 1)[-1]).write_text(json.dumps(original))
            raise subprocess.TimeoutExpired("adb", kwargs["timeout"])
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect):
            value, error = run._retrieve_profile_measurement("adb", "serial", {"measurementPath": source}, "r", 1, Path(directory) / "timeout.json")
            self.assertEqual(original["frames"], value["frames"])
            self.assertEqual("measurement_journal_retrieval_timeout", error)

    @staticmethod
    def journal_tar(original, indexes):
        import io
        import tarfile
        buffer = io.BytesIO()
        with tarfile.open(fileobj=buffer, mode="w:gz") as archive:
            for index in indexes:
                data = json.dumps(original).encode()
                member = tarfile.TarInfo(f"joint-measurement-r-1-part-{index:05d}.json")
                member.size = len(data)
                archive.addfile(member, io.BytesIO(data))
        return buffer.getvalue()

    def test_large_journal_uses_bounded_compressed_transport_with_original_validation(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        packed = self.journal_tar(original, range(1, 33))
        def collect(_adb, _serial, *args, **kwargs):
            if args[0] == "shell":
                return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 32}), stderr="")
            self.assertEqual(("exec-out", "tar", "-czf"), args[:3])
            self.assertFalse(kwargs["text"])
            self.assertLessEqual(kwargs["timeout"], 90)
            return SimpleNamespace(returncode=0, stdout=packed, stderr=b"")
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect):
            value, error = run._retrieve_profile_measurement("adb", "s", {"measurementPath": source}, "r", 1, Path(directory) / "large.json")
            self.assertIsNone(error)
            self.assertEqual(original["frames"], value["frames"])

    def test_journal_of_hundreds_of_parts_is_read_in_short_batches_and_logged(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        tar_calls = []
        def collect(_adb, _serial, *args, **kwargs):
            if args == ("shell", "cat", source):
                return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 248}), stderr="")
            if args[:2] == ("shell", "stat"):
                self.assertEqual(("shell", "stat", "-c", "'%n %s'", source[:-5] + "-part-*.json"), args)
                lines = [f"{source[:-5]}-part-{index:05d}.json {1000 + index}" for index in range(1, 249)]
                return SimpleNamespace(returncode=0, stdout="\n".join(lines) + "\n", stderr="")
            self.assertEqual(("exec-out", "tar", "-czf"), args[:3])
            names = args[6:]
            self.assertLessEqual(len(names), 32)
            tar_calls.append(names)
            indexes = [int(name[-10:-5]) for name in names]
            return SimpleNamespace(returncode=0, stdout=self.journal_tar(original, indexes), stderr=b"")
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect):
            artifact = Path(directory) / "joint-measurement-1.json"
            value, error = run._retrieve_profile_measurement("adb", "s", {"measurementPath": source}, "r", 1, artifact, 300.0)
            self.assertIsNone(error)
            self.assertEqual(original["frames"], value["frames"])
            transfer = json.loads(artifact.with_name("joint-measurement-1-transfer.json").read_text())
        self.assertEqual(8, len(tar_calls))
        self.assertEqual(248, transfer["segmentCount"])
        self.assertEqual(248, transfer["partsListed"])
        self.assertEqual(sum(1000 + index for index in range(1, 249)), transfer["totalBytes"])
        self.assertEqual(300.0, transfer["budgetSeconds"])
        self.assertEqual([(1, 32), (33, 64)], [(b["first"], b["last"]) for b in transfer["batches"][:2]])
        self.assertTrue(all("error" not in b and b["compressedBytes"] > 0 for b in transfer["batches"]))

    def test_whole_journal_size_limit_holds_across_batches(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        part_bytes = len(json.dumps(original).encode())
        tar_calls = []
        def collect(_adb, _serial, *args, **kwargs):
            if args == ("shell", "cat", source):
                return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 96}), stderr="")
            if args[:2] == ("shell", "stat"):
                return SimpleNamespace(returncode=1, stdout="", stderr="")
            indexes = [int(name[-10:-5]) for name in args[6:]]
            tar_calls.append(indexes)
            return SimpleNamespace(returncode=0, stdout=self.journal_tar(original, indexes), stderr=b"")
        transport = run._profile_artifact_transport()
        # Each batch fits the limit on its own; the first two together use it up.
        with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect), \
                patch.object(run, "_profile_artifact_transport", return_value=transport), \
                patch.object(transport, "MAX_JOURNAL_BYTES", part_bytes * 32 * 2 + part_bytes // 2):
            artifact = Path(directory) / "joint-measurement-1.json"
            value, error = run._retrieve_profile_measurement("adb", "s", {"measurementPath": source}, "r", 1, artifact)
            transfer = json.loads(artifact.with_name("joint-measurement-1-transfer.json").read_text())
            self.assertFalse(artifact.with_name("joint-measurement-1-part-00065.json").exists())
        self.assertEqual("compressed_measurement_part_00065_retrieval_failed", error)
        self.assertEqual(original["frames"], value["frames"])
        self.assertEqual(3, len(tar_calls))
        self.assertEqual([part_bytes * 32] * 2, [b["decodedBytes"] for b in transfer["batches"][:2]])
        self.assertIn("decoded journal exceeds", transfer["batches"][2]["error"])

    def test_failed_batch_keeps_earlier_parts_and_sends_no_further_commands(self):
        original = ProfileCanvasPerformanceParserTest.measurement()
        source = f"/sdcard/Android/data/{run.PROFILE_APP_PACKAGE}/files/joint-measurement-r-1.json"
        calls = []
        for failure, expected in (
            (SimpleNamespace(returncode=1, stdout=b"", stderr=b"device offline"), "compressed_measurement_part_00033_retrieval_failed"),
            (subprocess.TimeoutExpired("adb", 60), "measurement_part_00033_retrieval_timeout"),
        ):
            calls.clear()
            def collect(_adb, _serial, *args, **kwargs):
                calls.append(args[:2])
                if args == ("shell", "cat", source):
                    return SimpleNamespace(returncode=0, stdout=json.dumps({"checkpointVersion": 1, "segmentCount": 64}), stderr="")
                if args[:2] == ("shell", "stat"):
                    return SimpleNamespace(returncode=1, stdout="", stderr="stat: not found")
                if len([call for call in calls if call[0] == "exec-out"]) == 1:
                    return SimpleNamespace(returncode=0, stdout=self.journal_tar(original, range(1, 33)), stderr=b"")
                if isinstance(failure, BaseException):
                    raise failure
                return failure
            with tempfile.TemporaryDirectory() as directory, patch.object(run, "command", side_effect=collect):
                artifact = Path(directory) / "joint-measurement-1.json"
                value, error = run._retrieve_profile_measurement("adb", "s", {"measurementPath": source}, "r", 1, artifact)
                self.assertEqual(expected, error)
                self.assertEqual(original["frames"], value["frames"])
                self.assertTrue(artifact.with_name("joint-measurement-1-part-00032.json").is_file())
                self.assertFalse(artifact.with_name("joint-measurement-1-part-00033.json").exists())
                transfer = json.loads(artifact.with_name("joint-measurement-1-transfer.json").read_text())
            self.assertEqual("exit 1", transfer["sizeError"])
            self.assertEqual(2, len(transfer["batches"]))
            self.assertIn("error", transfer["batches"][1])
            # manifest, sizes, two tar batches: nothing after the failure
            self.assertEqual(4, len(calls))

    def test_retrieval_time_is_an_option_and_must_be_positive(self):
        with patch.object(sys, "argv", ["run.py", "--suite", "profile-canvas-performance", "--measurement-retrieval-seconds", "600"]):
            self.assertEqual(600.0, run.parse_args().measurement_retrieval_seconds)
        with patch.object(sys, "argv", ["run.py", "--measurement-retrieval-seconds", "0"]), \
                patch("sys.stderr", new=io.StringIO()), self.assertRaises(SystemExit):
            run.parse_args()


class PrepareTestExclusionTest(unittest.TestCase):
    def test_every_test_class_that_a_suite_names_exists(self):
        root = Path(run.__file__).resolve().parents[2] / "app/src/androidTest/java"
        names = set(re.findall(r"com\.lavacrafter\.notes(?:\.[a-z]\w*)*\.[A-Z]\w*Test\b", Path(run.__file__).read_text()))
        self.assertIn("com.lavacrafter.notes.HomeComposeUiTest", names)
        missing = sorted(name for name in names if not (root / (name.replace(".", "/") + ".kt")).is_file())
        self.assertEqual([], missing)

    def test_all_leaves_out_the_storage_smoke_restart_halves(self):
        args = run.instrumentation_args("run", "all")
        excluded = args[args.index("notClass") + 1].split(",")
        self.assertIn("com.lavacrafter.notes.automation.StorageSmokeRestartTest", excluded)


class StorageUpgradeSuiteTest(unittest.TestCase):
    def test_the_older_build_prepares_and_this_build_asserts_on_the_kept_data(self):
        steps = []

        def fake_command(adb, serial, *args, check=True, text=True, timeout=None):
            steps.append(args)
            return SimpleNamespace(returncode=0, stdout="Success\n", stderr="")

        def fake_instrument(adb, serial, run_id, suite, output, extra_args=None):
            steps.append(("instrument", suite))
            return True

        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "command", side_effect=fake_command), \
                patch.object(run, "run_instrumentation", side_effect=fake_instrument), \
                patch.object(run, "install_debug_apks", side_effect=lambda *a: steps.append(("install current",))), \
                patch.object(run, "apk_package", side_effect=lambda apk: run.TEST_PACKAGE if "androidTest" in str(apk) else run.APP_PACKAGE), \
                patch.object(run, "_file_sha256", return_value="0" * 64):
            artifacts = Path(temp_dir)
            passed = run.run_storage_upgrade_suite(
                "adb", "serial", "run", artifacts, Path("/old/app-debug.apk"), Path("/old/app-debug-androidTest.apk"),
            )
            record = json.loads((artifacts / "storage-upgrade.json").read_text(encoding="utf-8"))

        self.assertTrue(passed)
        self.assertEqual([
            ("install", "-r", "-d", "-t", "/old/app-debug.apk"),
            ("install", "-r", "-d", "-t", "/old/app-debug-androidTest.apk"),
            ("instrument", f"{run.STORAGE_SMOKE_CLASS}#prepare"),
            ("shell", "am", "force-stop", run.APP_PACKAGE),
            ("install current",),
            ("instrument", f"{run.STORAGE_SMOKE_CLASS}#assertAfterRestart"),
        ], steps)
        self.assertNotIn(("shell", "pm", "clear", run.APP_PACKAGE), steps)
        self.assertTrue(record["prepareSuccess"] and record["upgradeInstalled"] and record["assertSuccess"])

    def test_a_failed_prepare_stops_before_the_upgrade(self):
        steps = []
        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "command", return_value=SimpleNamespace(returncode=0, stdout="Success\n", stderr="")), \
                patch.object(run, "run_instrumentation", return_value=False), \
                patch.object(run, "install_debug_apks", side_effect=lambda *a: steps.append("install current")), \
                patch.object(run, "apk_package", side_effect=lambda apk: run.TEST_PACKAGE if "t.apk" in str(apk) else run.APP_PACKAGE), \
                patch.object(run, "_file_sha256", return_value="0" * 64):
            self.assertFalse(run.run_storage_upgrade_suite(
                "adb", "serial", "run", Path(temp_dir), Path("/old/a.apk"), Path("/old/t.apk"),
            ))
        self.assertEqual([], steps)

    def test_an_apk_of_another_package_is_refused_before_anything_is_installed(self):
        steps = []
        for wrong in ("com.lavacrafter.notes", "com.lavacrafter.notes.profile"):
            with self.subTest(package=wrong), tempfile.TemporaryDirectory() as temp_dir, \
                    patch.object(run, "command", side_effect=lambda *a, **k: steps.append(a)), \
                    patch.object(run, "run_instrumentation", side_effect=lambda *a, **k: steps.append("instrument")), \
                    patch.object(run, "apk_package", side_effect=lambda apk: wrong if "app.apk" in str(apk) else run.TEST_PACKAGE), \
                    patch.object(run, "_file_sha256", return_value="0" * 64):
                with self.assertRaisesRegex(RuntimeError, "installs only"):
                    run.run_storage_upgrade_suite("adb", "serial", "run", Path(temp_dir), Path("/old/app.apk"), Path("/old/t.apk"))
        self.assertEqual([], steps)

    def test_the_package_is_read_with_aapt2(self):
        with tempfile.TemporaryDirectory() as sdk:
            tools = [Path(sdk) / "build-tools" / version / "aapt2" for version in ("9.0.0", "36.1.0", "37.0.0")]
            for tool in tools:
                tool.parent.mkdir(parents=True)
                tool.write_text("")
            calls = []

            def fake_run(argv, **kwargs):
                calls.append(argv)
                return SimpleNamespace(returncode=0, stdout="com.lavacrafter.notes.debug\n", stderr="")

            with patch.dict(os.environ, {"ANDROID_HOME": sdk}), patch.object(run.subprocess, "run", side_effect=fake_run):
                self.assertEqual(run.APP_PACKAGE, run.apk_package(Path("/old/app.apk")))
        self.assertEqual([[str(tools[-1]), "dump", "packagename", "/old/app.apk"]], calls)

    def test_the_suite_needs_both_older_apks(self):
        with patch("sys.argv", ["run.py", "--suite", "storage-upgrade", "--upgrade-from-app-apk", "/missing.apk"]), \
                patch("sys.stderr"), \
                self.assertRaises(SystemExit):
            run.parse_args()


    def test_relative_apk_paths_are_made_absolute(self):
        # Gradle starts run.py in app/, while adb runs in the repository root: a relative path
        # must name the same file in both.
        with tempfile.TemporaryDirectory() as temp_dir:
            old = Path(temp_dir).resolve()
            (old / "a.apk").write_bytes(b"")
            (old / "t.apk").write_bytes(b"")
            cwd = os.getcwd()
            os.chdir(old)
            try:
                with patch("sys.argv", ["run.py", "--suite", "storage-upgrade",
                                        "--upgrade-from-app-apk", "a.apk", "--upgrade-from-test-apk", "t.apk"]):
                    args = run.parse_args()
            finally:
                os.chdir(cwd)
        self.assertEqual(str(old / "a.apk"), args.upgrade_from_app_apk)
        self.assertEqual(str(old / "t.apk"), args.upgrade_from_test_apk)


class InstrumentationResultTest(unittest.TestCase):
    @staticmethod
    def transcript(*results, numtests=None, end="OK (1 test)\n\nINSTRUMENTATION_CODE: -1\n"):
        """A test per result; None is one that starts and does not finish."""
        lines = []
        for index, result in enumerate(results):
            for code in (1, result) if result is not None else (1,):
                lines += [f"INSTRUMENTATION_STATUS: numtests={numtests or len(results)}",
                          f"INSTRUMENTATION_STATUS: test=test{index}", f"INSTRUMENTATION_STATUS_CODE: {code}"]
        return "\n".join(lines) + "\n" + end

    def test_passed_and_skipped_tests_pass(self):
        self.assertTrue(run.instrumentation_transcript_passed(self.transcript(0, -3, -4, 0)))

    def test_a_failure_counts_when_the_summary_is_cut_off(self):
        for code in (-1, -2):
            transcript = self.transcript(0, code, code, end="There were 2 failures:\n\tat androidx.test.internal.runner.TestExecut\n\nINSTRUMENTATION_CODE: -1\n")
            self.assertNotIn("FAILURES!!!", transcript)
            self.assertFalse(run.instrumentation_transcript_passed(transcript), code)
            self.assertEqual(2, run.instrumentation_failure_count(transcript))

    def test_tests_that_did_not_finish_or_run_fail(self):
        self.assertFalse(run.instrumentation_transcript_passed(self.transcript(0, None)))
        self.assertFalse(run.instrumentation_transcript_passed(self.transcript(0, 0, numtests=3)))

    def test_a_status_that_a_test_sends_is_no_result(self):
        own = "INSTRUMENTATION_STATUS: measured=12\nINSTRUMENTATION_STATUS_CODE: 0\n"
        self.assertTrue(run.instrumentation_transcript_passed(own + self.transcript(0)))
        self.assertFalse(run.instrumentation_transcript_passed(own + self.transcript(None)))

    def test_the_markers_still_count_without_any_status(self):
        for marker in ("FAILURES!!!", "INSTRUMENTATION_FAILED: x", "INSTRUMENTATION_RESULT: shortMsg=Process crashed."):
            self.assertFalse(run.instrumentation_transcript_passed(marker))
        self.assertTrue(run.instrumentation_transcript_passed("OK (1 test)"))

    def test_the_run_uses_it(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(
            run, "command", return_value=SimpleNamespace(returncode=0, stdout=self.transcript(0, -2, end=""), stderr=""),
        ):
            self.assertFalse(run.run_instrumentation("adb", "serial", "run", "com.example.SomeTest", Path(directory) / "instrumentation.txt"))


class LavaConnectTest(unittest.TestCase):
    CONNECT_APK = Path("/connect/app-debug.apk")

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.artifacts = Path(directory.name)
        self.commands = []

    def fake_command(self, adb, serial, *args, check=True, text=True, timeout=None):
        self.commands.append(args)
        output = "Success\n" if args[0] in ("install", "uninstall") else ""
        if args[:4] == ("shell", "cmd", "package", "list"):
            package = args[-1]
            uid = 10300 if package == run.APP_PACKAGE else 10200
            # As on a device: the filter matches the test package too, which can come first.
            output = f"package:{package}.test uid:9999\npackage:{package} uid:{uid}\n"
        return SimpleNamespace(returncode=0, stdout=output, stderr="")

    def contract(self, transcripts=None, command=None):
        """The steps with the transcript each check produced; [transcripts] replaces some, by step number."""
        checks = []

        def instrument(adb, serial, run_id, suite, output, extra_args=None):
            checks.append((suite, extra_args))
            self.commands.append(("check",))
            passed = InstrumentationResultTest.transcript(0, 0)
            transcript = (transcripts or {}).get(len(checks), passed)
            output.write_text(f"INSTRUMENTATION_STATUS: syncPermissionDeclaredBy=app{len(checks)}\n"
                              f"INSTRUMENTATION_STATUS_CODE: 0\n{transcript}", encoding="utf-8")
            return run.instrumentation_transcript_passed(transcript)

        with patch.object(run, "command", side_effect=command or self.fake_command), \
                patch.object(run, "run_instrumentation", side_effect=instrument), \
                patch.object(Path, "is_file", return_value=True), \
                patch.object(run, "_file_sha256", return_value="0" * 64):
            try:
                passed = run.run_connect_contract_suite("adb", "serial", "run", self.artifacts, self.CONNECT_APK)
            finally:
                self.record = json.loads((self.artifacts / "connect-contract.json").read_text(encoding="utf-8"))
        self.assertEqual({(run.CONNECT_CONTRACT_CLASS, (("connectContract", "true"),))},
                         {(suite, tuple(extra.items())) for suite, extra in checks})
        return passed

    def test_the_contract_is_checked_after_every_order_of_installing(self):
        self.assertTrue(self.contract())
        note, connect = ("install", "-r", "-t", str(run.APP_APK)), ("install", "-r", "-t", str(self.CONNECT_APK))
        no_note, no_connect, check = ("uninstall", run.APP_PACKAGE), ("uninstall", run.CONNECT_DEBUG_PACKAGE), ("check",)
        self.assertEqual([
            no_note, no_connect, note, connect, check,
            no_note, note, check,
            connect, check,
            note, check,
            no_note, no_connect, connect, note, check,
            no_connect, connect, check,
        ], [args for args in self.commands if args[0] in ("install", "uninstall", "check")])
        self.assertEqual([name for name, _ in run.CONNECT_CONTRACT_STEPS], [step["name"] for step in self.record["steps"]])
        self.assertEqual([f"app{number}" for number in range(1, 7)], [step["declaredBy"] for step in self.record["steps"]])
        self.assertIn(("logcat", "-d", "-v", "threadtime", "--uid=10300,10200"), self.commands)
        self.assertTrue((self.artifacts / "contract-6-connect-reinstalled.txt").is_file())
        self.assertEqual(6, (self.artifacts / "instrumentation.txt").read_text(encoding="utf-8").count("OK (1 test)"))
        self.assertIn(f"after uninstalling {run.CONNECT_DEBUG_PACKAGE}",
                      (self.artifacts / "contract-1-permission.txt").read_text(encoding="utf-8"))

    def test_a_failed_or_skipped_check_fails_the_suite_and_the_later_steps_still_run(self):
        for result in (-2, -3, -4):
            with self.subTest(result=result):
                self.assertFalse(self.contract({2: InstrumentationResultTest.transcript(0, result)}))
                self.assertEqual([True, False, True, True, True, True], [step["passed"] for step in self.record["steps"]])

    def test_a_crash_of_either_app_fails_the_check(self):
        def command(adb, serial, *args, **options):
            result = self.fake_command(adb, serial, *args, **options)
            if args[:2] == ("logcat", "-d"):
                result.stdout = "E AndroidRuntime: FATAL EXCEPTION: main\n"
            return result

        self.assertFalse(self.contract(command=command))

    def test_a_failed_install_stops_the_suite(self):
        def command(adb, serial, *args, **options):
            result = self.fake_command(adb, serial, *args, **options)
            if args[0] == "install" and args[-1] == str(self.CONNECT_APK):
                result.returncode, result.stdout = 1, "Failure [INSTALL_FAILED_DUPLICATE_PERMISSION]"
            return result

        with self.assertRaisesRegex(RuntimeError, "INSTALL_FAILED_DUPLICATE_PERMISSION"):
            self.contract(command=command)
        self.assertEqual([None] * 6, [step["passed"] for step in self.record["steps"]])

    def main(self, package=run.CONNECT_DEBUG_PACKAGE, **options):
        """run.main() of an ordinary suite; returns the commands it started besides [command]."""
        args = SimpleNamespace(
            adb="adb", serial="serial", suite="com.example.SomeTest", orientation=None, artifacts=str(self.artifacts),
            guided_stylus=False, screenshot_on_failure=False, no_device_settings=True, **options,
        )
        process = SimpleNamespace(terminate=lambda: None, wait=lambda timeout=None: 0)
        with patch.object(run, "parse_args", return_value=args), \
                patch.object(run.shutil, "which", return_value="/usr/bin/adb"), \
                patch.object(run, "command", side_effect=self.fake_command), \
                patch.object(run, "select_serial", return_value="serial"), \
                patch.object(run, "collect_run_as_artifacts"), \
                patch.object(run, "run_instrumentation", return_value=True), \
                patch.object(Path, "is_file", return_value=True), \
                patch.object(run, "apk_package", return_value=package), \
                patch.object(run, "current_commit", return_value=None), \
                patch.object(Path, "read_text", return_value=""), \
                patch("sys.stdout", new=io.StringIO()), \
                patch.object(run.subprocess, "Popen", return_value=process) as popen:
            self.assertEqual(0, run.main())
        return [started.args[0] for started in popen.call_args_list]

    def test_another_suite_installs_lava_connect_next_to_the_app_only_when_asked(self):
        installs = [("install", "-r", "-t", str(run.APP_APK)), ("install", "-r", "-t", str(run.TEST_APK))]
        logcat = self.main()
        self.assertEqual(installs, [args for args in self.commands if args[0] == "install"])
        self.assertFalse([args for args in self.commands if run.CONNECT_DEBUG_PACKAGE in args])
        self.assertEqual([["adb", "-s", "serial", "logcat", "-v", "threadtime", "--uid=10300"]], logcat)

        self.commands.clear()
        logcat = self.main(connect_apk=str(self.CONNECT_APK))
        self.assertEqual([*installs, ("install", "-r", "-t", str(self.CONNECT_APK))],
                         [args for args in self.commands if args[0] == "install"])
        self.assertEqual("--uid=10300,10200", logcat[0][-1])

    def test_an_apk_of_another_package_is_refused_before_any_command(self):
        for wrong in ("com.lavacrafter.connect", "com.lavacrafter.connect.profile", run.APP_PACKAGE):
            with self.subTest(package=wrong), self.assertRaisesRegex(RuntimeError, "installs only"):
                self.main(package=wrong, connect_apk=str(self.CONNECT_APK))
        self.assertEqual([], self.commands)

    def test_the_option_is_checked(self):
        with tempfile.NamedTemporaryFile(suffix=".apk") as apk, patch("sys.stderr"):
            for wrong in (
                ["--suite", "connect-contract"],
                ["--connect-apk", "/missing.apk"],
                ["--suite", "profile-baseline", "--connect-apk", apk.name],
                ["--guided-stylus", "--connect-apk", apk.name],
            ):
                with self.subTest(options=wrong), patch("sys.argv", ["run.py", *wrong]), self.assertRaises(SystemExit):
                    run.parse_args()
            relative = os.path.relpath(apk.name)
            with patch("sys.argv", ["run.py", "--suite", "connect-contract", "--connect-apk", relative]):
                self.assertEqual(str(Path(apk.name).resolve()), run.parse_args().connect_apk)


class InstrumentationTimeoutTest(unittest.TestCase):
    def test_a_run_that_takes_too_long_is_stopped_and_recorded(self):
        calls = []

        def fake_command(adb, serial, *args, check=True, text=True, timeout=None):
            calls.append((args, timeout))
            if args[:3] == ("shell", "am", "instrument"):
                raise subprocess.TimeoutExpired(list(args), timeout, output=b"INSTRUMENTATION_STATUS: test=first\n")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "INSTRUMENTATION_TIMEOUT_SECONDS", 90.0), \
                patch.object(run, "TIMED_OUT_RUNS", []), \
                patch.object(run, "command", side_effect=fake_command):
            output = Path(temp_dir) / "instrumentation.txt"
            self.assertFalse(run.run_instrumentation("adb", "serial", "run", "com.example.SomeTest", output))
            transcript = output.read_text(encoding="utf-8")
            timed_out = list(run.TIMED_OUT_RUNS)

        self.assertEqual(90.0, calls[0][1])
        self.assertEqual(("shell", "am", "force-stop", run.APP_PACKAGE), calls[1][0])
        self.assertIn("INSTRUMENTATION_STATUS: test=first", transcript)
        self.assertIn(f"{run.RUNNER_TIMEOUT_MARKER}: stopped after 90 s", transcript)
        self.assertEqual(["instrumentation.txt"], timed_out)

    def test_a_force_stop_that_also_times_out_keeps_the_transcript(self):
        def fake_command(adb, serial, *args, check=True, text=True, timeout=None):
            raise subprocess.TimeoutExpired(list(args), timeout, output=b"INSTRUMENTATION_STATUS: test=first\n")

        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "INSTRUMENTATION_TIMEOUT_SECONDS", 90.0), \
                patch.object(run, "TIMED_OUT_RUNS", []), \
                patch.object(run, "command", side_effect=fake_command):
            output = Path(temp_dir) / "instrumentation.txt"
            self.assertFalse(run.run_instrumentation("adb", "serial", "run", "com.example.SomeTest", output))
            transcript = output.read_text(encoding="utf-8")
            timed_out = list(run.TIMED_OUT_RUNS)
        self.assertIn("INSTRUMENTATION_STATUS: test=first", transcript)
        self.assertIn("force-stop did not answer", transcript)
        self.assertEqual(["instrumentation.txt"], timed_out)

    def test_a_timeout_in_a_prepare_step_is_reported(self):
        def fake_command(adb, serial, *args, check=True, text=True, timeout=None):
            if args[:3] == ("shell", "am", "instrument"):
                raise subprocess.TimeoutExpired(list(args), timeout)
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "INSTRUMENTATION_TIMEOUT_SECONDS", 90.0), \
                patch.object(run, "TIMED_OUT_RUNS", []), \
                patch.object(run, "command", side_effect=fake_command):
            run.run_instrumentation("adb", "serial", "run", "com.example.SomeTest#prepare", Path(temp_dir) / "upgrade-prepare.txt")
            self.assertEqual(["upgrade-prepare.txt"], run.TIMED_OUT_RUNS)

    def test_without_a_timeout_the_run_is_not_limited(self):
        timeouts = []

        def fake_command(adb, serial, *args, check=True, text=True, timeout=None):
            timeouts.append(timeout)
            return SimpleNamespace(returncode=0, stdout="OK (1 test)\n", stderr="")

        with tempfile.TemporaryDirectory() as temp_dir, \
                patch.object(run, "INSTRUMENTATION_TIMEOUT_SECONDS", None), \
                patch.object(run, "command", side_effect=fake_command):
            self.assertTrue(run.run_instrumentation("adb", "serial", "run", "com.example.SomeTest", Path(temp_dir) / "out.txt"))
        self.assertEqual([None], timeouts)

    def test_timeout_must_be_positive(self):
        with patch("sys.argv", ["run.py", "--timeout-minutes", "0"]), \
                patch("sys.stderr"), \
                self.assertRaises(SystemExit):
            run.parse_args()
        with patch("sys.argv", ["run.py", "--suite", "com.example.SomeTest", "--timeout-minutes", "45", "--no-device-settings"]):
            args = run.parse_args()
        self.assertEqual(45.0, args.timeout_minutes)
        self.assertTrue(args.no_device_settings)


if __name__ == "__main__":
    unittest.main()
