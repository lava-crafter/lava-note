package com.lavacrafter.lavanote.data

import com.lavacrafter.lavanote.manager.Stroke

class DrawingData {
    val lock = Any()
    val undoStack = mutableListOf<Stroke>()
    val redoStack = mutableListOf<Stroke>()
}
