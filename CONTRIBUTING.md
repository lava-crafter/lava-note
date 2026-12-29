# Contributing to Lava Note

Thanks for your interest in Lava Note. This guide covers how to build the
project, how to test a change, what belongs in the repository, and the
conventions a pull request is expected to follow.

## Getting started

You need:

1. JDK 17
2. Android SDK Platform 37.2 (`platforms;android-37.2`), with platform-tools (`adb`) on `PATH`
3. Python 3 (`python3`), used by the verification and device-test tasks
4. `local.properties` with `sdk.dir`
5. A checkout of [lava_plugin_api](https://github.com/Eric-1029/lava_plugin_api)
   next to this repository (`../lava_plugin_api`); the build includes it:

   ```sh
   git clone https://github.com/Eric-1029/lava_plugin_api.git ../lava_plugin_api
   ```

Build with the Gradle wrapper:

```sh
./gradlew assembleDebug
```

Release signing is optional: without signing files the release build is
produced unsigned.

Start with [docs/current-architecture.md](docs/current-architecture.md) before
changing anything structural. The other files in [docs/](docs/) describe the
storage format, PDF rendering and the ink and math implementations.

## Before you open a pull request

Run the fast checks. They need no device:

```sh
./gradlew verifyFast verifyReleaseIsolation
```

- `verifyFast` runs the debug unit tests and the `:sync` module's tests,
  compiles the instrumentation tests and builds the debug APK.
- `verifyReleaseIsolation` builds the release and profile APKs and checks
  that no debug-only diagnostics, test tags or test-artifact code ended up in
  either. It works with signed and unsigned release builds.
- `verifyLicenses` runs as part of both, and of every release build. It fails
  when a shipped dependency has no entry in
  `app/src/main/assets/licenses/components.json`, which the app shows under
  Settings, About. Add the entry and the license text with the dependency.

`./gradlew verifyStatic` runs lint on `:app` and `:sync`. The project still carries existing lint
debt, so compare against `main` and fix only what your change introduces.

### Device tests

If your change touches input, rendering, storage or anything on the canvas,
also run the device tests. With one connected device (`adb devices`) no
device option is needed. With more than one, choose the device per task:
`connectedDebugAndroidTest` reads the `ANDROID_SERIAL` environment variable,
and the other device tasks (`deviceAcceptance`, `deviceGuidedStylus`, the
`profile*` tasks) take `-Pserial=<serial>`.

```sh
ANDROID_SERIAL=<serial> ./gradlew connectedDebugAndroidTest
./gradlew deviceAcceptance -Psuite=smoke -Pserial=<serial>
./gradlew deviceAcceptance -Psuite=all -Pserial=<serial>
./gradlew deviceAcceptance -Psuite=landscape -Pserial=<serial>
./gradlew deviceAcceptance -Psuite=recovery -Pserial=<serial>
```

The device tasks in this section install and drive only the debug package
`com.lavacrafter.notes.debug` and **clear its data** (the `profile*` tasks
below do the same to `com.lavacrafter.notes.profile`). They clear it once,
before the suite: `-Psuite=task-draft-recovery` and the other suites that stop
the process keep it between their steps on purpose.
Do not keep notes you care about in the debug or profile builds. The release
packages of Lava Note and Lava Connect are never touched: the runner refuses
every command that names one of them, except reading its version and install time.

`-Psuite` also accepts fully qualified instrumentation test classes, joined by
commas, and `-Porientation=landscape` runs a suite in landscape.

To keep the device awake and in a fixed orientation, the device tasks change
some device settings and restore them afterwards. `-PnoDeviceSettings=true`
leaves every setting alone, for remote device labs that block such commands.
`-PtimeoutMinutes=<n>` stops an instrumentation run that takes longer and
records it as failed.

For storage changes, `-Psuite=storage-smoke` writes notes through the real app
and checks them again in a new process. `-Psuite=storage-upgrade` does the same
across an upgrade: an older debug build writes the notes, and this build reads
them. Build the older version's debug APKs first (for example in a separate
`git worktree`) and pass them with
`-PupgradeFromAppApk=<app-debug.apk> -PupgradeFromTestApk=<app-debug-androidTest.apk>`,
either absolute or relative to the directory you run Gradle from.

For changes to the sync state store (`data/sync/`), `-Psuite=sync-state-restart` stops the
app in the middle of a transaction and checks in a new process that only what was committed is
there.

For changes to the connection with Lava Connect (`connect/`, the sync services and their
permission), build a debug APK of Lava Connect on the same computer, so that both apps carry the
same debug signature, and run:

```sh
./gradlew deviceAcceptance -Psuite=connect-contract -PconnectApk=<lava-connect-debug.apk> -Pserial=<serial>
```

It installs, updates and removes the two debug apps in different orders and checks each time that
both hold the shared permission and that Lava Note can call Lava Connect. **It uninstalls the debug
build of Lava Connect, which loses its paired devices.** With any other suite of
`deviceAcceptance`, `-PconnectApk` installs that APK next to the app and keeps its data.

`-PpeerSerial=<serial>` runs a suite of `tools/device-test/pair_run.py`, or test classes, on
two devices at once. `-Pserial` is role `a` and `-PpeerSerial` role `b`; a test reads its role from
the instrumentation argument `pairRole`, and skips itself without one. The suite `pair-selftest`
checks the runner itself:

```sh
./gradlew deviceAcceptance -Psuite=pair-selftest -Pserial=<serial> -PpeerSerial=<serial>
```

Unlock both screens first: such a run changes no device setting and wakes no screen. It clears the
data of the Lava Note debug build on both devices and never that of Lava Connect.
`-PtimeoutMinutes` limits the whole run, by default to 30 minutes. `report.json` covers both
devices; the files of each are in `a/` and `b/`.

For database schema changes, `-Psuite=task-phase3-upgrade` upgrades a version 9
database to the current schema and checks it again in a new process.

For changes to stylus input, prediction or stroke hand-off, also run the
guided stylus check. It opens a test note and asks you to write and report
what you saw:

```sh
./gradlew deviceGuidedStylus -Pserial=<serial>
```

`deviceAcceptance`, `deviceGuidedStylus` and the `profile*` tasks write their
results to `build/test-artifacts/<UTC-run-id>/`. Start with `report.json`, then
`instrumentation.txt` and `logcat.txt`. `connectedDebugAndroidTest` writes the
standard Android Gradle plugin report to `app/build/reports/androidTests/`.
These files stay local; do not commit them.

### Performance

`profileBaseline`, `profilePerformance` and `profileCanvasPerformance` run the
release-like profile workloads. Only compare reports from the same device,
variant, orientation, refresh rate and thermal state. For
`profileCanvasPerformance` reports, "the same device" means the same physical
unit on the same OS build: the comparison checks the device serial and build
fingerprint.

```sh
python3 tools/device-test/compare_profile_performance.py \
  --baseline build/test-artifacts/<baseline>/report.json \
  --candidate build/test-artifacts/<candidate>/report.json
```

If a pull request claims a performance change, describe the device and the
workload in the pull request. Do not commit the reports.

## What belongs in the repository

The repository holds the product and the tools to build and verify it. Keep
everything else local.

- **Documentation**: `docs/` holds architecture and format documentation that
  stays true of the current code. Plans, task lists, investigation notes,
  review records and device-run results stay out of the repository. Put the
  reasoning a reviewer needs in the pull request description.
- **Scripts**: only reusable test and performance tooling that anyone can run,
  such as the scripts behind the Gradle tasks above. Scripts written for one
  investigation or one measurement stay local.
- **Test data**: generate large fixtures (PDFs, stroke documents) when the test
  runs. Do not commit large binary fixtures, recorded traces or raw device
  data.
- **Device details**: do not hard-code device serial numbers, lab names or
  similar identifiers. Take the device from a task option, an environment
  variable or a command-line argument.
- **Build output**: never commit anything under `build/`, APKs, logs or
  temporary files. `.gitignore` covers the common cases.
- **Code comments**: explain the code itself. Do not point comments at
  documents or sections that only exist outside the repository.

## Code conventions

### UI test tags

Compose UI tests select elements by stable `testTag` values.

1. Use test tags for structural and action identity. Do not select by shape,
   colour, layout position or localized text.
2. Use kebab-case. Screen roots are `<screen>-root`; actions are
   `<screen>-action-<verb>[-<object>]`.
3. Entity instances are `<entity>[-<part>]:<stable-id>`, for example
   `workspace-tab:<id>`, `workspace-tab-close:<id>` or `folder-item:<id>`.
   The entity name must be unique across the app. For a new entity that
   appears on only one screen, prefer a screen prefix, as in
   `home-folder-card:<id>`.
4. Put the tag on the element that owns the callback, not on a decorative
   child icon.
5. A test tag does not replace accessibility. Keep `contentDescription`, role,
   state and the standard Compose semantics correct.
6. Debug builds expose tags through `automationTag`; release builds keep the
   API but erase the tags. Tests must not depend on release-only behaviour.
7. A tag on a long-press or drag action does not make that action
   discoverable to users.
8. Tags belong at the Compose presentation boundary. Do not add them to
   renderer, pointer-sample, persistence or storage objects.

Current prefixes:

| Surface | Root | Examples |
| --- | --- | --- |
| App navigation | `app-nav-rail`, `app-nav-bar` | `app-nav-recent`, `app-nav-settings` |
| Recent | `recent-root` | |
| Home | `home-root` | `home-action-new-note`, `home-folder-card:<id>` |
| Settings | `settings-root` | `settings-action-theme-mode` |
| Canvas | `canvas-toolbar`, `canvas-surface` | `canvas-action-undo` |
| Workspace | `workspace-root` | `workspace-tab:<id>`, `workspace-action-collapse-tabs` |
| Reading | `reading-surface` | `reading-action-exit`, `reading-action-jump-to-page` |

Renaming a tag means updating the tests that use it in the same change.

### Buttons

New code uses `LavaButton` for text buttons and `LavaIconButton` or
`LavaSelectableIconButton` for icon buttons, not Material's `Button`,
`FilledTonalButton`, `OutlinedButton` or `TextButton` directly. The Lava
buttons share one press feedback and follow the chosen shape style.

## Commits and pull requests

- Keep a pull request to one topic, and link the issue it addresses.
- Write commit messages that say what changed and why.
- Commit with an email address you are happy to publish. GitHub's
  `ID+username@users.noreply.github.com` address works well.

## License of contributions

Lava Note is licensed under the [Apache License, Version 2.0](LICENSE).
By submitting a pull request, patch or other contribution, you agree that it
is licensed under the same license, as described in section 5 of the Apache
License. You keep the copyright on what you write.

Only submit work you wrote yourself or have the right to submit. If a change
includes code from another project, say so in the pull request and keep that
code's original copyright and license notices.

## File headers

Every source file (`.kt`, `.kts`, `.gradle`, `.py`, `.sh`, `.xml`) starts
with an SPDX header:

```kotlin
// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0
```

Python and shell scripts use `#` comments, after the shebang line. XML files
use `<!-- -->` comments, after the `<?xml ...?>` declaration.

To add missing headers, or to check that none are missing:

```sh
python3 tools/license_headers.py --fix
python3 tools/license_headers.py --check
```

## Authors

If this is your first substantial contribution, add yourself to
[AUTHORS](AUTHORS) in the same pull request.
