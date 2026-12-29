# Storage and PDF lifecycle

This app keeps note data in a private note directory owned by `NoteContentFileStore` (`noteDir(noteId)` and `pdfAssetsDir(noteId)`). Each branch's ordered page metadata is in `branches/<branchId>/page_content.bin` and, once the branch has a page store, in its `manifest.bin`, which page-list changes then start from (see [storage-format.md](storage-format.md)); renderers and import code must not infer page ownership from previews or PDF cache state.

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
| `no_backup/pdf-import-preview/` | App-wide copies of PDFs whose pages the user is choosing; none belongs to a note yet. |
| `no_backup/sync/assets/` | App-wide PDFs and images sync has not received completely yet; no note uses them. |
| Snapshot / operation / math / preview files | Derived note sidecars managed by `NoteContentFileStore`. They are not the source of truth for document binding. |

## PDF import flow

`DocumentSource.importPdf(noteId, sourceUri, insertAtPageIndex)` is the entry point for PDF ingestion.

Default behavior:
1. Read the source PDF from `sourceUri`.
2. Extract page dimensions in PDF points (72 DPI) using `PdfiumBackend.getPageDimensions()`.
3. Copy the file into `noteDir/pdf/`.
4. Create the corresponding entries in the target branch's page list (`page_content.bin`, then the page store's `manifest.bin`), with `sourcePageWidth` and `sourcePageHeight` stored in points.
5. Return `PdfImportResult` with `insertedPageStart`, `insertedPageCount`, and `sourcePath`.

The default strategy is a sandbox copy so the imported PDF remains available even if the original URI changes, is revoked, or lives outside the app's lifetime.

### Choosing pages

The app's import entry points (the PDF button in a note, PDF import on Home, and a PDF opened from
another app) show every page of the PDF first, all checked, and import only the pages left checked:

1. `stagePdfImportPreview(sourceUri)` copies the PDF to `no_backup/pdf-import-preview/` and reads its page sizes into a `PdfImportPreview`, which the page-selection screen renders from.
2. `importPdfPages(...)` (into an existing note) or `importPdfPagesReplacingPage(...)` (a new note's blank page) moves that copy into `noteDir/pdf/` and commits the chosen source pages, in PDF order.
3. The whole PDF is kept; only the chosen pages enter `page_content.bin`. Cancelling deletes the copy and changes no note.

`PdfImportPreviewViewModel` keeps the copies across activity recreation and closes any not handed over to an import.

### Page dimensions

PDF source dimensions are recorded with the imported page metadata. `PageLayout.build()`
uses the persisted canvas page size directly; it does not apply an independent DPI conversion
during layout. Renderers must use the canonical viewport transform rather than introducing
per-renderer scaling.

## Alternative source strategy

A URI-reference strategy can be used as a non-default option when the caller intentionally wants to reference external content instead of copying it into `noteDir/pdf/`.

Use this only when:
- the URI permission is guaranteed to remain valid,
- the source document is expected to stay reachable,
- the app can tolerate the file disappearing or becoming unavailable later.

The default remains the sandbox-copy strategy because it gives predictable lifetime, deletion, and backup behavior.

## Copy, delete, and orphan cleanup

`NoteContentFileStore` owns note copying and deletion behavior.

- **Copying a note** copies the note directory, including branch-local metadata and the current
  `pdf/` and `images/` asset trees, into the destination note directory.
- **Deleting a note** removes the note directory and its owned `pdf/` assets.
- **Deleting pages** must also clear any now-unreferenced PDF assets.
- **Orphan cleanup** removes copied assets only when no branch-local page/image metadata references them.
- **Sync** brings pages before the files they refer to, so a referenced asset can be missing for a while.
  A received file is added under the note's lock, so a cleanup never sees half of one, and never to a note
  that was deleted meanwhile. If the note changed since the file was asked for, a cleanup is requested, in case
  its last reference is gone. A cleanup on one device never removes a file on another.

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
