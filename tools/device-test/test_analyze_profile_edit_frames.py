# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

import importlib.util
import pathlib
import unittest

PATH = pathlib.Path(__file__).with_name("analyze_profile_edit_frames.py")
SPEC = importlib.util.spec_from_file_location("analyze_profile_edit_frames", PATH)
analyzer = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(analyzer)


def fixture():
    return {"measurementVersion":"profile-edit-frame-warm-calibration-v4","historyDrawOverflowCount": 0, "overflowCount": 0,
        "initialRasterPolicy":"current-joint-high-observed-before-input-no-cache-flush",
        "schemaVersion":1,"scope":"single-pane-production-pdf-ink-edit-navigation-descriptive","failure":None,
        "edits": [{"noteId": 1, "branchId": "b", "beforeRevision": 2, "afterRevision": 4,
                   "startedNanos": 100, "endedNanos": 300, "targetRemoved": True, "targetStrokeId": 9}],
        "historyDraws": [{"noteId": 1, "branchId": "b", "revision": 3, "frameToken": 11,
            "callbackFrameTimeNanos": 101, "preferredTimelineId": 7, "startedNanos": 110, "endedNanos": 130,
            "prepareNanos": 5, "renderNanos": 6, "hardware": True, "targetStrokeId": 9, "targetPresent": False,
            "fullCaptureCount":0,"deltaCaptureCount":1,"hiddenStrokeIdCount":0}],
        "rawFrames": [{"intendedVsyncNanos": 100, "actualVsyncNanos": 101, "timelineId": 7,
            "totalNanos": 40, "drawNanos": 30, "layoutNanos": 1, "syncNanos": 2,
            "commandNanos": 3, "gpuNanos": 4, "dropped": 0}]}


class ProfileEditFramesTest(unittest.TestCase):
    def test_joint_quality_requires_same_committed_content_and_clear_ink(self):
        attribution=analyzer.analyze(fixture())
        ink={"layer":"ink","applicability":"applicable","contentValid":True,
             "requiredArea":100,"missingArea":0,"invalidContentArea":0,"highArea":100}
        pane={"identity":{"noteId":1,"branchId":"b","contentRevision":3},"layers":[ink]}
        joint={"frames":[{"frameToken":11,"committedAtNanos":500,"panes":[pane]}]}
        self.assertEqual([],analyzer.validate_joint_quality(attribution,joint))
        for field,value in (("missingArea",1),("highArea",20),("requiredArea",0),("contentValid",False)):
            old=ink[field]; ink[field]=value
            self.assertTrue(analyzer.validate_joint_quality(attribution,joint))
            ink[field]=old
        pane["identity"]["contentRevision"]=2
        self.assertIn("first_edit_quality_content_identity_missing",analyzer.validate_joint_quality(attribution,joint))
        joint["frames"][0]["committedAtNanos"]=None
        self.assertIn("first_edit_traversal_not_committed",analyzer.validate_joint_quality(attribution,joint))

    def test_diagnostic_success_and_frame_draw_subtraction(self):
        out = analyzer.analyze(fixture())
        self.assertEqual(out["status"], "diagnostic-only")
        self.assertFalse(out["performanceGateEligible"])
        self.assertFalse(out["phase2Complete"])
        self.assertEqual(out["edits"][0]["outsideHistoryUiRecordingNanos"], 10)

    def test_exact_identical_raw_duplicate_kept_but_counted_once(self):
        x = fixture(); x["rawFrames"].append(dict(x["rawFrames"][0]))
        out = analyzer.analyze(x)
        self.assertEqual(out["status"], "diagnostic-only")
        self.assertEqual(len(out["rawFrames"]), 2)

    def test_resync_preserves_native_identity_and_requires_exact_unique_actual_vsync(self):
        x=fixture(); x["rawFrames"][0]["timelineId"]=3; x["rawFrames"][0]["intendedVsyncNanos"]=90
        out=analyzer.analyze(x)
        self.assertEqual("diagnostic-only",out["status"])
        self.assertEqual(3,out["edits"][0]["firstIdentity"]["timelineId"])
        self.assertEqual(7,out["edits"][0]["preferredTimelineId"])
        x["rawFrames"].append({**x["rawFrames"][0],"timelineId":4})
        self.assertEqual("failclosed",analyzer.analyze(x)["status"])
        x=fixture(); x["rawFrames"][0]["actualVsyncNanos"]+=1
        self.assertEqual("failclosed",analyzer.analyze(x)["status"])

    def test_malformed_inputs_failclosed(self):
        mutations = [
            lambda x: x.update(historyDrawOverflowCount=1),
            lambda x: x.update(overflowCount=True),
            lambda x: x["rawFrames"][0].update(dropped=1),
            lambda x: x["rawFrames"][0].update(dropped=False),
            lambda x: x["rawFrames"][0].update(drawNanos=[]),
            lambda x: x["rawFrames"][0].update(gpuNanos=-2),
            lambda x: x["edits"][0].update(afterRevision=2),
            lambda x: x["edits"][0].update(targetStrokeId=None),
            lambda x: x["rawFrames"].append({**x["rawFrames"][0], "drawNanos": 31}),
            lambda x: x["historyDraws"][0].update(hardware=False),
            lambda x: x["historyDraws"][0].update(frameToken=True),
            lambda x: x["historyDraws"][0].update(prepareNanos=float("nan")),
            lambda x: x["historyDraws"][0].update(renderNanos=-1),
            lambda x: x["historyDraws"][0].update(endedNanos=109),
            lambda x: x["historyDraws"][0].update(callbackFrameTimeNanos=None),
            lambda x: x["historyDraws"][0].update(targetPresent=True),
            lambda x: x["edits"][0].update(targetRemoved=False),
            lambda x: x["edits"][0].update(startedNanos=True),
            lambda x: x["rawFrames"][0].update(gpuNanos=float("inf")),
            lambda x: x["edits"].clear(),
            lambda x: x["rawFrames"].clear(),
        ]
        for mutate in mutations:
            with self.subTest(mutation=mutate):
                x = fixture(); mutate(x)
                self.assertEqual(analyzer.analyze(x)["status"], "failclosed")

    def test_old_revision_wrong_branch_and_wrong_target_are_not_selected(self):
        for change in ({"revision": 2}, {"branchId": "other"}, {"targetStrokeId": 8}):
            x = fixture(); x["historyDraws"][0].update(change)
            self.assertEqual(analyzer.analyze(x)["status"], "failclosed")

    def test_never_uses_later_candidate_when_earliest_lacks_frame_identity(self):
        x = fixture()
        x["historyDraws"].insert(0, {**x["historyDraws"][0], "startedNanos": 105, "callbackFrameTimeNanos": 99})
        self.assertEqual(analyzer.analyze(x)["status"], "failclosed")

    def test_overlapping_spans_and_history_greater_than_draw_fail(self):
        x = fixture(); x["historyDraws"].append({**x["historyDraws"][0], "frameToken": 12, "startedNanos": 120, "endedNanos": 140})
        self.assertEqual(analyzer.analyze(x)["status"], "failclosed")
        x = fixture(); x["historyDraws"][0].update(startedNanos=100, endedNanos=131)
        self.assertEqual(analyzer.analyze(x)["status"], "failclosed")


if __name__ == "__main__": unittest.main()
