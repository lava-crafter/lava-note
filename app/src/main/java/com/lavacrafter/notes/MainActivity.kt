package com.lavacrafter.notes

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.ExternalPdfOpenRequest
import com.lavacrafter.notes.app.LavaNoteApp
import com.lavacrafter.notes.app.externalPdfOpenRequestOrNull
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import com.lavacrafter.notes.canvas.input.WindowStylusSignals
import com.lavacrafter.notes.ui.adaptive.calculateLavaWindowClass
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

open class MainActivity : AppCompatActivity() {
    private val taskShortcutRequests = Channel<Unit>(Channel.UNLIMITED)
    private val taskShortcutRequestFlow = taskShortcutRequests.receiveAsFlow()
    private val externalPdfOpenRequests = Channel<ExternalPdfOpenRequest>(Channel.UNLIMITED)
    private val externalPdfOpenRequestFlow = externalPdfOpenRequests.receiveAsFlow()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        WindowStylusSignals.dispatch(event)
        WorkspaceInputTrace.beginAtActivity(event)
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(event)) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "workspaceInput: stage=activity phase=enter ${WorkspaceInputTrace.eventSummary(event)}")
        }
        val handled = super.dispatchTouchEvent(event)
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(event)) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "workspaceInput: stage=activity phase=exit handled=$handled ${WorkspaceInputTrace.eventSummary(event)}")
        }
        WorkspaceInputTrace.finishAtActivity(event)
        return handled
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        WindowStylusSignals.dispatch(event)
        WorkspaceInputTrace.beginAtActivity(event)
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(event)) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "workspaceInput: stage=activityGeneric phase=enter ${WorkspaceInputTrace.eventSummary(event)}")
        }
        val handled = super.dispatchGenericMotionEvent(event)
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && WorkspaceInputTrace.isBoundaryEvent(event)) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "workspaceInput: stage=activityGeneric phase=exit handled=$handled ${WorkspaceInputTrace.eventSummary(event)}")
        }
        WorkspaceInputTrace.finishAtActivity(event)
        return handled
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LavaNote", "MainActivity: onCreate")
        val appContainer = (application as LavaNoteApplication).appContainer
        onAppContainerCreated(appContainer)
        (application as LavaNoteApplication).startRetentionCleanupOnce()
        if (savedInstanceState == null && intent.action == com.lavacrafter.notes.tasks.shortcuts.OPEN_RECENT_TASK_BOARD) taskShortcutRequests.trySend(Unit)
        val initialExternalPdfOpenRequest = intent.externalPdfOpenRequestOrNull()
        initialExternalPdfOpenRequest?.let(externalPdfOpenRequests::trySend)

        try {
            setContent {
                LavaNoteApp(
                    appContainer = appContainer,
                    windowClass = calculateLavaWindowClass(this),
                    externalPdfOpenRequests = externalPdfOpenRequestFlow,
                    taskShortcutRequests = taskShortcutRequestFlow,
                    initialExternalPdfOpenInProgress = initialExternalPdfOpenRequest != null,
                )
            }
        } catch (error: Exception) {
            Log.e("LavaNote", "Error in setContent", error)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        enqueueExternalPdfOpenRequest(intent)
        if (intent.action == com.lavacrafter.notes.tasks.shortcuts.OPEN_RECENT_TASK_BOARD) taskShortcutRequests.trySend(Unit)
    }

    /** Profile may observe startup without replacing the normal HOME navigation/UI. */
    protected open fun onAppContainerCreated(appContainer: AppContainer) = Unit

    private fun enqueueExternalPdfOpenRequest(intent: Intent) {
        intent.externalPdfOpenRequestOrNull()?.let(externalPdfOpenRequests::trySend)
    }
}
