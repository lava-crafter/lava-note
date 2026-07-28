package com.lavacrafter.notes.ink.pdf

/**
 * Viewport-local HIGH/NEAR_HIGH tiles that were actually composited in the last frame.
 *
 * These are deliberately separate from display leases: a partial HIGH overlay is
 * still valuable while a new scale bucket is rendering, but cannot form a
 * complete lease.
 */
internal class PdfPresentedHighQualityRegistry {
    private data class Entry(
        val sourceRevision: PdfSourceRevision,
        val keys: Set<PdfBitmapCacheKey>,
    )

    private val entries = LinkedHashMap<PdfDisplayLeaseKey, Entry>()

    fun retainedKeys(
        key: PdfDisplayLeaseKey,
        sourceRevision: PdfSourceRevision,
        visibleRegion: PdfPageTileRect,
    ): Set<PdfBitmapCacheKey> {
        val entry = entries[key] ?: return emptySet()
        if (entry.sourceRevision != sourceRevision) {
            entries.remove(key)
            return emptySet()
        }
        val retained = filterVisible(key, sourceRevision, visibleRegion, entry.keys)
        update(key, sourceRevision, retained)
        return retained
    }

    /** Replaces the entry with high-quality keys actually used to paint this frame. */
    fun recordPresented(
        key: PdfDisplayLeaseKey,
        sourceRevision: PdfSourceRevision,
        visibleRegion: PdfPageTileRect,
        keys: Collection<PdfBitmapCacheKey>,
    ) {
        update(key, sourceRevision, filterVisible(key, sourceRevision, visibleRegion, keys))
    }

    fun clear() {
        entries.clear()
    }

    private fun update(
        key: PdfDisplayLeaseKey,
        sourceRevision: PdfSourceRevision,
        keys: Set<PdfBitmapCacheKey>,
    ) {
        if (keys.isEmpty()) entries.remove(key) else entries[key] = Entry(sourceRevision, keys)
    }

    private fun filterVisible(
        leaseKey: PdfDisplayLeaseKey,
        sourceRevision: PdfSourceRevision,
        visibleRegion: PdfPageTileRect,
        keys: Collection<PdfBitmapCacheKey>,
    ): Set<PdfBitmapCacheKey> = keys.asSequence()
        .filter { candidate ->
            candidate.identity == leaseKey.identity &&
                candidate.sourceRevision == sourceRevision &&
                (candidate.quality == PdfRenderQuality.HIGH || candidate.quality == PdfRenderQuality.NEAR_HIGH) &&
                !candidate.isWholePage &&
                PdfPageTileCoverageResolver.rectFor(candidate).intersection(visibleRegion) != null
        }
        .toCollection(LinkedHashSet())
}

/** Pure replacement/union policy for cache eviction protection. */
internal data class PdfProtectedHighQualityViewport(
    val noteId: Long,
    val generation: Long,
    val frameId: Long,
    val currentRequestKeys: Set<PdfBitmapCacheKey>,
    val retainedPresentedKeys: Set<PdfBitmapCacheKey>,
    val lastSeenFrameByKey: Map<PdfBitmapCacheKey, Long> =
        (currentRequestKeys + retainedPresentedKeys).associateWith { frameId },
) {
    /** All keys protected from ordinary eviction; the categories remain distinct for replacement. */
    val keys: Set<PdfBitmapCacheKey>
        get() = currentRequestKeys + retainedPresentedKeys
}

internal object PdfHighQualityProtectionPolicy {
    fun handoff(
        previous: PdfProtectedHighQualityViewport?,
        noteId: Long,
        generation: Long,
    ): PdfProtectedHighQualityViewport {
        if (previous != null && previous.noteId == noteId && previous.generation == generation) {
            return previous
        }
        return PdfProtectedHighQualityViewport(
            noteId = noteId,
            generation = generation,
            frameId = Long.MIN_VALUE,
            currentRequestKeys = emptySet(),
            // Every key shown by the preceding generation receives one frame of
            // grace. protect() replaces this set with the new frame's presented keys.
            retainedPresentedKeys = previous
                ?.takeIf { it.noteId == noteId }
                ?.keys
                ?.let { filterDisplayKeys(it, noteId) }
                .orEmpty(),
            // Frame IDs may reset when a viewport is recreated. The retained keys
            // receive one explicit handoff frame below; do not carry old IDs.
            lastSeenFrameByKey = emptyMap(),
        )
    }

    fun protect(
        previous: PdfProtectedHighQualityViewport?,
        noteId: Long,
        generation: Long,
        frameId: Long,
        requestKeys: Collection<PdfBitmapCacheKey>,
        retainedPresentedKeys: Collection<PdfBitmapCacheKey>,
    ): PdfProtectedHighQualityViewport {
        // Final HIGH demand is intentionally separate from NEAR_HIGH display protection.
        val current = filterHighKeys(requestKeys, noteId)
        val retained = filterDisplayKeys(retainedPresentedKeys, noteId) - current
        if (previous == null || previous.noteId != noteId || previous.generation != generation) {
            return PdfProtectedHighQualityViewport(noteId, generation, frameId, current, retained)
        }
        if (previous.frameId == Long.MIN_VALUE) {
            return PdfProtectedHighQualityViewport(
                noteId = noteId,
                generation = generation,
                frameId = frameId,
                currentRequestKeys = current,
                retainedPresentedKeys = (previous.keys + retained) - current,
                lastSeenFrameByKey = (current + retained).associateWith { frameId },
            )
        }
        if (previous.frameId != frameId) {
            // Keep keys seen in the immediately preceding frame until every visible
            // page has had a chance to renew its lease in this frame.
            val graceKeys = previous.keys.filterTo(linkedSetOf()) { key ->
                (previous.lastSeenFrameByKey[key] ?: Long.MIN_VALUE) >= frameId - 1L
            }
            val seen = previous.lastSeenFrameByKey
                .filterKeys { it in graceKeys }
                .toMutableMap()
                .apply {
                    current.forEach { this[it] = frameId }
                    retained.forEach { this[it] = frameId }
                }
            return PdfProtectedHighQualityViewport(
                noteId = noteId,
                generation = generation,
                frameId = frameId,
                currentRequestKeys = current,
                retainedPresentedKeys = (graceKeys + retained) - current,
                lastSeenFrameByKey = seen,
            )
        }
        val mergedCurrent = previous.currentRequestKeys + current
        val seen = previous.lastSeenFrameByKey.toMutableMap().apply {
            current.forEach { this[it] = frameId }
            retained.forEach { this[it] = frameId }
        }
        return previous.copy(
            currentRequestKeys = mergedCurrent,
            retainedPresentedKeys = (previous.retainedPresentedKeys + retained) - mergedCurrent,
            lastSeenFrameByKey = seen,
        )
    }

    private fun filterHighKeys(
        keys: Collection<PdfBitmapCacheKey>,
        noteId: Long,
    ): Set<PdfBitmapCacheKey> = keys.asSequence()
        .filter { key ->
            key.identity.noteId == noteId && key.quality == PdfRenderQuality.HIGH && !key.isWholePage
        }
        .toCollection(LinkedHashSet())

    private fun filterDisplayKeys(
        keys: Collection<PdfBitmapCacheKey>,
        noteId: Long,
    ): Set<PdfBitmapCacheKey> = keys.asSequence()
        .filter { key ->
            key.identity.noteId == noteId &&
                (key.quality == PdfRenderQuality.HIGH || key.quality == PdfRenderQuality.NEAR_HIGH) &&
                !key.isWholePage
        }
        .toCollection(LinkedHashSet())
}

/**
 * Pure admission policy for atomically replacing a retained, lower-scale tile.
 *
 * A retained tile can only leave the cache after every viewport which retains it
 * has its currently requested visible overlap fully covered by cached, higher-scale
 * current tiles plus the incoming tile. Current request keys are never victims.
 */
internal object PdfRetainedHighQualityReplacementPolicy {
    fun replacementVictims(
        incomingKey: PdfBitmapCacheKey,
        cachedHighKeys: Collection<PdfBitmapCacheKey>,
        protectedViewports: Collection<PdfProtectedHighQualityViewport>,
    ): Set<PdfBitmapCacheKey> {
        if (!isHighTile(incomingKey)) return emptySet()
        val cached = cachedHighKeys.asSequence()
            .filter { key -> isHighTile(key) }
            .toCollection(LinkedHashSet())
        val currentKeys = protectedViewports.flatMapTo(LinkedHashSet()) { it.currentRequestKeys }
        val retainedKeys = protectedViewports.flatMapTo(LinkedHashSet()) { it.retainedPresentedKeys }
        return (cached intersect retainedKeys).asSequence()
            .filter { candidate -> candidate !in currentKeys }
            .filter { candidate ->
                val owners = protectedViewports.filter { candidate in it.retainedPresentedKeys }
                owners.isNotEmpty() && owners.all { viewport ->
                    isFullyReplacedForViewport(candidate, incomingKey, cached, viewport)
                }
            }
            .toCollection(LinkedHashSet())
    }

    private fun isFullyReplacedForViewport(
        retainedKey: PdfBitmapCacheKey,
        incomingKey: PdfBitmapCacheKey,
        cachedHighKeys: Set<PdfBitmapCacheKey>,
        viewport: PdfProtectedHighQualityViewport,
    ): Boolean {
        if (retainedKey.identity != incomingKey.identity ||
            retainedKey.sourceRevision != incomingKey.sourceRevision ||
            incomingKey.scaleBucket <= retainedKey.scaleBucket ||
            incomingKey !in viewport.currentRequestKeys
        ) return false

        val visibleRequests = viewport.currentRequestKeys.filter {
            it.identity == retainedKey.identity && it.sourceRevision == retainedKey.sourceRevision
        }
        if (visibleRequests.isEmpty()) return false
        val replacementKeys = (cachedHighKeys + incomingKey).filter {
            it.identity == retainedKey.identity &&
                it.sourceRevision == retainedKey.sourceRevision &&
                it.scaleBucket > retainedKey.scaleBucket &&
                (it in viewport.currentRequestKeys || it == incomingKey)
        }
        return visibleRequests.all { request ->
            val visibleOverlap = PdfPageTileCoverageResolver.rectFor(retainedKey)
                .intersection(PdfPageTileCoverageResolver.rectFor(request))
                ?: return@all true
            PdfPageTileCoverageResolver.resolveAnyScale(visibleOverlap, replacementKeys).isComplete
        }
    }

    private fun isHighTile(key: PdfBitmapCacheKey): Boolean =
        key.quality == PdfRenderQuality.HIGH && !key.isWholePage
}
