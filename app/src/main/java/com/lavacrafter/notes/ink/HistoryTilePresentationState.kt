package com.lavacrafter.notes.ink

/**
 * Commits a complete history-tile composition as one presentation generation.
 *
 * Raster work is allowed to populate [pendingExactSnapshots] incrementally, but callers keep
 * drawing [currentSnapshots] until every required tile has an exact replacement. This class is
 * deliberately renderer-agnostic so its atomic-commit contract can be unit tested without a
 * Canvas or bitmap cache.
 */
internal class HistoryTilePresentationState<TileId, Snapshot> {
    data class Key(
        val contentRevision: Long,
        val sceneGeneration: Long,
        val viewportGeneration: Long,
        val scaleBucketBits: Int,
        val viewportSignature: Int = 0,
    )

    enum class Mode {
        Live,
        HoldCoverage,
        AwaitExactCommit,
    }

    data class Selection<TileId, Snapshot>(
        val snapshotsByTile: Map<TileId, Snapshot>,
        val mode: Mode,
        val generation: Long,
        val barrierActive: Boolean,
        val currentCoverageComplete: Boolean,
        val pendingExactComplete: Boolean,
        /** A content-safe presentation from the preceding viewport request remains displayable. */
        val transitionHoldActive: Boolean = false,
        /** This call atomically replaced the committed presentation. */
        val replacementCommittedThisCall: Boolean = false,
        /** A preceding presentation left the protected set as part of this replacement. */
        val oldPresentationRetired: Boolean = false,
    )

    private data class Presentation<TileId, Snapshot>(
        val key: Key,
        val requiredTiles: Set<TileId>,
        val snapshotsByTile: Map<TileId, Snapshot>,
        val exact: Boolean,
    )

    private var current: Presentation<TileId, Snapshot>? = null
    private var pendingKey: Key? = null
    private var pendingRequiredTiles: Set<TileId> = emptySet()
    private var pendingExactSnapshots: Map<TileId, Snapshot> = emptyMap()
    private var presentationGeneration = 0L

    fun select(
        key: Key,
        requiredTiles: Set<TileId>,
        coverageSnapshots: Map<TileId, Snapshot>,
        exactSnapshots: Map<TileId, Snapshot>,
        coverageMayReplaceCurrent: Boolean = false,
        retainCurrentForTransition: Boolean = false,
    ): Selection<TileId, Snapshot> {
        val active = current
        if (active != null && active.key != key && !retainCurrentForTransition) {
            // A different revision, scene, viewport generation, or scale generation must never
            // retain a composition whose geometry/content no longer matches the request.
            current = null
            clearPending()
        }

        if (requiredTiles.isEmpty()) {
            // An empty visible-ink request must not retain a previous non-empty composition.
            current = null
            clearPending()
            return Selection(
                snapshotsByTile = emptyMap(),
                mode = Mode.Live,
                generation = presentationGeneration,
                barrierActive = false,
                currentCoverageComplete = true,
                pendingExactComplete = true,
            )
        }

        val normalizedRequiredTiles = requiredTiles.toSet()
        val normalizedCoverage = coverageSnapshots.filterKeys { it in normalizedRequiredTiles }
        val normalizedExact = exactSnapshots.filterKeys { it in normalizedRequiredTiles }
        val coverageComplete = normalizedRequiredTiles.all(normalizedCoverage::containsKey)
        val exactComplete = normalizedRequiredTiles.all(normalizedExact::containsKey)

        if (pendingKey != key || pendingRequiredTiles != normalizedRequiredTiles) {
            pendingKey = key
            pendingRequiredTiles = normalizedRequiredTiles
            pendingExactSnapshots = emptyMap()
        }
        // Protect every exact result collected for this request, not only a complete set. Cache
        // trimming must not make an atomic commit impossible between frames.
        pendingExactSnapshots = normalizedExact.toMap()

        val currentPresentation = current
        val generationBeforeSelection = presentationGeneration
        when {
            currentPresentation == null && coverageComplete -> {
                commit(key, normalizedRequiredTiles, if (exactComplete) normalizedExact else normalizedCoverage, exactComplete)
            }
            currentPresentation != null && currentPresentation.key != key && coverageComplete &&
                (!retainCurrentForTransition || exactComplete) -> {
                // Keep the previous content-safe presentation until the new viewport is complete.
                // A transition hold specifically waits for the exact barrier so fallback coverage
                // and incrementally generated exact tiles cannot take over tile-by-tile.
                commit(key, normalizedRequiredTiles, if (exactComplete) normalizedExact else normalizedCoverage, exactComplete)
            }
            exactComplete && !isCompleteExactPresentation(
                currentPresentation,
                key,
                normalizedRequiredTiles,
                normalizedExact,
            ) -> {
                // Exact completeness is authoritative. In particular, a same-key request whose
                // required set expanded must replace an older exact subset exactly once.
                commit(key, normalizedRequiredTiles, normalizedExact, exact = true)
            }
            currentPresentation?.key == key && currentPresentation.requiredTiles == normalizedRequiredTiles &&
                coverageComplete && coverageMayReplaceCurrent -> {
                // A better qualified coverage candidate may replace a lower-quality committed
                // composition, but callers must prove it cannot downgrade any tile.
                commit(key, normalizedRequiredTiles, normalizedCoverage, exact = false)
            }
        }

        val committed = current
        val currentCoverageComplete = committed != null &&
            committed.key == key &&
            committed.requiredTiles == normalizedRequiredTiles &&
            normalizedRequiredTiles.all(committed.snapshotsByTile::containsKey)
        val barrierActive = committed != null && !exactComplete &&
            (!currentCoverageComplete || !committed.exact)
        val mode = when {
            committed == null -> Mode.AwaitExactCommit
            barrierActive -> Mode.HoldCoverage
            else -> Mode.Live
        }
        val replacementCommittedThisCall = presentationGeneration != generationBeforeSelection
        val oldPresentationRetired = replacementCommittedThisCall &&
            active != null && active.key != key
        return Selection(
            snapshotsByTile = committed?.snapshotsByTile.orEmpty(),
            mode = mode,
            generation = presentationGeneration,
            barrierActive = barrierActive,
            currentCoverageComplete = currentCoverageComplete,
            pendingExactComplete = exactComplete,
            transitionHoldActive = committed != null && committed.key != key,
            replacementCommittedThisCall = replacementCommittedThisCall,
            oldPresentationRetired = oldPresentationRetired,
        )
    }

    fun protectedSnapshots(): Collection<Snapshot> =
        buildList {
            current?.snapshotsByTile?.values?.let(::addAll)
            addAll(pendingExactSnapshots.values)
        }.distinct()

    fun currentSnapshots(): Map<TileId, Snapshot> = current?.snapshotsByTile.orEmpty()

    fun currentKey(): Key? = current?.key

    fun clear() {
        current = null
        clearPending()
    }

    /** Drops a retained composition before it can expose a destructive-stale snapshot. */
    fun invalidateIf(snapshotIsCurrent: (Snapshot) -> Boolean): Boolean {
        val active = current ?: return false
        if (!active.snapshotsByTile.values.all(snapshotIsCurrent)) {
            current = null
            clearPending()
            return true
        }
        return false
    }

    private fun isCompleteExactPresentation(
        presentation: Presentation<TileId, Snapshot>?,
        key: Key,
        requiredTiles: Set<TileId>,
        exactSnapshots: Map<TileId, Snapshot>,
    ): Boolean = presentation?.exact == true &&
        presentation.key == key &&
        presentation.requiredTiles == requiredTiles &&
        requiredTiles.all(presentation.snapshotsByTile::containsKey) &&
        presentation.snapshotsByTile == exactSnapshots

    private fun clearPending() {
        pendingKey = null
        pendingRequiredTiles = emptySet()
        pendingExactSnapshots = emptyMap()
    }

    private fun commit(
        key: Key,
        requiredTiles: Set<TileId>,
        snapshots: Map<TileId, Snapshot>,
        exact: Boolean,
    ) {
        current = Presentation(
            key = key,
            requiredTiles = requiredTiles.toSet(),
            snapshotsByTile = snapshots.toMap(),
            exact = exact,
        )
        clearPending()
        presentationGeneration += 1L
    }
}
