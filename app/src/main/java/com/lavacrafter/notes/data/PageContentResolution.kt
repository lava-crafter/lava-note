// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex

/**
 * [images] by page of [pageList], as the page store takes them: each on the page it resolves to,
 * then normalized; images on no page are left out. Resolving comes first, so an image that names
 * its page only by index keeps it.
 */
internal fun imagesByPage(pageList: List<PageContentData>, images: List<ImageObjectData>): Map<Long, List<ImageObjectData>> {
    val resolver = PageResolver(pageList)
    return images.mapNotNull(resolver::resolve).normalizedImageObjects().groupBy(ImageObjectData::pageId)
}

/** As [imagesByPage], for math. Widgets on no page (workspace ones) are left out. */
internal fun mathByPage(pageList: List<PageContentData>, widgets: List<MathWidget>): Map<Long, List<MathWidget>> {
    val resolver = PageResolver(pageList)
    return widgets.mapNotNull(resolver::resolve).groupBy { requireNotNull(it.notePageId) }
}

/** Assigns content to a page of [pageList] (in order; indexes are derived) or to none. */
private class PageResolver(pageList: List<PageContentData>) {
    private val pageIds = pageList.map(PageContentData::pageId)
    private val indexById = pageIds.withIndex().associate { (index, id) -> id to index }

    private fun pageIdOf(pageId: Long, pageIndex: Int): Long? {
        // A positive page ID is authoritative.  Falling back to its former visual index
        // would attach orphaned content to whichever page later occupies that index.
        if (pageId > 0L) return pageId.takeIf(indexById::containsKey)
        return pageIds.getOrNull(pageIndex)
    }

    fun resolve(image: ImageObjectData): ImageObjectData? {
        val pageId = pageIdOf(image.pageId, image.pageIndex) ?: return null
        return image.copy(pageId = pageId, pageIndex = indexById.getValue(pageId))
    }

    fun resolve(widget: MathWidget): MathWidget? {
        val explicitPageId = widget.notePageId?.takeIf { it > 0L }
        val pageId = if (explicitPageId != null) {
            explicitPageId.takeIf(indexById::containsKey)
        } else {
            widget.notePageIndexForCanvas()?.let(pageIds::getOrNull)
        } ?: return null
        return widget.copy(notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(indexById.getValue(pageId)))
    }
}

/** Valid images only, a bad crop reset, in page then ID order. */
internal fun List<ImageObjectData>.normalizedImageObjects(): List<ImageObjectData> {
    return asSequence()
        .filter { imageObject ->
            imageObject.id > 0L &&
                imageObject.sourcePath.isNotBlank() &&
                imageObject.pageId > 0L &&
                imageObject.pageIndex >= 0 &&
                imageObject.width > 0f &&
                imageObject.height > 0f &&
                imageObject.xOnPage.isFinite() &&
                imageObject.yOnPage.isFinite() &&
                imageObject.width.isFinite() &&
                imageObject.height.isFinite()
        }
        .map { image -> if (image.crop.isValid()) image else image.copy(crop = ImageCropRect()) }
        .sortedWith(compareBy<ImageObjectData> { it.pageIndex }.thenBy { it.id })
        .toList()
}
