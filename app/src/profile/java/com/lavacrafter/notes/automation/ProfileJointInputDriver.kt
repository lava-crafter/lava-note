// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Real touchscreen trajectories; this class deliberately has no viewport control path. */
internal class ProfileJointInputDriver(private val dispatch: (MotionEvent) -> Boolean) {
    suspend fun pan(session: ProfileCanvasAutomationSession, screenfuls: Float, durationMs: Long, fling: Boolean = false, brake: Boolean = false): Map<String, Any?> =
        panInternal(session, screenfuls, durationMs, fling, brake, awaitNatural = true)

    suspend fun rebound(session: ProfileCanvasAutomationSession): Map<String, Any?> =
        panInternal(session, -.46f, 480L, fling = false, brake = false, awaitNatural = true, rebound = true)

    /**
     * Consecutive finger pans, each released and settled before the next (Phase 7 §4: a long slow
     * scroll is regrabbed; a near look back and forth reverses). One input spanning all gestures.
     */
    suspend fun pans(session: ProfileCanvasAutomationSession, moves: List<Pair<Float, Long>>, id: String): Map<String, Any?> =
        combine(moves.map { (screenfuls, durationMs) ->
            panInternal(session, screenfuls, durationMs, fling = false, brake = false, awaitNatural = true)
        }, "touch-pans", id)

    /** A fling reversed by a second fling before the first one ends (Phase 7 §4 item 4). */
    suspend fun flingReverse(session: ProfileCanvasAutomationSession): Map<String, Any?> {
        val first = panInternal(session, 1f, 96L, fling = true, brake = false, awaitNatural = false)
        delay(150L)
        val second = panInternal(session, -1f, 96L, fling = true, brake = false, awaitNatural = true)
        return combine(listOf(first, second), "touch-fling-reverse", "input-v1:fling-reverse")
    }

    private fun combine(parts: List<Map<String, Any?>>, source: String, id: String): Map<String, Any?> {
        val first = parts.first(); val last = parts.last()
        fun sum(key: String) = parts.sumOf { (it[key] as? Number)?.toDouble() ?: 0.0 }
        return mapOf(
            "version" to "input-v1", "trajectoryId" to id, "source" to source,
            "inputAccepted" to parts.all { it["inputAccepted"] == true },
            "inputDispatchCount" to parts.sumOf { (it["inputDispatchCount"] as? Number)?.toInt() ?: 0 },
            "beforeOriginX" to first["beforeOriginX"], "beforeOriginY" to first["beforeOriginY"],
            "afterOriginX" to last["afterOriginX"], "afterOriginY" to last["afterOriginY"],
            "durationMs" to sum("durationMs"), "sampleTimeUptimeMs" to last["sampleTimeUptimeMs"],
            "navigationFinished" to (last["navigationFinished"] == true),
            "startedAtNanos" to first["startedAtNanos"], "finishedAtNanos" to last["finishedAtNanos"],
            "inputTimeScope" to first["inputTimeScope"], "beforeScale" to first["beforeScale"], "afterScale" to last["afterScale"],
            "actualScreenfuls" to sum("actualScreenfuls"),
            "pathScreenfuls" to parts.sumOf { kotlin.math.abs((it["actualScreenfuls"] as? Number)?.toDouble() ?: 0.0) },
            "gestureCount" to parts.size,
            "inputEventSamples" to parts.flatMap { (it["inputEventSamples"] as? List<*>).orEmpty() },
            "gestures" to parts.map { part -> part.filterKeys { it in GESTURE_SUMMARY_KEYS } },
            "failureReason" to parts.firstNotNullOfOrNull { it["failureReason"] as? String },
        )
    }

    private suspend fun panInternal(session: ProfileCanvasAutomationSession, screenfuls: Float, durationMs: Long, fling: Boolean, brake: Boolean, awaitNatural: Boolean, rebound: Boolean = false): Map<String, Any?> {
        val before = snap(session)
        val bounds = withContext(Dispatchers.Main) { session.surfaceBoundsInWindow() } ?: return failure("surface-bounds-unavailable", before)
        if (bounds.width() <= 0f || bounds.height() <= 0f) return failure("surface-bounds-invalid", before)
        val started = SystemClock.elapsedRealtime()
        val x = bounds.centerX(); val startY = bounds.centerY()
        val travel = (bounds.height() * screenfuls).coerceIn(-bounds.height() * .46f, bounds.height() * .46f)
        val endY = (startY - travel).coerceIn(bounds.top + 8f, bounds.bottom - 8f)
        val steps = (durationMs.coerceAtLeast(1L) / 16L).toInt().coerceIn(1, 12)
        val down = SystemClock.uptimeMillis(); var count = 0; var dispatched = true
        dispatched = emit(finger(down, MotionEvent.ACTION_DOWN, x, startY) ) && dispatched; count++
        delay(100L)
        // Candidate movements are deliberately discarded by production admission. Establish
        // ownership before the timed trajectory, rather than calling a late accepted pan a
        // successful fling even though it never acquired a useful velocity history.
        var admitted = false
        var admissionY = startY
        var admissionState: Map<String, Any?> = emptyMap()
        val direction = if (endY < startY) -1f else 1f
        repeat(8) {
            if (!admitted) {
                admissionY = (startY + direction * (32f + it * 8f)).coerceIn(bounds.top + 8f, bounds.bottom - 8f)
                dispatched = emit(finger(down, MotionEvent.ACTION_MOVE, x, admissionY)) && dispatched; count++
                delay(40L)
                admissionState = snap(session)
                admitted = admissionState["touchNavigationAccepted"] == true &&
                    (admissionState["acceptedTouchPointerCount"] as? Number)?.toInt() == 1
            }
        }
        val motionStarted = SystemClock.elapsedRealtimeNanos()
        var motionFinished = motionStarted
        var beforeUp: Map<String, Any?> = emptyMap()
        var releaseSnapshot: Map<String, Any?> = emptyMap()
        var upTime = 0L
        val eventSamples = mutableListOf<Map<String, Any?>>()
        deliverProfileTimedPan(steps, durationMs, admissionY, endY, fling,
            create = { action, y -> finger(down, action, x, y) },
            consume = { event -> withContext(Dispatchers.Main) {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    beforeUp = observe(session)
                    upTime = event.eventTime
                }
                val deliveryStarted = SystemClock.uptimeMillis()
                // Frame commits use elapsedRealtime; first-input response compares against this.
                val deliveredAtNanos = SystemClock.elapsedRealtimeNanos()
                dispatched = dispatch(event) && dispatched
                count++
                eventSamples += mapOf("action" to event.actionMasked, "eventUptimeMs" to event.eventTime,
                    "deliveredAtUptimeMs" to deliveryStarted, "deliveredAtElapsedNanos" to deliveredAtNanos,
                    "deliveryFinishedUptimeMs" to SystemClock.uptimeMillis(),
                    "x" to event.x, "y" to event.y)
                if (event.actionMasked == MotionEvent.ACTION_MOVE) motionFinished = SystemClock.elapsedRealtimeNanos()
                if (event.actionMasked == MotionEvent.ACTION_UP) releaseSnapshot = observe(session)
            } },
        )
        val activeAfterFirstUp = releaseSnapshot["navigationActive"] == true
        if (brake) {
            delay(80L)
            val brakeDown = SystemClock.uptimeMillis()
            dispatched = emit(finger(brakeDown, MotionEvent.ACTION_DOWN, x, endY)) && dispatched; count++
            delay(100L)
            dispatched = emit(finger(brakeDown, MotionEvent.ACTION_UP, x, endY)) && dispatched; count++
        }
        val finish = if (awaitNatural) naturallyFinish(session) else Finish(true, null)
        val after = snap(session)
        val moved = changed(before["originX"], after["originX"]) || changed(before["originY"], after["originY"])
        val reboundObserved = beforeUp["directTouchOverscroll"] == true && activeAfterFirstUp && finish.reason == null
        val source = when { brake -> "touch-fling-brake"; fling -> "touch-fling"; else -> "touch-pan" }
        val actualScreenfuls = ((after["originY"] as? Number)?.toDouble()?.minus((before["originY"] as? Number)?.toDouble() ?: 0.0))
            ?.times((before["scale"] as? Number)?.toDouble() ?: Double.NaN)?.div(bounds.height().toDouble())
        return result(before, after, dispatched && admitted && (moved || rebound && reboundObserved) &&
            (!rebound || reboundObserved) && (!fling || activeAfterFirstUp) && finish.reason == null, count, source, finish, started, "input-v1:pan:$screenfuls:$durationMs:fling:$fling:brake:$brake") + mapOf(
            "requestedScreenfuls" to screenfuls, "actualScreenfuls" to actualScreenfuls, "requestedDurationMs" to durationMs,
            "requestedGestureTravelFraction" to kotlin.math.abs(endY - startY) / bounds.height(),
            "timedMotionStartedAtNanos" to motionStarted, "timedMotionFinishedAtNanos" to motionFinished,
            "timedInputPolicy" to "source-clock-v1;producer-independent-of-ui",
            "inputEventSamples" to eventSamples,
            "touchNavigationAccepted" to admitted, "admissionOwner" to admissionState["inputOwner"],
            "actualMoved" to moved, "animationActiveAfterFirstUp" to activeAfterFirstUp,
            "releaseEventUptimeMs" to upTime, "directOverscrollBeforeUp" to beforeUp["directTouchOverscroll"],
            "releasePolicyEvidence" to releaseSnapshot["lastViewportFlingEvidence"],
            "reboundObserved" to reboundObserved,
            "flingStartCountBeforeUp" to beforeUp["flingStartCount"], "flingStartCountAfterUp" to releaseSnapshot["flingStartCount"],
            "failureReason" to when { !dispatched || !admitted -> "input-not-accepted"; !moved -> "viewport-did-not-move"; fling && !activeAfterFirstUp -> "fling-did-not-start"; finish.reason != null -> finish.reason; else -> null },
        )
    }

    suspend fun pinch(session: ProfileCanvasAutomationSession, targetScale: Float): Map<String, Any?> {
        val before = snap(session); val bounds = withContext(Dispatchers.Main) { session.surfaceBoundsInWindow() }
            ?: return failure("surface-bounds-unavailable", before)
        val initial = (before["scale"] as? Number)?.toFloat() ?: return failure("scale-unavailable", before)
        if (targetScale <= 0f) return failure("target-scale-invalid", before)
        val started = SystemClock.elapsedRealtime(); var current = initial; var count = 0; var dispatched = true; var gestures = 0; var admittedGestures = 0; var progress = true
        val prep = mutableListOf<Map<String, Any?>>()
        val remainingPointers = mutableListOf<Map<String, Any?>>()
        while (kotlin.math.abs(targetScale - current) > targetScale * .01f && gestures < 12 && progress) {
            val factor = (targetScale / current).coerceIn(1f / 1.5f, 1.5f)
            val span = (bounds.width().coerceAtMost(bounds.height()) * .16f).coerceAtLeast(24f)
            val cx = bounds.centerX(); val cy = bounds.centerY(); val down = SystemClock.uptimeMillis(); gestures++
            dispatched = emit(finger(down, MotionEvent.ACTION_DOWN, cx - span / 2, cy)) && dispatched; count++
            delay(100L)
            dispatched = emit(two(down, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), cx - span / 2, cx + span / 2, cy)) && dispatched; count++
            // Admission discards candidate movement. Establish a real accepted two-finger
            // translation first, then apply the requested pinch from its active baseline.
            var shift = 32f
            var admitted = false
            repeat(8) {
                if (!admitted) {
                    delay(40L)
                    dispatched = emit(two(down, MotionEvent.ACTION_MOVE, cx + shift - span / 2, cx + shift + span / 2, cy)) && dispatched; count++
                    val admission = snap(session)
                    admitted = admission["touchNavigationAccepted"] == true && (admission["acceptedTouchPointerCount"] as? Number)?.toInt() == 2
                    if (!admitted) shift += 8f
                }
            }
            if (admitted) admittedGestures++
            val activeCenter = cx + shift
            val steps = 8
            for (step in 1..steps) {
                delay(16L)
                val f = Math.pow(factor.toDouble(), step.toDouble() / steps).toFloat()
                dispatched = emit(two(down, MotionEvent.ACTION_MOVE, activeCenter - span * f / 2, activeCenter + span * f / 2, cy)) && dispatched; count++
            }
            val finalSpan = span * factor
            val beforePointerUp = snap(session)
            dispatched = emit(two(down, MotionEvent.ACTION_POINTER_UP or (1 shl 8), activeCenter - finalSpan / 2, activeCenter + finalSpan / 2, cy)) && dispatched; count++
            val remaining = snap(session)
            remainingPointers += mapOf(
                "acceptedTouchPointerCount" to remaining["acceptedTouchPointerCount"],
                "navigationActive" to remaining["navigationActive"],
                "stopBeforePointerUp" to beforePointerUp["lastStopId"],
                "stopAfterPointerUp" to remaining["lastStopId"],
            )
            dispatched = emit(finger(down, MotionEvent.ACTION_UP, activeCenter - finalSpan / 2, cy)) && dispatched; count++
            val finish = naturallyFinish(session)
            val observed = (snap(session)["scale"] as? Number)?.toFloat()
            progress = observed != null && kotlin.math.abs(observed - current) > .001f
            if (observed != null) current = observed
            if (finish.reason != null) prep += mapOf("failureReason" to finish.reason)
        }
        val after = snap(session); val actual = (after["scale"] as? Number)?.toFloat()
        val accurate = actual != null && kotlin.math.abs(actual - targetScale) <= targetScale * .01f
        val finish = naturallyFinish(session)
        val noPrematureStop = remainingPointers.isNotEmpty() && remainingPointers.all {
            (it["acceptedTouchPointerCount"] as? Number)?.toInt() == 1 && it["navigationActive"] == true &&
                it["stopBeforePointerUp"] == it["stopAfterPointerUp"]
        }
        return result(before, after, dispatched && noPrematureStop && admittedGestures == gestures && gestures > 0 && changed(initial, actual) && accurate && finish.reason == null, count, "pinch", finish, started, "input-v1:pinch:$targetScale") + mapOf(
            "requestedScale" to targetScale, "actualScale" to actual, "gestureCount" to gestures, "preparatoryInputs" to prep,
            "admittedGestureCount" to admittedGestures,
            "remainingPointerSnapshots" to remainingPointers, "noPrematurePointerStop" to noPrematureStop,
            "failureReason" to when { !dispatched || admittedGestures != gestures -> "input-not-accepted"; actual == null -> "scale-unavailable-after-input"; !progress && !accurate -> "scale-did-not-progress"; !accurate -> "scale-target-not-reached"; finish.reason != null -> finish.reason; else -> null },
        )
    }

    suspend fun scrollbar(session: ProfileCanvasAutomationSession, jumpFraction: Float, durationMs: Long, cancel: Boolean = false): Map<String, Any?> {
        var before = snap(session); val preparations = mutableListOf<Map<String, Any?>>()
        if (before["scrollbarInteractive"] != true) {
            preparations += panInternal(session, 1f, 120L, fling = true, brake = false, awaitNatural = false)
            before = snap(session)
        }
        if (before["scrollbarInteractive"] != true) return failure("scrollbar-not-interactive", before) + mapOf("preparatoryInputs" to preparations)
        val thumb = before["scrollbarThumb"] as? RectF ?: return failure("scrollbar-thumb-geometry-missing", before) + mapOf("preparatoryInputs" to preparations)
        val track = before["scrollbarTrack"] as? RectF ?: return failure("scrollbar-track-geometry-missing", before) + mapOf("preparatoryInputs" to preparations)
        if (jumpFraction !in 0f..1f || track.height() <= 0f) return failure("scrollbar-geometry-invalid", before) + mapOf("preparatoryInputs" to preparations)
        val started = SystemClock.elapsedRealtime(); val x = thumb.centerX(); val targetY = track.top + track.height() * jumpFraction; val down = SystemClock.uptimeMillis()
        var count = 0; var dispatched = true
        dispatched = emit(finger(down, MotionEvent.ACTION_DOWN, x, thumb.centerY())) && dispatched; count++; delay(100L)
        val downObservation = snap(session)
        var admissionY = thumb.centerY() + 24f
        dispatched = emit(finger(down, MotionEvent.ACTION_MOVE, x, admissionY)) && dispatched; count++
        val admissionDeadline = SystemClock.uptimeMillis() + 500L; var admitted = false
        while (SystemClock.uptimeMillis() <= admissionDeadline) {
            admitted = snap(session)["scrollbarAccepted"] == true
            if (admitted) break
            delay(40L)
            admissionY = (admissionY + 8f).coerceAtMost(track.bottom - 4f)
            dispatched = emit(finger(down, MotionEvent.ACTION_MOVE, x, admissionY)) && dispatched; count++
        }
        val steps = (durationMs.coerceAtLeast(1L) / 16L).toInt().coerceIn(1, 8)
        if (admitted) for (step in 1..steps) { delay((durationMs.coerceAtLeast(1L) / steps).coerceAtLeast(1L)); dispatched = emit(finger(down, MotionEvent.ACTION_MOVE, x, admissionY + (targetY - admissionY) * step / steps)) && dispatched; count++ }
        val acceptedBeforeUp = snap(session)["scrollbarAccepted"] == true
        val finalY = (targetY + 12f).coerceAtMost(track.bottom - 1f)
        val afterFinalMove = snap(session)
        // Compose's AndroidView cancellation may erase coordinates. Deliver the final position
        // as a real MOVE first, then exercise the production CANCEL ownership/stop path.
        if (cancel && acceptedBeforeUp) {
            dispatched = emit(finger(down, MotionEvent.ACTION_MOVE, x, finalY)) && dispatched; count++
        }
        val terminal = finger(down, if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, x, finalY)
        val terminalHandled = emit(terminal)
        // Android/Compose need not return consumed for a CANCEL; accepted ownership ending and
        // the final progress/production stop below, not this dispatch return, are the evidence.
        if (!cancel) dispatched = terminalHandled && dispatched
        count++
        val afterFinalInput = snap(session)
        val finish = naturallyFinish(session); val after = snap(session)
        val surface = withContext(Dispatchers.Main) { session.surfaceBoundsInWindow() }
        val screenfuls = ((after["originY"] as? Number)?.toDouble()?.minus((before["originY"] as? Number)?.toDouble() ?: 0.0))
            ?.times((before["scale"] as? Number)?.toDouble() ?: Double.NaN)?.div(surface?.height()?.toDouble() ?: Double.NaN)
        val finalProgressApplied = changed(afterFinalMove["originY"], afterFinalInput["originY"]) && afterFinalInput["scrollbarAccepted"] != true
        return result(before, after, dispatched && admitted && acceptedBeforeUp && finalProgressApplied && finish.reason == null, count, "scrollbar", finish, started, "input-v1:scrollbar:$jumpFraction:$durationMs") + mapOf(
            "requestedFraction" to jumpFraction, "requestedDurationMs" to durationMs, "scrollbarAccepted" to acceptedBeforeUp, "preparatoryInputs" to preparations,
            "afterFinalMoveSnapshot" to afterFinalMove, "afterFinalInputSnapshot" to afterFinalInput,
            "finalProgressApplied" to finalProgressApplied, "terminalAction" to if (cancel) "CANCEL" else "UP",
            "terminalDispatchHandled" to terminalHandled,
            "finalProgressInputAction" to if (cancel) "MOVE-before-CANCEL" else "UP",
            "actualScreenfuls" to screenfuls,
            "thumb" to listOf(thumb.left, thumb.top, thumb.right, thumb.bottom),
            "track" to listOf(track.left, track.top, track.right, track.bottom),
            "downAdmission" to downObservation["scrollbarAdmission"], "downOwner" to downObservation["inputOwner"],
            "downObservation" to downObservation["lastInputObservation"],
            "surfaceBounds" to before["surfaceBounds"], "inputCoordinateSpace" to before["inputCoordinateSpace"],
            "failureReason" to when { !dispatched -> "input-not-accepted"; !admitted || !acceptedBeforeUp -> "scrollbar-input-not-accepted"; finish.reason != null -> finish.reason; else -> null },
        )
    }

    private data class Finish(val finished: Boolean, val reason: String?)
    private suspend fun naturallyFinish(session: ProfileCanvasAutomationSession): Finish {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) { val value = snap(session)["navigationActive"] ?: return Finish(false, "navigation-state-missing"); if (value != true) return Finish(true, null); delay(25L) }
        val value = snap(session)["navigationActive"] ?: return Finish(false, "navigation-state-missing")
        return if (value == true) Finish(false, "navigation-timeout") else Finish(true, null)
    }

    private suspend fun emit(event: MotionEvent): Boolean = try { withContext(Dispatchers.Main) { dispatch(event) } } finally { event.recycle() }
    private fun finger(down: Long, action: Int, x: Float, y: Float) = event(down, action, arrayOf(x to y))
    private fun two(down: Long, action: Int, x0: Float, x1: Float, y: Float) = event(down, action, arrayOf(x0 to y, x1 to y))
    private fun event(down: Long, action: Int, points: Array<Pair<Float, Float>>): MotionEvent {
        val props = Array(points.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply { x = points[i].first; y = points[i].second; pressure = 1f; size = .02f } }
        return MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, points.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }
    private suspend fun snap(session: ProfileCanvasAutomationSession) = withContext(Dispatchers.Main) { observe(session) }
    private fun observe(session: ProfileCanvasAutomationSession): Map<String, Any?> {
        val started = SystemClock.elapsedRealtimeNanos()
        return (session.inputStateSnapshot() + mapOf("lastStopId" to com.lavacrafter.notes.performance.CanvasPerformanceMetrics.measurement?.latestStop(session.sessionId)?.stopId)).also {
            com.lavacrafter.notes.performance.CanvasPerformanceMetrics.measurement?.cost(
                SystemClock.elapsedRealtimeNanos() - started, kind = "driver-input-observation")
        }
    }
    private fun changed(a: Any?, b: Any?) = a is Number && b is Number && kotlin.math.abs(a.toDouble() - b.toDouble()) > .001
    private companion object {
        val GESTURE_SUMMARY_KEYS = setOf("trajectoryId", "inputAccepted", "actualScreenfuls", "durationMs",
            "startedAtNanos", "finishedAtNanos", "failureReason")
    }
    private fun failure(reason: String, before: Map<String, Any?>) = result(before, before, false, 0, "failure", Finish(false, reason), SystemClock.elapsedRealtime(), "input-v1:failure") + mapOf("failureReason" to reason)
    private fun result(before: Map<String, Any?>, after: Map<String, Any?>, accepted: Boolean, count: Int, source: String, finish: Finish, started: Long, id: String) = mapOf(
        "version" to "input-v1", "trajectoryId" to id, "source" to source, "inputAccepted" to accepted, "inputDispatchCount" to count,
        "beforeOriginX" to before["originX"], "beforeOriginY" to before["originY"], "afterOriginX" to after["originX"], "afterOriginY" to after["originY"],
        "durationMs" to (SystemClock.elapsedRealtime() - started), "sampleTimeUptimeMs" to SystemClock.uptimeMillis(), "navigationFinished" to finish.finished,
        "startedAtNanos" to started * 1_000_000L, "finishedAtNanos" to SystemClock.elapsedRealtimeNanos(),
        "inputTimeScope" to "driver-event-boundaries;start-millisecond-resolution",
        "beforeScale" to before["scale"], "afterScale" to after["scale"],
    )
}
