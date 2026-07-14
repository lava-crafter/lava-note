package com.lavacrafter.notes.shape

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

import com.lavacrafter.notes.manager.StrokePoint

internal data class ShapeRecognitionCandidate(
    val result: ShapeRecognitionResult,
    val confidence: Float,
)

internal data class ShapeRecognitionDebugTrace(
    val strokeCount: Int,
    val pointCount: Int,
    val preferredMode: ShapeToolMode,
    val selectedType: RecognizedShapeType,
    val confidence: Float,
)

internal data class ShapeRecognitionPipelineResult(
    val candidate: ShapeRecognitionCandidate,
    val debugTrace: ShapeRecognitionDebugTrace,
)

internal object ShapeRecognitionPipeline {
    fun recognize(
        strokes: List<List<StrokePoint>>,
        preferredMode: ShapeToolMode,
    ): ShapeRecognitionPipelineResult {
        val result = ShapeRecognizer.recognizeStrokes(
            strokes = strokes,
            preferredMode = preferredMode,
        )
        val pointCount = strokes.sumOf { it.size }
        val confidence = when {
            pointCount < 8 -> 0.4f
            preferredMode != ShapeToolMode.AUTO -> 0.95f
            else -> 0.8f
        }
        return ShapeRecognitionPipelineResult(
            candidate = ShapeRecognitionCandidate(
                result = result,
                confidence = confidence,
            ),
            debugTrace = ShapeRecognitionDebugTrace(
                strokeCount = strokes.size,
                pointCount = pointCount,
                preferredMode = preferredMode,
                selectedType = result.type,
                confidence = confidence,
            ),
        )
    }
}
