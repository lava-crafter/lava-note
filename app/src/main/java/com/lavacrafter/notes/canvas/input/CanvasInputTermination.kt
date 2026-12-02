// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent

/** True when Android ended input authoritatively rather than accepting a normal release. */
internal fun MotionEvent.isCanceledTermination(): Boolean {
    return actionMasked == MotionEvent.ACTION_CANCEL ||
        ((actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_POINTER_UP) &&
            flags and MotionEvent.FLAG_CANCELED != 0)
}
