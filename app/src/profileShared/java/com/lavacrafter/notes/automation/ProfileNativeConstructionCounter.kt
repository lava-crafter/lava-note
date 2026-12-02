// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import com.lavacrafter.notes.performance.NativeConstructionDiagnosticSink

internal data class ProfileNativeConstructionMemory(
    val nativeBytes: Long,
    val gcCount: Long,
    val atNanos: Long,
)

/** Scalar-only accounting for native construction hooks; deliberately retains no SDK objects. */
internal class ProfileNativeConstructionCounter(
    private val readMemory: () -> ProfileNativeConstructionMemory,
    private val maxEvents: Int = 4096,
    private val clockNanos: () -> Long = System::nanoTime,
) : NativeConstructionDiagnosticSink {
    private data class Page(
        val noteId: Long, val branchId: String, val pageId: Long,
        val cycle: Int, val stage: String, val start: ProfileNativeConstructionMemory?,
    )

    private data class Renderer(val kind: String)

    private val pages = mutableMapOf<Long, Page>()
    private val renderers = mutableMapOf<Long, Renderer>()
    private val creates = mutableMapOf<String, Long>()
    private val closes = mutableMapOf<String, Long>()
    private val live = mutableMapOf<String, Long>()
    private val events = mutableListOf<Map<String, Any?>>()
    private var nextPage = 1L
    private var nextRenderer = 1L
    private var pageStarts = 0L
    private var pageFinishes = 0L
    private var rebuiltStrokes = 0L
    private var failedPages = 0L
    private var cancelledPages = 0L
    private var overflow = 0L
    private var readerErrors = 0L
    private var protocolErrors = 0L
    private var readerCalls = 0L
    private var readerWallNanos = 0L

    init { require(maxEvents > 0) { "maxEvents must be positive" } }

    private fun read(): ProfileNativeConstructionMemory? {
        val started = clockNanos()
        readerCalls++
        return try {
            readMemory().also { require(it.nativeBytes >= 0 && it.gcCount >= 0 && it.atNanos >= 0) }
        } catch (_: Throwable) {
            readerErrors++
            null
        } finally {
            readerWallNanos += (clockNanos() - started).coerceAtLeast(0)
        }
    }

    private fun emit(event: Map<String, Any?>) {
        if (events.size < maxEvents) events += event else overflow++
    }

    @Synchronized
    override fun pageStarted(noteId: Long, branchId: String, pageId: Long): Long {
        val ticket = nextPage++
        pageStarts++
        pages[ticket] = Page(noteId, branchId, pageId, currentCycle, currentStage, read())
        return ticket
    }

    private var currentCycle = 0
    private var currentStage = ""

    @Synchronized
    fun enter(cycle: Int, stage: String) { currentCycle = cycle; currentStage = stage }

    @Synchronized
    override fun pageFinished(ticket: Long, rebuiltStrokes: Int, failed: Boolean, cancelled: Boolean) {
        val page = pages.remove(ticket)
        if (page == null) { protocolErrors++; return }
        val end = read()
        if (page.start != null && end != null &&
            (end.atNanos < page.start.atNanos || end.gcCount < page.start.gcCount)) protocolErrors++
        pageFinishes++
        if (failed) failedPages++ else if (rebuiltStrokes >= 0) this.rebuiltStrokes += rebuiltStrokes
        else protocolErrors++
        if (cancelled) cancelledPages++
        if (failed && cancelled) protocolErrors++
        emit(mapOf(
            "type" to "page", "ticket" to ticket, "noteId" to page.noteId,
            "branchId" to page.branchId, "pageId" to page.pageId,
            "startCycle" to page.cycle, "startStage" to page.stage,
            "endCycle" to currentCycle, "endStage" to currentStage,
            "rebuiltStrokes" to if (failed) -1 else rebuiltStrokes,
            "failed" to failed,
            "cancelled" to cancelled,
            "nativeBytesBefore" to page.start?.nativeBytes, "nativeBytesAfter" to end?.nativeBytes,
            "gcCountBefore" to page.start?.gcCount, "gcCountAfter" to end?.gcCount,
            "startedAtNanos" to page.start?.atNanos, "endedAtNanos" to end?.atNanos,
            "nativeBytesDelta" to delta(page.start?.nativeBytes, end?.nativeBytes),
            "gcCountDelta" to delta(page.start?.gcCount, end?.gcCount),
            "durationNanos" to duration(page.start?.atNanos, end?.atNanos),
            "byteAttributionExclusive" to false,
        ))
    }

    @Synchronized
    override fun rendererCreated(kind: String): Long {
        val ticket = nextRenderer++
        renderers[ticket] = Renderer(kind)
        creates[kind] = (creates[kind] ?: 0) + 1
        live[kind] = (live[kind] ?: 0) + 1
        emit(mapOf("type" to "renderer", "action" to "create", "ticket" to ticket, "kind" to kind,
            "cycle" to currentCycle, "stage" to currentStage, "atNanos" to clockNanos()))
        return ticket
    }

    @Synchronized
    override fun rendererClosed(ticket: Long) {
        val renderer = renderers.remove(ticket)
        if (renderer == null) { protocolErrors++; return }
        closes[renderer.kind] = (closes[renderer.kind] ?: 0) + 1
        live[renderer.kind] = (live[renderer.kind] ?: 1) - 1
        emit(mapOf("type" to "renderer", "action" to "close", "ticket" to ticket, "kind" to renderer.kind,
            "cycle" to currentCycle, "stage" to currentStage, "atNanos" to clockNanos()))
    }

    @Synchronized
    fun snapshot(includeEvents: Boolean = false): Map<String, Any?> = buildMap {
        put("snapshotAtNanos", clockNanos()); put("cycle", currentCycle); put("stage", currentStage)
        put("pageStarts", pageStarts); put("pageFinishes", pageFinishes)
        put("rebuiltStrokes", rebuiltStrokes); put("failedPages", failedPages)
        put("cancelledPages", cancelledPages)
        put("activePageTickets", pages.size); put("rendererCreates", creates.toMap())
        put("rendererCloses", closes.toMap()); put("liveRenderers", live.filterValues { it != 0L }.toMap())
        put("overflow", overflow); put("readerErrors", readerErrors); put("protocolErrors", protocolErrors)
        put("readerCalls", readerCalls); put("readerWallNanos", readerWallNanos)
        put("byteAttributionExclusive", false)
        put("countsEvidenceSufficient", readerErrors == 0L && protocolErrors == 0L && overflow == 0L && failedPages == 0L && pages.isEmpty() && renderers.isEmpty())
        if (includeEvents) put("events", events.toList())
    }

    private fun delta(start: Long?, end: Long?): Long? = if (start == null || end == null) null else end - start
    private fun duration(start: Long?, end: Long?): Long? = if (start == null || end == null) null else end - start
}
