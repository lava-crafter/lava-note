// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.session

import com.lavacrafter.notes.canvas.CanvasLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test

class CanvasDocumentLoadCoordinatorTest {
    private val loadResult = CanvasLoadResult(
        savedCanvasWidth = 100f,
        savedCanvasHeight = 200f,
        savedCanvasPageHeight = 50f,
        pendingOperationCount = 0,
        previewMissing = false,
        contentLoaded = true,
    )

    @Test fun `same loaded token is idempotent and a refresh token reloads`() {
        val coordinator = CanvasDocumentLoadCoordinator()
        val owner = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Owner
        assertTrue(coordinator.complete(owner, loadResult))
        val loaded = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Loaded
        assertEquals(loadResult, loaded.loadResult)
        assertTrue(coordinator.acquire(1) is CanvasDocumentLoadCoordinator.Lease.Owner)
    }

    @Test fun `follower waits for shared load completion`() = runBlocking {
        val coordinator = CanvasDocumentLoadCoordinator()
        val owner = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Owner
        val follower = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Follower
        val waiter = async { coordinator.await(follower) }
        coordinator.complete(owner, loadResult)
        val result = waiter.await() as CanvasDocumentLoadCoordinator.AwaitResult.Completed
        assertEquals(loadResult, result.loadResult)
    }

    @Test fun `failed shared load releases follower and permits retry`() = runBlocking {
        val coordinator = CanvasDocumentLoadCoordinator()
        val owner = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Owner
        val follower = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Follower
        val waiter = async { coordinator.await(follower) }
        coordinator.fail(owner, IllegalStateException("load failed"))
        val result = waiter.await() as CanvasDocumentLoadCoordinator.AwaitResult.Failed
        assertTrue(result.cause.message?.contains("load failed") == true)
        assertTrue(coordinator.acquire(0) is CanvasDocumentLoadCoordinator.Lease.Owner)
    }

    @Test fun `owner cancellation lets followers retry without accepting stale completion`() = runBlocking {
        val coordinator = CanvasDocumentLoadCoordinator()
        val firstOwner = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Owner
        val follower = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Follower
        val waiter = async { coordinator.await(follower) }

        assertTrue(coordinator.fail(firstOwner, kotlinx.coroutines.CancellationException("owner disposed")))
        assertEquals(CanvasDocumentLoadCoordinator.AwaitResult.Retry, waiter.await())

        val retryOwner = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Owner
        assertFalse(coordinator.complete(firstOwner, loadResult))
        assertTrue(coordinator.complete(retryOwner, loadResult))
        assertTrue(coordinator.acquire(0) is CanvasDocumentLoadCoordinator.Lease.Loaded)
    }

    @Test fun `new refresh token makes existing followers retry`() = runBlocking {
        val coordinator = CanvasDocumentLoadCoordinator()
        coordinator.acquire(0)
        val follower = coordinator.acquire(0) as CanvasDocumentLoadCoordinator.Lease.Follower
        val waiter = async { coordinator.await(follower) }

        assertTrue(coordinator.acquire(1) is CanvasDocumentLoadCoordinator.Lease.Owner)
        assertEquals(CanvasDocumentLoadCoordinator.AwaitResult.Retry, waiter.await())
    }
}
