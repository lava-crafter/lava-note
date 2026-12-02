#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(git -C "$here" rev-parse --show-toplevel)"
ndk_root="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk}"
ndk="${NDK_VERSION:-30.0.16248370}"
clang="$ndk_root/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android21-clang"
[[ -x "$clang" ]] || { echo "NDK clang not found: $clang" >&2; exit 1; }
if [[ $# -gt 1 ]]; then echo "usage: $0 [new-output-directory]" >&2; exit 2; fi
if [[ $# == 1 ]]; then
  outdir="$1"
  [[ "$outdir" = /* ]] || outdir="$PWD/$outdir"
else
  base="$repo/build/test-artifacts/phase6-real-pressure-helper-offline"
  mkdir -p "$base"
  outdir="$base/$(date -u +%Y%m%dT%H%M%SZ)-$$"
fi
mkdir -p "$(dirname "$outdir")"
mkdir "$outdir" || { echo "refusing existing output directory: $outdir" >&2; exit 1; }
out="$outdir/pressure_helper"
"$clang" -std=c11 -O2 -Wall -Wextra -Werror "$here/pressure_helper.c" -o "$out"
sha256sum "$out" > "$out.sha256"
echo "Built $out and $out.sha256"
