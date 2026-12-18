#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

# Run the storage baseline and the duplicated-PDF-page reproduction through run.py and keep the
# STORAGE_BASELINE lines of the run's logcat.txt. Debug package only; never touches a Release install.
#
#   tools/device-test/run_storage_baseline.sh [TestMethod] [output.jsonl] [Gradle options...]
#   TestMethod: measureBaseline | measureStrokeBatches | measureCompaction | measurePreviewContention |
#     measureRestore | reproduceIssue129 | reproduceIssue129Variants (default: all)
#   Gradle options are those of deviceAcceptance: -Pserial=<serial> -PnoDeviceSettings=true
#     -PtimeoutMinutes=<n>. They may also come first, which keeps the default method and output.
#
# PROJECT_DIR=<checkout> measures another checkout of this repository, for example the version to
# compare with, using the tools of this one. A relative output path is taken from the current directory.
#
# The lines are extracted even when the run fails, so measurements emitted before the failure are
# kept; the script then exits with Gradle's status.
set -euo pipefail
tools="$(cd "$(dirname "$0")" && pwd)"
project="$(cd "${PROJECT_DIR:-$tools/../..}" && pwd)"
# The positional arguments end at the first option, so Gradle options alone keep both defaults.
method=""
out=""
if [[ $# -gt 0 && "$1" != -* ]]; then method="$1"; shift; fi
if [[ $# -gt 0 && "$1" != -* ]]; then out="$1"; shift; fi
out="$(realpath -m "${out:-$project/build/storage-baseline/run-$(date +%Y%m%d-%H%M%S).jsonl}")"
class="com.lavacrafter.notes.data.StorageBaselineDeviceTest"
[[ -n "$method" ]] && class="$class#$method"
console="$(mktemp)"
trap 'rm -f "$console"' EXIT
status=0
(cd "$project" && ./gradlew deviceAcceptance -Psuite="$class" "$@") | tee "$console" || status=$?
artifacts="$(sed -n 's/^Artifacts: //p' "$console" | tail -n 1)"
if [[ -z "$artifacts" ]]; then
  echo "run.py reported no artifact directory, nothing was measured" >&2
  exit $(( status ? status : 1 ))
fi
extracted=0
python3 "$tools/storage_baseline_log.py" "$artifacts/logcat.txt" "$out" || extracted=$?
if [[ $status -ne 0 ]]; then
  echo "deviceAcceptance failed (exit $status); kept the lines emitted before the failure" >&2
  exit "$status"
fi
exit "$extracted"
