# Storage Format

This document describes the current on-disk storage layout.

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

Rules:

- `branches/<branchId>/page_content.bin` is the source of truth for that branch's ordered page metadata.
- `pdf/` holds imported PDF assets.
- `images/` is a shared asset pool for imported images.
- strokes, page ordering, image placement, and note-page math embeds are branch-local.
- page defaults and math workspace source data are note-owned and shared across branches.

## Page content payload

Each branch-local `page_content.bin` stores `PageContentSnapshot` / `PageContentData` entries.

Current fields:

```text
pageId
pageIndex
pageKind
pageSize
background
createdAt
updatedAt
```

`pageKind` is currently:

- `STANDARD`
- `PDF`

`background` records the page template or asset binding. For PDF pages it includes
the copied asset path and source-page metrics. The legacy `type`, `sourcePath`, and
`sourcePage*` accessors are derived compatibility views, not serialized fields.

## Branch payloads

Branch metadata lives in `branches.bin` and the per-branch payloads live in `branches/<branchId>/`.

Current payloads:

- `snapshot.bin` → ink branch snapshot
- `operation.bin` → ink branch operation log
- `page_content.bin` → branch-local ordered pages and PDF bindings
- `image_objects.bin` → branch-local image placements
- `note_math_embeds.bin` → branch-local note-page math embeds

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

## Performance considerations

Storage should:

- avoid loading all pages simultaneously
- lazily decode protobuf payloads
- support chunked persistence
- debounce frequent saves
- separate transient overlays from committed content

Large PDFs and large stroke collections should remain navigable without full memory residency.
