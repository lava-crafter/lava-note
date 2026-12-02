// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import com.lavacrafter.notes.BuildConfig

internal const val LONG_NOTE_INK_EXPERIMENT_TAG = "LongNoteInkExperiment"
internal const val ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS = false
internal val LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED: Boolean
    get() = BuildConfig.DEBUG && ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS
internal const val FORCE_HISTORY_CANVAS_SOFTWARE_LAYER_FOR_DEBUG = false
internal const val DISABLE_HISTORY_TILE_BITMAP_SAMPLING_FOR_DEBUG = false
internal const val SNAP_HISTORY_TILE_DESTINATION_RECTS_TO_INTEGER_PIXELS_FOR_DEBUG = false
