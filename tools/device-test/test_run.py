import importlib.util
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch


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
            "D/PageBackgroundRenderer(1): pdfState baseCacheEntries=1 baseCacheBytes=100 "
            "baseCacheHitCount=2 baseCacheMissCount=3 baseCacheEvictionCount=1 "
            "highCacheEntries=2 highCacheBytes=1000 highCacheHitCount=4 highCacheMissCount=5 "
            "highCacheEvictionCount=6 protectedEvictionAttemptCount=0",
            "D/PageBackgroundRenderer(1): pdfDrawResult baseDrawCount=1 highTileDrawCount=2 "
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
        self.assertEqual(6, metrics["cache"]["cacheHitCount"])
        self.assertEqual(8, metrics["cache"]["cacheMissCount"])
        self.assertEqual(7, metrics["cache"]["evictionCount"])
        self.assertEqual(3, metrics["frame"]["skippedFrames"])
        self.assertEqual(18, metrics["draw"]["drawDurationP50Ms"])

    def test_gfxinfo_and_meminfo_parsers_read_live_dump_formats(self):
        gfx = run.parse_gfxinfo("Total frames rendered: 372\nJanky frames: 197 (52.9%)\n")
        mem = run.parse_meminfo("Native Heap    67496    67408\n            TOTAL PSS:   271583            TOTAL RSS: 415976\n")
        self.assertEqual({"jankyFrames": 197, "totalFrames": 372}, gfx)
        self.assertEqual({"totalPssKb": 271583, "nativeHeapKb": 67496}, mem)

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

    def test_suite_orientation_defaults_and_landscape_mapping(self):
        self.assertEqual("portrait", run.orientation_for_suite("all"))
        self.assertEqual("portrait", run.orientation_for_suite("smoke"))
        self.assertEqual("landscape", run.orientation_for_suite("landscape"))
        self.assertEqual("landscape", run.orientation_for_suite("SomeTest", "landscape"))
        self.assertEqual("portrait", run.parse_display_orientation("mRotation=ROTATION_0"))
        self.assertEqual("landscape", run.parse_display_orientation("mRotation=ROTATION_1"))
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
            events.append({
                **base,
                "event": "profile-canvas-performance-complete",
                "buildType": "profile",
                "profileable": True,
                "scenarioCount": 14,
                "productionPathHit": True,
                "counters": counters,
            })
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

    def test_rejects_insufficient_runs_and_missing_exact_high(self):
        insufficient = run.parse_profile_canvas_performance_events(self.events(iterations=4))
        self.assertFalse(insufficient["valid"])
        self.assertIn("insufficient_iterations", insufficient["reasons"])

        missing_high = run.parse_profile_canvas_performance_events(self.events(exact_high=False))
        self.assertFalse(missing_high["valid"])
        self.assertIn("invalid_iteration_run", missing_high["reasons"])
        self.assertIn("pdf_exact_high_not_converged", missing_high["runs"][0]["reasons"])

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


if __name__ == "__main__":
    unittest.main()
