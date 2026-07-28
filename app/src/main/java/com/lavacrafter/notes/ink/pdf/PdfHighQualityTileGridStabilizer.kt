package com.lavacrafter.notes.ink.pdf

/** Keeps a HIGH tile edge from growing again while its required scale is unchanged. */
internal class PdfHighQualityTileGridStabilizer {
    private data class Choice(val requiredScale: Float, val tileSizePx: Int)

    private val choices = LinkedHashMap<Long, Choice>()

    @Synchronized
    fun resolve(viewportId: Long, requiredScale: Float, plannedTileSizePx: Int, pressureCeilingPx: Int): Int {
        val candidate = minOf(plannedTileSizePx, pressureCeilingPx).coerceAtLeast(1)
        val previous = choices[viewportId]
        val resolved = if (previous?.requiredScale == requiredScale) minOf(previous.tileSizePx, candidate) else candidate
        choices[viewportId] = Choice(requiredScale, resolved)
        return resolved
    }

    @Synchronized fun clear(viewportId: Long) { choices.remove(viewportId) }

    @Synchronized fun clear() { choices.clear() }
}
