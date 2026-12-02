// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageDemand
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.DocumentSession
import com.lavacrafter.notes.data.StrokeData
import java.security.MessageDigest

/** One diagnostic owner, not a native byte accountant. No rendering, GC, or SDK cleanup calls. */
internal class ProfileNativeModelIsolationOwner private constructor(
    private val arm: ProfileNativeModelIsolationArm,
    private val noteId: Long,
    private val branchId: String,
    private val pageId: Long,
    private val expectedCount: Int,
    private val expectedIdsSha256: String,
    private var decoded: List<StrokeData>? = null,
    private var session: DocumentSession? = null,
    private var materialization: DocumentMaterialization? = null,
) : AutoCloseable {
    private var closed = false
    var sessionReadyPagesAfterClose: Int? = null
        private set

    /** Call only AFTER the native operation-end read; inspection allocates ordinary Java metadata. */
    fun describe(): Map<String, Any> {
        check(!closed)
        val ids: List<Int>
        val points: Int
        val model = materialization
        if (arm == ProfileNativeModelIsolationArm.DECODED_DATA) {
            val data = checkNotNull(decoded)
            require(data.all { it.pageId == pageId })
            ids = data.map { it.id }
            points = data.sumOf { it.points.size }
        } else {
            val value = checkNotNull(model)
            require(value.manifest.noteId == noteId && value.manifest.branchId == branchId)
            require(value.readyPages.size == 1 && value.readyPages.single().pageId == pageId)
            require(value.states.values.count { it is DocumentPageState.Ready } == 1)
            val page = value.readyPages.single()
            require(page.mathWidgets.isEmpty() && page.imageObjects.isEmpty())
            require(page.strokes.all { it.pageId == pageId })
            ids = page.strokes.map { it.id }
            points = page.strokes.sumOf { it.points.size }
        }
        require(ids.size == expectedCount && ids.toSet().size == expectedCount)
        val digest = idsSha256(ids)
        require(digest == expectedIdsSha256 && points == expectedCount * 2)
        return mapOf(
            "driverPayloadRetained" to true, "logicalStrokeRows" to ids.size,
            "pointCount" to points, "strokeIdsSha256" to digest,
            "readyPages" to if (model != null) 1 else 0,
            "sdkModelRows" to if (model != null) ids.size else 0,
            "decodedRows" to if (decoded != null) ids.size else 0,
            "nativeBytesKnown" to false,
        )
    }

    fun retainsPayload(): Boolean = decoded != null || materialization != null || session != null

    /** Only synchronous Profile diagnostics may borrow this list; never persist it in evidence. */
    fun modelStrokesForDiagnostic(): List<com.lavacrafter.notes.manager.Stroke> {
        check(!closed && arm == ProfileNativeModelIsolationArm.MATERIALIZED_MODEL)
        return checkNotNull(materialization).readyPages.single().strokes
    }

    override fun close() {
        if (closed) return
        try {
            session?.let {
                it.close()
                sessionReadyPagesAfterClose = it.pageStates().values.count { state -> state is DocumentPageState.Ready }
                check(sessionReadyPagesAfterClose == 0) { "Closed session still publishes Ready pages" }
            }
        } finally {
            // A suspended sampler must not itself keep returned SDK models alive after close.
            decoded = null
            materialization = null
            session = null
            closed = true
        }
    }

    companion object {
        fun idsSha256(ids: List<Int>): String = MessageDigest.getInstance("SHA-256")
            .digest(ids.sorted().joinToString(",").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        suspend fun acquire(
            arm: ProfileNativeModelIsolationArm,
            noteId: Long,
            branchId: String,
            pageId: Long,
            expectedCount: Int,
            expectedIdsSha256: String,
            ownerId: String,
            decode: () -> List<StrokeData>,
            openSession: () -> DocumentSession,
        ): ProfileNativeModelIsolationOwner {
            require(noteId > 0 && pageId > 0 && branchId.isNotEmpty() && ownerId.isNotEmpty())
            require(expectedCount in 1..5000 && expectedIdsSha256.matches(Regex("[0-9a-f]{64}")))
            if (arm == ProfileNativeModelIsolationArm.DECODED_DATA) {
                return ProfileNativeModelIsolationOwner(arm, noteId, branchId, pageId, expectedCount,
                    expectedIdsSha256, decoded = decode())
            }
            val session = openSession()
            try {
                // Uses the production page loader, but no adjacent pages, Workspace or renderer.
                val loaded = session.updateDemand(DocumentPageDemand(
                    ownerId = ownerId, visiblePageIds = setOf(pageId), adjacentPageCount = 0))
                return ProfileNativeModelIsolationOwner(arm, noteId, branchId, pageId, expectedCount,
                    expectedIdsSha256, session = session, materialization = loaded)
            } catch (failure: Throwable) {
                try { session.close() } catch (close: Throwable) { failure.addSuppressed(close) }
                throw failure
            }
        }
    }
}
