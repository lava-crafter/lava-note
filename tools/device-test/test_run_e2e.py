import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("run_e2e", Path(__file__).with_name("run_e2e.py"))
run_e2e = importlib.util.module_from_spec(spec)
spec.loader.exec_module(run_e2e)


class RunE2eTest(unittest.TestCase):
    def test_simple_names_get_the_automation_package(self):
        self.assertEqual("com.lavacrafter.notes.automation.A", run_e2e.qualify("A"))
        self.assertEqual("com.lavacrafter.notes.automation.A#t", run_e2e.qualify("A#t"))
        self.assertEqual("com.lavacrafter.notes.math.B#t", run_e2e.qualify("com.lavacrafter.notes.math.B#t"))

    def test_groups_expand_in_order_and_keep_actions_and_expected_deaths(self):
        steps = run_e2e.expand([":recovery"])
        self.assertTrue(steps[0].startswith("!com.lavacrafter.notes.pluginpoc."))
        self.assertIn("!com.lavacrafter.notes.automation.MainActivityMathProcessDeathE2eTest#killWhileSaving", steps)
        self.assertEqual("com.lavacrafter.notes.automation.MainActivityMathProcessDeathE2eTest#reopenAfterProcessDeath", steps[-1])
        absent = run_e2e.expand([":absent"])
        self.assertEqual(("@uninstall-plugin", "@install-plugin"), (absent[0], absent[-1]))
        self.assertTrue(all(":" not in step for step in run_e2e.expand([":math"])))
        with self.assertRaises(SystemExit):
            run_e2e.expand([":nope"])

    def test_ok_run_passes(self):
        self.assertEqual((True, "OK (1 test)"), run_e2e.summarize("com.x.A:.\n\nTime: 3.2\n\nOK (1 test)\n"))

    def test_failure_keeps_the_test_frames_and_drops_framework_frames(self):
        transcript = (
            "com.x.A:\nError in t(com.x.A):\n\nTime: 36\nThere was 1 failure:\n1) t(com.x.A)\n"
            "androidx.compose.ui.test.ComposeTimeoutException: Condition still not satisfied after 30000 ms\n"
            "\tat androidx.compose.ui.test.Env.waitUntil(ComposeUiTest.android.kt:901)\n"
            "\tat com.x.A.t(A.kt:118)\n\nFAILURES!!!\nTests run: 1,  Failures: 1\n")
        passed, summary = run_e2e.summarize(transcript)
        self.assertFalse(passed)
        self.assertIn("A.kt:118", summary)
        self.assertNotIn("ComposeUiTest.android.kt", summary)
        self.assertTrue(summary.startswith("There was 1 failure"))

    def test_a_run_without_a_result_line_fails(self):
        passed, summary = run_e2e.summarize("INSTRUMENTATION_FAILED: com.x.test/Runner\n")
        self.assertFalse(passed)
        self.assertIn("INSTRUMENTATION_FAILED", summary)


if __name__ == "__main__":
    unittest.main()
