// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.serialization.NavBackStackSerializer
import com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest
import kotlinx.serialization.Serializable

/** The app's root destinations. Each one appears at most once on the back stack. */
@Serializable
internal sealed interface AppKey : NavKey {
    @Serializable
    data object Home : AppKey

    @Serializable
    data object Tasks : AppKey

    /** A library folder opened from a task, browsed outside the home screen. */
    @Serializable
    data class TaskFolder(val folderId: Long) : AppKey

    @Serializable
    data object Settings : AppKey

    /** The whole workspace: its tabs and panes are its own state, not destinations. */
    @Serializable
    data object Workspace : AppKey
}

/** A task shortcut request waiting for the Tasks screen; [request] grows with every shortcut. */
@Serializable
internal data class TaskShortcutDelivery(val request: Long, val taskId: String?)

/** The last shortcut request number, and the delivery the current Tasks screen still has to read. */
@Serializable
internal data class TaskShortcutState(val lastRequest: Long = 0, val delivery: TaskShortcutDelivery? = null)

/**
 * Every root navigation goes through here.
 *
 * The rule that keeps the back stack free of duplicates: opening a destination that is already
 * on the stack moves it to the top, with its view models and saved state, instead of adding a
 * second copy. Two equal keys would share one view model store and one saved state.
 *
 * A task folder moved up this way is marked as reopened: its screen goes back to the folder it
 * was opened for, leaving the subfolder it was left in (see [isReopened]).
 */
@Stable
internal class AppNavigator(
    val backStack: NavBackStack<AppKey> = NavBackStack(AppKey.Home),
    private val shortcutState: MutableState<TaskShortcutState> = mutableStateOf(TaskShortcutState()),
) {
    init {
        require(backStack.isNotEmpty()) { "The back stack needs a root destination" }
    }

    /**
     * Task folders moved to the top by [open] that have not gone back to their folder yet. Kept in
     * memory only: after process death the screen has a new view model, which starts at its folder.
     */
    private var reopenedFolders by mutableStateOf(emptySet<AppKey.TaskFolder>())

    val current: AppKey get() = backStack.last()

    /** The shortcut request for the Tasks screen, or null when there is none. */
    val shortcutDelivery: TaskShortcutDelivery? get() = shortcutState.value.delivery

    /** Shows [key]: nothing if it is on top, moved to the top if it is lower down, added otherwise. */
    fun open(key: AppKey) {
        if (backStack.last() == key) return
        Snapshot.withMutableSnapshot {
            val moved = backStack.remove(key)
            backStack.add(key)
            if (moved && key is AppKey.TaskFolder) reopenedFolders = reopenedFolders + key
        }
    }

    /** True when [key] was opened again from lower on the stack and its screen has not reset yet. */
    fun isReopened(key: AppKey.TaskFolder): Boolean = key in reopenedFolders

    /** Clears [key]'s reopened mark; true when it was set, so the caller resets the screen once. */
    fun takeReopened(key: AppKey.TaskFolder): Boolean {
        if (key !in reopenedFolders) return false
        reopenedFolders = reopenedFolders - key
        return true
    }

    /** Leaves the top destination. The root stays: there is always something to show. */
    fun back() {
        if (backStack.size <= 1) return
        Snapshot.withMutableSnapshot {
            backStack.removeAt(backStack.lastIndex)
            forgetLeftDestinations()
        }
    }

    /** Leaves everything above [key]; false when [key] is not on the stack. */
    fun popTo(key: AppKey): Boolean {
        val index = backStack.lastIndexOf(key)
        if (index < 0) return false
        Snapshot.withMutableSnapshot {
            while (backStack.lastIndex > index) backStack.removeAt(backStack.lastIndex)
            forgetLeftDestinations()
        }
        return true
    }

    /** An empty workspace goes back one destination, or to Home when it was the only one. */
    fun returnFromWorkspace() {
        if (backStack.last() != AppKey.Workspace) return
        if (backStack.size > 1) {
            back()
        } else {
            Snapshot.withMutableSnapshot {
                backStack.clear()
                backStack.add(AppKey.Home)
                forgetLeftDestinations()
            }
        }
    }

    /** Opens Tasks for a shortcut, widget, tile or reminder, reusing the Tasks screen on the stack. */
    fun openTasks(request: TaskOpenRequest) {
        Snapshot.withMutableSnapshot {
            val number = shortcutState.value.lastRequest + 1
            shortcutState.value = TaskShortcutState(number, TaskShortcutDelivery(number, request.taskId))
            open(AppKey.Tasks)
        }
    }

    /**
     * A delivery belongs to the Tasks screen it was made for. Once that screen leaves the stack,
     * a later Tasks screen starts without it, as a new screen with a fresh view model would
     * otherwise replay the old request. A reopened mark goes with its folder screen the same way.
     */
    private fun forgetLeftDestinations() {
        val state = shortcutState.value
        if (state.delivery != null && AppKey.Tasks !in backStack) shortcutState.value = state.copy(delivery = null)
        if (reopenedFolders.any { it !in backStack }) reopenedFolders = reopenedFolders.filterTo(HashSet()) { it in backStack }
    }
}

/** The app's navigator; its back stack and shortcut state survive configuration changes and process death. */
@Composable
internal fun rememberAppNavigator(): AppNavigator {
    val backStack = rememberSerializable(serializer = NavBackStackSerializer(AppKey.serializer())) {
        NavBackStack<AppKey>(AppKey.Home)
    }
    val shortcutState = rememberSerializable(stateSerializer = TaskShortcutState.serializer()) {
        mutableStateOf(TaskShortcutState())
    }
    return remember(backStack, shortcutState) { AppNavigator(backStack, shortcutState) }
}
