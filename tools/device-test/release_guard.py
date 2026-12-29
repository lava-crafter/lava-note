# SPDX-FileCopyrightText: 2026 The Lava Note Authors
# SPDX-License-Identifier: Apache-2.0

"""Refuse any device command that names a Release package before it is sent.

The user's own device keeps important data in Release `com.lavacrafter.notes`, and in Release
`com.lavacrafter.connect` (Lava Connect) its paired devices; Profile (`.profile`) and Debug
(`.debug`, `.debug.test`) packages are the only allowed targets.
Package presence/metadata queries stay allowed because the Release `lastUpdateTime` must
still be checked before and after each run. An APK's package cannot be read from argv, so
`install` only rejects APK names that say "release"; drivers verify frozen Profile APK SHAs.
"""
import re

RELEASE_PACKAGE = "com.lavacrafter.notes"
RELEASE_PACKAGES = (RELEASE_PACKAGE, "com.lavacrafter.connect")
_ANY_RELEASE = "(?:" + "|".join(map(re.escape, RELEASE_PACKAGES)) + ")"
# `.profile`, `.debug` and Kotlin class names continue with "." or a word character.
_RELEASE_NAME = re.compile(rf"(?<![\w.]){_ANY_RELEASE}(?![\w.])")
_READ_ONLY_METADATA = (
    re.compile(rf"pm list packages(?: -[A-Za-z]+)*(?: {_ANY_RELEASE})?"),
    re.compile(rf"dumpsys package {_ANY_RELEASE}"),
)


class ReleasePackageRefused(RuntimeError):
    pass


def _device_args(argv):
    """Arguments after `adb [-s serial]`; non-adb commands (aapt2, git, trace_processor) pass through."""
    argv = [str(value) for value in argv]
    if not argv or not re.search(r"(?:^|/)adb(?:\.exe)?$", argv[0]):
        return None
    rest = argv[1:]
    while rest[:1] in (["-s"], ["-t"], ["-H"], ["-P"]) and len(rest) >= 2:
        rest = rest[2:]
    return rest


def release_refusal(argv):
    """The reason this command would touch a Release package, or None when it may be sent."""
    rest = _device_args(argv)
    if rest is None:
        return None
    joined = " ".join(rest)
    if rest[:1] == ["shell"]:
        script = " ".join(rest[1:]).strip()
        if any(pattern.fullmatch(script) for pattern in _READ_ONLY_METADATA):
            return None
    if match := _RELEASE_NAME.search(joined):
        return f"command names Release package {match[0]}"
    if any(value in ("install", "install-multiple", "install-multi-package") for value in rest) and \
            any(value.lower().endswith(".apk") and "release" in value.lower().rsplit("/", 1)[-1] for value in rest):
        return "command installs an APK named as a Release build"
    return None


def require_not_release(argv):
    reason = release_refusal(argv)
    if reason is not None:
        raise ReleasePackageRefused(f"{reason}; refused before sending: {' '.join(map(str, argv))}")
