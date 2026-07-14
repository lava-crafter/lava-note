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

# Storage and PDF lifecycle

This app keeps note data in a private note directory owned by `NoteContentFileStore` (`noteDir(noteId)` and `pdfAssetsDir(noteId)`). Each branch's `branches/<branchId>/page_content.bin` is the source of truth for that branch's ordered page metadata; renderers and import code must not infer page ownership from previews or PDF cache state.

Ink branch storage is a breaking on-disk change. Before testing the current branch implementation, clear app data instead of expecting legacy note data to migrate.

## File layout

| Path | Role |
| --- | --- |
| `branches.bin` | Branch metadata, including the current active branch. |
| `page_id_allocator.bin` / `page_defaults.bin` | Note-owned stable page-ID allocation and default page settings. |
| `branches/<branchId>/snapshot.bin` | Branch-local stroke snapshot. |
| `branches/<branchId>/operation.bin` | Branch-local stroke operation log. |
| `branches/<branchId>/page_content.bin` | Canonical ordered page metadata and PDF bindings for one branch. |
| `branches/<branchId>/image_objects.bin` | Branch-local image placements for the active annotation layer. |
| `branches/<branchId>/note_math_embeds.bin` | Branch-local math embeds placed on note pages. |
| `math/math_snapshot.bin` | Note-owned math workspace source data shared by branches. |
| `noteDir/pdf/` | Default home for imported PDF assets. Files here are sandbox-local copies owned by the note. |
| `noteDir/images/` | Shared binary asset pool for imported images. Placement remains branch-local. |
| Snapshot / operation / math / preview files | Derived note sidecars managed by `NoteContentFileStore`. They are not the source of truth for document binding. |

## PDF import flow

`DocumentSource.importPdf(noteId, sourceUri, insertAtPageIndex)` is the entry point for PDF ingestion.

Default behavior:
1. Read the source PDF from `sourceUri`.
2. Extract page dimensions in PDF points (72 DPI) using `PdfiumBackend.getPageDimensions()`.
3. Copy the file into `noteDir/pdf/`.
4. Create the corresponding entries in the target branch's `page_content.bin`, with `sourcePageWidth` and `sourcePageHeight` stored in points.
5. Return `PdfImportResult` with `insertedPageStart`, `insertedPageCount`, and `sourcePath`.

The default strategy is a sandbox copy so the imported PDF remains available even if the original URI changes, is revoked, or lives outside the app's lifetime.

### Dimension scaling

PDF page dimensions are stored in points (72 DPI) but must be converted to screen pixels (96 DPI) for layout:
- `PageLayout.build()` applies the conversion factor `96f / 72f ≈ 1.333` to PDF dimensions
- This ensures PDFs display at correct size and aspect ratio relative to standard page formats (A4, etc.)
- The conversion happens once during page layout construction, not during rendering

## Alternative source strategy

A URI-reference strategy can be used as a non-default option when the caller intentionally wants to reference external content instead of copying it into `noteDir/pdf/`.

Use this only when:
- the URI permission is guaranteed to remain valid,
- the source document is expected to stay reachable,
- the app can tolerate the file disappearing or becoming unavailable later.

The default remains the sandbox-copy strategy because it gives predictable lifetime, deletion, and backup behavior.

## Copy, delete, and orphan cleanup

`NoteContentFileStore` owns note copying and deletion behavior.

- **Copying a note** copies branch-local page metadata and referenced PDF assets into the destination note directory.
- **Deleting a note** removes the note directory and its owned `pdf/` assets.
- **Deleting pages** must also clear any now-unreferenced PDF assets.
- **Orphan cleanup** removes copied assets only when no branch-local page/image metadata references them.

The important guarantee is that the on-disk PDF payload follows page metadata, not the other way around.

## Runtime expectations

- PDF decode and render work must stay off the main thread.
- Large PDFs should be loaded lazily, with rendering limited to the visible window plus a small prefetch margin.
- Bitmap/decoder lifetime should be bounded to avoid holding the entire document in memory.
- Coordinate alignment must come from the canonical viewport transform, not from ad hoc per-renderer scaling.

## Regression checklist

Any PDF storage or lifecycle change should preserve these baseline behaviors:

- predictable import performance,
- bounded memory use for large documents,
- deletion cleanup with no orphaned note-local assets,
- stable Ink/PDF alignment across zoom, pan, and render scale changes.
