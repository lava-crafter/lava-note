package com.lavacrafter.notes.model

import kotlinx.serialization.Serializable

@Serializable
enum class StrokeCoordinateSpace {
    DocumentGlobal,
    PageLocal,
}
