// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

/** Optional record of the trim levels the system actually delivered. No observer in Debug or Release. */
internal object TrimMemoryObservation {
    @Volatile var observer: ((level: Int) -> Unit)? = null
}
