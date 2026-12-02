// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppPreferencesStrokePredictionTest {
    @Test
    fun strokePredictionPersistsAcrossInstancesAndCanBeDisabled() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferences = AppPreferences(context)

        preferences.setStrokePredictionEnabled(false)
        assertFalse(AppPreferences(context).strokePredictionEnabled.first())

        preferences.setStrokePredictionEnabled(true)
        assertTrue(AppPreferences(context).strokePredictionEnabled.first())
    }
}
