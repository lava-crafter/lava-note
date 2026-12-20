// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.lavacrafter.notes.data.UiShapeProfile
import androidx.compose.material3.MotionScheme as MaterialMotionScheme

/**
 * The app's motion springs. Feature UI reads these instead of Material Expressive APIs or fixed
 * durations.
 *
 * - Effects springs animate colour, alpha and elevation; they never overshoot.
 * - Spatial springs animate position and size; in the expressive profile they overshoot a little.
 * - Calm spatial springs animate position and size next to the canvas (toolbar, workspace tab
 *   bar, the editor sidebar sliding out), where nothing should overshoot. They are critically damped
 *   and use the stiffness of the matching Material spatial spring. The editor sidebar opens with the
 *   default spatial spring: the one place in the editor that overshoots, and only in the expressive
 *   profile.
 */
@Immutable
class LavaMotionScheme internal constructor(
    internal val material: MaterialMotionScheme,
    private val calmStiffness: CalmStiffness,
) {
    fun <T> fastEffects(): FiniteAnimationSpec<T> = material.fastEffectsSpec()
    fun <T> defaultEffects(): FiniteAnimationSpec<T> = material.defaultEffectsSpec()
    fun <T> slowEffects(): FiniteAnimationSpec<T> = material.slowEffectsSpec()

    fun <T> fastSpatial(): FiniteAnimationSpec<T> = material.fastSpatialSpec()
    fun <T> defaultSpatial(): FiniteAnimationSpec<T> = material.defaultSpatialSpec()
    fun <T> slowSpatial(): FiniteAnimationSpec<T> = material.slowSpatialSpec()

    fun <T> fastCalmSpatial(): FiniteAnimationSpec<T> = calm(calmStiffness.fast)
    fun <T> defaultCalmSpatial(): FiniteAnimationSpec<T> = calm(calmStiffness.default)
    fun <T> slowCalmSpatial(): FiniteAnimationSpec<T> = calm(calmStiffness.slow)

    private fun <T> calm(stiffness: Float): FiniteAnimationSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness)

    internal data class CalmStiffness(val fast: Float, val default: Float, val slow: Float)
}

object LavaMotion {
    // Stiffness of the spatial springs in material3 1.5.0 (ExpressiveMotionTokens and
    // StandardMotionTokens), kept here with damping 1 for the calm variants.
    val expressive = LavaMotionScheme(
        material = MaterialMotionScheme.expressive(),
        calmStiffness = LavaMotionScheme.CalmStiffness(fast = 800f, default = 380f, slow = 200f),
    )
    val standard = LavaMotionScheme(
        material = MaterialMotionScheme.standard(),
        calmStiffness = LavaMotionScheme.CalmStiffness(fast = 1400f, default = 700f, slow = 300f),
    )

    fun schemeFor(profile: UiShapeProfile): LavaMotionScheme = when (profile) {
        UiShapeProfile.EXPRESSIVE -> expressive
        UiShapeProfile.SQUARE -> standard
    }

    fun materialSchemeFor(profile: UiShapeProfile): MaterialMotionScheme = schemeFor(profile).material
}

/** Motion springs of the current theme. */
val LocalLavaMotion = staticCompositionLocalOf { LavaMotion.expressive }
