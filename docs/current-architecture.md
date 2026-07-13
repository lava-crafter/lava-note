# Current Architecture

This document describes the implemented architecture. Historical files under
`docs/` may explain why a subsystem exists, but this file and the production
code are the source of truth for current ownership.

## Application shell

The project currently ships as one Android `:app` module. `MainActivity` starts
AndroidX Ink and hosts the Compose application. Root navigation has three
destinations:

```text
home -> settings
home -> workspace -> canvas or math page per pane
```

Dependencies are assembled manually. There is no Hilt or Koin container.

## Library metadata

Room owns folder and note metadata through `AppDatabase` and `NoteDao`. This
includes title, folder, deletion state, preview path, and legacy/default canvas
dimensions. Heavy note content is not stored in Room.

DataStore-backed `AppPreferences` owns app preferences, brush settings, toolbar
configuration, and the remembered workspace back action.

## Workspace

`WorkspaceController` is the tab, pane, split-layout, focus, and per-pane view
state state machine. `WorkspaceViewModel` publishes controller state and handles
Android-facing concerns such as note title loading and saved preferences.

`WorkspaceScreen` hosts one active canvas or math page per visible pane. Retained
document state owns document data, load coordination, and history coordination;
retained pane state owns viewport and other pane-local UI state.

## Canvas runtime

`CanvasScreen` is the Compose coordinator. It creates or connects these major
boundaries:

- `CanvasSession` for document, persistence, history, viewport, page, branch,
  image, math, PDF, selection, brush, and input controllers.
- `CanvasSurfaceLayer` for Android drawing views and low-latency input overlays.
- `CanvasOverlayLayer` and toolbar/dialog layers for Compose chrome.
- `CanvasDocumentLoadCoordinator` for retained/shared loading.
- `CanvasLifecyclePersistenceBridge` for pause, stop, back, and disposal flushes.

High-frequency stylus and viewport state is mutable session state by design. It
must not be converted to a Flow emission per pointer sample.

## Note storage ownership

Room stores metadata. `NoteContentFileStore` owns note-local paths. The current
layout is:

```text
notes/<noteId>/
  branches.bin
  page_id_allocator.bin
  page_defaults.bin
  preview.png
  math/
    math_snapshot.bin
  pdf/
  images/
  branches/<branchId>/
    snapshot.bin
    operation.bin
    page_content.bin
    image_objects.bin
    note_math_embeds.bin
```

Ownership rules:

- Branch metadata is note-level.
- Ordered note pages, strokes, image placements, and note-page math embeds are
  branch-owned.
- Math workspaces and math workspace pages are note-owned shared source data.
- PDF and image binaries are immutable note-owned assets referenced by branches.
- Page IDs are stable within a note; page indexes are current visual order only.
- `BranchContentMutationCoordinator` reconciles branch snapshots. Page metadata
  is the visibility commit point for multi-file page mutations.

`NoteContentRepository` implements the broad compatibility-facing
`DocumentSource` API and coordinates the smaller stores. New persistence work
should be added to a focused store or service rather than directly expanding the
repository.

## Rendering

The visible canvas is layered as:

```text
page/PDF background
-> committed history tiles
-> math and image content
-> active ink/handoff overlays
-> selection and prediction overlays
```

`HistoryCanvasView` adapts Android View drawing and scheduling to
`InkHistoryRenderer`. `TiledInkHistoryRenderer` owns committed ink tile caching
and prefetch. `PdfRenderCoordinator` owns asynchronous PDF rendering and
multi-quality bitmap caches. Predicted strokes are transient and never enter
history or storage.

## Dependency direction

New code should follow this direction:

```text
Compose/UI -> session or controller -> storage/rendering API -> implementation
```

Storage code must not reach into Compose state. Rendering policy should remain
independent from navigation and screen state. Android `Uri` handling belongs at
asset import/export boundaries rather than general document APIs.

## Refactoring rules

1. Preserve the current on-disk format unless a migration or destructive reset
   is explicitly planned.
2. Do not combine package moves, behavior changes, and performance changes in
   one change.
3. Characterize renderer behavior before extracting cache or scheduling code.
4. Keep controllers testable without Compose where practical.
5. Keep Compose at the application and feature UI edge.
