// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import android.view.View
import androidx.activity.ComponentActivity
import com.lavacrafter.notes.ui.system.WindowExperienceController
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
@Suppress("DEPRECATION")
class TaskWindowExperienceTest {
    private val bars = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
    private fun hidden(activity: ComponentActivity) = activity.window.decorView.systemUiVisibility and bars == bars

    @Test fun overlappingTaskAndWorkspaceSessionsKeepBarsHiddenUntilBothLeave() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val tasks = WindowExperienceController.enterImmersive(activity)
            assertTrue(hidden(activity))
            val workspace = WindowExperienceController.enterImmersive(activity)
            tasks.restore()
            assertTrue(hidden(activity))
            tasks.restore() // An outgoing owner cannot release the incoming owner twice.
            assertTrue(hidden(activity))
            workspace.restore()
            assertFalse(hidden(activity))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun returningFromWorkspaceToTasksKeepsImmersionAndHomeRestoresBars() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val workspace = WindowExperienceController.enterImmersive(activity)
            val tasks = WindowExperienceController.enterImmersive(activity)
            workspace.restore()
            assertTrue(hidden(activity))
            tasks.restore()
            assertFalse(hidden(activity))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun recreatedActivityHasIndependentWindowOwnership() {
        val old = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val recreated = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val oldTasks = WindowExperienceController.enterImmersive(old.get())
            val newTasks = WindowExperienceController.enterImmersive(recreated.get())
            oldTasks.restore()
            assertTrue(hidden(recreated.get()))
            newTasks.restore()
            assertFalse(hidden(recreated.get()))
        } finally {
            old.pause().stop().destroy()
            recreated.pause().stop().destroy()
        }
    }
}
