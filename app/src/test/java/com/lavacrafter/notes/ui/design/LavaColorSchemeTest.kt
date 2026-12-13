// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.design

import android.annotation.SuppressLint
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.google.android.material.color.utilities.DynamicColor
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.TonalPalette
import com.google.android.material.color.utilities.Variant
import com.lavacrafter.notes.data.ColorFamily
import kotlin.reflect.KProperty1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The schemes in LavaColorScheme.kt are generated offline. These tests rebuild them from the rules
 * written above the schemes, with the Material color utilities that ship in
 * com.google.android.material (restricted API, used only here, never by app code) for the tones,
 * so a hand edit or a changed source color cannot drift unnoticed.
 */
@SuppressLint("RestrictedApi")
class LavaColorSchemeTest {
    private val dynamic = MaterialDynamicColors()

    @Test
    fun everyRoleFollowsTheSourceTintsAndGreySurfaces() {
        for (family in ColorFamily.entries) for (isDark in listOf(false, true)) {
            val expected = expectedRoles(family, isDark)
            val actual = lavaColorScheme(isDark, family)
            for ((name, property) in roles) {
                assertEquals(
                    "$family ${if (isDark) "dark" else "light"} $name",
                    hex(expected.getValue(name)),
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
    fun lightPrimaryContainerIsTheSourceColor() {
        for (family in ColorFamily.entries) {
            assertEquals(family.sourceColor, lavaColorScheme(false, family).primaryContainer)
        }
    }

    @Test
    fun noAccentRoleIsDarkerThanTheSourceExceptForReadableText() {
        // Mixing black into orange turns it brown: only the light primary, which carries text, may
        // be darker than the source, and only by what 4.5:1 on the surface needs.
        for (family in ColorFamily.entries) for (isDark in listOf(false, true)) {
            val scheme = lavaColorScheme(isDark, family)
            val sourceTone = Hct.fromInt(family.sourceColor.toArgb()).tone
            for (role in listOf(scheme.primaryContainer, scheme.secondaryContainer, scheme.primaryFixed, scheme.primaryFixedDim)) {
                if (role.red == role.green && role.green == role.blue) continue
                assertTrue("$family $isDark ${hex(role.toArgb())}", Hct.fromInt(role.toArgb()).tone >= sourceTone - 0.5)
            }
        }
        assertEquals("#FFBB5500", hex(lavaColorScheme(false, ColorFamily.ORANGE).primary.toArgb()))
    }

    @Test
    fun iconOnPrimaryContainerKeepsIconContrast() {
        for (family in ColorFamily.entries) for (isDark in listOf(false, true)) {
            val scheme = lavaColorScheme(isDark, family)
            val ratio = contrast(scheme.primaryContainer, scheme.iconOnPrimaryContainer)
            assertTrue("$family ${if (isDark) "dark" else "light"}: $ratio", ratio >= 3.0)
        }
        assertEquals(Color.White, lavaColorScheme(false, ColorFamily.ORANGE).iconOnPrimaryContainer)
    }

    /** The rules written above the schemes in LavaColorScheme.kt, applied to every role. */
    private fun expectedRoles(family: ColorFamily, isDark: Boolean): Map<String, Int> {
        val source = family.sourceColor.toArgb()
        val sourceHct = Hct.fromInt(source)
        val grey = TonalPalette.fromHueAndChroma(0.0, 0.0)
        val neutral = DynamicScheme(sourceHct, Variant.NEUTRAL, isDark, 0.0, grey, grey, grey, grey, grey)
        val expected = roles.associate { (name, _) ->
            name to (MaterialDynamicColors::class.java.getMethod(name).invoke(dynamic) as DynamicColor).getArgb(neutral)
        }.toMutableMap()

        val ink = grey.tone(10)
        val white = 0xFFFFFFFF.toInt()
        val lightSurface = DynamicScheme(sourceHct, Variant.NEUTRAL, false, 0.0, grey, grey, grey, grey, grey)
            .let { dynamic.surface().getArgb(it) }
        var lightPrimary = source
        var tone = sourceHct.tone
        while (contrast(lightPrimary, lightSurface) < 4.5) {
            tone -= 0.25
            lightPrimary = Hct.from(sourceHct.hue, 200.0, tone).toInt()
        }
        val darkPrimary = mixWithWhite(source, 0.45)
        val tint = tintToTone(source, 90.0)

        val primary = if (isDark) darkPrimary else lightPrimary
        val primaryContainer = if (isDark) darkPrimary else source
        val container = if (isDark) grey.tone(30) else tint
        fun textOn(color: Int) = if (contrast(white, color) >= 4.5) white else ink
        expected["primary"] = primary
        expected["onPrimary"] = textOn(primary)
        expected["primaryContainer"] = primaryContainer
        expected["onPrimaryContainer"] = textOn(primaryContainer)
        expected["inversePrimary"] = if (isDark) lightPrimary else darkPrimary
        expected["surfaceTint"] = primary
        for (accent in listOf("secondary", "tertiary")) {
            val capitalized = accent.replaceFirstChar(Char::uppercaseChar)
            expected[accent] = primary
            expected["on$capitalized"] = textOn(primary)
            expected["${accent}Container"] = container
            expected["on${capitalized}Container"] = if (isDark) tint else ink
        }
        for (accent in listOf("primary", "secondary", "tertiary")) {
            val capitalized = accent.replaceFirstChar(Char::uppercaseChar)
            expected["${accent}Fixed"] = tint
            expected["${accent}FixedDim"] = darkPrimary
            expected["on${capitalized}Fixed"] = ink
            expected["on${capitalized}FixedVariant"] = grey.tone(20)
        }
        return expected
    }

    private fun mixWithWhite(color: Int, amount: Double): Int {
        var result = 0xFF shl 24
        for (shift in listOf(16, 8, 0)) {
            val channel = (color shr shift) and 0xFF
            result = result or (Math.round(channel + (255 - channel) * amount).toInt() shl shift)
        }
        return result
    }

    /** The least white that brings [color] up to [tone], found by bisection. */
    private fun tintToTone(color: Int, tone: Double): Int {
        var low = 0.0
        var high = 1.0
        repeat(40) {
            val middle = (low + high) / 2
            if (Hct.fromInt(mixWithWhite(color, middle)).tone < tone) low = middle else high = middle
        }
        return mixWithWhite(color, high)
    }

    private fun contrast(first: Color, second: Color): Double = contrast(first.toArgb(), second.toArgb())

    private fun contrast(first: Int, second: Int): Double {
        val lighter = maxOf(luminance(first), luminance(second)) + 0.05
        val darker = minOf(luminance(first), luminance(second)) + 0.05
        return lighter / darker
    }

    private fun luminance(argb: Int): Double {
        val (r, g, b) = listOf(16, 8, 0).map { shift ->
            val channel = ((argb shr shift) and 0xFF) / 255.0
            if (channel <= 0.04045) channel / 12.92 else Math.pow((channel + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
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
