package com.lavacrafter.notes.canvas.input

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

import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace

/**
 * Non-geometric metadata retained while AndroidX Ink owns an in-progress or finished stroke.
 *
 * The authoritative geometry is supplied by AndroidX Ink when the stroke finishes. This record
 * only preserves application identity and page ownership until that completed stroke is committed.
 */
internal data class PendingInkStrokeMetadata(
    val noteId: Long,
    val branchId: String,
    val strokeId: Int,
    val brush: Brush,
    val pageIndex: Int,
    val pageId: Long,
    val strokeUnitLengthCm: Float,
    val coordinateSpace: StrokeCoordinateSpace,
    val startSceneGeneration: Long? = null,
)
