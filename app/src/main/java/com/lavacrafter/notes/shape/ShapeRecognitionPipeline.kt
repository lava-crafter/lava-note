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

internal data class ShapeRecognitionDebugTrace(
    val strokeCount: Int,
    val pointCount: Int,
    val options: ShapeRecognitionOptions,
    val selectedType: RecognizedShapeType?,
    val confidence: Float,
    val rejectionReason: String?,
)

internal data class ShapeRecognitionPipelineResult(
    val outcome: ShapeRecognitionOutcome,
    val debugTrace: ShapeRecognitionDebugTrace,
)

internal object ShapeRecognitionPipeline {
    fun recognize(
        strokes: List<List<StrokePoint>>,
        options: ShapeRecognitionOptions,
    ): ShapeRecognitionPipelineResult {
        val outcome = ShapeRecognizer.recognizeStrokes(strokes, options)
        val accepted = outcome as? ShapeRecognitionOutcome.Accepted
        val rejected = outcome as? ShapeRecognitionOutcome.Rejected
        return ShapeRecognitionPipelineResult(
            outcome = outcome,
            debugTrace = ShapeRecognitionDebugTrace(
                strokeCount = strokes.size,
                pointCount = strokes.sumOf { it.size },
                options = options,
                selectedType = accepted?.type,
                confidence = accepted?.confidence ?: 0f,
                rejectionReason = rejected?.reason,
            ),
        )
    }
}
