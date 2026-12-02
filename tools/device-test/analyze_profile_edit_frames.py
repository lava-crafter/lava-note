# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Fail-closed attribution of profile edit history work to exact frame metrics.

Diagnostic only: this module deliberately defines no performance budgets or pass gate.
"""
import argparse
import json
from pathlib import Path


def _integer(value, nonnegative=True):
    return type(value) is int and (not nonnegative or value >= 0)


def analyze(report):
    errors = []
    result = {"status": "failclosed", "errors": errors,
              "performanceGateEligible": False, "phase2Complete": False,
              "edits": [], "rawFrames": report.get("rawFrames", []) if isinstance(report, dict) and isinstance(report.get("rawFrames"), list) else []}
    def err(message): errors.append(message)
    if not isinstance(report, dict):
        err("input must be an object")
        return result
    if report.get("measurementVersion") != "profile-edit-frame-warm-calibration-v4": err("unsupported measurementVersion")
    if report.get("initialRasterPolicy") != "current-joint-high-observed-before-input-no-cache-flush": err("invalid initialRasterPolicy")
    if type(report.get("schemaVersion")) is not int or report["schemaVersion"]!=1: err("invalid schemaVersion")
    if report.get("scope")!="single-pane-production-pdf-ink-edit-navigation-descriptive": err("invalid scope")
    if "failure" not in report or report["failure"] is not None: err("workload failure or missing outcome")
    for key in ("edits", "historyDraws", "rawFrames"):
        if not isinstance(report.get(key), list): err(key + " must be an array")
    edits = report.get("edits") if isinstance(report.get("edits"), list) else []
    draws = report.get("historyDraws") if isinstance(report.get("historyDraws"), list) else []
    frames = report.get("rawFrames") if isinstance(report.get("rawFrames"), list) else []
    result["rawEditEvents"]=edits
    result["rawHistoryDrawEvents"]=draws
    for key in ("historyDrawOverflowCount", "overflowCount"):
        if not _integer(report.get(key)) or report[key] != 0: err(key + " must be zero")
    required_draw = ("noteId", "revision", "frameToken", "callbackFrameTimeNanos", "preferredTimelineId", "startedNanos", "endedNanos", "prepareNanos", "renderNanos",
                     "fullCaptureCount", "deltaCaptureCount", "hiddenStrokeIdCount")
    for i, d in enumerate(draws):
        if not isinstance(d, dict): err(f"historyDraw {i} malformed"); continue
        for k in required_draw:
            if not _integer(d.get(k)): err(f"historyDraw {i} invalid {k}")
        if d.get("frameToken")==0 or d.get("noteId")==0: err(f"historyDraw {i} missing owner/traversal identity")
        for k in ("branchId",):
            if type(d.get(k)) is not str or not d[k]: err(f"historyDraw {i} invalid {k}")
        if type(d.get("hardware")) is not bool: err(f"historyDraw {i} invalid hardware")
        if d.get("targetStrokeId") is not None and type(d.get("targetPresent")) is not bool: err(f"historyDraw {i} invalid targetPresent")
        if d.get("targetStrokeId") is None and d.get("targetPresent") is not None: err(f"historyDraw {i} target presence without identity")
        if d.get("hardware") is not True: err(f"historyDraw {i} not hardware")
        for k in ("prepareNanos", "renderNanos"):
            if not _integer(d.get(k)): err(f"historyDraw {i} invalid {k}")
        if _integer(d.get("startedNanos")) and _integer(d.get("endedNanos")) and d["endedNanos"] < d["startedNanos"]: err(f"historyDraw {i} reversed time")
        if all(_integer(d.get(k)) for k in ("startedNanos","endedNanos","prepareNanos","renderNanos")) and d["prepareNanos"]+d["renderNanos"]>d["endedNanos"]-d["startedNanos"]: err(f"historyDraw {i} phase costs exceed span")
        if d.get("targetStrokeId") is not None and not _integer(d.get("targetStrokeId")): err(f"historyDraw {i} invalid targetStrokeId")
    for i, e in enumerate(edits):
        if not isinstance(e, dict): err(f"edit {i} malformed"); continue
        for k in ("noteId", "beforeRevision", "afterRevision", "startedNanos", "endedNanos"):
            if not _integer(e.get(k)): err(f"edit {i} invalid {k}")
        if type(e.get("branchId")) is not str or not e["branchId"]: err(f"edit {i} invalid branchId")
        if e.get("targetRemoved") is not True: err(f"edit {i} targetRemoved must be true")
        if not _integer(e.get("targetStrokeId")): err(f"edit {i} invalid targetStrokeId")
        if _integer(e.get("beforeRevision")) and _integer(e.get("afterRevision")) and e["afterRevision"]<=e["beforeRevision"]: err(f"edit {i} no content revision change")
        if _integer(e.get("startedNanos")) and _integer(e.get("endedNanos")) and e["endedNanos"] < e["startedNanos"]: err(f"edit {i} reversed time")
    # De-duplicate only byte-equivalent metric records at exact (vsync,timeline) identity.
    fmap = {}
    frame_fields = ("intendedVsyncNanos", "actualVsyncNanos", "timelineId", "totalNanos", "drawNanos", "layoutNanos", "syncNanos", "commandNanos", "gpuNanos", "dropped")
    for i, f in enumerate(frames):
        if not isinstance(f, dict): err(f"rawFrame {i} malformed"); continue
        for k in frame_fields:
            v = f.get(k)
            valid = _integer(v) if k != "gpuNanos" else type(v) is int and v >= -1
            if not valid: err(f"rawFrame {i} invalid {k}")
        if f.get("dropped") != 0: err(f"rawFrame {i} dropped")
        if _integer(f.get("intendedVsyncNanos")) and _integer(f.get("timelineId")):
            fmap.setdefault((f["intendedVsyncNanos"], f["timelineId"]), []).append(f)
    if errors: return result
    unique = {}
    for identity, group in fmap.items():
        signatures = {json.dumps(f,sort_keys=True) for f in group}
        if len(signatures) != 1: err("conflicting raw frames for exact identity")
        else: unique[identity] = group[0]
    actual_frames={}
    for identity, frame in unique.items():
        actual_frames.setdefault(frame["actualVsyncNanos"],[]).append((identity,frame))
    draw_identities = {}
    for d in draws:
        identity=d["callbackFrameTimeNanos"]
        draw_identities.setdefault(identity,set()).add(d["frameToken"])
    if any(len(tokens)!=1 for tokens in draw_identities.values()): err("multiple traversal tokens at one frame identity")
    result["rawFrames"] = frames
    for ei, e in enumerate(edits):
        if not isinstance(e, dict): continue
        candidates = []
        for d in draws:
            if not isinstance(d, dict): continue
            if (d.get("noteId") == e.get("noteId") and d.get("branchId") == e.get("branchId") and
                _integer(d.get("startedNanos")) and _integer(e.get("startedNanos")) and d["startedNanos"] >= e["startedNanos"] and
                _integer(d.get("revision")) and _integer(e.get("beforeRevision")) and _integer(e.get("afterRevision")) and
                e["beforeRevision"] < d["revision"] <= e["afterRevision"] and d.get("targetPresent") is False and
                d.get("targetStrokeId") == e.get("targetStrokeId")):
                candidates.append(d)
        if not candidates:
            err(f"edit {ei} has no applicable effective draw"); continue
        d = min(candidates, key=lambda x: x["startedNanos"])
        candidates=actual_frames.get(d["callbackFrameTimeNanos"],[])
        if len(candidates)!=1: err(f"edit {ei} first draw has no unique exact actual-vsync frame"); continue
        identity,f=candidates[0]
        if not f["intendedVsyncNanos"] <= d["callbackFrameTimeNanos"] <= d["startedNanos"]: err(f"edit {ei} frame timestamp after draw"); continue
        spans = []
        for other in draws:
            if isinstance(other, dict) and other.get("callbackFrameTimeNanos") == d["callbackFrameTimeNanos"]:
                if not (_integer(other.get("startedNanos")) and _integer(other.get("endedNanos"))): continue
                spans.append((other["startedNanos"], other["endedNanos"]))
        spans.sort()
        if any(spans[j][1] > spans[j+1][0] for j in range(len(spans)-1)):
            err(f"edit {ei} overlapping history draw spans"); continue
        elapsed = sum(end-start for start, end in spans)
        if elapsed > f.get("drawNanos", -1): err(f"edit {ei} history spans exceed frame draw duration"); continue
        result["edits"].append({"firstIdentity": {"intendedVsyncNanos": identity[0], "timelineId": identity[1], "frameToken": d.get("frameToken")},
            "callbackFrameTimeNanos": d["callbackFrameTimeNanos"], "preferredTimelineId": d["preferredTimelineId"],
            "associationPolicy":"exact unique actual-vsync; callback preferred timeline is not native intended timeline after resync",
            "noteId":d["noteId"],"branchId":d["branchId"],"contentRevision":d["revision"],
            "fullCaptureCount":d["fullCaptureCount"],"deltaCaptureCount":d["deltaCaptureCount"],"hiddenStrokeIdCount":d["hiddenStrokeIdCount"],
            "historyPrepareNanos": d.get("prepareNanos"), "historyRenderNanos": d.get("renderNanos"),
            "outsideHistoryUiRecordingNanos": f["drawNanos"] - elapsed,
            "outsideScope": "Window DRAW_DURATION minus measured history renderer CPU spans; includes unmeasured HistoryCanvasView work; not GPU or total-frame slack",
            "historyDrawElapsedNanos": elapsed,"frameTotalNanos":f["totalNanos"],"frameGpuNanos":f["gpuNanos"]})
    if errors: result["edits"] = []; result["status"] = "failclosed"
    elif not edits or not frames: err("no edit or no valid frame"); result["status"] = "failclosed"
    else: result["status"] = "diagnostic-only"
    return result


def validate_joint_quality(attribution, joint_report):
    """Require the same committed traversal's current ink quality, never a latest gauge."""
    errors=[]
    if attribution.get("status") != "diagnostic-only": return ["edit_attribution_not_valid"]
    if not isinstance(joint_report,dict) or not isinstance(joint_report.get("frames"),list): return ["joint_frames_missing"]
    frames=joint_report["frames"]
    for edit in attribution["edits"]:
        token=edit["firstIdentity"]["frameToken"]
        matches=[f for f in frames if isinstance(f,dict) and type(f.get("frameToken")) is int and f["frameToken"]==token and type(f.get("committedAtNanos")) is int]
        if not matches: errors.append("first_edit_traversal_not_committed"); continue
        panes=[]
        for f in matches:
            for pane in f.get("panes",[]) if isinstance(f.get("panes"),list) else []:
                if not isinstance(pane,dict) or not isinstance(pane.get("identity"),dict): continue
                identity=pane["identity"]
                if (type(identity.get("noteId")) is int and type(identity.get("contentRevision")) is int and
                    identity["noteId"]==edit["noteId"] and identity.get("branchId")==edit["branchId"] and identity["contentRevision"]==edit["contentRevision"]): panes.append(pane)
        if not panes: errors.append("first_edit_quality_content_identity_missing"); continue
        signatures={json.dumps(p,sort_keys=True) for p in panes}
        if len(signatures)!=1: errors.append("conflicting_first_edit_quality"); continue
        layers=panes[0].get("layers")
        inks=[l for l in layers if isinstance(l,dict) and l.get("layer")=="ink"] if isinstance(layers,list) else []
        if len(inks)!=1: errors.append("first_edit_ink_quality_missing"); continue
        ink=inks[0]
        if ink.get("applicability")!="applicable" or ink.get("contentValid") is not True: errors.append("first_edit_ink_content_invalid"); continue
        try:
            import math
            fields=("requiredArea","missingArea","invalidContentArea","highArea")
            if any(type(ink.get(k)) not in (int,float) or not math.isfinite(ink[k]) or ink[k]<0 for k in fields): raise ValueError()
            if ink["requiredArea"]<=0 or ink["missingArea"]!=0 or ink["invalidContentArea"]!=0 or ink["highArea"]<ink["requiredArea"]*.995: errors.append("first_edit_ink_not_clear")
        except (ValueError,OverflowError): errors.append("invalid_first_edit_quality_areas")
    return sorted(set(errors))


def main():
    p = argparse.ArgumentParser(); p.add_argument("input"); p.add_argument("output", nargs="?"); a = p.parse_args()
    try:
        report = json.loads(Path(a.input).read_text(), parse_constant=lambda x: (_ for _ in ()).throw(ValueError("invalid " + x)))
        out = analyze(report)
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        out = analyze(None); out["errors"].append("input error: " + str(exc))
    rendered = json.dumps(out, indent=2, allow_nan=False) + "\n"
    if a.output: Path(a.output).write_text(rendered)
    else: print(rendered, end="")
    raise SystemExit(1 if out["status"] == "failclosed" else 0)


if __name__ == "__main__": main()
