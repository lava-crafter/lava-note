// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.v2.AndroidComposeTestRule as createAndroidComposeTestRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.lavacrafter.notes.MainActivity

/** Starts each end-to-end test from a new task instead of reusing MainActivity's singleTop task. */
internal fun createFreshMainActivityComposeRule(): AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity> {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val activityRule = ActivityScenarioRule<MainActivity>(
        Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
        ),
    )
    return createAndroidComposeTestRule(activityRule) { rule ->
        var activity: MainActivity? = null
        rule.scenario.onActivity { activity = it }
        requireNotNull(activity)
    }
}
