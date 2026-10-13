import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import run
from test_analyze_phase41c_memory import lifecycle_batch


class MemoryAcceptanceScopesTest(unittest.TestCase):
    def test_runner_requires_new_outcome_scope_and_explicit_none_mode(self):
        for mutate in (lambda d: d.pop("persistenceOutcomeScope"),
                       lambda d: d.update(persistenceOutcomeScope="unknown")):
            passed, analysis, _, _ = self.invoke("phase41c-lifecycle", mutate)
            self.assertFalse(passed)
            self.assertIn("retrieved identity mismatch", analysis["reasons"])
        passed, analysis, _, _ = self.invoke("phase41c-lifecycle", lambda d: d.pop("lifecycleDiagnosticMode", None))
        self.assertFalse(passed)
        self.assertIn("retrieved identity mismatch", analysis["reasons"])

    def invoke(self, scope, mutate=lambda d: None, retrieval_code=0, terminal="measurement-focused-complete", diagnostics=False):
        d = lifecycle_batch()
        d.update(lifecycleDiagnosticMode="none", lifecycleWeakReferenceDiagnostics=False, artGcProgressDiagnostics=False)
        for row in d["records"]:
            row["pssKb"] = 10**9  # Deliberate 4.1D failure with stable growth.
        mutate(d)
        identity = {"physicalSerial": "device", "fingerprint": "build"}
        calls = []
        event = {"runId": "r", "step": "profile-canvas-performance", "iteration": 1, "event": terminal}
        def command(*args, **kwargs):
            calls.append(args)
            output = json.dumps(event) if "logcat" in args else json.dumps(d) if "cat" in args else "OK"
            return subprocess.CompletedProcess(args, retrieval_code if "cat" in args else 0, output, "")
        outer = run.run_profile_workload
        with tempfile.TemporaryDirectory() as tmp, patch.object(run, "command", side_effect=command), \
                patch.object(run, "snapshot_device_identity", return_value=identity), \
                patch.object(run, "verify_device_identity", return_value=(identity, None)), \
                patch.object(run, "run_profile_workload", return_value=True):
            output = Path(tmp)/"run.txt"
            passed = outer("adb", "device", "r", output, "profile-canvas-performance",
                           focused=True, focused_kind="memory", memory_acceptance=scope,
                           lifecycle_reference_diagnostics=diagnostics)
            analysis = json.loads((Path(tmp)/"phase41c-memory-1.analysis.json").read_text())
            events = [json.loads(line) for line in output.with_name("profile-canvas-performance.jsonl").read_text().splitlines()]
        return passed, analysis, events, calls

    def test_lifecycle_selection_keeps_joint_failure_and_absolute_budget_evidence(self):
        passed, analysis, events, calls = self.invoke("phase41c-lifecycle")
        self.assertTrue(passed)
        self.assertFalse(analysis["passed"])
        self.assertFalse(analysis["assessments"]["phase41dSystemBudget"]["passed"])
        event = next(e for e in events if e["event"] == "memory-analysis")
        self.assertFalse(event["legacyJointPassed"])
        self.assertEqual("phase41c-lifecycle", event["acceptanceScope"])
        self.assertTrue(any("memoryAcceptance" in call and "phase41c-lifecycle" in call for call in calls))

    def test_default_joint_result_still_fails_absolute_budget(self):
        self.assertFalse(self.invoke("joint")[0])

    def test_weak_reference_diagnostic_never_accepted_and_mode_echo_required(self):
        passed, analysis, events, calls = self.invoke("phase41c-lifecycle",
            lambda d: d.update(lifecycleReferenceDiagnostics=True, lifecycleDiagnosticMode="full",
                               lifecycleWeakReferenceDiagnostics=True, artGcProgressDiagnostics=True), diagnostics=True)
        self.assertFalse(passed)
        self.assertFalse(analysis["assessments"]["phase41cLifecycle"]["passed"])
        self.assertTrue(any("lifecycleReferenceDiagnostics" in call for call in calls))
        self.assertTrue(next(e for e in events if e["event"] == "memory-analysis")["lifecycleReferenceDiagnostics"])
        self.assertIn("diagnostic", " ".join(analysis["reasons"]))
        self.assertFalse(self.invoke("phase41c-lifecycle", diagnostics=True)[0])
        self.assertFalse(self.invoke("phase41c-lifecycle", lambda d: d.update(lifecycleReferenceDiagnostics=True))[0])

    def test_diagnostic_rejected_outside_memory(self):
        with patch.object(run, "command") as command:
            with self.assertRaises(ValueError):
                run.run_profile_workload("adb", "device", "r", Path("unused"),
                    "profile-canvas-performance", lifecycle_reference_diagnostics=True)
            command.assert_not_called()
        with patch.object(sys, "argv", ["run.py", "--suite", "render-memory", "--memory-lifecycle-reference-probe"]), \
                patch.object(sys, "stderr"), self.assertRaises(SystemExit):
            run.parse_args()

    def test_lifecycle_cannot_hide_identity_missing_cycles_retrieval_or_action_failure(self):
        for mutate in (lambda d: d.update(runId="wrong"), lambda d: d.update(completedCycles=1),
                       lambda d: d.pop("acceptanceRevision")):
            self.assertFalse(self.invoke("phase41c-lifecycle", mutate)[0])
        self.assertFalse(self.invoke("phase41c-lifecycle", retrieval_code=1)[0])
        self.assertFalse(self.invoke("phase41c-lifecycle", terminal="profile-canvas-performance-failed")[0])

    def test_revised_scope_rejected_outside_memory_before_commands(self):
        with patch.object(run, "command") as command:
            with self.assertRaises(ValueError):
                run.run_profile_workload("adb", "device", "r", Path("unused"),
                    "profile-canvas-performance", focused=True, memory_acceptance="phase41c-lifecycle")
            command.assert_not_called()

    def test_cli_scope_is_explicit_and_rejected_for_unrelated_suites(self):
        with patch.object(sys, "argv", ["run.py", "--serial", "device", "--suite", "profile-canvas-performance",
                "--canvas-focused", "--canvas-focused-kind", "memory", "--memory-acceptance", "phase41c-lifecycle"]):
            self.assertEqual("phase41c-lifecycle", run.parse_args().memory_acceptance)
        with patch.object(sys, "argv", ["run.py", "--serial", "device", "--suite", "render-memory",
                "--memory-acceptance", "phase41c-lifecycle"]), patch.object(sys, "stderr"):
            with self.assertRaises(SystemExit):
                run.parse_args()


if __name__ == "__main__":
    unittest.main()
