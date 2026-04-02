/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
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
    val penMode: String = PenMode.FIXED.name,
    val epsilon: Float = 0.1f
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
    val version: Int = 1,
    val strokes: List<StrokeData>,
    val viewportX: Float = 0f,
    val viewportY: Float = 0f,
    val zoom: Float = 1f
)

data class NoteLoadResult(
    val strokes: List<com.lavacrafter.lavanote.manager.Stroke>,
    val pendingOperationCount: Int
)
