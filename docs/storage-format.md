# Storage Format

This document describes the current on-disk storage layout and the nearby target shape.

## Current layers

```text
Room metadata
 -> note-local files
 -> protobuf / kotlinx.serialization payloads
```

Room currently stores note/folder metadata. Heavy note content stays in the note directory owned by `NoteContentFileStore`.

## Current note directory layout

```text
notes/<noteId>/
  branches.bin
  page_content.bin
  math_snapshot.bin
  preview.png
  pdf/
  images/
  branches/<branchId>/
    snapshot.bin
    operation.bin
    image_objects.bin
```

Rules:

- `page_content.bin` is the source of truth for per-page document metadata.
- `pdf/` holds imported PDF assets.
- `images/` is a shared asset pool for imported images.
- branch-local stroke and image placement live under `branches/<branchId>/`.

## Page content payload

`page_content.bin` stores `PageContentSnapshot` / `PageContentData` entries.

Current fields:

```text
pageIndex
type
sourcePath
sourcePageIndex
sourcePageWidth
sourcePageHeight
```

`type` is currently:

- `STANDARD`
- `PDF`

## Branch payloads

Branch metadata lives in `branches.bin` and the per-branch payloads live in `branches/<branchId>/`.

Current payloads:

- `snapshot.bin` → ink branch snapshot
- `operation.bin` → ink branch operation log
- `image_objects.bin` → branch-local image placements

## Current Room metadata

The app currently uses note/folder tables rather than a dedicated PDF document table.

Important note fields:

- `title`
- `folderId`
- `deletedAt`
- `previewPath`
- `canvasWidth`
- `canvasHeight`
- `canvasPageHeight`

## Serialization rules

- keep payloads backward compatible
- preserve unknown fields where applicable
- prefer additive changes
- avoid reusing field ids or semantic meanings

## Target PDF model

`docs/pdf-annotation-model.md` describes the future PDF-specific model. It is still a target design; the current code base has not introduced `PdfDocumentEntity` / `PdfAnnotationSetEntity` yet.
- object-level UUIDs
- conflict resolution at object granularity

## Performance considerations

Storage should:

- avoid loading all pages simultaneously
- lazily decode protobuf payloads
- support chunked persistence
- debounce frequent saves
- separate transient overlays from committed content

Large PDFs and large stroke collections should remain navigable without full memory residency.
