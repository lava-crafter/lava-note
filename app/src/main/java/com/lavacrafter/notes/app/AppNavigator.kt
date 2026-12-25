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
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.tasks.shortcuts.TaskOpenRequest
import kotlinx.serialization.Serializable

/** The app's destinations. Each one appears at most once across all back stacks. */
@Serializable
internal sealed interface AppKey : NavKey {
    /** Root of [TopLevel.Recent]. */
    @Serializable
    data object Recent : AppKey

    /** Root of [TopLevel.Home]: the library at Home Folder or All Notes. */
    @Serializable
    data object Home : AppKey

    /** Root of [TopLevel.Tasks]. */
    @Serializable
    data object Tasks : AppKey

    /** A library folder opened from a task, browsed outside the home screen. */
    @Serializable
    data class TaskFolder(val folderId: Long) : AppKey

    /** Root of [TopLevel.Settings]. */
    @Serializable
    data object Settings : AppKey

    /** The whole workspace: its tabs and panes are its own state, not destinations. */
    @Serializable
    data object Workspace : AppKey
}

/** The top-level destinations, each with its own back stack that starts at [root]. */
@Serializable
internal enum class TopLevel(val root: AppKey) {
    Recent(AppKey.Recent),
    Home(AppKey.Home),
    Tasks(AppKey.Tasks),
    Settings(AppKey.Settings),
}

/** The top-level destination the app opened on, and the one shown now. */
@Serializable
internal data class TopLevelState(val start: TopLevel, val current: TopLevel = start)

/** The start destination for the "default home" setting: Recent Notes starts at recent, the rest at home. */
internal fun HomeLanding.startTopLevel(): TopLevel = when (this) {
    HomeLanding.RECENT_NOTES -> TopLevel.Recent
    HomeLanding.HOME_FOLDER, HomeLanding.ALL_NOTES -> TopLevel.Home
}

/** A task shortcut request waiting for the Tasks screen; [request] grows with every shortcut. */
@Serializable
internal data class TaskShortcutDelivery(val request: Long, val taskId: String?)

/** The last shortcut request number, and the delivery the Tasks screen still has to read. */
@Serializable
internal data class TaskShortcutState(val lastRequest: Long = 0, val delivery: TaskShortcutDelivery? = null)

/** A folder that home should open, null for the top level, and the note in it to show, if any. */
internal data class PlaceInHome(val folderId: Long?, val noteId: Long? = null)

/** Called before leaving a top-level destination; it calls `proceed` once leaving may go on, or never. */
internal typealias LeaveGuard = (proceed: () -> Unit) -> Unit

/**
 * Every navigation goes through here.
 *
 * Each top-level destination has its own back stack, starting at its root, which never leaves it.
 * What is shown is the start destination's stack followed by the current destination's stack
 * ([displayed]): back from the root of another destination goes to the start destination, and back
 * at the start destination's root leaves the app.
 *
 * The rule that keeps the stacks free of duplicates: opening a destination that is already on a
 * stack moves it to the top of the current stack, with its view models and saved state, instead
 * of adding a second copy. Two equal keys would share one view model store and one saved state.
 *
 * A task folder moved this way is marked as reopened: its screen goes back to the folder it was
 * opened for, leaving the subfolder it was left in (see [isReopened]).
 */
@Stable
internal class AppNavigator(
    private val stacks: Map<TopLevel, NavBackStack<AppKey>>,
    private val topLevel: MutableState<TopLevelState>,
    private val shortcutState: MutableState<TaskShortcutState> = mutableStateOf(TaskShortcutState()),
) {
    /** A navigator with fresh stacks, opened on [start]. */
    constructor(start: TopLevel = TopLevel.Home) : this(
        stacks = TopLevel.entries.associateWith { NavBackStack(it.root) },
        topLevel = mutableStateOf(TopLevelState(start)),
    )

    init {
        TopLevel.entries.forEach { tab ->
            val stack = requireNotNull(stacks[tab]) { "No back stack for $tab" }
            require(stack.firstOrNull() == tab.root) { "The $tab back stack must start at ${tab.root}" }
        }
    }

    /**
     * Task folders moved to the top by [open] that have not gone back to their folder yet. Kept in
     * memory only: after process death the screen has a new view model, which starts at its folder.
     */
    private var reopenedFolders by mutableStateOf(emptySet<AppKey.TaskFolder>())

    /** Top-level destinations selected again while shown, whose screens have not gone back to their start yet. */
    private var reselectedTabs by mutableStateOf(emptySet<TopLevel>())

    /** What home still has to show. In memory only: it is taken as soon as home is on screen. */
    var placeForHome by mutableStateOf<PlaceInHome?>(null)
        private set

    /**
     * Runs after the workspace leaves the stacks without having been closed itself, as when its
     * destination goes back to its root. Nothing leads back to its notes then, so they must close.
     */
    var onWorkspaceDropped: () -> Unit = {}

    private val leaveGuards = mutableMapOf<TopLevel, LeaveGuard>()

    val start: TopLevel get() = topLevel.value.start

    /** The top-level destination shown now. */
    val currentTab: TopLevel get() = topLevel.value.current

    /** The destination shown now: the top of the current back stack. */
    val current: AppKey get() = stack(currentTab).last()

    /** The back stack of [tab], root first. */
    fun stack(tab: TopLevel): List<AppKey> = stacks.getValue(tab)

    /** What the display shows: the start destination's stack, then the current one's when it is another. */
    val displayed: List<AppKey>
        get() = if (currentTab == start) stack(start) else stack(start) + stack(currentTab)

    /** Every key on every stack. Each appears once; their entries keep state while they stay here. */
    val allKeys: List<AppKey> get() = TopLevel.entries.flatMap { stack(it) }

    /** The shortcut request for the Tasks screen, or null when there is none. */
    val shortcutDelivery: TaskShortcutDelivery? get() = shortcutState.value.delivery

    /**
     * Shows [tab]. When it is shown already, its stack goes back to the root and its screen back to
     * its start. Leaving a destination with a [LeaveGuard] waits for the guard.
     */
    fun selectTab(tab: TopLevel) {
        if (tab == currentTab) {
            droppingWorkspace {
                popToRoot(tab)
                reselectedTabs = reselectedTabs + tab
            }
            return
        }
        val guard = leaveGuards[currentTab]
        if (guard == null) switchTo(tab) else guard { switchTo(tab) }
    }

    private fun switchTo(tab: TopLevel) {
        Snapshot.withMutableSnapshot { topLevel.value = topLevel.value.copy(current = tab) }
    }

    /**
     * Registers [guard] to run before [tab] is left for another top-level destination. It does not
     * run for back, a shortcut to Tasks, or a destination opened on top of [tab].
     */
    fun setLeaveGuard(tab: TopLevel, guard: LeaveGuard) {
        leaveGuards[tab] = guard
    }

    /** Removes [guard] if it is still the one registered for [tab]. */
    fun clearLeaveGuard(tab: TopLevel, guard: LeaveGuard) {
        if (leaveGuards[tab] === guard) leaveGuards.remove(tab)
    }

    /** True when [tab] was selected again and its screen has not gone back to its start yet. */
    fun isReselected(tab: TopLevel): Boolean = tab in reselectedTabs

    /** Clears [tab]'s reselected mark; true when it was set, so the caller resets the screen once. */
    fun takeReselected(tab: TopLevel): Boolean {
        if (tab !in reselectedTabs) return false
        reselectedTabs = reselectedTabs - tab
        return true
    }

    /** Shows home at its root, and there [place] ([takePlaceForHome]). */
    fun showInHome(place: PlaceInHome) {
        droppingWorkspace {
            popToRoot(TopLevel.Home)
            placeForHome = place
            switchTo(TopLevel.Home)
        }
    }

    /** What home has to show, once. */
    fun takePlaceForHome(): PlaceInHome? = placeForHome.also { placeForHome = null }

    /**
     * Shows [key]. A top-level root selects its destination ([selectTab]). Any other key: nothing if
     * it is on top, moved to the top of the current stack if it is on any stack, added otherwise.
     */
    fun open(key: AppKey) {
        TopLevel.entries.firstOrNull { it.root == key }?.let { tab ->
            selectTab(tab)
            return
        }
        val target = stacks.getValue(currentTab)
        if (target.last() == key) return
        Snapshot.withMutableSnapshot {
            // Removed and added in one snapshot: the display only sees the result, never a pop.
            val moved = stacks.values.any { it.remove(key) }
            target.add(key)
            if (moved && key is AppKey.TaskFolder) reopenedFolders = reopenedFolders + key
        }
    }

    /** True when [key] was opened again from a stack and its screen has not reset yet. */
    fun isReopened(key: AppKey.TaskFolder): Boolean = key in reopenedFolders

    /** Clears [key]'s reopened mark; true when it was set, so the caller resets the screen once. */
    fun takeReopened(key: AppKey.TaskFolder): Boolean {
        if (key !in reopenedFolders) return false
        reopenedFolders = reopenedFolders - key
        return true
    }

    /**
     * Leaves the top destination of the current stack; at the root of another destination, goes to
     * the start destination. At the start destination's root there is nothing to do: the display
     * shows one entry and lets the system handle back.
     */
    fun back() {
        val stack = stacks.getValue(currentTab)
        if (stack.size > 1) {
            Snapshot.withMutableSnapshot {
                stack.removeAt(stack.lastIndex)
                forgetLeftDestinations()
            }
        } else if (currentTab != start) {
            switchTo(start)
        }
    }

    /** Leaves everything above [key] on the current stack; false when [key] is not on it. */
    fun popTo(key: AppKey): Boolean {
        val stack = stacks.getValue(currentTab)
        val index = stack.lastIndexOf(key)
        if (index < 0) return false
        droppingWorkspace {
            while (stack.lastIndex > index) stack.removeAt(stack.lastIndex)
            forgetLeftDestinations()
        }
        return true
    }

    /** An empty workspace goes back one destination. */
    fun returnFromWorkspace() {
        if (current == AppKey.Workspace) back()
    }

    /**
     * Opens Tasks at its root for a shortcut, widget, tile or reminder, without the leave guard:
     * the Tasks screen reads the request itself. Destinations above its root leave its stack.
     */
    fun openTasks(request: TaskOpenRequest) {
        droppingWorkspace {
            val number = shortcutState.value.lastRequest + 1
            shortcutState.value = TaskShortcutState(number, TaskShortcutDelivery(number, request.taskId))
            popToRoot(TopLevel.Tasks)
            switchTo(TopLevel.Tasks)
        }
    }

    /** Makes [change] in one snapshot, then reports the workspace if that took it off the stacks. */
    private fun droppingWorkspace(change: () -> Unit) {
        val had = AppKey.Workspace in allKeys
        Snapshot.withMutableSnapshot(change)
        if (had && AppKey.Workspace !in allKeys) onWorkspaceDropped()
    }

    private fun popToRoot(tab: TopLevel) {
        val stack = stacks.getValue(tab)
        if (stack.size <= 1) return
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        forgetLeftDestinations()
    }

    /** A reopened mark goes with its folder screen once that screen leaves every stack. */
    private fun forgetLeftDestinations() {
        if (reopenedFolders.isEmpty()) return
        val keys = allKeys.toSet()
        if (reopenedFolders.any { it !in keys }) reopenedFolders = reopenedFolders.filterTo(HashSet()) { it in keys }
    }
}

/**
 * The app's navigator, opened on [start] the first time. Its stacks, top-level state and shortcut
 * state survive configuration changes and process death; [start] is then read from saved state.
 */
@Composable
internal fun rememberAppNavigator(start: TopLevel = TopLevel.Home): AppNavigator {
    val serializer = NavBackStackSerializer(AppKey.serializer())
    val recent = rememberSerializable(serializer = serializer) { NavBackStack<AppKey>(AppKey.Recent) }
    val home = rememberSerializable(serializer = serializer) { NavBackStack<AppKey>(AppKey.Home) }
    val tasks = rememberSerializable(serializer = serializer) { NavBackStack<AppKey>(AppKey.Tasks) }
    val settings = rememberSerializable(serializer = serializer) { NavBackStack<AppKey>(AppKey.Settings) }
    val topLevel = rememberSerializable(stateSerializer = TopLevelState.serializer()) {
        mutableStateOf(TopLevelState(start))
    }
    val shortcutState = rememberSerializable(stateSerializer = TaskShortcutState.serializer()) {
        mutableStateOf(TaskShortcutState())
    }
    return remember(recent, home, tasks, settings, topLevel, shortcutState) {
        AppNavigator(
            stacks = mapOf(
                TopLevel.Recent to recent,
                TopLevel.Home to home,
                TopLevel.Tasks to tasks,
                TopLevel.Settings to settings,
            ),
            topLevel = topLevel,
            shortcutState = shortcutState,
        )
    }
}
