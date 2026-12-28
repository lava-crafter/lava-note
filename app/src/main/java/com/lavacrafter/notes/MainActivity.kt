// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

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
import com.lavacrafter.notes.tasks.shortcuts.taskOpenRequestOrNull
import kotlinx.coroutines.flow.receiveAsFlow

open class MainActivity : AppCompatActivity() {
    private val taskShortcutRequests = Channel<com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest>(Channel.UNLIMITED)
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A window over this one can take the pen's last events.
        if (!hasFocus) WindowStylusSignals.pen.clear()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LavaNote", "MainActivity: onCreate")
        val appContainer = (application as LavaNoteApplication).appContainer
        onAppContainerCreated(appContainer)
        (application as LavaNoteApplication).startRetentionCleanupOnce()
        (application as LavaNoteApplication).startRetiredLegacyCleanupOnce()
        // Before onStart, which it needs to see.
        (application as LavaNoteApplication).startSyncOnce()
        if (savedInstanceState == null) intent.taskOpenRequestOrNull()?.let(taskShortcutRequests::trySend)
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
        intent.taskOpenRequestOrNull()?.let(taskShortcutRequests::trySend)
    }

    /** Profile may observe startup without replacing the normal HOME navigation/UI. */
    protected open fun onAppContainerCreated(appContainer: AppContainer) = Unit

    private fun enqueueExternalPdfOpenRequest(intent: Intent) {
        intent.externalPdfOpenRequestOrNull()?.let(externalPdfOpenRequests::trySend)
    }
}
