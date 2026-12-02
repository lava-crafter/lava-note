// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-level render-memory broker.
 *
 * The broker owns admission and byte accounting only. Consumers continue to own cache eviction,
 * raster scheduling, and bitmap lifetime. No consumer callback is invoked while [lock] is held.
 * Granted bytes cover only connected, controlled allocations, not all process/native/GPU memory.
 */
internal class RenderMemoryAllocator(
    val capBytes: Long,
    private val transitionHeadroomBytes: Long = 0L,
) {
    init {
        require(capBytes > 0L) { "Render memory cap must be positive" }
        require(transitionHeadroomBytes in 0L..capBytes) { "Transition headroom must fit inside the cap" }
    }

    enum class ResourceKind {
        BASE,
        HIGH,
        SCRATCH,
        WORKING_SET,
    }

    /** Lower order is more important and may reclaim leases with a larger order. */
    enum class Priority(val order: Int) {
        VISIBLE_EXACT_HIGH(0),
        VISIBLE_FALLBACK_BASE(1),
        TRANSITION_HEADROOM(2),
        GUARD(3),
        ADJACENT_BASE(4),
        SPECULATIVE(5),
        OLD_BUCKET(6),
    }

    enum class Residency {
        TRANSIENT,
        RESIDENT,
        RETIRED,
    }

    enum class DeniedReason {
        REQUEST_EXCEEDS_CAP,
        HEADROOM_RESERVED,
        LOWER_PRIORITY_MEMORY_PENDING_RECLAIM,
        CAP_EXHAUSTED,
        CONSUMER_UNREGISTERED,
        OWNER_TURN_PENDING,
        PROTECTED_WORKING_SET_EXCEEDS_CAP,
    }

    data class Request(
        val ownerId: String,
        val paneId: String,
        val documentId: String?,
        val resourceKind: ResourceKind,
        val priority: Priority,
        val bucket: String?,
        val demandRevision: Long,
        val bytes: Long,
        val residency: Residency = Residency.TRANSIENT,
        val tag: String,
        /** In-flight native allocations are deliberately not reclaimable. */
        val reclaimable: Boolean = residency == Residency.RESIDENT,
    ) {
        init {
            require(ownerId.isNotBlank()) { "ownerId must not be blank" }
            require(paneId.isNotBlank()) { "paneId must not be blank" }
            require(bytes >= 0L) { "Render memory request bytes must be non-negative" }
            require(tag.isNotBlank()) { "Render memory request tag must not be blank" }
        }
    }

    data class ReclaimRequest(
        val generation: Long,
        val leaseIds: Set<Long>,
        val targetBytes: Long,
        val incomingPriority: Priority,
        /** Whose reservation caused this reclaim; measurement attribution only. */
        val incomingOwnerId: String? = null,
        val incomingTag: String? = null,
    )

    data class ConsumerCallbacks(
        val onReclaim: (ReclaimRequest) -> Unit = {},
        val onBudgetAvailable: (generation: Long) -> Unit = {},
        /** Used only by shadow-accounting diagnostics; never while allocator state is locked. */
        val currentResidentBytes: () -> Long = { 0L },
    )

    sealed interface Reservation {
        data class Granted(val lease: Lease) : Reservation
        data class Denied(
            val reason: DeniedReason,
            val generation: Long,
            val requestedBytes: Long,
            val availableBytes: Long,
        ) : Reservation
    }

    data class AdmissionPlan(
        val generation: Long,
        val totalVisibleExactBytes: Long,
        val ownerVisibleExactBytes: Long,
        val fitsProcessCap: Boolean,
    )

    data class Snapshot(
        val generation: Long,
        val capBytes: Long,
        val grantedBytes: Long,
        val transientBytes: Long,
        val residentBytes: Long,
        val retiredBytes: Long,
        val leaseCount: Int,
        val consumerCount: Int,
        val totalVisibleExactWorkingSetBytes: Long,
        val deniedCount: Long,
        val shadowReportedResidentBytes: Long,
        val shadowResidentDeltaBytes: Long,
        val peakGrantedBytes: Long = 0L,
    )

    /** One consumer's granted bytes by the leases' current priority and residency (read-only accounting). */
    data class OwnerUsage(
        val ownerId: String,
        val visibleExactWorkingSetBytes: Long,
        val workingSetSize: Int,
        val bytesByPriority: Map<Priority, Long>,
        val bytesByResidency: Map<Residency, Long>,
        val leaseCount: Int,
    )

    class Lease internal constructor(
        val id: Long,
        val ownerId: String,
        private val allocator: RenderMemoryAllocator,
    ) {
        fun snapshot(): Request? = allocator.requestFor(this)
    }

    inner class ConsumerHandle internal constructor(
        val ownerId: String,
        private val consumerId: Long,
    ) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        fun reserve(request: Request): Reservation {
            require(request.ownerId == ownerId) { "Request owner does not match consumer handle" }
            return if (closed.get()) {
                deniedForClosed(request.bytes)
            } else {
                reserveInternal(consumerId, request)
            }
        }

        /** Returns false when growing the lease could not be admitted. Shrinks always succeed. */
        fun resize(lease: Lease, actualBytes: Long): Boolean {
            require(actualBytes >= 0L) { "actualBytes must be non-negative" }
            return !closed.get() && resizeInternal(consumerId, lease, actualBytes)
        }

        fun transfer(lease: Lease, residency: Residency): Boolean =
            !closed.get() && transferInternal(consumerId, lease, residency)

        /** Retirement is physical cleanup and remains legal after owner shutdown. */
        fun retireLease(lease: Lease): Boolean = transferInternal(consumerId, lease, Residency.RETIRED)

        /** Updates priority/identity metadata without changing the granted byte count. */
        fun retag(lease: Lease, request: Request): Boolean {
            require(request.ownerId == ownerId) { "Request owner does not match consumer handle" }
            return !closed.get() && retagInternal(consumerId, lease, request)
        }

        fun release(lease: Lease) {
            releaseInternal(consumerId, lease)
        }

        /** Publishes desired viewport memory without reserving it. This forms the global plan generation. */
        fun publishWorkingSet(requests: Collection<Request>): AdmissionPlan {
            requests.forEach { request ->
                require(request.ownerId == ownerId) { "Working-set owner does not match consumer handle" }
                require(request.resourceKind == ResourceKind.WORKING_SET) {
                    "Working-set publication requires WORKING_SET requests"
                }
            }
            return if (closed.get()) emptyAdmissionPlan() else publishWorkingSetInternal(consumerId, requests)
        }

        fun clearWorkingSet(): AdmissionPlan = publishWorkingSet(emptyList())

        /** A superseded or locally infeasible job must not retain admission eligibility. */
        fun cancelWaitingReservation() = cancelWaitingInternal(consumerId)

        fun unregisterConsumer() = close()

        /** Stop admission/callbacks, not physical ownership. Outstanding leases require release. */
        override fun close() {
            if (closed.compareAndSet(false, true)) unregisterInternal(consumerId)
        }
    }

    private data class ConsumerRecord(
        val id: Long,
        val ownerId: String,
        val callbacks: ConsumerCallbacks,
        var workingSet: List<Request> = emptyList(),
    )

    private data class LeaseRecord(
        val lease: Lease,
        val consumerId: Long,
        var request: Request,
        val sequence: Long,
    )

    private data class WaitingRequest(
        val priority: Priority,
        val bytes: Long,
        var notifiedGeneration: Long = -1L,
    )

    private data class CallbackBatch(
        val reclaim: List<Pair<ConsumerCallbacks, ReclaimRequest>> = emptyList(),
        val budgetAvailable: List<Pair<ConsumerCallbacks, Long>> = emptyList(),
    )

    private val lock = Any()
    private val nextConsumerId = AtomicLong(0L)
    private val nextLeaseId = AtomicLong(0L)
    private val nextSequence = AtomicLong(0L)
    private val consumers = LinkedHashMap<Long, ConsumerRecord>()
    private val leases = LinkedHashMap<Long, LeaseRecord>()
    private val waitingConsumers = LinkedHashMap<Long, WaitingRequest>()
    private val pendingReclaimLeaseIds = LinkedHashSet<Long>()
    private var generation = 0L
    private var grantedBytes = 0L
    private var peakGrantedBytes = 0L
    private var deniedCount = 0L

    fun registerConsumer(ownerId: String, callbacks: ConsumerCallbacks = ConsumerCallbacks()): ConsumerHandle {
        require(ownerId.isNotBlank()) { "ownerId must not be blank" }
        val id = nextConsumerId.incrementAndGet()
        synchronized(lock) {
            require(consumers.values.none { it.ownerId == ownerId }) { "Duplicate render-memory ownerId: $ownerId" }
            consumers[id] = ConsumerRecord(id, ownerId, callbacks)
            generation += 1L
        }
        return ConsumerHandle(ownerId, id)
    }

    fun snapshot(includeShadowAccounting: Boolean = true): Snapshot {
        val base = synchronized(lock) {
            val resident = leases.values.sumBytes { it.request.residency == Residency.RESIDENT }
            val retired = leases.values.sumBytes { it.request.residency == Residency.RETIRED }
            val transient = (grantedBytes - resident - retired).coerceAtLeast(0L)
            Snapshot(
                generation = generation,
                capBytes = capBytes,
                grantedBytes = grantedBytes,
                transientBytes = transient,
                residentBytes = resident,
                retiredBytes = retired,
                leaseCount = leases.size,
                consumerCount = consumers.size,
                totalVisibleExactWorkingSetBytes = visibleExactWorkingSetBytesLocked(),
                deniedCount = deniedCount,
                shadowReportedResidentBytes = 0L,
                shadowResidentDeltaBytes = 0L,
                peakGrantedBytes = peakGrantedBytes,
            ) to consumers.values.map { it.callbacks }
        }
        val reported = if (includeShadowAccounting) {
            base.second.fold(0L) { total, callbacks ->
                saturatedAdd(total, runCatching(callbacks.currentResidentBytes).getOrDefault(0L).coerceAtLeast(0L))
            }
        } else {
            base.first.residentBytes
        }
        return base.first.copy(
            shadowReportedResidentBytes = reported,
            shadowResidentDeltaBytes = reported - base.first.residentBytes,
        )
    }

    /**
     * Read-only liveness evidence: who waits, who the admission head is, and how much of the granted
     * memory the allocator could ask owners to reclaim. A frozen [generation] with a non-empty waiter
     * list and a head that never retries is a lost wakeup; an empty eligible set with waiters is a
     * genuine capacity deadlock.
     */
    fun stallDiagnostic(): Map<String, Any?> = synchronized(lock) {
        fun owner(consumerId: Long) = consumers[consumerId]?.ownerId ?: "unregistered:$consumerId"
        val head = firstEligibleWaiterLocked()
        val reclaimable = leases.values.filter { it.request.reclaimable }
        mapOf(
            "generation" to generation,
            "waiters" to waitingConsumers.map { (id, request) ->
                mapOf("owner" to owner(id), "priority" to request.priority.name, "bytes" to request.bytes,
                    "notifiedGeneration" to request.notifiedGeneration)
            },
            "headOwner" to head?.key?.let(::owner),
            "headPriority" to head?.value?.priority?.name,
            "headBytes" to head?.value?.bytes,
            "pendingReclaimLeaseCount" to pendingReclaimLeaseIds.size,
            "reclaimableBytes" to reclaimable.sumBytes { true },
            "reclaimableBytesByPriority" to reclaimable.groupBy { it.request.priority.name }
                .mapValues { (_, records) -> records.sumBytes { true } },
            "nonReclaimableResidentBytes" to leases.values.sumBytes {
                it.request.residency == Residency.RESIDENT && !it.request.reclaimable
            },
            "transientBytes" to leases.values.sumBytes { it.request.residency == Residency.TRANSIENT },
            "ordinaryEffectiveCapBytes" to effectiveCapFor(Priority.SPECULATIVE),
            "deniedCount" to deniedCount,
        )
    }

    /**
     * Per-consumer usage for the pressure-ladder evidence (Phase 6 §109): which priority classes hold the
     * granted bytes, and whether the owner still publishes a working set (an inactive or hidden pane does not).
     */
    fun ownerUsage(): List<OwnerUsage> = synchronized(lock) {
        val byConsumer = leases.values.groupBy { it.consumerId }
        consumers.values.map { consumer ->
            val owned = byConsumer[consumer.id].orEmpty()
            OwnerUsage(
                ownerId = consumer.ownerId,
                visibleExactWorkingSetBytes = visibleExactBytes(consumer.workingSet),
                workingSetSize = consumer.workingSet.size,
                bytesByPriority = owned.groupBy { it.request.priority }.mapValues { (_, records) -> records.sumBytes { true } },
                bytesByResidency = owned.groupBy { it.request.residency }.mapValues { (_, records) -> records.sumBytes { true } },
                leaseCount = owned.size,
            )
        }
    }

    private fun reserveInternal(consumerId: Long, request: Request): Reservation {
        if (request.bytes > capBytes) {
            cancelWaitingInternal(consumerId)
            return deny(consumerId, request.bytes, DeniedReason.REQUEST_EXCEEDS_CAP, 0L)
        }
        attemptReserve(consumerId, request)?.let { return it }

        val callbacks = synchronized(lock) { reclaimCallbacksLocked(consumerId, request) }
        invokeCallbacks(callbacks)
        attemptReserve(consumerId, request)?.let { return it }
        val result = finalReserveOrDeny(consumerId, request)
        if (result is Reservation.Granted) notifyNextWaiter()
        return result
    }

    private fun attemptReserve(consumerId: Long, request: Request): Reservation.Granted? {
        val result = synchronized(lock) {
            if (consumerId !in consumers || !hasAdmissionTurnLocked(consumerId, request.priority)) return@synchronized null
            val effectiveCap = effectiveCapFor(request.priority)
            if (request.bytes > effectiveCap - grantedBytes) return@synchronized null
            grantLocked(consumerId, request)
        }
        if (result != null) notifyNextWaiter()
        return result
    }

    private fun finalReserveOrDeny(consumerId: Long, request: Request): Reservation = synchronized(lock) {
        if (consumerId !in consumers) {
            deniedCount += 1L
            return@synchronized Reservation.Denied(
                DeniedReason.CONSUMER_UNREGISTERED,
                generation,
                request.bytes,
                0L,
            )
        }
        val effectiveCap = effectiveCapFor(request.priority)
        val available = (effectiveCap - grantedBytes).coerceAtLeast(0L)
        if (request.bytes <= available && hasAdmissionTurnLocked(consumerId, request.priority)) {
            return@synchronized grantLocked(consumerId, request)
        }
        val reason = when {
            !hasAdmissionTurnLocked(consumerId, request.priority) -> DeniedReason.OWNER_TURN_PENDING
            request.bytes > capBytes - leases.values.sumBytes {
                it.request.residency == Residency.RESIDENT && !it.request.reclaimable
            } -> DeniedReason.PROTECTED_WORKING_SET_EXCEEDS_CAP
            effectiveCap < capBytes -> DeniedReason.HEADROOM_RESERVED
            leases.values.any {
                it.consumerId in consumers && it.request.reclaimable && it.request.priority.order > request.priority.order
            } -> DeniedReason.LOWER_PRIORITY_MEMORY_PENDING_RECLAIM
            else -> DeniedReason.CAP_EXHAUSTED
        }
        enqueueWaiterLocked(consumerId, request.priority, request.bytes)
        deniedCount += 1L
        Reservation.Denied(reason, generation, request.bytes, available)
    }

    private fun grantLocked(consumerId: Long, request: Request): Reservation.Granted {
        val lease = Lease(nextLeaseId.incrementAndGet(), request.ownerId, this)
        leases[lease.id] = LeaseRecord(lease, consumerId, request, nextSequence.incrementAndGet())
        grantedBytes += request.bytes
        peakGrantedBytes = maxOf(peakGrantedBytes, grantedBytes)
        waitingConsumers.remove(consumerId)
        generation += 1L
        return Reservation.Granted(lease)
    }

    private fun resizeInternal(consumerId: Long, lease: Lease, actualBytes: Long): Boolean {
        val reclaim = synchronized(lock) {
            val record = leases[lease.id]?.takeIf { it.consumerId == consumerId && it.lease === lease }
                ?: return false
            val growth = actualBytes - record.request.bytes
            if (growth > 0L) reclaimCallbacksLocked(consumerId,
                record.request.copy(bytes = growth, tag = "${record.request.tag}#resize"))
            else CallbackBatch()
        }
        invokeCallbacks(reclaim)
        val (resized, notifications) = synchronized(lock) {
            val record = leases[lease.id]?.takeIf { it.consumerId == consumerId && it.lease === lease }
                ?: return false
            // Reclaim callbacks and concurrent resizes can change this very lease.
            val delta = actualBytes - record.request.bytes
            if (delta > 0L && (delta > effectiveCapFor(record.request.priority) - grantedBytes ||
                    !hasAdmissionTurnLocked(consumerId, record.request.priority))) {
                enqueueWaiterLocked(consumerId, record.request.priority, delta)
                deniedCount += 1L
                false to CallbackBatch()
            } else {
                record.request = record.request.copy(bytes = actualBytes)
                grantedBytes += delta
                peakGrantedBytes = maxOf(peakGrantedBytes, grantedBytes)
                waitingConsumers.remove(consumerId)
                generation += 1L
                true to budgetCallbacksLocked()
            }
        }
        invokeCallbacks(notifications)
        return resized
    }

    private fun transferInternal(consumerId: Long, lease: Lease, residency: Residency): Boolean = synchronized(lock) {
        val record = leases[lease.id] ?: return@synchronized false
        if (record.consumerId != consumerId || record.lease !== lease) return@synchronized false
        record.request = record.request.copy(
            residency = residency,
            reclaimable = residency == Residency.RESIDENT,
        )
        generation += 1L
        true
    }

    private fun retagInternal(consumerId: Long, lease: Lease, request: Request): Boolean {
        val callbacks = synchronized(lock) {
            val record = leases[lease.id] ?: return false
            if (record.consumerId != consumerId || record.lease !== lease) return false
            require(request.bytes == record.request.bytes) { "Retag cannot change lease bytes; use resize first" }
            if (record.request == request) return true
            record.request = request
            generation += 1L
            // A source can remain cached after its last contribution was actually replaced.
            // Ending protection creates reclaim eligibility, not physical capacity. Give the
            // eligible waiter a turn to request that reclaim rather than stranding it forever.
            budgetCallbacksLocked()
        }
        invokeCallbacks(callbacks)
        return true
    }

    private fun releaseInternal(consumerId: Long, lease: Lease) {
        val callbacks = synchronized(lock) {
            val record = leases[lease.id] ?: return@synchronized CallbackBatch()
            if (record.consumerId != consumerId || record.lease !== lease) return@synchronized CallbackBatch()
            leases.remove(lease.id)
            pendingReclaimLeaseIds.remove(lease.id)
            grantedBytes = (grantedBytes - record.request.bytes).coerceAtLeast(0L)
            generation += 1L
            budgetCallbacksLocked()
        }
        invokeCallbacks(callbacks)
    }

    private fun publishWorkingSetInternal(consumerId: Long, requests: Collection<Request>): AdmissionPlan {
        val (plan, callbacks) = synchronized(lock) {
            val consumer = consumers[consumerId] ?: return emptyAdmissionPlanLocked()
            val next = requests.toList()
            if (consumer.workingSet == next) return@synchronized admissionPlanLocked(consumer) to CallbackBatch()
            consumer.workingSet = next
            waitingConsumers.remove(consumerId)
            generation += 1L
            admissionPlanLocked(consumer) to budgetCallbacksLocked()
        }
        invokeCallbacks(callbacks)
        return plan
    }

    private fun cancelWaitingInternal(consumerId: Long) {
        val callbacks = synchronized(lock) {
            if (waitingConsumers.remove(consumerId) == null) return@synchronized CallbackBatch()
            generation += 1L
            budgetCallbacksLocked()
        }
        invokeCallbacks(callbacks)
    }

    private fun unregisterInternal(consumerId: Long) {
        val callbacks = synchronized(lock) {
            consumers.remove(consumerId) ?: return@synchronized CallbackBatch()
            // A closed owner may still have native output in flight or draw-guarded retirement.
            // Removing callbacks/working sets must not create fictitious admission capacity.
            waitingConsumers.remove(consumerId)
            generation += 1L
            budgetCallbacksLocked()
        }
        invokeCallbacks(callbacks)
    }

    private fun reclaimCallbacksLocked(consumerId: Long, incoming: Request): CallbackBatch {
        if (consumerId !in consumers || !hasAdmissionTurnLocked(consumerId, incoming.priority)) return CallbackBatch()
        val effectiveCap = effectiveCapFor(incoming.priority)
        val available = (effectiveCap - grantedBytes).coerceAtLeast(0L)
        val required = (incoming.bytes - available).coerceAtLeast(0L)
        if (required == 0L) return CallbackBatch()
        var selectedBytes = 0L
        val selected = leases.values.asSequence()
            .filter { record ->
                record.consumerId in consumers && record.lease.id !in pendingReclaimLeaseIds && record.request.reclaimable &&
                    record.request.priority.order > incoming.priority.order
            }
            .sortedWith(
                compareByDescending<LeaseRecord> { it.request.priority.order }
                    .thenBy { it.sequence },
            )
            .takeWhileInclusive { selectedBytes < required }
            .onEach { selectedBytes = saturatedAdd(selectedBytes, it.request.bytes) }
            .toList()
        if (selected.isEmpty()) return CallbackBatch()
        pendingReclaimLeaseIds += selected.map { it.lease.id }
        val nextGeneration = generation + 1L
        val reclaim = selected.groupBy { it.consumerId }.mapNotNull { (ownerConsumerId, records) ->
            val callback = consumers[ownerConsumerId]?.callbacks ?: return@mapNotNull null
            callback to ReclaimRequest(
                generation = nextGeneration,
                leaseIds = records.mapTo(linkedSetOf()) { it.lease.id },
                targetBytes = records.sumOf { it.request.bytes },
                incomingPriority = incoming.priority,
                incomingOwnerId = incoming.ownerId,
                incomingTag = incoming.tag,
            )
        }
        return CallbackBatch(reclaim = reclaim)
    }

    private fun budgetCallbacksLocked(): CallbackBatch {
        if (waitingConsumers.isEmpty()) return CallbackBatch()
        val (id, request) = firstEligibleWaiterLocked() ?: return CallbackBatch()
        val available = (effectiveCapFor(request.priority) - grantedBytes).coerceAtLeast(0L)
        val reclaimable = leases.values.fold(0L) { total, record ->
            if (record.consumerId in consumers && record.lease.id !in pendingReclaimLeaseIds &&
                record.request.reclaimable && record.request.priority.order > request.priority.order)
                saturatedAdd(total, record.request.bytes) else total
        }
        if (request.bytes > saturatedAdd(available, reclaimable) || request.notifiedGeneration == generation)
            return CallbackBatch()
        val callbacks = consumers[id]?.callbacks ?: return CallbackBatch()
        request.notifiedGeneration = generation
        return CallbackBatch(budgetAvailable = listOf(callbacks to generation))
    }

    // LinkedHashMap preserves FIFO within a priority. Eligibility, not callback timing, prevents
    // the releasing owner (or a faster worker) from taking the same capacity back from a waiter.
    private fun hasAdmissionTurnLocked(consumerId: Long, priority: Priority): Boolean {
        val first = firstEligibleWaiterLocked() ?: return true
        return priority.order < first.value.priority.order || first.key == consumerId
    }

    private fun enqueueWaiterLocked(consumerId: Long, priority: Priority, bytes: Long) {
        val previous = waitingConsumers[consumerId]
        if (previous?.priority == priority && previous.bytes == bytes) return
        waitingConsumers[consumerId] = WaitingRequest(priority, bytes)
    }

    private fun firstEligibleWaiterLocked() = waitingConsumers.entries
        .filter { (_, request) ->
            val reclaimable = leases.values.fold(0L) { total, record ->
                if (record.consumerId in consumers && record.request.reclaimable &&
                    record.request.priority.order > request.priority.order)
                    saturatedAdd(total, record.request.bytes) else total
            }
            // FIFO applies among requests that can make progress. A protected or
            // in-flight charge cannot be reclaimed to satisfy an impossible head.
            request.bytes <= (effectiveCapFor(request.priority) - (grantedBytes - reclaimable)).coerceAtLeast(0L)
        }
        .minByOrNull { it.value.priority.order }

    private fun notifyNextWaiter() = invokeCallbacks(synchronized(lock) { budgetCallbacksLocked() })

    private fun invokeCallbacks(batch: CallbackBatch) {
        batch.reclaim.forEach { (callbacks, request) ->
            try {
                runCatching { callbacks.onReclaim(request) }
            } finally {
                synchronized(lock) { pendingReclaimLeaseIds.removeAll(request.leaseIds) }
            }
        }
        batch.budgetAvailable.forEach { (callbacks, callbackGeneration) ->
            runCatching { callbacks.onBudgetAvailable(callbackGeneration) }
        }
    }

    private fun deny(
        @Suppress("UNUSED_PARAMETER") consumerId: Long,
        bytes: Long,
        reason: DeniedReason,
        availableBytes: Long,
    ): Reservation.Denied = synchronized(lock) {
        deniedCount += 1L
        Reservation.Denied(reason, generation, bytes, availableBytes.coerceAtLeast(0L))
    }

    private fun deniedForClosed(bytes: Long): Reservation.Denied = synchronized(lock) {
        deniedCount += 1L
        Reservation.Denied(DeniedReason.CONSUMER_UNREGISTERED, generation, bytes, 0L)
    }

    private fun requestFor(lease: Lease): Request? = synchronized(lock) {
        leases[lease.id]?.takeIf { it.lease === lease }?.request
    }

    private fun effectiveCapFor(priority: Priority): Long =
        if (priority.order > Priority.TRANSITION_HEADROOM.order) {
            // Each worker declares the bound of its next necessary output (including its scratch
            // overlap). In-flight/retired pixels remain charged separately; never rely on 5%.
            val remainingReplacement = consumers.values.fold(0L) { total, consumer ->
                val desired = consumer.workingSet.filter { it.priority == Priority.TRANSITION_HEADROOM }
                    .maxOfOrNull { it.bytes } ?: 0L
                val inFlight = leases.values.filter { it.consumerId == consumer.id &&
                    it.request.residency == Residency.TRANSIENT &&
                    it.request.priority.order <= Priority.TRANSITION_HEADROOM.order }
                    .fold(0L) { bytes, record -> saturatedAdd(bytes, record.request.bytes) }
                saturatedAdd(total, (desired - inFlight).coerceAtLeast(0L))
            }
            capBytes - maxOf(transitionHeadroomBytes, remainingReplacement.coerceAtMost(capBytes))
        } else {
            capBytes
        }

    private fun visibleExactWorkingSetBytesLocked(): Long = consumers.values.fold(0L) { total, consumer ->
        saturatedAdd(total, visibleExactBytes(consumer.workingSet))
    }

    private fun admissionPlanLocked(consumer: ConsumerRecord): AdmissionPlan {
        val total = visibleExactWorkingSetBytesLocked()
        val owner = visibleExactBytes(consumer.workingSet)
        return AdmissionPlan(generation, total, owner, visibleExactWorkingSetFitsCapLocked())
    }

    private fun emptyAdmissionPlan(): AdmissionPlan = synchronized(lock) { emptyAdmissionPlanLocked() }
    private fun emptyAdmissionPlanLocked(): AdmissionPlan = AdmissionPlan(
        generation = generation,
        totalVisibleExactBytes = visibleExactWorkingSetBytesLocked(),
        ownerVisibleExactBytes = 0L,
        fitsProcessCap = visibleExactWorkingSetFitsCapLocked(),
    )

    private fun visibleExactBytes(requests: Collection<Request>): Long = requests.fold(0L) { total, request ->
        if (request.priority == Priority.VISIBLE_EXACT_HIGH) saturatedAdd(total, request.bytes) else total
    }

    private fun visibleExactWorkingSetFitsCapLocked(): Boolean {
        var remaining = capBytes
        consumers.values.forEach { consumer ->
            consumer.workingSet.forEach { request ->
                if (request.priority != Priority.VISIBLE_EXACT_HIGH) return@forEach
                if (request.bytes > remaining) return false
                remaining -= request.bytes
            }
        }
        return true
    }

    private inline fun Collection<LeaseRecord>.sumBytes(predicate: (LeaseRecord) -> Boolean): Long =
        fold(0L) { total, record ->
            if (predicate(record)) saturatedAdd(total, record.request.bytes) else total
        }

    private fun <T> Sequence<T>.takeWhileInclusive(predicate: (T) -> Boolean): Sequence<T> = sequence {
        for (element in this@takeWhileInclusive) {
            if (!predicate(element)) break
            yield(element)
        }
    }

    private fun saturatedAdd(first: Long, second: Long): Long =
        if (first > Long.MAX_VALUE - second) Long.MAX_VALUE else first + second
}
