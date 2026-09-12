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

# Ink/PDF implementation baseline

This document records the contract that the PDF backend and ink renderer must preserve. The goal is to keep document lifetime, memory usage, and coordinate mapping stable as the implementation evolves.

## Core alignment contract

`CanvasViewportTransform` is the single source of truth for mapping between:
- canvas/touch coordinates,
- note/page coordinates,
- rendered PDF coordinates.

Do not introduce separate alignment math in individual renderers. Any Ink stroke overlay, page background render, or PDF rasterization pass must consume the same viewport transform so zoom and pan stay visually locked.

## PDF document lifecycle

The expected lifecycle is:

1. `DocumentSource.importPdf(noteId, sourceUri, insertAtPageIndex)` imports the PDF.
2. The default path copies the PDF into `noteDir/pdf/`.
3. The target branch's `page_content.bin` records per-page metadata and document binding.
4. `PdfImportResult` reports the inserted range via `insertedPageStart` and `insertedPageCount`.
5. `NoteContentFileStore` owns note-local路径；`NoteAssetGarbageCollector` 会在页面或分支
   不再引用资产时清理孤立的 PDF 和图片文件。

The non-default URI-reference strategy is acceptable only when the source URI is intentionally managed outside the app and can be kept valid for the document lifetime.

## Rendering expectations

For large PDFs:
- decode only the visible window, plus a small prefetch margin if needed,
- avoid eager full-document rasterization,
- release render resources for pages that move far outside the viewport.

PDF decode and render work must run off the main thread. UI code can request work, but the expensive PDF operations belong on background dispatchers.

## Performance and memory baseline

The implementation should continue to satisfy these baseline checks:

- scrolling and zooming remain responsive on large documents,
- memory usage stays bounded by the visible page window,
- imported PDFs do not remain duplicated after note deletion,
- orphaned copied assets are removed when page metadata no longer references them.

## Alignment baseline

The regression target is that Ink and PDF content remain aligned under:
- zoom changes,
- pan changes,
- render-scale changes,
- note copy/import/delete operations.

If alignment drifts, the first thing to verify is that every rendering path is using the canonical viewport transform and not an independently derived page-space mapping.
