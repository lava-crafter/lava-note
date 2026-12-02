// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.model

import kotlinx.serialization.Serializable

@Serializable
enum class StrokeCoordinateSpace {
    DocumentGlobal,
    PageLocal,
}
