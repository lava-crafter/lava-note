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

Lava Note is a Jetpack Compose note app for handwriting, PDF annotation, math editing, and large-document navigation.

## Requirements

Android 7.0 (API 24) or newer is required to run the app. Builds use compileSdk and targetSdk 37.

1. JDK 17
2. Android SDK 37
3. `local.properties` with `sdk.dir`
4. Gradle wrapper: `./gradlew`

## Build

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

Debug APK:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Release signing is optional; the app still builds without the files under `~/.android/`.

Builds also require the sibling `../lava_plugin_api` checkout. The **Math Plugin PoC**
Debug launcher entry uses an independently installed `lava_math_plugin` APK for batched
math computation while keeping input and drawing in this app. It uses an isolated test
document; the existing math workspace has not been migrated. See
`docs/ARCHITECTURE_AND_MIGRATION_PLAN.md` and the plugin repository's `plan/`.

## Current scope

- low-latency ink input with prediction
- PDF import and annotation
- floating toolbar customization
- shape recognition
- math page / math editor
- branch-based note storage

## Rendering model

Simplified persistent and transient layer order:

```text
page/PDF background
 -> image and math content
 -> committed strokes
 -> active ink/handoff overlay
 -> selection overlay
 -> prediction overlay
```

Predicted strokes are transient and are never written into storage.

## Current code layout

The app is still a single `:app` module, but most code already lives in separated packages under:

- `canvas/*`
- `data/*`
- `math/*`
- `shape/*`
- `ui/toolbar/*`
- `ui/system/*`

See `docs/current-architecture.md` for the implemented architecture and `storage.md`
for storage lifecycle notes.

## Tooling

Current toolbar actions include:

- pen
- highlighter
- eraser
- lasso
- shapes
- add page
- PDF import
- math page
- math editor
- undo / redo

See `docs/tools.md`.

## Performance

Target workloads:

- 120Hz stylus devices
- 1000-page PDFs
- 50k+ stroke notes

See `docs/performance.md` and `docs/testing.md`.

## Notes

- `CanvasScreen` is still the main coordinator, but canvas state and layers are already split out.
- Current storage uses branch-local `page_content.bin`, stroke/image/math-embed branch payloads, note-owned math workspace data, `branches.bin`, `preview.png`, `pdf/`, and `images/`.
- PDF rendering and annotation rendering should stay independent.

## Documentation index

- `docs/README.md`
- `docs/current-architecture.md`
- `docs/storage-format.md`
- `docs/pdf-rendering.md`
- `docs/tools.md`
- `docs/performance.md`
- `docs/testing.md`
- `docs/test-guide.md`
- `docs/ui-semantic-naming.md`
- `manual/README.md`
- `storage.md`
