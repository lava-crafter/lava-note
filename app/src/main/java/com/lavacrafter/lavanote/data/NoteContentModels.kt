package com.lavacrafter.lavanote.data

import com.lavacrafter.lavanote.model.PenMode
import kotlinx.serialization.Serializable

@Serializable
data class PointData(
    val x: Float,
    val y: Float,
    val p: Float,
    val t: Long
)

@Serializable
data class StrokeData(
    val id: Int,
    val points: List<PointData>,
    val color: Int,
    val width: Float,
    val toolType: Int,
    val penMode: Int = PenMode.FOUNTAIN_PEN.storageValue,
    val pageIndex: Int
)

@Serializable
data class NoteOperation(
    val type: OpType,
    val stroke: StrokeData? = null,
    val targetIds: List<Int> = emptyList()
)

@Serializable
enum class OpType {
    ADD,
    REMOVE_MANY,
    CLEAR
}

@Serializable
data class NoteSnapshot(
    val version: Int = 2,
    val strokes: List<StrokeData>,
    val viewportX: Float = 0f,
    val viewportY: Float = 0f,
    val zoom: Float = 1f
)

data class NoteLoadResult(
    val strokes: List<com.lavacrafter.lavanote.manager.Stroke>,
    val mathWidgets: List<com.lavacrafter.lavanote.math.MathWidget> = emptyList(),
    val pendingOperationCount: Int
)
