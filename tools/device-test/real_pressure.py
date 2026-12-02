# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Registered, bounded real-pressure experiment. Never synthesizes a trim callback.

The native helper is independently limited to 60s/30 steps. Host loss cannot
leave an unbounded allocator behind. This module never selects a device itself.
"""
import hashlib
import json
import re
import shlex
import time
from pathlib import Path

from capacity_background_phase import frame_full_high
from capacity_pressure_phase import false_completions, own_crash_or_anr

QUESTION = "phase6-real-pressure-v1"
CONTRACT = "phase6-real-pressure-phase-v1"
POLICY = "phase6-real-pressure-policy-v1"
PACKAGE = "com.lavacrafter.notes.profile"


def validate_registration(plan):
    config = plan.get("realPressure")
    slot = plan.get("matrixSlot", {})
    if not isinstance(slot, dict) or plan.get("questionId") != QUESTION or slot.get("phase") != "real-pressure" or \
            slot.get("panes") not in (2, 3) or slot.get("density") != 5000 or \
            not isinstance(config, dict) or config.get("policy") != POLICY or \
            config.get("nonPersonalDevice") is not True or config.get("executionAuthorized") is not True:
        raise ValueError("separately authorized non-personal 2/3-pane real-pressure registration required")
    if not isinstance(config.get("helperPath"), str):
        raise ValueError("registered pressure helper path required")
    path = Path(config["helperPath"])
    if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != config.get("helperSha256"):
        raise ValueError("registered pressure helper missing or changed")
    return config


def process_stat(text):
    """PID, start ticks and state; comm can contain spaces and parentheses."""
    head, sep, tail = text.rpartition(") ")
    parts = tail.split()
    if not sep or len(parts) < 20:
        raise ValueError("invalid /proc stat")
    return int(head.split("(", 1)[0].strip()), parts[19], parts[0]


def helper_events(text, token):
    events = []
    for line in text.splitlines():
        try:
            row = json.loads(line)
        except ValueError:
            continue  # stderr is preserved separately; an incomplete last line is not evidence
        if isinstance(row, dict) and row.get("token") == token:
            events.append(row)
    return events


class RealPressureHost:
    """Collection hook. Starts only on the app's ready event, never retries.

    Uses only a registered helper and identity-bound signals; no pkill/killall,
    settings writes, or operations on Release. close() runs in the case's finally.
    """
    def __init__(self, command, adb, serial, *, config, output, run_id, iteration,
                 pid, start_ticks, clock=time.monotonic):
        self.command, self.adb, self.serial = command, adb, serial
        self.config, self.output = config, Path(output)
        self.output.mkdir(parents=True, exist_ok=True)
        self.run_id, self.iteration = run_id, iteration
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,100}", run_id) or type(iteration) is not int or iteration < 1:
            raise ValueError("restricted real pressure run identity required")
        self.target = pid, str(start_ticks)
        self.clock, self.started = clock, None
        self.token = hashlib.sha256(f"{run_id}:{iteration}:{pid}:{start_ticks}".encode()).hexdigest()[:32]
        self.device_dir = f"/data/local/tmp/phase6-pressure-{self.token}"
        self.exe = self.device_dir + "/pressure_helper"
        self.log = self.device_dir + "/events.jsonl"
        self.helper = None
        self.first_callback = None
        self.done = False
        self.actions = []
        self.state = {"contract": CONTRACT, "policy": POLICY, "runId": run_id, "iteration": iteration,
                      "processId": pid, "processStartTicks": str(start_ticks), "token": self.token,
                      "actions": self.actions, "errors": [], "safetyEvents": [], "helperEvents": [],
                      "helperStopped": False, "crashOrAnr": None, "targetAliveAfter": None}

    def call(self, *args, timeout=8):
        result = self.command(self.adb, self.serial, *args, check=False, timeout=timeout)
        self.actions.append({"args": list(args), "returncode": result.returncode})
        if result.returncode:
            raise RuntimeError(f"pressure command failed: {args[:3]}: {result.stderr[-500:]}")
        return result.stdout.strip()

    def stat(self, pid):
        result = self.command(self.adb, self.serial, "shell", "cat", f"/proc/{pid}/stat", check=False, timeout=5)
        return process_stat(result.stdout) if result.returncode == 0 and result.stdout.strip() else None

    def alive(self):
        if self.helper is None:
            return False
        pid, ticks = self.helper
        stat = self.stat(pid)
        return stat is not None and stat[:2] == (pid, ticks) and stat[2] != "Z"

    def control(self, state, stopped_at=None):
        row = {k: self.state[k] for k in ("contract", "runId", "iteration", "processId", "processStartTicks")}
        row.update(state=state, stoppedAtNanos=stopped_at)
        path = self.output / "control.json"
        path.write_text(json.dumps(row) + "\n")
        remote = f"/sdcard/Android/data/{PACKAGE}/files/real-pressure-control-{self.run_id}-{self.iteration}.json"
        self.call("push", str(path), remote + ".tmp")
        self.call("shell", "mv", remote + ".tmp", remote)

    def start(self):
        self.started = self.clock()  # before any launch, so errors never permit a retry
        self.call("shell", "mkdir", self.device_dir)
        self.call("push", self.config["helperPath"], self.exe)
        actual = self.call("shell", "sha256sum", self.exe).split()[0]
        if actual != self.config["helperSha256"]:
            raise ValueError("device pressure helper SHA mismatch")
        self.call("shell", "chmod", "700", self.exe)
        cmd = f"{shlex.quote(self.exe)} --token {self.token} > {shlex.quote(self.log)} 2>&1 < /dev/null & echo $!"
        pid = int(self.call("shell", "sh", "-c", shlex.quote(cmd)))
        stat = self.stat(pid)
        if stat is None or stat[0] != pid:
            raise RuntimeError("pressure helper exited before identity capture")
        self.helper = pid, stat[1]
        self.state["helperIdentity"] = {"pid": pid, "startTicks": stat[1], "exe": self.exe}
        self.control("started")

    def refresh(self):
        text = self.call("shell", "cat", self.log)
        (self.output / "helper-events.jsonl").write_text(text + "\n")
        self.state["helperEvents"] = helper_events(text, self.token)

    def __call__(self, window):
        if self.done:
            return
        try:
            for event in window.events:
                if event.get("event") == "capacity-real-pressure-ready" and self.started is None:
                    if event.get("action") != "start-real-pressure":
                        raise ValueError("unregistered pressure action")
                    self.start()
                elif event.get("event") == "capacity-real-pressure-callback" and self.started is not None:
                    observed = event.get("trimCallbacks") or {}
                    callbacks = observed.get("callbacks") or []
                    valid_times = [c["atNanos"] for c in callbacks if type(c.get("atNanos")) is int and c["atNanos"] > 0]
                    if not valid_times:
                        raise ValueError("real-pressure callback event has no timestamp")
                    if self.first_callback is None:
                        device_now = float(self.call("shell", "cat", "/proc/uptime").split()[0])
                        self.first_callback = self.clock() - max(0, device_now - min(valid_times)/1e9)
                    self.state.setdefault("callbackObservations", []).append(observed)
                elif event.get("event") == "capacity-real-pressure-abort" and self.started is not None:
                    self.state["safetyEvents"].append("app reported visible coverage loss")
                elif self.started is not None and (event.get("event") == "profile-canvas-performance-failed" or
                        event.get("event") == "capacity-pressure-complete" and event.get("failure") is not None):
                    self.state["safetyEvents"].append("app reported experiment failure")
            if self.started is None:
                return
            stat = self.stat(self.target[0])
            self.state["targetAliveAfter"] = stat is not None and stat[:2] == self.target and stat[2] != "Z"
            if not self.state["targetAliveAfter"]:
                self.state["safetyEvents"].append("measured process exited or changed identity")
            thermal = self.call("shell", "dumpsys", "thermalservice")
            status = re.search(r"Thermal Status:\s*(\d+)", thermal)
            if not status:
                raise RuntimeError("thermal status missing")
            if int(status[1]) >= 2:
                self.state["safetyEvents"].append("Thermal >= 2")
            self.refresh()
            if not self.alive() or self.state["safetyEvents"] or self.clock() - self.started >= 60 or \
                    (self.first_callback is not None and self.clock() - self.first_callback >= 10):
                self.close()
        except Exception as error:
            self.state["errors"].append(repr(error))
            self.close()
        finally:
            self.save()

    def save(self):
        (self.output / "host-evidence.json").write_text(json.dumps(self.state, indent=2) + "\n")

    def close(self):
        if self.done:
            return
        try:
            if self.helper is not None and self.alive():
                pid, ticks = self.helper
                # Check executable as well as PID/startTicks immediately before signaling.
                exe = self.call("shell", "readlink", f"/proc/{pid}/exe")
                current = self.stat(pid)
                if exe != self.exe or current is None or current[:2] != (pid, ticks):
                    raise RuntimeError("helper identity changed; refuse signal")
                self.call("shell", "kill", "-TERM", str(pid))
                # Do not let app recovery start while any pressure mapping is still live.
                until = self.clock() + 3
                while self.alive() and self.clock() < until:
                    time.sleep(.05)
                if self.alive():
                    raise RuntimeError("helper did not exit; no unverified SIGKILL")
            if self.started is not None:
                self.refresh()
                self.state["helperStopped"] = self.helper is not None and not self.alive()
                if self.state["helperStopped"]:
                    uptime = self.call("shell", "cat", "/proc/uptime").split()[0]
                    ends = [e for e in self.state["helperEvents"] if e.get("event") == "end"]
                    stopped_at = ends[-1]["boottimeNs"] if ends else int(float(uptime) * 1e9)
                    self.state["stoppedAtNanos"] = stopped_at
                    self.control("stopped", stopped_at)
                    local = self.output / "helper-events.jsonl"
                    self.call("pull", self.log, str(local))
                    remote_sha = self.call("shell", "sha256sum", self.log).split()[0]
                    if hashlib.sha256(local.read_bytes()).hexdigest() != remote_sha:
                        raise RuntimeError("helper event log preservation SHA mismatch; leave device files")
                    self.state["helperLogSha256"] = remote_sha
                    self.call("shell", "rm", self.exe, self.log)
                    self.call("shell", "rmdir", self.device_dir)
                    self.state["deviceFilesRetired"] = True
            log = self.call("logcat", "-d", "-b", "events", "-v", "brief", "-t", "2000",
                            "am_anr:I", "am_crash:I", "am_kill:I", "lmkd:I", "*:S")
            (self.output / "safety-events.log").write_text(log + "\n")
            self.state["crashOrAnr"] = own_crash_or_anr(log, self.target[0], PACKAGE)
            target = self.stat(self.target[0])
            self.state["targetAliveAfter"] = target is not None and target[:2] == self.target and target[2] != "Z"
        except Exception as error:
            self.state["errors"].append("cleanup: " + repr(error))
        finally:
            self.done = True
            self.save()


def _analyze_real_pressure(raw, phase, host):
    """Fail closed; raw verdicts and earlier runs are never rewritten."""
    problems, failures = [], []
    if not isinstance(phase, dict) or not isinstance(host, dict):
        return {"status": "evidence-insufficient", "problems": ["phase or host evidence missing"], "failures": []}
    for block in (phase, host):
        if block.get("contract") != CONTRACT or any(block.get(k) != raw.get(k) or type(block.get(k)) is not type(raw.get(k))
                for k in ("runId", "iteration", "processId", "processStartTicks",)):
            problems.append("real pressure phase/host binding mismatch")
    if problems:
        return {"status": "evidence-insufficient", "problems": problems, "failures": []}
    if any(phase.get(k) != raw.get(k) for k in ("paneCount", "density")):
        problems.append("raw/phase group mismatch")
    if phase.get("paneCount") not in (2, 3) or phase.get("density") != 5000:
        problems.append("unregistered group")
    if phase.get("failure") or host.get("errors"):
        problems.append("phase/host execution failed")
    trim = phase.get("trimCallbacks") or {}
    if type(trim.get("count")) is not int or type(trim.get("maxRecorded")) is not int or \
            not 0 <= trim["count"] <= trim["maxRecorded"]:
        problems.append("trim callback evidence missing or truncated")
    if host.get("policy") != POLICY or host.get("helperStopped") is not True:
        problems.append("fixed policy or helper termination not proven")
    if host.get("safetyEvents") or host.get("crashOrAnr") or host.get("targetAliveAfter") is False:
        failures.append("safety event, measured process death, crash or ANR")
    if host.get("crashOrAnr") is None or host.get("targetAliveAfter") is None:
        problems.append("host crash/liveness check missing")
    events = host.get("helperEvents") or []
    starts = [e for e in events if e.get("event") == "start"]
    ends = [e for e in events if e.get("event") == "end"]
    if len(starts) != 1 or starts[0].get("oomScoreAdj") != 1000:
        problems.append("helper start with oom adj 1000 not proven")
    if len(ends) != 1:
        problems.append("helper end absent (kill attribution requires device review)")
    helper = host.get("helperIdentity") or {}
    for event in events:
        if event.get("token") != host.get("token") or event.get("pid") != helper.get("pid") or \
                str(event.get("processStartTicks")) != helper.get("startTicks"):
            problems.append("helper event identity mismatch")
    if not helper.get("pid") or not helper.get("startTicks") or not host.get("token"):
        problems.append("helper identity missing")
    if starts and ends:
        end, start = ends[-1], starts[0]
        if end.get("status") not in ("complete", "terminated") or \
                type(end.get("allocatedBytes")) is not int or end.get("mappingsReleasedBytes") != end.get("allocatedBytes"):
            problems.append("helper successful bounded cleanup not proven")
        if end.get("stopReason") not in ("signal", "deadline", "max_steps", "low_mem_available"):
            problems.append("helper stopped because of an execution error")
        times = [e.get("boottimeNs") for e in events]
        if any(type(t) is not int or t <= 0 for t in times) or times != sorted(times):
            problems.append("helper event clock invalid")
        for event in events:
            size = event.get("allocatedBytes")
            if type(size) is not int or not 0 <= size <= 30*64*1024*1024:
                problems.append("helper allocation exceeded fixed bounds or size missing")
            if event.get("event") == "step" and type(event.get("boottimeNs")) is int and \
                    type(start.get("boottimeNs")) is int and event["boottimeNs"]-start["boottimeNs"] > 60_000_000_000:
                problems.append("helper step completed after the fixed deadline")
    callbacks = [c for snapshot in host.get("callbackObservations") or [] for c in snapshot.get("callbacks") or []]
    callback_reached = bool(starts and ends and any(type(c.get("level")) is int and type(c.get("atNanos")) is int and
                           starts[0].get("boottimeNs", 0) <= c["atNanos"] <= ends[-1].get("boottimeNs", 0) for c in callbacks))
    reached = any(e.get("stopReason") == "low_mem_available" and
                  type(e.get("initialMemAvailableBytes")) is int and e["initialMemAvailableBytes"] > 0 and
                  type(e.get("minMemAvailableBytes")) is int and
                  0 <= e["minMemAvailableBytes"] < e["initialMemAvailableBytes"] / 10 for e in ends) or \
        callback_reached
    if not reached:
        problems.append("real pressure threshold/callback was not reached; no automatic escalation")
    experiment = phase.get("experiment") or {}
    if experiment.get("overflowBefore") is None or experiment.get("overflowAfter") != experiment.get("overflowBefore"):
        problems.append("frame evidence overflow or counter missing")
    frames = experiment.get("frames") or []
    visible = (phase.get("setup") or {}).get("visiblePaneCount")
    if not frames or type(visible) is not int or not experiment.get("requestedAtNanos"):
        problems.append("current frames/visible count missing")
    else:
        setup_frame = (phase.get("setup") or {}).get("fullHighFrame")
        def identities(frame):
            return {p["identity"]["ownerId"]: {k: p["identity"].get(k) for k in
                    ("ownerId", "noteId", "branchId", "contentRevision")} for p in (frame or {}).get("panes", [])}
        expected = identities(setup_frame)
        if not frame_full_high(setup_frame, visible, (setup_frame or {}).get("drawnAtNanos")) or \
                (setup_frame or {}).get("committedAtNanos") != phase["setup"].get("fullHighAtNanos"):
            problems.append("initial full HIGH frame missing")
        for frame in frames:
            if frame.get("accepted") is not True or not frame_full_high(frame, visible, experiment["requestedAtNanos"]):
                failures.append("visible clear coverage lost during real pressure")
            if identities(frame) != expected:
                problems.append("pressure frame identity differs from the ready setup")
            if false_completions(frame):
                failures.append("incomplete layer reported complete")
    readings = experiment.get("readings") or []
    if len(readings) < 2:
        problems.append("pressure readings missing")
    for left, right in zip(readings, readings[1:]):
        a, b = left.get("atNanos"), right.get("atNanos")
        if type(a) is not int or type(b) is not int or not 0 < b-a <= 1_500_000_000:
            problems.append("pressure sample timing missing, reversed or gap >1.5s")
    requested, stopped = experiment.get("requestedAtNanos"), host.get("stoppedAtNanos")
    if type(stopped) is not int or experiment.get("stoppedAtNanos") != stopped:
        problems.append("app/host pressure stop binding missing")
    if readings and type(requested) is int and type(stopped) is int:
        first, last = readings[0].get("atNanos"), readings[-1].get("endedAtNanos")
        if type(first) is not int or type(last) is not int or not 0 <= first-requested <= 1_500_000_000 or \
                not 0 <= last-stopped <= 1_500_000_000:
            problems.append("pressure boundary samples missing")
    # Each observed window of up to 3s; missing/bad counters are never treated as zero.
    for i, left in enumerate(readings):
        for right in readings[i+1:]:
            a, b = left.get("atNanos"), right.get("atNanos")
            if type(a) is not int or type(b) is not int or not 0 < b-a <= 3_000_000_000:
                continue
            for get in (lambda r: r.get("allocatorDeniedCount"), lambda r: (r.get("renderAllocation") or {}).get("allocationCount")):
                x, y = get(left), get(right)
                if type(x) is not int or type(y) is not int or x < 0 or y < x:
                    problems.append("busy-loop counters missing or reversed")
                elif y-x > 10:
                    failures.append("busy-loop counter exceeded 10 in an observed <=3s window")
    # A 3s interval can begin BETWEEN samples. A longer enclosing interval with
    # <=10 increments proves the bound; >10 only leaves it unknown unless one of
    # the observed <=3s windows above already proves failure. Never silently pass
    # a burst hidden by the polling grid.
    if type(stopped) is int:
        for i, left in enumerate(readings[:-1]):
            next_at = readings[i+1].get("atNanos")
            if type(next_at) is not int:
                continue
            endpoint = min(stopped, next_at + 3_000_000_000)
            right = next((r for r in readings[i+1:] if type(r.get("atNanos")) is int and r["atNanos"] >= endpoint), readings[-1])
            for get in (lambda r: r.get("allocatorDeniedCount"), lambda r: (r.get("renderAllocation") or {}).get("allocationCount")):
                x, y = get(left), get(right)
                if type(x) is not int or type(y) is not int or x < 0 or y < x:
                    problems.append("busy-loop counters missing or reversed")
                elif y-x > 10:
                    problems.append("sampling cannot bound every continuous 3s busy-loop interval")
    recovery = phase.get("recovery") or {}
    stopped = host.get("stoppedAtNanos")
    high = recovery.get("highAtNanos")
    if type(stopped) is not int or type(high) is not int:
        problems.append("recovery timing missing")
    elif high != (recovery.get("frame") or {}).get("committedAtNanos") or high < stopped or high-stopped > 10_000_000_000 or \
            not frame_full_high(recovery.get("frame"), raw.get("paneCount"), stopped) or false_completions(recovery.get("frame")):
        failures.append("did not recover full HIGH within 10s after helper stopped")
    return {"contract": "phase6-real-pressure-analysis-v1", "status": "fail" if failures else
            "evidence-insufficient" if problems else "pass", "problems": sorted(set(problems)),
            "failures": sorted(set(failures)), "acceptanceEligible": False,
            "scope": "real-pressure experiment only; does not replace ladder or formal matrix"}


def analyze_real_pressure(raw, phase, host):
    try:
        return _analyze_real_pressure(raw, phase, host)
    except (TypeError, ValueError, KeyError, AttributeError) as error:
        return {"status": "evidence-insufficient", "problems": [f"malformed real pressure evidence ({type(error).__name__})"],
                "failures": [], "acceptanceEligible": False}


def load_inputs(path):
    """Offline matrix attachment: never trust a cached 'pass'; re-read all SHA-bound inputs."""
    index = json.loads(Path(path).read_text())
    if index.get("contract") != "phase6-real-pressure-inputs-v1" or not isinstance(index.get("experiments"), list):
        raise ValueError("real-pressure input index contract")
    experiments = []
    for entry in index["experiments"]:
        triple = []
        for key in ("raw", "phase", "host"):
            item = entry[key]
            source = Path(item["path"])
            if not source.is_absolute():
                source = Path(path).resolve().parent / source
            raw = source.read_bytes()
            if hashlib.sha256(raw).hexdigest() != item.get("sha256"):
                raise ValueError(f"real pressure {key} SHA mismatch")
            triple.append(json.loads(raw))
        experiments.append(tuple(triple))
    return experiments


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description="Offline real-pressure evidence analysis; never accesses a device")
    for key in ("raw", "phase", "host", "output"):
        parser.add_argument("--" + key, required=True)
    args = parser.parse_args()
    inputs = {key: Path(getattr(args, key)).read_bytes() for key in ("raw", "phase", "host")}
    report = analyze_real_pressure(*(json.loads(inputs[k]) for k in ("raw", "phase", "host")))
    report["inputs"] = {key: {"path": str(Path(getattr(args, key)).resolve()),
                              "sha256": hashlib.sha256(value).hexdigest()} for key, value in inputs.items()}
    with Path(args.output).open("x") as stream:
        stream.write(json.dumps(report, indent=2) + "\n")
