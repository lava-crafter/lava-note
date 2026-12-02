# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Versioned, future-only closed measurement. No smoothing or budget deductions."""

POLICY = "stable-v1"
CONTRACT = "phase6-closed-stability-v1"
REVISION = "phase41c-lifecycle-stable-closed-v1"
PURGEABLE_ACCOUNTING = "included-no-deduction-v1"
INTERVAL = 250_000_000
WINDOW = 1_000_000_000
MAX_WAIT = 5_000_000_000
MAX_LATENESS = 125_000_000
METRICS = {"nativeHeapAllocatedBytes": 4 * 1024 * 1024, "pssKb": 4096, "graphicsKb": 4096}


def _int(value, minimum=0):
    return type(value) is int and value >= minimum


def resources_closed(row):
    a, life = row.get("allocator"), row.get("allocationLifetime")
    return (isinstance(a, dict) and isinstance(life, dict) and
            row.get("accountingCoherent") is True and row.get("collectionWindowStable") is True and
            all(type(a.get(k)) is int and a[k] == 0 for k in ("grantedBytes", "retiredBytes", "leaseCount")) and
            all(type(life.get(k)) is int and life[k] == 0 for k in ("actualAllocatedBytes", "delayedRetirementBytes")) and
            _int(life.get("allocationCount")) and _int(life.get("physicalReleaseCount")) and
            life["allocationCount"] == life["physicalReleaseCount"] and
            all(type(row.get(k)) is int and row[k] == 0 for k in
                ("pendingPersistenceJobs", "persistenceFailureEvents", "persistenceCancellationEvents", "measurementOverflowCount")) and
            _int(a.get("generation")) and type(row.get("accountingAfterGeneration")) is int and
            a["generation"] == row["accountingAfterGeneration"] and
            _int(row.get("accountingSnapshotAttempts"), 1) and row["accountingSnapshotAttempts"] <= 8)


def audit_closed_stability(data):
    """Recompute first qualifying windows from full raw rows, never trust app's stable flag.

    Returns (reasons, selected_rows); any missing/invalid cycle prevents endpoint selection.
    Identity/content/absolute budgets and legacy immediate checkpoints remain the parent
    analyzer's responsibility. Stable rows themselves retain full resource/accounting data.
    """
    errors, selected = [], []

    def need(ok, message):
        if not ok:
            errors.append("evidenceInsufficient: closed stability " + message)

    need(data.get("closedMeasurementPolicy") == POLICY and data.get("closedStabilityContract") == CONTRACT and
         data.get("acceptanceRevision") == REVISION and
         data.get("hwuiPurgeableAccounting") == PURGEABLE_ACCOUNTING and
         type(data.get("purgeableDeductedBytes")) is int and data["purgeableDeductedBytes"] == 0,
         "version/accounting mismatch")
    final = data.get("closedStabilityFinal")
    captures = final.get("captures") if isinstance(final, dict) else None
    need(isinstance(final, dict) and final.get("contract") == CONTRACT and isinstance(captures, list), "final missing")
    if not isinstance(captures, list):
        return errors, []
    need([c.get("cycle") if isinstance(c, dict) else None for c in captures] == list(range(-2, 30)) and
         all(isinstance(c, dict) and type(c.get("cycle")) is int for c in captures), "32 ordered captures required")
    records = data.get("records")
    if not isinstance(records, list):
        return errors + ["evidenceInsufficient: closed stability records missing"], []
    rows = [r for r in records if isinstance(r, dict) and r.get("kind") == "closed-stability-sample"]
    need(all(type(r.get("cycle")) is int and r["cycle"] in range(-2, 30) and r.get("stage") == "closed" for r in rows),
         "sample cycle/stage")
    for capture in captures:
        if not isinstance(capture, dict) or type(capture.get("cycle")) is not int:
            continue
        cycle = capture["cycle"]
        cycle_errors = len(errors)
        checkpoints = [r for r in records if isinstance(r, dict) and r.get("kind") == "checkpoint" and
                       r.get("cycle") == cycle and r.get("stage") == "closed"]
        samples = [r for r in rows if r.get("cycle") == cycle]
        need(len(checkpoints) == 1 and 5 <= len(samples) <= 21, f"cycle {cycle} checkpoint/sample count")
        if len(checkpoints) != 1 or not samples:
            continue
        immediate = checkpoints[0]
        checkpoint_index = next(i for i, r in enumerate(records) if r is immediate)
        sample_indexes = [i for i, r in enumerate(records) if isinstance(r, dict) and
                          r.get("kind") == "closed-stability-sample" and r.get("cycle") == cycle]
        next_window = next((i for i in range(checkpoint_index + 1, len(records))
                            if isinstance(records[i], dict) and records[i].get("cycle") != cycle), len(records))
        need(all(checkpoint_index < i < next_window for i in sample_indexes), f"cycle {cycle} record window")
        close, start, end = (capture.get(k) for k in ("closeRequestedAtNanos", "startedAtNanos", "endedAtNanos"))
        immediate_start, immediate_end = (immediate.get(k) for k in ("collectionStartedAtNanos", "collectionEndedAtNanos"))
        times_valid = all(_int(t, 1) for t in (close, start, end, immediate_start, immediate_end))
        need(times_valid and close <= immediate_start <= immediate_end <= start <= end <= close + MAX_WAIT,
             f"cycle {cycle} close/hold interval")
        need(type(immediate.get("closeRequestedAtNanos")) is int and immediate.get("closeRequestedAtNanos") == close,
             f"cycle {cycle} immediate binding")
        need(type(capture.get("sampleCount")) is int and capture["sampleCount"] == len(samples) and
             capture.get("stable") is True and capture.get("failureReason") is None,
             f"cycle {cycle} result/count")
        need(times_valid and type(capture.get("deadlineAtNanos")) is int and capture["deadlineAtNanos"] == close + MAX_WAIT,
             f"cycle {cycle} deadline")
        if not times_valid:
            continue
        first_match = None
        for seq, row in enumerate(samples):
            rs, re, at = (row.get(k) for k in ("collectionStartedAtNanos", "collectionEndedAtNanos", "atNanos"))
            good_times = all(_int(t, 1) for t in (rs, re, at))
            target = start + seq * INTERVAL
            need(type(row.get("stabilitySequence")) is int and row["stabilitySequence"] == seq and
                 type(row.get("closeRequestedAtNanos")) is int and row["closeRequestedAtNanos"] == close,
                 f"cycle {cycle} sample {seq} binding")
            need(good_times and target <= rs <= target + MAX_LATENESS and
                 rs <= at <= re <= end and re <= close + MAX_WAIT and re - rs <= INTERVAL,
                 f"cycle {cycle} sample {seq} timing")
            if seq:
                previous = samples[seq - 1].get("collectionEndedAtNanos")
                need(good_times and _int(previous, 1) and rs > previous, f"cycle {cycle} sample {seq} overlap")
            need(resources_closed(row), f"cycle {cycle} sample {seq} resources/accounting")
            good_metrics = all(_int(row.get(k), 0 if k == "graphicsKb" else 1) for k in METRICS)
            need(good_metrics, f"cycle {cycle} sample {seq} memory values")
            if good_times and good_metrics:
                candidates = [j for j in range(seq + 1) if _int(samples[j].get("collectionEndedAtNanos"), 1) and
                              re - samples[j]["collectionEndedAtNanos"] >= WINDOW]
                if candidates:
                    first = candidates[-1]
                    window = samples[first:seq + 1]
                    if len(window) >= 5 and all(all(_int(r.get(k), 0 if k == "graphicsKb" else 1) for r in window) and
                                               max(r[k] for r in window) - min(r[k] for r in window) <= limit
                                               for k, limit in METRICS.items()):
                        if first_match is None:
                            first_match = (first, seq)
        need(first_match is not None and first_match[1] == len(samples) - 1 and
             type(capture.get("windowFirstSequence")) is int and type(capture.get("selectedSequence")) is int and
             first_match == (capture.get("windowFirstSequence"), capture.get("selectedSequence")),
             f"cycle {cycle} first qualifying window/selection")
        if len(errors) == cycle_errors:
            selected.append(samples[-1])
    return errors, selected if not errors else []
