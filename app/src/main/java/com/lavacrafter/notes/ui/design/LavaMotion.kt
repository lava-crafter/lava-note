package com.lavacrafter.notes.ui.design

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
