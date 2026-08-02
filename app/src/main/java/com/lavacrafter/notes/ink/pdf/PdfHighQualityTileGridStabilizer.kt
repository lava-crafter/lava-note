package com.lavacrafter.notes.ink.pdf

/** Keeps a HIGH tile edge stable while its required scale is unchanged unless recovery is explicit. */
internal class PdfHighQualityTileGridStabilizer {
    private data class Choice(val requiredScaleBits: Int, val tileSizePx: Int)

    private val choices = LinkedHashMap<Long, Choice>()

    @Synchronized
    fun resolve(
        viewportId: Long,
        requiredScale: Float,
        plannedTileSizePx: Int,
        pressureCeilingPx: Int,
        allowGrowth: Boolean,
    ): Int {
        val candidate = minOf(plannedTileSizePx, pressureCeilingPx)
            .coerceAtLeast(PdfPageTilePlanner.MIN_TILE_SIZE_PX)
        val requiredScaleBits = requiredScale.toBits()
        val previous = choices[viewportId]
        val resolved = when {
            previous == null -> candidate
            previous.requiredScaleBits != requiredScaleBits -> candidate
            allowGrowth -> candidate
            else -> minOf(previous.tileSizePx, candidate)
        }
        choices[viewportId] = Choice(requiredScaleBits, resolved)
        return resolved
    }

    @Synchronized fun clear(viewportId: Long) { choices.remove(viewportId) }

    @Synchronized fun clear() { choices.clear() }
}
