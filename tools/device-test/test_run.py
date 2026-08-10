import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch


MODULE_PATH = Path(__file__).with_name("run.py")
SPEC = importlib.util.spec_from_file_location("device_test_run", MODULE_PATH)
assert SPEC is not None and SPEC.loader is not None
run = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(run)


class PdfPerformanceParserTest(unittest.TestCase):
    def test_missing_and_malformed_lines_are_safe(self):
        parsed = run.parse_pdf_performance_log(
            "D/PageBackgroundRenderer(1): pdfDrawResult drawDurationMs=bad visibleTileCount=2 "
            "cachedVisibleTileCount=1 missingVisibleTileCount=1 guardTileCount=0\n"
            "D/PageBackgroundRenderer(1): pdfDrawResult drawDurationMs=3 visibleTileCount=2 "
            "cachedVisibleTileCount=2 missingVisibleTileCount=0 guardTileCount=1\n"
            "D/PdfRenderCoordinator(1): pdfRasterEvent malformed\n"
            "not a structured line\n"
        )

        self.assertEqual(2, parsed["demand"]["visibleTileCount"])
        self.assertEqual(1, parsed["demand"]["guardTileCount"])
        self.assertEqual(2, parsed["draw"]["drawCount"])
        self.assertEqual(3, parsed["draw"]["drawDurationP50Ms"])
        self.assertEqual(1, parsed["malformedLogLineCount"])

    def test_multiple_revisions_report_complete_and_incomplete_convergence(self):
        logcat = "\n".join((
            "D/PageBackgroundRenderer(1): pdfDemand phase=plan demandRevision=1 "
            "demandPublishedUptimeMs=100 visibleTileCount=4 guardTileCount=2",
            "D/PageBackgroundRenderer(1): pdfDemand phase=progress demandRevision=1 "
            "observedUptimeMs=110 visibleTileCount=4 cachedVisibleTileCount=1 missingVisibleTileCount=3 guardTileCount=2",
            "D/PageBackgroundRenderer(1): pdfDemand phase=progress demandRevision=1 "
            "observedUptimeMs=140 visibleTileCount=4 cachedVisibleTileCount=4 missingVisibleTileCount=0 guardTileCount=2",
            "D/PageBackgroundRenderer(1): pdfDemand phase=plan demandRevision=2 "
            "demandPublishedUptimeMs=200 visibleTileCount=4 guardTileCount=1",
            "D/PageBackgroundRenderer(1): pdfDemand phase=progress demandRevision=2 "
            "observedUptimeMs=220 visibleTileCount=4 cachedVisibleTileCount=2 missingVisibleTileCount=2 guardTileCount=1",
        ))

        convergence = run.parse_pdf_performance_log(logcat)["convergence"]

        self.assertEqual(2, convergence["settledDemandRevisionCount"])
        self.assertEqual(1, convergence["completeDemandRevisionCount"])
        self.assertEqual(1, convergence["incompleteDemandRevisionCount"])
        self.assertEqual(40, convergence["timeTo100PercentHighMs"])

    def test_raster_draw_cache_and_frame_metrics_aggregate(self):
        logcat = "\n".join((
            "D/PdfRenderCoordinator(1): pdfRasterEvent quality=HIGH outcome=completed "
            "durationMs=4 bytes=100 nativeCall=true canceledBeforeStart=false",
            "D/PdfRenderCoordinator(1): pdfRasterEvent quality=HIGH outcome=failed "
            "durationMs=8 bytes=0 nativeCall=true canceledBeforeStart=false",
            "D/PdfRenderCoordinator(1): pdfRasterEvent quality=HIGH outcome=canceled "
            "durationMs=0 bytes=0 nativeCall=false canceledBeforeStart=true",
            "D/PdfRenderCoordinator(1): pdfCacheEvent quality=HIGH event=hit entries=2 cacheBytes=1000",
            "D/PdfRenderCoordinator(1): pdfCacheEvent quality=HIGH event=miss entries=2 cacheBytes=1000",
            "D/PdfRenderCoordinator(1): pdfCacheEvent quality=HIGH event=eviction evicted=true entries=1 cacheBytes=500",
            "D/PageBackgroundRenderer(1): pdfDrawResult baseDrawCount=1 highTileDrawCount=2 "
            "drawDurationMs=18 visibleTileCount=2 cachedVisibleTileCount=2 missingVisibleTileCount=0 guardTileCount=1",
            "I/Choreographer(1): Skipped 3 frames!",
        ))

        metrics = run.parse_pdf_performance_log(logcat)["metrics"]

        self.assertEqual(2, metrics["raster"]["rasterRequestCount"])
        self.assertEqual(1, metrics["raster"]["rasterCompletedCount"])
        self.assertEqual(1, metrics["raster"]["rasterFailedCount"])
        self.assertEqual(1, metrics["raster"]["rasterCanceledBeforeStartCount"])
        self.assertEqual(100, metrics["raster"]["rasterBytes"])
        self.assertEqual(1, metrics["cache"]["cacheHitCount"])
        self.assertEqual(1, metrics["cache"]["cacheMissCount"])
        self.assertEqual(1, metrics["cache"]["evictionCount"])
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
                    '"rasterFailedCount":0,"nativeRenderFailureCount":0,"maxSingleBitmapBytes":4194304}'
                )
        lines.append(
            '{"step":"pdf-tile-raster-benchmark","event":"base-sample",'
            '"scale":1.0,"readabilityPass":true}'
        )

        parsed = run.parse_pdf_performance_events("\n".join(lines))

        self.assertEqual(1024, parsed["selectedHighTileEdge"])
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
        self.assertIn("pdfPerformance", performance_args)
        self.assertTrue(any("PdfTileRasterBenchmarkDeviceTest" in value for value in performance_args))
        self.assertIn("PdfiumBackendDeviceIntegrationTest", regression_args[-1])

        class Result:
            returncode = 0
            stdout = ""
            stderr = ""

        with patch.object(run, "command", return_value=Result()) as command:
            self.assertTrue(run.restore_log_tags("adb", "serial", {"PageBackgroundRenderer": "INFO"}))
            command.assert_called_once()


if __name__ == "__main__":
    unittest.main()
