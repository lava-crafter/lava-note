// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.shape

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
