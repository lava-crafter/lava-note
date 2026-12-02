// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppPreferencesMathTest {
    @Test
    fun mathPreferencesAreClampedOpaqueAndPersistent() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferences = AppPreferences(context)

        preferences.setMathDecimalPlaces(99)
        assertEquals(10, AppPreferences(context).mathDecimalPlaces.first())
        preferences.setMathDecimalPlaces(-4)
        assertEquals(0, AppPreferences(context).mathDecimalPlaces.first())

        preferences.setLastMathElementColor(0x00123456)
        assertEquals(0xFF123456.toInt(), AppPreferences(context).lastMathElementColor.first())
    }
}
