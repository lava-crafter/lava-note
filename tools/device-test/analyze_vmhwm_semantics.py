#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Offline VmHWM semantics audit. Never an acceptance analyzer or device runner.

android15-6.6 task_mem() reports VmHWM = max(mm->hiwater_rss, VmRSS) from one
snapshot, and mm->hiwater_rss only moves up (update_hiwater_rss uses the
approximate per-CPU read; reset only via clear_refs). From that source the
reported value may fall only while it equals the same-snapshot VmRSS, and a
value that exceeded its VmRSS is a floor for every later sample of the process.
This tool checks those falsifiable predictions over saved raws; it does not
change any existing rejection, clamp values or approve a budget.
"""
import argparse
import hashlib
import json
from pathlib import Path

KERNEL_REFERENCE = "android15-6.6@71955ed4b3385b08298ace8fa609c84dbbba74fe"


def _integer(value):
    return type(value) is int and value >= 0


def _record_lists(data):
    """Every list stored under a 'records' key, in document order."""
    if isinstance(data, dict):
        for key, value in data.items():
            if key == "records" and isinstance(value, list):
                yield value
            else:
                yield from _record_lists(value)
    elif isinstance(data, list):
        for value in data:
            yield from _record_lists(value)


def audit_series(rows):
    """rows: [(rssKb, rssHighWaterKb)] in stored order of one process."""
    below, decreases, floor_violations = [], [], []
    floor = None
    stored_dominated = 0
    for index, (rss, hwm) in enumerate(rows):
        if hwm < rss:
            below.append(index)
        if index:
            prev_rss, prev_hwm = rows[index - 1]
            if hwm < prev_hwm:
                decreases.append({"index": index, "dropKb": prev_hwm - hwm,
                                  "before": {"rssKb": prev_rss, "rssHighWaterKb": prev_hwm},
                                  "after": {"rssKb": rss, "rssHighWaterKb": hwm},
                                  "beforeEqualsRss": prev_hwm == prev_rss,
                                  "afterEqualsRss": hwm == rss})
        if floor is not None and hwm < floor:
            floor_violations.append({"index": index, "rssHighWaterKb": hwm, "floorKb": floor})
        if hwm > rss:
            stored_dominated += 1
            floor = hwm if floor is None else max(floor, hwm)
    refuting = [d for d in decreases if not d["beforeEqualsRss"]]
    return {"samples": len(rows), "hwmEqualsRss": len(rows) - stored_dominated - len(below),
            "hwmAboveRss": stored_dominated, "hwmBelowRssIndexes": below,
            "decreases": decreases, "decreasesWithHwmAboveRssBefore": len(refuting),
            "storedFloorViolations": floor_violations,
            "predictionRefuted": bool(below or refuting or floor_violations)}


def audit_raw(data):
    series = []
    for records in _record_lists(data):
        rows = [(r["rssKb"], r["rssHighWaterKb"]) for r in records if isinstance(r, dict) and
                _integer(r.get("rssKb")) and _integer(r.get("rssHighWaterKb"))]
        if rows:
            series.append(audit_series(rows))
    if not series:
        return None
    identity = {k: data.get(k) for k in ("runId", "processId", "processStartTicks", "methodVersion")
                if isinstance(data, dict) and k in data}
    return {"identity": identity, "series": series}


def run(root, output):
    by_sha = {}
    for path in sorted(Path(root).rglob("*.json")):
        raw = path.read_bytes()
        if b"rssHighWaterKb" not in raw:
            continue
        by_sha.setdefault(hashlib.sha256(raw).hexdigest(), {"paths": [], "bytes": raw})["paths"].append(
            str(path.relative_to(root)))
    files, totals = [], {"rawFiles": 0, "samples": 0, "decreases": 0, "decreasesWithHwmAboveRssBefore": 0,
                         "hwmBelowRss": 0, "storedFloorViolations": 0, "seriesWithHwmAboveRss": 0,
                         "maxDropKb": 0}
    for sha, entry in sorted(by_sha.items()):
        try:
            data = json.loads(entry["bytes"])
        except (UnicodeDecodeError, json.JSONDecodeError):
            continue
        result = audit_raw(data)
        if result is None:
            continue
        totals["rawFiles"] += 1
        for s in result["series"]:
            totals["samples"] += s["samples"]
            totals["decreases"] += len(s["decreases"])
            totals["decreasesWithHwmAboveRssBefore"] += s["decreasesWithHwmAboveRssBefore"]
            totals["hwmBelowRss"] += len(s["hwmBelowRssIndexes"])
            totals["storedFloorViolations"] += len(s["storedFloorViolations"])
            totals["seriesWithHwmAboveRss"] += s["hwmAboveRss"] > 0
            totals["maxDropKb"] = max([totals["maxDropKb"]] + [d["dropKb"] for d in s["decreases"]])
        files.append({"sha256": sha, "paths": entry["paths"], **result})
    report = {"tool": "analyze_vmhwm_semantics", "kernelReference": KERNEL_REFERENCE,
              "scope": "offline-source-semantics-audit;exact-vendor-kernel-unbound;not-acceptance",
              "acceptanceEligible": False, "changesFormalContract": False,
              "predictionRefuted": any(s["predictionRefuted"] for f in files for s in f["series"]),
              "totals": totals, "files": files}
    Path(output).write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", help="directory searched recursively for saved raw JSON")
    parser.add_argument("output")
    report = run(parser.parse_args().root, parser.parse_args().output)
    print(json.dumps({"predictionRefuted": report["predictionRefuted"], **report["totals"]}))


if __name__ == "__main__":
    main()
