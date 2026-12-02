// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.shape

import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot

object ShapeDebugRecorder {
    const val LOG_TAG = "ShapeToolDebug"
    private const val FILE_NAME = "shape_debug.jsonl"
    private val fileLock = Any()

    @Suppress("UNUSED_PARAMETER")
    fun isEnabled(fileStore: NoteContentFileStore): Boolean =
        BuildConfig.DEBUG && BuildConfig.ENABLE_SHAPE_DEBUG_RECORDING

    fun log(event: String, details: String = "") {
        if (BuildConfig.DEBUG && BuildConfig.ENABLE_SHAPE_DEBUG_RECORDING) {
            Log.d(LOG_TAG, "event=$event${if (details.isBlank()) "" else " $details"}")
        }
    }

    inline fun log(event: String, details: () -> String) {
        if (BuildConfig.DEBUG && BuildConfig.ENABLE_SHAPE_DEBUG_RECORDING) {
            log(event, details())
        }
    }

    fun appendSession(
        noteId: Long,
        fileStore: NoteContentFileStore,
        recognitionId: Long,
        reason: String,
        options: ShapeRecognitionOptions,
        inputStrokes: List<Stroke>,
        outcome: ShapeRecognitionOutcome,
        outputStroke: Stroke?,
        recognitionDurationMs: Float,
    ) {
        if (!isEnabled(fileStore)) return

        val accepted = outcome as? ShapeRecognitionOutcome.Accepted
        val rejected = outcome as? ShapeRecognitionOutcome.Rejected
        val metrics = accepted?.metrics ?: rejected?.metrics
        val record = JSONObject()
            .put("timestampEpochMs", System.currentTimeMillis())
            .put("noteId", noteId)
            .put("recognitionId", recognitionId)
            .put("reason", reason)
            .put("mode", options.mode.name)
            .put("regularShapeEnabled", options.regularShapeEnabled)
            .put("recognitionDurationMs", recognitionDurationMs.toDouble())
            .put("result", if (accepted != null) "accepted" else "rejected")
            .put("recognizedShape", accepted?.type?.name ?: JSONObject.NULL)
            .put("triangleSubtype", accepted?.triangleSubtype?.name ?: JSONObject.NULL)
            .put("confidence", accepted?.confidence?.toDouble() ?: 0.0)
            .put("rejectionReason", rejected?.reason ?: JSONObject.NULL)
            .put("metrics", JSONObject()
                .put("normalizedResidual", metrics?.normalizedResidual?.toDouble() ?: 0.0)
                .put("closureRatio", metrics?.closureRatio?.toDouble() ?: 0.0)
                .put("cornerCount", metrics?.cornerCount ?: 0)
                .put("regularityError", metrics?.regularityError?.toDouble() ?: 0.0))
            .put("inputStrokeCount", inputStrokes.size)
            .put("inputPointCount", inputStrokes.sumOf { it.points.size })
            .put("inputStrokes", JSONArray().also { array -> inputStrokes.forEach { array.put(strokeJson(it, includePoints = true)) } })
            .put("outputStroke", outputStroke?.let { strokeJson(it, includePoints = true) } ?: JSONObject.NULL)

        val file = fileStore.ensureNoteDir(noteId).resolve(FILE_NAME)
        synchronized(fileLock) {
            file.appendText(record.toString() + "\n", Charsets.UTF_8)
        }
        Log.i(LOG_TAG, "event=debug_record_written recognitionId=$recognitionId file=${file.absolutePath} bytes=${file.length()}")
    }

    private fun strokeJson(stroke: Stroke, includePoints: Boolean): JSONObject {
        val points = stroke.points
        val pathLength = points.zipWithNext().sumOf { (a, b) -> hypot(b.x - a.x, b.y - a.y).toDouble() }
        val firstLastDistance = if (points.size >= 2) {
            hypot(points.last().x - points.first().x, points.last().y - points.first().y).toDouble()
        } else 0.0
        return JSONObject()
            .put("id", stroke.id)
            .put("pageIndex", stroke.pageIndex)
            .put("pageId", stroke.pageId)
            .put("coordinateSpace", stroke.coordinateSpace.name)
            .put("brushType", stroke.brush.type.name)
            .put("brushSize", stroke.brush.size.toDouble())
            .put("pointCount", points.size)
            .put("pathLength", pathLength)
            .put("firstLastDistance", firstLastDistance)
            .put("bounds", stroke.bounds?.let { bounds ->
                JSONObject().put("left", bounds.left.toDouble()).put("top", bounds.top.toDouble())
                    .put("right", bounds.right.toDouble()).put("bottom", bounds.bottom.toDouble())
            } ?: JSONObject.NULL)
            .also { json ->
                if (includePoints) json.put("points", JSONArray().also { array -> points.forEach { array.put(pointJson(it)) } })
            }
    }

    private fun pointJson(point: StrokePoint): JSONArray = JSONArray()
        .put(point.x.toDouble())
        .put(point.y.toDouble())
        .put(point.pressure.toDouble())
        .put(point.elapsedTimeMillis)
}
