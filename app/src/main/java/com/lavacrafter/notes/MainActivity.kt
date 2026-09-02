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

import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import com.lavacrafter.notes.app.AppContainer
import com.lavacrafter.notes.app.LavaNoteApp
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import com.lavacrafter.notes.ui.adaptive.calculateLavaWindowClass

class MainActivity : AppCompatActivity() {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LavaNote", "MainActivity: onCreate")
        val appContainer = AppContainer(applicationContext)

        try {
            setContent {
                LavaNoteApp(
                    appContainer = appContainer,
                    windowClass = calculateLavaWindowClass(this),
                )
            }
        } catch (error: Exception) {
            Log.e("LavaNote", "Error in setContent", error)
        }
    }
}
