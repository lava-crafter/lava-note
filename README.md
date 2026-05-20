<!--
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->

# lava_note

Lava Note is a Jetpack Compose whiteboard and PDF annotation app focused on low-latency handwriting, stylus prediction, large-document support, and future extensibility.

## Current focus

Primary areas under active development:

- low-latency handwriting
- motion prediction
- large PDF support
- multi-annotation-set PDF workflows
- shape recognition
- scalable rendering architecture

## Requirements

1. Install JDK 17.
2. Install Android SDK with SDK 34+.
3. Configure `local.properties` with `sdk.dir`.
4. Use the Gradle wrapper via `./gradlew`.

## Debug builds

Debug builds should work even if release signing files are missing.

Optional release signing files:

```text
~/.android/release-signing.properties
~/.android/my-release-key.jks
```

These are only required for signed release builds.

## Build commands

### Debug APK

```bash
./gradlew assembleDebug
```

### Release APK

```bash
./gradlew assembleRelease
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Architecture overview

The project is evolving toward separated systems for:

- input collection
- ink rendering
- PDF rendering
- tools
- undo/redo history
- persistence
- performance testing

See:

- `docs/architecture.md`
- `docs/storage-format.md`
- `docs/pdf-annotation-model.md`

## Rendering model

The rendering pipeline is separated into:

```text
PDF/page background
 -> committed strokes
 -> active editing overlay
 -> selection overlay
 -> prediction overlay
```

Predicted strokes are transient and are never written into history or storage.

## PDF support

The long-term PDF model supports:

- large PDF rendering
- cached page/tile rendering
- multiple annotation sets per PDF
- fast annotation layer switching
- future flattened export

## Tool roadmap

Planned or in-progress tools:

- pen
- pencil
- highlighter
- eraser
- lasso select
- shape auto-recognition
- forced shape mode
- ruler
- dashed lines
- tabs
- PDF annotation set switcher

See `docs/tools.md`.

## Performance goals

Target workloads:

- 120Hz stylus devices
- 1000-page PDFs
- 50k+ stroke notes

Performance targets and methodology are documented in:

- `docs/performance.md`
- `docs/testing.md`

## Development notes

- `CanvasScreen` has already moved state, controllers, and UI layers into `canvas/*`; input routing and final coordinator cleanup are still in progress.
- Undo/redo is moving toward a command-based architecture.
- PDF rendering and annotation rendering should remain independent.
- Heavy note payloads should use protobuf-backed storage.

## Documentation index

- `docs/architecture.md`
- `docs/pdf-annotation-model.md`
- `docs/performance.md`
- `docs/tools.md`
- `docs/storage-format.md`
- `docs/testing.md`
