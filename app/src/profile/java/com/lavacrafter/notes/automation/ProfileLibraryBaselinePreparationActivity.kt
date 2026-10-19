package com.lavacrafter.notes.automation

/** One counted, independent setup PID; exports HOME identity, never baseline samples. */
class ProfileLibraryBaselinePreparationActivity : ProfileLibraryMemoryBaselineActivity() {
    override val preparationOnly: Boolean = true
}
