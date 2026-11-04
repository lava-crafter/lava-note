package com.lavacrafter.notes.ink.pdf

/** Immutable geometry and cache identity for one cached PDF tile draw. */
internal data class PdfDrawTile(
    val key: PdfHighTileKey,
    val pageLocalRect: PdfPageTileRect,
) {
    /** The plan may be older than the viewport; read only tiles still visible now. */
    fun intersects(visiblePageRect: PdfPageTileRect): Boolean =
        pageLocalRect.left < visiblePageRect.right && pageLocalRect.right > visiblePageRect.left &&
            pageLocalRect.top < visiblePageRect.bottom && pageLocalRect.bottom > visiblePageRect.top
}

/**
 * Event-produced, immutable input for drawing one visible PDF page.
 *
 * Source validation and tile planning happen before this object is published. The canvas path may
 * only match this versioned source/layout, query the bounded resident page/region index, and draw
 * content-valid coverage. Target tiles describe raster demand/diagnostics, not presentation priority.
 */
internal data class PdfDrawPlan(
    val noteId: Long,
    val branchId: String?,
    val documentPageIndex: Int,
    val pageId: Long,
    val pageContentUpdatedAt: Long,
    val identity: PdfPageIdentity,
    val sourceRevision: PdfSourceRevision,
    val baseKey: PdfBaseKey,
    val viewportId: Long,
    val viewportGeneration: Long,
    val demandRevision: Long,
    val layoutRenderSignature: Int,
    val motionState: PdfViewportMotionState,
    val desiredTargetBucket: PdfScaleBucketId,
    val targetBucket: PdfScaleBucketId,
    val fallbackBucket: PdfScaleBucketId?,
    val targetTiles: List<PdfDrawTile>,
    val fallbackTiles: List<PdfDrawTile>,
    val pageRectDocument: PdfPageTileRect,
    val pageRectLocal: PdfPageTileRect,
    val visiblePageRect: PdfPageTileRect,
    val targetScale: Float,
    val targetVisibleWorkingSetBytes: Long,
) {
    init {
        require(identity.noteId == noteId)
        require(baseKey.identity == identity && baseKey.sourceRevision == sourceRevision)
        require(targetTiles.all { tile ->
            tile.key.identity == identity &&
                tile.key.sourceRevision == sourceRevision &&
                tile.key.scaleBucketId == targetBucket
        })
        require(fallbackTiles.all { tile ->
            tile.key.identity == identity &&
                tile.key.sourceRevision == sourceRevision &&
                tile.key.scaleBucketId == fallbackBucket
        })
        require(fallbackBucket != null || fallbackTiles.isEmpty())
    }

    val targetVisibleTileKeys: List<PdfHighTileKey>
        get() = targetTiles.map(PdfDrawTile::key)

    val fallbackVisibleTileKeys: List<PdfHighTileKey>
        get() = fallbackTiles.map(PdfDrawTile::key)

    /** Source/layout compatibility is enough to retain the full-page BASE transition. */
    fun matchesSourceAndLayout(
        noteId: Long,
        branchId: String?,
        documentPageIndex: Int,
        pageId: Long,
        pageContentUpdatedAt: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        layoutRenderSignature: Int,
        pageRectDocument: PdfPageTileRect,
        pageRectLocal: PdfPageTileRect,
    ): Boolean = this.noteId == noteId &&
        this.branchId == branchId &&
        this.documentPageIndex == documentPageIndex &&
        this.pageId == pageId &&
        this.pageContentUpdatedAt == pageContentUpdatedAt &&
        identity.sourcePath == sourcePath &&
        identity.pageIndex == sourcePageIndex &&
        this.layoutRenderSignature == layoutRenderSignature &&
        this.pageRectDocument == pageRectDocument &&
        this.pageRectLocal == pageRectLocal

    /** Only the owning viewport may reuse this plan; movement does not invalidate its tile bitmaps. */
    fun canPresentHighIn(viewportId: Long): Boolean = this.viewportId == viewportId

    /** Exact match is for demand/draw diagnostics, not the validity of cached HIGH pixels. */
    fun matchesViewport(
        viewportId: Long,
        viewportGeneration: Long,
        visiblePageRect: PdfPageTileRect,
    ): Boolean = this.viewportId == viewportId &&
        this.viewportGeneration == viewportGeneration &&
        this.visiblePageRect == visiblePageRect
}

/** Converts planner keys to immutable draw geometry on the event path, never in Canvas.onDraw(). */
internal fun pdfDrawTiles(
    keys: List<PdfHighTileKey>,
    pageRect: PdfPageTileRect,
): List<PdfDrawTile> = keys.map { key ->
    PdfDrawTile(
        key = key,
        pageLocalRect = checkNotNull(PdfTilePlanner.tileRect(pageRect, key)) {
            "PDF planner emitted a tile outside its page grid: $key"
        },
    )
}
