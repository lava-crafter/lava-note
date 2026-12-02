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
class AppPreferencesPostStrokeCorrectionTest {
    @Test
    fun postStrokeCorrectionDefaultsFalseAndPersistsAcrossInstances() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferences = AppPreferences(context)

        assertFalse(preferences.postStrokeCorrectionEnabled.first())
        preferences.setPostStrokeCorrectionEnabled(true)

        assertTrue(AppPreferences(context).postStrokeCorrectionEnabled.first())

        preferences.setPostStrokeCorrectionEnabled(false)
    }
}
