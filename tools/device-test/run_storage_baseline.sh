#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

# Run the storage baseline and the duplicated-PDF-page reproduction on the connected device and keep
# the STORAGE_BASELINE logcat lines. Debug package only; never touches a Release install.
#
#   tools/device-test/run_storage_baseline.sh [TestMethod] [output.jsonl]
#   TestMethod: measureBaseline | measureStrokeBatches | measureCompaction | measurePreviewContention |
#     measureRestore | reproduceIssue129 | reproduceIssue129Variants (default: all)
#
# The logcat lines are collected even when the test run fails, so measurements emitted before the
# failure are kept; the script then exits with Gradle's status. Lines longer than logcat's ~4 KB
# limit arrive as `~<id>:<part>/<parts>:<text>` pieces (see StorageBaselineDeviceTest.emit) and are
# joined back into one JSON object per line here.
set -euo pipefail
cd "$(dirname "$0")/../.."
method="${1:-}"
out="${2:-build/storage-baseline/run-$(date +%Y%m%d-%H%M%S).jsonl}"
class="com.lavacrafter.notes.data.StorageBaselineDeviceTest"
[[ -n "$method" ]] && class="$class#$method"
adb get-state >/dev/null
echo "device: $(adb shell getprop ro.product.model | tr -d '\r')"
adb logcat -c
status=0
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class="$class" || status=$?
mkdir -p "$(dirname "$out")"
adb logcat -d -v raw -s STORAGE_BASELINE:I | tr -d '\r' | sed -e '/^-----/d' -e '/^$/d' | awk '
  /^~[0-9]+:[0-9]+\/[0-9]+:/ {
    match($0, /^~[0-9]+:[0-9]+\/[0-9]+:/)
    split(substr($0, 2, RLENGTH - 2), h, /[:\/]/)
    buf[h[1]] = buf[h[1]] substr($0, RLENGTH + 1)
    if (h[2] + 1 == h[3]) { print buf[h[1]]; delete buf[h[1]] }
    next
  }
  { print }
  END { for (id in buf) printf "{\"kind\":\"truncated-line\",\"id\":%s}\n", id }
' > "$out"
echo "wrote $(wc -l < "$out") lines to $out"
if [[ $status -ne 0 ]]; then
  echo "connectedDebugAndroidTest failed (exit $status); kept the lines emitted before the failure" >&2
fi
exit "$status"
