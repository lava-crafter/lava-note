// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design

import android.annotation.SuppressLint
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.google.android.material.color.utilities.DynamicColor
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.SchemeFidelity
import com.google.android.material.color.utilities.TonalPalette
import com.google.android.material.color.utilities.Variant
import com.lavacrafter.notes.data.ColorFamily
import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The schemes in LavaColorScheme.kt are generated offline. These tests regenerate them with the
 * Material color utilities that ship in com.google.android.material (restricted API, used only
 * here, never by app code) so a hand edit or a changed source color cannot drift unnoticed.
 */
@SuppressLint("RestrictedApi")
class LavaColorSchemeTest {
    private val dynamic = MaterialDynamicColors()

    @Test
    fun everyRoleMatchesTheFidelitySchemeWithGreySurfaces() {
        for (family in ColorFamily.entries) for (isDark in listOf(false, true)) {
            val expected = expectedScheme(family, isDark)
            val actual = lavaColorScheme(isDark, family)
            for ((name, property) in roles) {
                val dynamicColor = MaterialDynamicColors::class.java.getMethod(name).invoke(dynamic) as DynamicColor
                assertEquals(
                    "$family ${if (isDark) "dark" else "light"} $name",
                    hex(expected.getArgb(dynamicColor)),
                    hex(property.get(actual).toArgb()),
                )
            }
        }
    }

    @Test
    fun textOnEveryContainerKeepsMaterialContrast() {
        val pairs = listOf<Pair<KProperty1<ColorScheme, Color>, KProperty1<ColorScheme, Color>>>(
            ColorScheme::primary to ColorScheme::onPrimary,
            ColorScheme::primaryContainer to ColorScheme::onPrimaryContainer,
            ColorScheme::secondary to ColorScheme::onSecondary,
            ColorScheme::secondaryContainer to ColorScheme::onSecondaryContainer,
            ColorScheme::tertiary to ColorScheme::onTertiary,
            ColorScheme::tertiaryContainer to ColorScheme::onTertiaryContainer,
            ColorScheme::error to ColorScheme::onError,
            ColorScheme::errorContainer to ColorScheme::onErrorContainer,
            ColorScheme::surface to ColorScheme::onSurface,
            ColorScheme::surfaceContainerHighest to ColorScheme::onSurface,
            ColorScheme::surfaceContainerHighest to ColorScheme::onSurfaceVariant,
            ColorScheme::surface to ColorScheme::primary,
            ColorScheme::inverseSurface to ColorScheme::inverseOnSurface,
        )
        for (family in ColorFamily.entries) for (isDark in listOf(false, true)) {
            val scheme = lavaColorScheme(isDark, family)
            for ((background, foreground) in pairs) {
                val ratio = contrast(background.get(scheme), foreground.get(scheme))
                assertTrue(
                    "$family ${if (isDark) "dark" else "light"} ${foreground.name} on ${background.name}: $ratio",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun surfacesAndOutlinesAreGrey() {
        val neutralRoles = listOf<KProperty1<ColorScheme, Color>>(
            ColorScheme::background, ColorScheme::surface, ColorScheme::surfaceDim, ColorScheme::surfaceBright,
            ColorScheme::surfaceContainerLowest, ColorScheme::surfaceContainerLow, ColorScheme::surfaceContainer,
            ColorScheme::surfaceContainerHigh, ColorScheme::surfaceContainerHighest, ColorScheme::surfaceVariant,
            ColorScheme::onSurface, ColorScheme::onSurfaceVariant, ColorScheme::outline, ColorScheme::outlineVariant,
            ColorScheme::inverseSurface, ColorScheme::inverseOnSurface,
        )
        for (family in ColorFamily.entries) for (isDark in listOf(false, true)) {
            val scheme = lavaColorScheme(isDark, family)
            for (role in neutralRoles) {
                val color = role.get(scheme)
                assertTrue("$family ${role.name} ${hex(color.toArgb())}", color.red == color.green && color.green == color.blue)
            }
        }
    }

    @Test
    fun primaryContainerIsTheSourceColor() {
        for (family in ColorFamily.entries) for (isDark in listOf(false, true)) {
            assertEquals(family.sourceColor, lavaColorScheme(isDark, family).primaryContainer)
        }
    }

    private fun expectedScheme(family: ColorFamily, isDark: Boolean): DynamicScheme {
        val source = Hct.fromInt(family.sourceColor.toArgb())
        val fidelity = SchemeFidelity(source, isDark, 0.0)
        val grey = TonalPalette.fromHueAndChroma(source.hue, 0.0)
        return DynamicScheme(
            source, Variant.FIDELITY, isDark, 0.0,
            fidelity.primaryPalette, fidelity.secondaryPalette, fidelity.tertiaryPalette, grey, grey,
        )
    }

    private fun contrast(first: Color, second: Color): Double {
        val lighter = maxOf(first.luminance(), second.luminance()) + 0.05
        val darker = minOf(first.luminance(), second.luminance()) + 0.05
        return lighter.toDouble() / darker
    }

    private fun hex(argb: Int) = "#%08X".format(argb)

    private val roles: List<Pair<String, KProperty1<ColorScheme, Color>>> = listOf(
        "primary" to ColorScheme::primary,
        "onPrimary" to ColorScheme::onPrimary,
        "primaryContainer" to ColorScheme::primaryContainer,
        "onPrimaryContainer" to ColorScheme::onPrimaryContainer,
        "inversePrimary" to ColorScheme::inversePrimary,
        "secondary" to ColorScheme::secondary,
        "onSecondary" to ColorScheme::onSecondary,
        "secondaryContainer" to ColorScheme::secondaryContainer,
        "onSecondaryContainer" to ColorScheme::onSecondaryContainer,
        "tertiary" to ColorScheme::tertiary,
        "onTertiary" to ColorScheme::onTertiary,
        "tertiaryContainer" to ColorScheme::tertiaryContainer,
        "onTertiaryContainer" to ColorScheme::onTertiaryContainer,
        "background" to ColorScheme::background,
        "onBackground" to ColorScheme::onBackground,
        "surface" to ColorScheme::surface,
        "onSurface" to ColorScheme::onSurface,
        "surfaceVariant" to ColorScheme::surfaceVariant,
        "onSurfaceVariant" to ColorScheme::onSurfaceVariant,
        "surfaceTint" to ColorScheme::surfaceTint,
        "inverseSurface" to ColorScheme::inverseSurface,
        "inverseOnSurface" to ColorScheme::inverseOnSurface,
        "error" to ColorScheme::error,
        "onError" to ColorScheme::onError,
        "errorContainer" to ColorScheme::errorContainer,
        "onErrorContainer" to ColorScheme::onErrorContainer,
        "outline" to ColorScheme::outline,
        "outlineVariant" to ColorScheme::outlineVariant,
        "scrim" to ColorScheme::scrim,
        "surfaceBright" to ColorScheme::surfaceBright,
        "surfaceContainer" to ColorScheme::surfaceContainer,
        "surfaceContainerHigh" to ColorScheme::surfaceContainerHigh,
        "surfaceContainerHighest" to ColorScheme::surfaceContainerHighest,
        "surfaceContainerLow" to ColorScheme::surfaceContainerLow,
        "surfaceContainerLowest" to ColorScheme::surfaceContainerLowest,
        "surfaceDim" to ColorScheme::surfaceDim,
        "primaryFixed" to ColorScheme::primaryFixed,
        "primaryFixedDim" to ColorScheme::primaryFixedDim,
        "onPrimaryFixed" to ColorScheme::onPrimaryFixed,
        "onPrimaryFixedVariant" to ColorScheme::onPrimaryFixedVariant,
        "secondaryFixed" to ColorScheme::secondaryFixed,
        "secondaryFixedDim" to ColorScheme::secondaryFixedDim,
        "onSecondaryFixed" to ColorScheme::onSecondaryFixed,
        "onSecondaryFixedVariant" to ColorScheme::onSecondaryFixedVariant,
        "tertiaryFixed" to ColorScheme::tertiaryFixed,
        "tertiaryFixedDim" to ColorScheme::tertiaryFixedDim,
        "onTertiaryFixed" to ColorScheme::onTertiaryFixed,
        "onTertiaryFixedVariant" to ColorScheme::onTertiaryFixedVariant,
    )
}
