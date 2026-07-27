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
    )

    private data class Presentation<TileId, Snapshot>(
        val key: Key,
        val snapshotsByTile: Map<TileId, Snapshot>,
        val exact: Boolean,
    )

    private var current: Presentation<TileId, Snapshot>? = null
    private var pendingExactSnapshots: Map<TileId, Snapshot> = emptyMap()
    private var presentationGeneration = 0L

    fun select(
        key: Key,
        requiredTiles: Set<TileId>,
        coverageSnapshots: Map<TileId, Snapshot>,
        exactSnapshots: Map<TileId, Snapshot>,
        coverageMayReplaceCurrent: Boolean = false,
    ): Selection<TileId, Snapshot> {
        val active = current
        if (active != null && active.key != key) {
            // A different revision, scene, viewport generation, or scale generation must never
            // retain a composition whose geometry/content no longer matches the request.
            current = null
            pendingExactSnapshots = emptyMap()
        }

        val coverageComplete = requiredTiles.all(coverageSnapshots::containsKey)
        val exactComplete = requiredTiles.all(exactSnapshots::containsKey)
        if (coverageComplete) {
            pendingExactSnapshots = exactSnapshots
        } else {
            pendingExactSnapshots = emptyMap()
        }

        val currentPresentation = current
        when {
            currentPresentation == null && coverageComplete -> {
                commit(key, if (exactComplete) exactSnapshots else coverageSnapshots, exactComplete)
            }
            currentPresentation?.key == key && exactComplete &&
                (!currentPresentation.exact || coverageMayReplaceCurrent) -> {
                // The exact set is complete, so replace the entire visible composition once.
                commit(key, exactSnapshots, exact = true)
            }
            currentPresentation?.key == key && coverageComplete && coverageMayReplaceCurrent -> {
                // A better qualified coverage candidate may replace a lower-quality committed
                // composition, but callers must prove it cannot downgrade any tile.
                commit(key, coverageSnapshots, exact = false)
            }
        }

        val committed = current
        val barrierActive = committed?.key == key && !committed.exact && !exactComplete
        val mode = when {
            committed == null -> Mode.AwaitExactCommit
            barrierActive -> Mode.HoldCoverage
            else -> Mode.Live
        }
        return Selection(
            snapshotsByTile = committed?.snapshotsByTile.orEmpty(),
            mode = mode,
            generation = presentationGeneration,
            barrierActive = barrierActive,
            currentCoverageComplete = committed?.key == key,
            pendingExactComplete = coverageComplete && exactComplete,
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
        pendingExactSnapshots = emptyMap()
    }

    /** Drops a retained composition before it can expose a destructive-stale snapshot. */
    fun invalidateIf(snapshotIsCurrent: (Snapshot) -> Boolean) {
        if (current?.snapshotsByTile?.values?.all(snapshotIsCurrent) != true) {
            current = null
            pendingExactSnapshots = emptyMap()
        }
    }

    private fun commit(key: Key, snapshots: Map<TileId, Snapshot>, exact: Boolean) {
        current = Presentation(key = key, snapshotsByTile = snapshots.toMap(), exact = exact)
        pendingExactSnapshots = emptyMap()
        presentationGeneration += 1L
    }
}
