package com.lavacrafter.notes.performance

/** Optional record of the trim levels the system actually delivered. No observer in Debug or Release. */
internal object TrimMemoryObservation {
    @Volatile var observer: ((level: Int) -> Unit)? = null
}
