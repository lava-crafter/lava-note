// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import com.lavacrafter.notes.performance.StartupStateObservation

/** Installed before any activity/AppContainer; never resets on activity recreation. */
internal object ProfileBaselineBootstrap {
    val state = ProfileLibraryBaselineState()
    var observationStartedAtNanos = 0L
        private set

    fun initialize(application: Application) {
        check(observationStartedAtNanos == 0L)
        observationStartedAtNanos = SystemClock.elapsedRealtimeNanos()
        StartupStateObservation.observer = state
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) { state.activityCreated() }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) { state.event("interruption") }
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
