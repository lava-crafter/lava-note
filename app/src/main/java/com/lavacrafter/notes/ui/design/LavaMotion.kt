package com.lavacrafter.notes.ui.design

import androidx.compose.runtime.staticCompositionLocalOf

data class LavaMotionSpec(
    val microMillis: Int,
    val standardMillis: Int,
    val expressiveMillis: Int,
)

object LavaMotion {
    val standard = LavaMotionSpec(
        microMillis = 120,
        standardMillis = 200,
        expressiveMillis = 320,
    )
}

/** Motion tokens consumed by the design-system components. */
val LocalLavaMotion = staticCompositionLocalOf { LavaMotion.standard }
