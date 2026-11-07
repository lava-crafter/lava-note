#!/usr/bin/env bash
# Issue #141 PR1: run the storage baseline / #129 reproduction on the connected device and keep
# the STORAGE_BASELINE logcat lines. Debug package only; never touches a Release install.
#
#   tools/device-test/run_storage_baseline.sh [TestMethod] [output.jsonl]
#   TestMethod: measureBaseline | reproduceIssue129 | reproduceIssue129Variants (default: all)
set -euo pipefail
cd "$(dirname "$0")/../.."
method="${1:-}"
out="${2:-docs/storage-baseline/run-$(date +%Y%m%d-%H%M%S).jsonl}"
class="com.lavacrafter.notes.data.StorageBaselineDeviceTest"
[[ -n "$method" ]] && class="$class#$method"
adb get-state >/dev/null
echo "device: $(adb shell getprop ro.product.model | tr -d '\r')"
adb logcat -c
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class="$class"
mkdir -p "$(dirname "$out")"
adb logcat -d -s STORAGE_BASELINE | sed -e 's/^.*STORAGE_BASELINE: //' -e '/^-----/d' > "$out"
echo "wrote $(wc -l < "$out") lines to $out"
