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
package com.lavacrafter.lavanote.model

enum class ToolType { PEN, HIGHLIGHTER, ERASER, LASSO }
enum class PenMode { FOUNTAIN_PEN, BALLPOINT_PEN, PENCIL, BRUSH, FIXED }

data class Brush(
    val type: ToolType = ToolType.PEN,
    val color: Int,
    val size: Float,
    val alpha: Float = 1.0f,
    val penMode: PenMode = PenMode.FIXED,
    val epsilon: Float = 0.1f
) {
    companion object {
        fun createDefault(): Brush {
            return Brush(
                type = ToolType.PEN,
                color = android.graphics.Color.BLACK,
                size = 5f,
                penMode = PenMode.FOUNTAIN_PEN,
                epsilon = 0.1f
            )
        }

        fun createWithColorInt(colorInt: Int, size: Float, epsilon: Float = 0.1f): Brush {
            return Brush(
                color = colorInt,
                size = size,
                penMode = PenMode.FOUNTAIN_PEN,
                epsilon = epsilon
            )
        }
    }
}
