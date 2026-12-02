// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.session

import com.lavacrafter.notes.canvas.CanvasLoadResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

sealed interface DocumentLoadState {
    data object NotLoaded : DocumentLoadState
    data class Loading(val refreshToken: Int) : DocumentLoadState
    data class Loaded(val refreshToken: Int) : DocumentLoadState
    data class Failed(val refreshToken: Int, val cause: Throwable) : DocumentLoadState
}

internal class CanvasDocumentLoadCoordinator {
    @Volatile
    var state: DocumentLoadState = DocumentLoadState.NotLoaded
        private set

    private var completion: CompletableDeferred<AwaitResult>? = null
    private var nextLeaseId = 0L
    private var activeLeaseId: Long? = null
    private var lastLoadResult: CanvasLoadResult? = null

    sealed interface Lease {
        class Owner internal constructor(
            internal val refreshToken: Int,
            internal val leaseId: Long,
        ) : Lease
        class Loaded internal constructor(
            internal val loadResult: CanvasLoadResult,
        ) : Lease
        class Follower internal constructor(
            internal val completion: CompletableDeferred<AwaitResult>,
        ) : Lease
    }

    sealed interface AwaitResult {
        class Completed internal constructor(
            internal val loadResult: CanvasLoadResult,
        ) : AwaitResult
        data object Retry : AwaitResult
        data class Failed(val cause: Throwable) : AwaitResult
    }

    @Synchronized
    fun acquire(refreshToken: Int): Lease {
        val current = state
        if (current is DocumentLoadState.Loaded && current.refreshToken == refreshToken) {
            return Lease.Loaded(requireNotNull(lastLoadResult))
        }
        if (current is DocumentLoadState.Loading && current.refreshToken == refreshToken) {
            return Lease.Follower(requireNotNull(completion))
        }
        completion?.complete(AwaitResult.Retry)
        state = DocumentLoadState.Loading(refreshToken)
        completion = CompletableDeferred()
        activeLeaseId = ++nextLeaseId
        lastLoadResult = null
        return Lease.Owner(refreshToken, requireNotNull(activeLeaseId))
    }

    suspend fun await(follower: Lease.Follower): AwaitResult = follower.completion.await()

    @Synchronized
    fun complete(owner: Lease.Owner, loadResult: CanvasLoadResult): Boolean {
        if (!matches(owner)) return false
        state = DocumentLoadState.Loaded(owner.refreshToken)
        lastLoadResult = loadResult
        completion?.complete(AwaitResult.Completed(loadResult))
        completion = null
        activeLeaseId = null
        return true
    }

    @Synchronized
    fun fail(owner: Lease.Owner, cause: Throwable): Boolean {
        if (!matches(owner)) return false
        state = DocumentLoadState.Failed(owner.refreshToken, cause)
        lastLoadResult = null
        completion?.complete(
            if (cause is CancellationException) AwaitResult.Retry else AwaitResult.Failed(cause),
        )
        completion = null
        activeLeaseId = null
        return true
    }

    @Synchronized
    fun reset() {
        completion?.complete(AwaitResult.Retry)
        completion = null
        activeLeaseId = null
        lastLoadResult = null
        state = DocumentLoadState.NotLoaded
    }

    private fun matches(owner: Lease.Owner): Boolean =
        state is DocumentLoadState.Loading &&
            (state as DocumentLoadState.Loading).refreshToken == owner.refreshToken &&
            activeLeaseId == owner.leaseId
}
