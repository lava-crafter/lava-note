// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import android.view.GestureDetector
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.math.MathWidget

internal class CanvasSelectionGestureState {
    var activePointerId = -1
    var longPressDetector: GestureDetector? = null
    var images: List<ImageObjectData> = emptyList()
    var mathWidgets: List<MathWidget> = emptyList()
}
