// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.ArrayDeque
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderMemoryAllocatorTest {
    @Test
    fun protectedInfeasibleHeadDoesNotBlockSmallerFeasibleWaiter() {
        val allocator = RenderMemoryAllocator(100, transitionHeadroomBytes = 0)
        val holder = allocator.registerConsumer("protected")
        val protected = (holder.reserve(request("protected", 80).copy(
            residency = RenderMemoryAllocator.Residency.RESIDENT, reclaimable = false)) as
            RenderMemoryAllocator.Reservation.Granted).lease
        val notifications = AtomicLong()
        val first = allocator.registerConsumer("large", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { notifications.incrementAndGet() }))
        val second = allocator.registerConsumer("small")
        assertTrue(first.reserve(request("large", 40)) is RenderMemoryAllocator.Reservation.Denied)
        val small = second.reserve(request("small", 10)) as RenderMemoryAllocator.Reservation.Granted
        assertEquals(90L, allocator.snapshot().grantedBytes)
        assertEquals(0L, notifications.get())
        holder.release(protected)
        assertEquals(1L, notifications.get())
        val large = first.reserve(request("large", 40)) as RenderMemoryAllocator.Reservation.Granted
        first.release(large.lease); second.release(small.lease)
        holder.close(); first.close(); second.close()
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun temporarilyInFlightHeadRemainsQueuedAndRegainsTurnAfterRelease() {
        val allocator = RenderMemoryAllocator(100, transitionHeadroomBytes = 0)
        val holder = allocator.registerConsumer("worker")
        val inFlight = (holder.reserve(request("worker", 80)) as RenderMemoryAllocator.Reservation.Granted).lease
        val first = allocator.registerConsumer("large")
        val second = allocator.registerConsumer("small")
        assertTrue(first.reserve(request("large", 40)) is RenderMemoryAllocator.Reservation.Denied)
        val small = second.reserve(request("small", 10)) as RenderMemoryAllocator.Reservation.Granted
        holder.release(inFlight)
        assertTrue(second.reserve(request("small", 10)) is RenderMemoryAllocator.Reservation.Denied)
        val large = first.reserve(request("large", 40)) as RenderMemoryAllocator.Reservation.Granted
        first.release(large.lease); second.release(small.lease)
        first.close(); second.close(); holder.close()
    }

    @Test
    fun observedReservationPeakSurvivesResizeAndPhysicalRelease() {
        val allocator = RenderMemoryAllocator(100)
        val owner = allocator.registerConsumer("peak")
        val first = (owner.reserve(request("peak", 40)) as RenderMemoryAllocator.Reservation.Granted).lease
        val second = (owner.reserve(request("peak", 20)) as RenderMemoryAllocator.Reservation.Granted).lease
        assertEquals(60L, allocator.snapshot().peakGrantedBytes)
        assertTrue(owner.resize(second, 50))
        assertEquals(90L, allocator.snapshot().peakGrantedBytes)
        assertTrue(owner.resize(second, 10))
        owner.release(first); owner.release(second); owner.close()
        assertEquals(0L, allocator.snapshot().grantedBytes)
        assertEquals(90L, allocator.snapshot().peakGrantedBytes)
    }

    @Test
    fun retiringDisplayProtectionWakesEligibleWaiterToReclaimRedundantResidentPixels() {
        val allocator = RenderMemoryAllocator(100)
        lateinit var owner: RenderMemoryAllocator.ConsumerHandle
        lateinit var lease: RenderMemoryAllocator.Lease
        owner = allocator.registerConsumer("display", RenderMemoryAllocator.ConsumerCallbacks(
            onReclaim = { reclaim -> if (lease.id in reclaim.leaseIds) owner.release(lease) }))
        val protected = request("display", 100, RenderMemoryAllocator.Priority.OLD_BUCKET)
            .copy(residency = RenderMemoryAllocator.Residency.RESIDENT, reclaimable = false)
        lease = (owner.reserve(protected) as RenderMemoryAllocator.Reservation.Granted).lease
        val notifications = ArrayDeque<Long>()
        val waiter = allocator.registerConsumer("repair", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { notifications.add(it) }))
        assertTrue(waiter.reserve(request("repair", 100)) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(notifications.isEmpty())
        // Actual replacement has drawn, but the redundant source remains in spare local cache.
        // No pixels were physically released; a retry can now legitimately reclaim them.
        val redundant = protected.copy(reclaimable = true)
        assertTrue(owner.retag(lease, redundant))
        assertEquals("new reclaim eligibility must wake the waiting owner", 1, notifications.size)
        val generation = allocator.snapshot().generation
        repeat(5) { assertTrue(owner.retag(lease, redundant)) }
        assertEquals("unchanged tags are not new budget generations", generation, allocator.snapshot().generation)
        assertEquals(1, notifications.size)
        val replacement = waiter.reserve(request("repair", 100)) as RenderMemoryAllocator.Reservation.Granted
        waiter.release(replacement.lease)
        owner.close(); waiter.close()
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun fifoWaitersCannotBeBargedAndEachGetsOneTurn() {
        val allocator = RenderMemoryAllocator(100)
        val callbacks = ArrayDeque<() -> Unit>()
        val holder = allocator.registerConsumer("holder")
        val held = (holder.reserve(request("holder", 100)) as RenderMemoryAllocator.Reservation.Granted).lease
        fun waiter(owner: String) = allocator.registerConsumer(owner,
            RenderMemoryAllocator.ConsumerCallbacks(onBudgetAvailable = { callbacks.add { } }))
        val first = waiter("first")
        val second = waiter("second")
        val r1 = request("first", 100)
        val r2 = request("second", 100)
        assertTrue(first.reserve(r1) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(second.reserve(r2) is RenderMemoryAllocator.Reservation.Denied)

        holder.release(held)
        assertEquals(1, callbacks.size)
        val barging = holder.reserve(request("holder", 100)) as RenderMemoryAllocator.Reservation.Denied
        assertEquals(RenderMemoryAllocator.DeniedReason.OWNER_TURN_PENDING, barging.reason)
        val firstLease = (first.reserve(r1) as RenderMemoryAllocator.Reservation.Granted).lease
        assertTrue(second.reserve(r2) is RenderMemoryAllocator.Reservation.Denied)
        // Only the eligible first owner is notified until it takes its turn.
        assertEquals(1, callbacks.size)
        first.release(firstLease)
        assertTrue(second.reserve(r2) is RenderMemoryAllocator.Reservation.Granted)
    }

    @Test
    fun changedImpossibleWaiterCannotStrandTheNextOwner() {
        val allocator = RenderMemoryAllocator(100)
        val holder = allocator.registerConsumer("holder")
        val held = (holder.reserve(request("holder", 100)) as RenderMemoryAllocator.Reservation.Granted).lease
        val first = allocator.registerConsumer("first")
        val notifications = AtomicLong()
        val second = allocator.registerConsumer("second", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { notifications.incrementAndGet() }))
        assertTrue(first.reserve(request("first", 50)) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(second.reserve(request("second", 50)) is RenderMemoryAllocator.Reservation.Denied)
        val impossible = first.reserve(request("first", 101)) as RenderMemoryAllocator.Reservation.Denied
        assertEquals(RenderMemoryAllocator.DeniedReason.REQUEST_EXCEEDS_CAP, impossible.reason)
        holder.release(held)
        assertEquals(1L, notifications.get())
        val granted = second.reserve(request("second", 50)) as RenderMemoryAllocator.Reservation.Granted
        second.release(granted.lease)
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun declaredNextReplacementReservesItsBoundRatherThanAFixedPercentage() {
        val allocator = RenderMemoryAllocator(100, transitionHeadroomBytes = 5)
        val history = allocator.registerConsumer("history")
        val pdf = allocator.registerConsumer("pdf")
        history.publishWorkingSet(listOf(workingSet("history", 30).copy(
            priority = RenderMemoryAllocator.Priority.TRANSITION_HEADROOM)))
        pdf.publishWorkingSet(listOf(workingSet("pdf", 20).copy(
            priority = RenderMemoryAllocator.Priority.TRANSITION_HEADROOM)))
        val speculative = allocator.registerConsumer("spec")
        val spare = (speculative.reserve(request("spec", 50, RenderMemoryAllocator.Priority.SPECULATIVE)) as
            RenderMemoryAllocator.Reservation.Granted).lease
        assertTrue(speculative.reserve(request("spec", 1, RenderMemoryAllocator.Priority.SPECULATIVE)) is
            RenderMemoryAllocator.Reservation.Denied)
        val inkOutput = (history.reserve(request("history", 30)) as RenderMemoryAllocator.Reservation.Granted).lease
        val pdfOutput = (pdf.reserve(request("pdf", 20)) as RenderMemoryAllocator.Reservation.Granted).lease
        assertEquals(100L, allocator.snapshot().grantedBytes)
        speculative.cancelWaitingReservation()
        speculative.release(spare)
        history.release(inkOutput)
        pdf.release(pdfOutput)
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun waitingAdmissionSkipsHigherPriorityFirstAndStaleHeadIsRemoved() {
        val allocator = RenderMemoryAllocator(100)
        val pending = ArrayDeque<() -> Unit>()
        val holder = allocator.registerConsumer("holder")
        val held = (holder.reserve(request("holder", 100)) as RenderMemoryAllocator.Reservation.Granted).lease
        fun handle(owner: String) = allocator.registerConsumer(owner,
            RenderMemoryAllocator.ConsumerCallbacks(onBudgetAvailable = { pending.add { } }))
        val low = handle("low")
        val high = handle("high")
        val lowRequest = request("low", 100, RenderMemoryAllocator.Priority.SPECULATIVE)
        val highRequest = request("high", 100)
        assertTrue(low.reserve(lowRequest) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(high.reserve(highRequest) is RenderMemoryAllocator.Reservation.Denied)
        holder.release(held)
        val highLease = (high.reserve(highRequest) as RenderMemoryAllocator.Reservation.Granted).lease
        assertTrue(low.reserve(lowRequest) is RenderMemoryAllocator.Reservation.Denied)
        high.release(highLease)
        assertTrue(low.reserve(lowRequest) is RenderMemoryAllocator.Reservation.Granted)
    }

    @Test
    fun staleWorkingSetWaiterAndImpossibleRequestDoNotBlockAdmission() {
        val allocator = RenderMemoryAllocator(100)
        val callbacks = ArrayDeque<() -> Unit>()
        val holder = allocator.registerConsumer("holder")
        val held = (holder.reserve(request("holder", 100)) as RenderMemoryAllocator.Reservation.Granted).lease
        val stale = allocator.registerConsumer("stale", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { callbacks.add { } },
        ))
        val viable = allocator.registerConsumer("viable", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { callbacks.add { } },
        ))
        assertTrue(stale.reserve(request("stale", 100)) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(viable.reserve(request("viable", 100)) is RenderMemoryAllocator.Reservation.Denied)
        stale.publishWorkingSet(listOf(workingSet("stale", 1)))
        val generation = allocator.snapshot().generation
        stale.publishWorkingSet(emptyList())
        assertEquals(generation + 1, allocator.snapshot().generation)
        val unchanged = stale.publishWorkingSet(emptyList())
        assertEquals(generation + 1, unchanged.generation)
        holder.release(held)
        assertTrue(viable.reserve(request("viable", 100)) is RenderMemoryAllocator.Reservation.Granted)

        val impossible = allocator.registerConsumer("impossible")
        assertTrue(impossible.reserve(request("impossible", 101)) is RenderMemoryAllocator.Reservation.Denied)
    }

    @Test
    fun delayedNotificationsAreSingleAndOnlyEligibleHeadCanReserve() {
        val allocator = RenderMemoryAllocator(100)
        val notifications = ArrayDeque<() -> Unit>()
        val holder = allocator.registerConsumer("holder")
        val lease = (holder.reserve(request("holder", 100)) as RenderMemoryAllocator.Reservation.Granted).lease
        val attempts = mutableListOf<RenderMemoryAllocator.Reservation>()
        lateinit var first: RenderMemoryAllocator.ConsumerHandle
        lateinit var second: RenderMemoryAllocator.ConsumerHandle
        first = allocator.registerConsumer("first", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { notifications.add { attempts.add(first.reserve(request("first", 100))) } },
        ))
        second = allocator.registerConsumer("second", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { notifications.add { attempts.add(second.reserve(request("second", 100))) } },
        ))
        assertTrue(first.reserve(request("first", 100)) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(second.reserve(request("second", 100)) is RenderMemoryAllocator.Reservation.Denied)
        holder.release(lease)
        assertEquals(1, notifications.size)
        notifications.removeFirst().invoke()
        assertTrue(attempts.single() is RenderMemoryAllocator.Reservation.Granted)
        // Notification delivery may lag; the ineligible second owner cannot take capacity.
        assertTrue(second.reserve(request("second", 100)) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun cancelingWaiterAdvancesHeadWithoutCallbackStorm() {
        val allocator = RenderMemoryAllocator(100)
        val notifications = ArrayDeque<() -> Unit>()
        val holder = allocator.registerConsumer("holder")
        val lease = (holder.reserve(request("holder", 100)) as RenderMemoryAllocator.Reservation.Granted).lease
        val canceled = allocator.registerConsumer("canceled", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { notifications.add { } },
        ))
        val next = allocator.registerConsumer("next", RenderMemoryAllocator.ConsumerCallbacks(
            onBudgetAvailable = { notifications.add { } },
        ))
        assertTrue(canceled.reserve(request("canceled", 100)) is RenderMemoryAllocator.Reservation.Denied)
        assertTrue(next.reserve(request("next", 100)) is RenderMemoryAllocator.Reservation.Denied)
        canceled.cancelWaitingReservation()
        val generation = allocator.snapshot().generation
        next.publishWorkingSet(emptyList())
        assertEquals(generation, allocator.snapshot().generation)
        holder.release(lease)
        assertTrue(next.reserve(request("next", 100)) is RenderMemoryAllocator.Reservation.Granted)
        assertEquals(1, notifications.size)
    }

    @Test
    fun acquireResizeTransferReleaseConservesBytesWithoutDoubleCounting() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val consumer = allocator.registerConsumer("pdf")

        val lease = consumer.reserve(request("pdf", 60L))
            .let { it as RenderMemoryAllocator.Reservation.Granted }
            .lease
        assertEquals(60L, allocator.snapshot().transientBytes)

        assertTrue(consumer.resize(lease, 40L))
        assertTrue(consumer.transfer(lease, RenderMemoryAllocator.Residency.RESIDENT))

        val resident = allocator.snapshot()
        assertEquals(40L, resident.grantedBytes)
        assertEquals(0L, resident.transientBytes)
        assertEquals(40L, resident.residentBytes)

        consumer.release(lease)
        assertEquals(0L, allocator.snapshot().grantedBytes)
        consumer.close()
    }

    @Test
    fun deniedResizeGrowthRecoversWhenOnlyGrowthBytesBecomeAvailable() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        lateinit var grower: RenderMemoryAllocator.ConsumerHandle
        lateinit var growingLease: RenderMemoryAllocator.Lease
        val recovered = AtomicBoolean(false)
        grower = allocator.registerConsumer(
            "grower",
            RenderMemoryAllocator.ConsumerCallbacks(
                onBudgetAvailable = {
                    recovered.set(grower.resize(growingLease, 100L))
                },
            ),
        )
        growingLease = (grower.reserve(request("grower", 60L)) as RenderMemoryAllocator.Reservation.Granted).lease
        val blocker = allocator.registerConsumer("blocker")
        val blockingLease = (blocker.reserve(request("blocker", 40L)) as
            RenderMemoryAllocator.Reservation.Granted).lease

        assertFalse(grower.resize(growingLease, 100L))
        blocker.release(blockingLease)

        assertTrue(recovered.get())
        assertEquals(100L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun resizeRechecksCurrentLeaseBytesAfterReentrantReclaim() {
        val allocator = RenderMemoryAllocator(100)
        val grower = allocator.registerConsumer("grower")
        val growing = (grower.reserve(request("grower", 40)) as RenderMemoryAllocator.Reservation.Granted).lease
        lateinit var blocker: RenderMemoryAllocator.ConsumerHandle
        lateinit var blocking: RenderMemoryAllocator.Lease
        blocker = allocator.registerConsumer("blocker", RenderMemoryAllocator.ConsumerCallbacks(onReclaim = {
            assertTrue(grower.resize(growing, 20))
            blocker.release(blocking)
        }))
        blocking = (blocker.reserve(request("blocker", 60,
            RenderMemoryAllocator.Priority.SPECULATIVE, RenderMemoryAllocator.Residency.RESIDENT)) as
            RenderMemoryAllocator.Reservation.Granted).lease
        assertTrue(grower.resize(growing, 100))
        assertEquals(100L, growing.snapshot()!!.bytes)
        assertEquals(100L, allocator.snapshot().grantedBytes)
        grower.release(growing)
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun reservationOnClosedHandleIsCountedAsDenied() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val consumer = allocator.registerConsumer("closed")
        consumer.close()

        val result = consumer.reserve(request("closed", 10L))

        assertTrue(result is RenderMemoryAllocator.Reservation.Denied)
        assertEquals(1L, allocator.snapshot().deniedCount)
    }

    @Test
    fun unregisterStopsAdmissionButKeepsOutstandingPhysicalCharges() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val consumer = allocator.registerConsumer("history")
        val transient = (consumer.reserve(request("history", 30L)) as RenderMemoryAllocator.Reservation.Granted).lease
        val resident = (consumer.reserve(request("history", 40L)) as RenderMemoryAllocator.Reservation.Granted).lease
        consumer.transfer(resident, RenderMemoryAllocator.Residency.RESIDENT)
        consumer.publishWorkingSet(listOf(workingSet("history", 80L)))

        consumer.unregisterConsumer()

        val snapshot = allocator.snapshot()
        assertEquals(70L, snapshot.grantedBytes)
        assertEquals(2, snapshot.leaseCount)
        assertEquals(0, snapshot.consumerCount)
        assertEquals(0L, snapshot.totalVisibleExactWorkingSetBytes)
        assertTrue(consumer.reserve(request("history", 1L)) is RenderMemoryAllocator.Reservation.Denied)
        val other = allocator.registerConsumer("other")
        assertTrue(other.reserve(request("other", 40L)) is RenderMemoryAllocator.Reservation.Denied)
        // Physical owners can release after unregister. Duplicate releases remain harmless.
        consumer.release(transient)
        consumer.release(transient)
        assertEquals(40L, allocator.snapshot().grantedBytes)
        consumer.release(resident)
        assertEquals(0L, allocator.snapshot().grantedBytes)
        assertEquals(0, allocator.snapshot().leaseCount)
    }

    @Test
    fun reclaimNamesTheReservationThatCausedItForAttribution() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        lateinit var holder: RenderMemoryAllocator.ConsumerHandle
        lateinit var lease: RenderMemoryAllocator.Lease
        val received = mutableListOf<RenderMemoryAllocator.ReclaimRequest>()
        holder = allocator.registerConsumer("history-1", RenderMemoryAllocator.ConsumerCallbacks(onReclaim = { reclaim ->
            received += reclaim
            holder.release(lease)
        }))
        lease = (holder.reserve(request("history-1", 80L, RenderMemoryAllocator.Priority.OLD_BUCKET,
            RenderMemoryAllocator.Residency.RESIDENT)) as RenderMemoryAllocator.Reservation.Granted).lease
        val pdf = allocator.registerConsumer("pdf-2")

        val granted = pdf.reserve(request("pdf-2", 70L, tag = "visible-tile")) as RenderMemoryAllocator.Reservation.Granted

        val reclaim = received.single()
        assertEquals("pdf-2", reclaim.incomingOwnerId)
        assertEquals("visible-tile", reclaim.incomingTag)
        assertEquals(RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, reclaim.incomingPriority)
        pdf.release(granted.lease); holder.close(); pdf.close()
    }

    @Test
    fun visibleExactSynchronouslyReclaimsSpeculativeAndCallbackCanReenter() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        lateinit var speculative: RenderMemoryAllocator.ConsumerHandle
        lateinit var speculativeLease: RenderMemoryAllocator.Lease
        val callbackReentered = AtomicBoolean(false)
        speculative = allocator.registerConsumer(
            "image",
            RenderMemoryAllocator.ConsumerCallbacks(
                onReclaim = { reclaim ->
                    assertTrue(reclaim.leaseIds.contains(speculativeLease.id))
                    // Both calls reenter allocator state and must not deadlock.
                    allocator.snapshot()
                    speculative.release(speculativeLease)
                    callbackReentered.set(true)
                },
            ),
        )
        speculativeLease = (speculative.reserve(
            request(
                owner = "image",
                bytes = 80L,
                priority = RenderMemoryAllocator.Priority.SPECULATIVE,
                residency = RenderMemoryAllocator.Residency.RESIDENT,
            ),
        ) as RenderMemoryAllocator.Reservation.Granted).lease
        val visible = allocator.registerConsumer("pdf")

        val result = visible.reserve(
            request("pdf", 70L, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH),
        )

        assertTrue(callbackReentered.get())
        assertTrue(result is RenderMemoryAllocator.Reservation.Granted)
        assertEquals(70L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun visibleExactCanReclaimSameConsumersSpeculativeLease() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        lateinit var consumer: RenderMemoryAllocator.ConsumerHandle
        lateinit var speculative: RenderMemoryAllocator.Lease
        consumer = allocator.registerConsumer(
            "mixed",
            RenderMemoryAllocator.ConsumerCallbacks(onReclaim = { reclaim ->
                if (speculative.id in reclaim.leaseIds) consumer.release(speculative)
            }),
        )
        speculative = (consumer.reserve(request(
            "mixed",
            80L,
            RenderMemoryAllocator.Priority.SPECULATIVE,
            RenderMemoryAllocator.Residency.RESIDENT,
        )) as RenderMemoryAllocator.Reservation.Granted).lease

        val visible = consumer.reserve(request(
            "mixed",
            70L,
            RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
        ))

        assertTrue(visible is RenderMemoryAllocator.Reservation.Granted)
        assertEquals(70L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun lowerPriorityCannotConsumeReservedTransitionHeadroom() {
        val allocator = RenderMemoryAllocator(capBytes = 100L, transitionHeadroomBytes = 20L)
        val speculative = allocator.registerConsumer("spec")
        assertTrue(speculative.reserve(request(
            "spec",
            80L,
            RenderMemoryAllocator.Priority.SPECULATIVE,
        )) is RenderMemoryAllocator.Reservation.Granted)
        assertTrue(speculative.reserve(request(
            "spec",
            1L,
            RenderMemoryAllocator.Priority.SPECULATIVE,
        )) is RenderMemoryAllocator.Reservation.Denied)

        val transition = allocator.registerConsumer("transition")
        assertTrue(transition.reserve(request(
            "transition",
            20L,
            RenderMemoryAllocator.Priority.TRANSITION_HEADROOM,
        )) is RenderMemoryAllocator.Reservation.Granted)
        assertEquals(100L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun pdfHistoryAndScratchShareOneCapAndTransferIsSingleAccounting() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val pdf = allocator.registerConsumer("pdf")
        val history = allocator.registerConsumer("history")
        val pdfLease = (pdf.reserve(request("pdf", 35L)) as RenderMemoryAllocator.Reservation.Granted).lease
        val historyLease = (history.reserve(request("history", 45L)) as RenderMemoryAllocator.Reservation.Granted).lease
        pdf.transfer(pdfLease, RenderMemoryAllocator.Residency.RESIDENT)
        history.transfer(historyLease, RenderMemoryAllocator.Residency.RESIDENT)

        val scratch = pdf.reserve(request("pdf", 20L, resource = RenderMemoryAllocator.ResourceKind.SCRATCH))
        assertTrue(scratch is RenderMemoryAllocator.Reservation.Granted)
        assertEquals(100L, allocator.snapshot().grantedBytes)
        pdf.transfer((scratch as RenderMemoryAllocator.Reservation.Granted).lease,
            RenderMemoryAllocator.Residency.RESIDENT)
        assertEquals(100L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun releaseNotifiesDeniedConsumerAndAllowsAutomaticRetry() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val holder = allocator.registerConsumer("holder")
        val held = (holder.reserve(request(
            "holder",
            100L,
            RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
            RenderMemoryAllocator.Residency.RESIDENT,
        )) as RenderMemoryAllocator.Reservation.Granted).lease
        lateinit var waiter: RenderMemoryAllocator.ConsumerHandle
        val recovered = AtomicBoolean(false)
        waiter = allocator.registerConsumer(
            "waiter",
            RenderMemoryAllocator.ConsumerCallbacks(
                onBudgetAvailable = {
                    recovered.set(waiter.reserve(request(
                        "waiter",
                        100L,
                        RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
                    )) is RenderMemoryAllocator.Reservation.Granted)
                },
            ),
        )
        assertTrue(waiter.reserve(request(
            "waiter",
            100L,
            RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
        )) is RenderMemoryAllocator.Reservation.Denied)

        holder.release(held)

        assertTrue(recovered.get())
        assertEquals(100L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun workingSetPlanAggregatesAllPanesWithGeneration() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val first = allocator.registerConsumer("pane-1")
        val second = allocator.registerConsumer("pane-2")
        val firstPlan = first.publishWorkingSet(listOf(workingSet("pane-1", 60L)))
        val secondPlan = second.publishWorkingSet(listOf(workingSet("pane-2", 50L)))

        assertTrue(secondPlan.generation > firstPlan.generation)
        assertEquals(110L, secondPlan.totalVisibleExactBytes)
        assertEquals(50L, secondPlan.ownerVisibleExactBytes)
        assertFalse(secondPlan.fitsProcessCap)
    }

    @Test
    fun workingSetAccountingSaturatesInsteadOfOverflowing() {
        val allocator = RenderMemoryAllocator(capBytes = Long.MAX_VALUE)
        val first = allocator.registerConsumer("pane-1")
        val second = allocator.registerConsumer("pane-2")
        first.publishWorkingSet(listOf(workingSet("pane-1", Long.MAX_VALUE)))

        val plan = second.publishWorkingSet(listOf(workingSet("pane-2", Long.MAX_VALUE)))

        assertEquals(Long.MAX_VALUE, plan.totalVisibleExactBytes)
        assertFalse(plan.fitsProcessCap)
    }

    @Test
    fun concurrentReservationsNeverExceedCap() {
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val consumers = (0 until 8).map { allocator.registerConsumer("owner-$it") }
        val start = CountDownLatch(1)
        val done = CountDownLatch(consumers.size)
        val maximum = AtomicLong(0L)
        val executor = Executors.newFixedThreadPool(consumers.size)
        consumers.forEachIndexed { index, consumer ->
            executor.execute {
                start.await()
                repeat(100) { iteration ->
                    val result = consumer.reserve(request("owner-$index", 10L, tag = "$index-$iteration"))
                    if (result is RenderMemoryAllocator.Reservation.Granted) {
                        maximum.accumulateAndGet(allocator.snapshot().grantedBytes, ::maxOf)
                        consumer.release(result.lease)
                    }
                }
                done.countDown()
            }
        }
        start.countDown()

        assertTrue(done.await(5L, TimeUnit.SECONDS))
        executor.shutdownNow()
        assertTrue(maximum.get() <= 100L)
        assertTrue(allocator.snapshot().grantedBytes <= 100L)
    }

    @Test
    fun shadowAccountingReportsResidentDelta() {
        val reported = AtomicLong(45L)
        val allocator = RenderMemoryAllocator(capBytes = 100L)
        val consumer = allocator.registerConsumer(
            "pdf",
            RenderMemoryAllocator.ConsumerCallbacks(currentResidentBytes = reported::get),
        )
        val lease = (consumer.reserve(request("pdf", 40L)) as RenderMemoryAllocator.Reservation.Granted).lease
        consumer.transfer(lease, RenderMemoryAllocator.Residency.RESIDENT)

        val snapshot = allocator.snapshot()
        assertEquals(45L, snapshot.shadowReportedResidentBytes)
        assertEquals(5L, snapshot.shadowResidentDeltaBytes)
    }

    private fun workingSet(owner: String, bytes: Long) = request(
        owner = owner,
        bytes = bytes,
        priority = RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
        resource = RenderMemoryAllocator.ResourceKind.WORKING_SET,
        residency = RenderMemoryAllocator.Residency.RESIDENT,
    )

    @Test
    fun ownerUsageGroupsGrantedBytesByCurrentPriorityAndWorkingSet() {
        val allocator = RenderMemoryAllocator(100, transitionHeadroomBytes = 0)
        val visible = allocator.registerConsumer("visible")
        val hidden = allocator.registerConsumer("hidden")
        visible.publishWorkingSet(listOf(workingSet("visible", 30)))
        val exact = (visible.reserve(request("visible", 30, residency = RenderMemoryAllocator.Residency.RESIDENT)) as
            RenderMemoryAllocator.Reservation.Granted).lease
        val guard = (visible.reserve(request("visible", 10, RenderMemoryAllocator.Priority.GUARD,
            RenderMemoryAllocator.Residency.RESIDENT)) as RenderMemoryAllocator.Reservation.Granted).lease
        val old = (hidden.reserve(request("hidden", 20, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
            RenderMemoryAllocator.Residency.RESIDENT)) as RenderMemoryAllocator.Reservation.Granted).lease
        // A retag (e.g. after the demand moved on) is what the usage reports, not the original request.
        assertTrue(hidden.retag(old, requireNotNull(old.snapshot()).copy(priority = RenderMemoryAllocator.Priority.OLD_BUCKET)))
        val usage = allocator.ownerUsage().associateBy { it.ownerId }
        assertEquals(mapOf(RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH to 30L, RenderMemoryAllocator.Priority.GUARD to 10L),
            usage.getValue("visible").bytesByPriority)
        assertEquals(30L, usage.getValue("visible").visibleExactWorkingSetBytes)
        assertEquals(1, usage.getValue("visible").workingSetSize)
        assertEquals(mapOf(RenderMemoryAllocator.Priority.OLD_BUCKET to 20L), usage.getValue("hidden").bytesByPriority)
        assertEquals(0, usage.getValue("hidden").workingSetSize)
        assertEquals(mapOf(RenderMemoryAllocator.Residency.RESIDENT to 20L), usage.getValue("hidden").bytesByResidency)
        visible.release(exact); visible.release(guard); hidden.release(old)
        visible.close(); hidden.close()
        assertEquals(emptyList<RenderMemoryAllocator.OwnerUsage>(), allocator.ownerUsage())
    }

    private fun request(
        owner: String,
        bytes: Long,
        priority: RenderMemoryAllocator.Priority = RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
        residency: RenderMemoryAllocator.Residency = RenderMemoryAllocator.Residency.TRANSIENT,
        resource: RenderMemoryAllocator.ResourceKind = RenderMemoryAllocator.ResourceKind.HIGH,
        tag: String = "$owner-$bytes-$priority",
    ) = RenderMemoryAllocator.Request(
        ownerId = owner,
        paneId = owner,
        documentId = "document",
        resourceKind = resource,
        priority = priority,
        bucket = "1000",
        demandRevision = 1L,
        bytes = bytes,
        residency = residency,
        tag = tag,
        reclaimable = residency == RenderMemoryAllocator.Residency.RESIDENT,
    )
}
