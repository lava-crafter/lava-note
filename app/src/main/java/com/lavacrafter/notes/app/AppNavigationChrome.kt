// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.adaptive.LavaNavigationLayout
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.component.LavaAppLogo
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaNavigationItem
import com.lavacrafter.notes.ui.design.component.LavaTooltip

/** Height of the bottom navigation bar, without the system navigation bar below it. */
internal val AppNavigationBarHeight = 80.dp

private val RailWidth = 80.dp

/** Below this height the rail leaves out the logo. */
private val RailLogoMinHeight = 480.dp

/** How the app shows its top-level navigation in [windowClass]. */
internal enum class AppNavigationForm { RAIL, BAR }

internal fun appNavigationForm(windowClass: LavaWindowClass): AppNavigationForm =
    if (windowClass.navigation == LavaNavigationLayout.MODAL) AppNavigationForm.BAR else AppNavigationForm.RAIL

/** True when the top-level navigation shows over [current]: everywhere but the workspace. */
internal fun showsAppNavigation(current: AppKey): Boolean = current != AppKey.Workspace

/**
 * The top-level navigation around [content]: a rail at the start at 600dp and wider, a bottom bar
 * below that, neither in the workspace. The rail lists recent, home and tasks with settings at the
 * bottom; the bar lists the three, and the screens put settings at their top end
 * ([AppSettingsButton]). It sits outside the screens, so it stays still while they switch.
 */
@Composable
internal fun AppNavigationChrome(
    navigator: AppNavigator,
    windowClass: LavaWindowClass,
    content: @Composable () -> Unit,
) {
    val visible = showsAppNavigation(navigator.current)
    LibraryKeyboardResize(navigator.current)
    val selected = navigator.currentTab
    val form = appNavigationForm(windowClass)
    val rail = visible && form == AppNavigationForm.RAIL
    val bar = visible && form == AppNavigationForm.BAR
    // The content keeps one place in the composition for both forms. The activity handles rotation
    // itself, so a content composed anew would lose even the state it saves.
    Row(Modifier.fillMaxSize()) {
        if (rail) {
            AppNavigationRail(selected, navigator::selectTab)
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            val consumed = when {
                rail -> WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Start)
                bar -> WindowInsets.systemBars.only(WindowInsetsSides.Bottom)
                else -> WindowInsets(0, 0, 0, 0)
            }
            // The keyboard covers the bar first, so a screen's IME padding leaves the bar's height out.
            val barHeight = PaddingValues(bottom = if (bar) AppNavigationBarHeight else 0.dp)
            Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(consumed).consumeWindowInsets(barHeight)) { content() }
            if (bar) AppNavigationBar(selected, navigator::selectTab)
        }
    }
}

/**
 * Before Android 15 the window is not edge to edge, and the system keeps the keyboard's height to itself,
 * so IME padding is zero. The library then has the window shrink instead, or the keyboard would cover the
 * search results. Only the library: a canvas must not be laid out anew for a keyboard.
 */
@Composable
private fun LibraryKeyboardResize(current: AppKey) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) return
    val window = LocalActivity.current?.window ?: return
    val library = current == AppKey.Home || current == AppKey.Recent
    DisposableEffect(window, library) {
        val before = window.attributes.softInputMode
        // Not setSoftInputMode: it cannot go back to "unspecified".
        fun set(mode: Int) {
            window.attributes = window.attributes.apply { softInputMode = mode }
        }
        @Suppress("DEPRECATION")
        val resize = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if (library) set((before and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or resize)
        onDispose { if (library) set(before) }
    }
}

private class Destination(val tab: TopLevel, val icon: ImageVector, val label: Int, val tag: String?)

private val destinations = listOf(
    Destination(TopLevel.Recent, Icons.Outlined.History, R.string.home_recent, AutomationTags.appNavRecent),
    Destination(TopLevel.Home, Icons.Outlined.Home, R.string.app_nav_home, AutomationTags.appNavHome),
    Destination(TopLevel.Tasks, Icons.Outlined.TaskAlt, R.string.task_entry_title, AutomationTags.appNavTasks),
)

private val settingsDestination =
    Destination(TopLevel.Settings, Icons.Outlined.Settings, R.string.settings_title, AutomationTags.appNavSettings)

@Composable
private fun NavigationItem(destination: Destination, selected: TopLevel, onSelect: (TopLevel) -> Unit, modifier: Modifier = Modifier) {
    LavaNavigationItem(
        selected = destination.tab == selected,
        onClick = { onSelect(destination.tab) },
        icon = destination.icon,
        label = stringResource(destination.label),
        modifier = modifier.automationTag(destination.tag),
    )
}

@Composable
internal fun AppNavigationRail(selected: TopLevel, onSelect: (TopLevel) -> Unit) {
    BoxWithConstraints(
        Modifier
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .windowInsetsPadding(
                WindowInsets.systemBars.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
            )
            .width(RailWidth)
            .automationTag(AutomationTags.appNavRail),
    ) {
        val showLogo = maxHeight >= RailLogoMinHeight
        Column(
            Modifier
                .fillMaxSize()
                .padding(vertical = 12.dp)
                .selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showLogo) LavaAppLogo(size = 40.dp, modifier = Modifier.padding(bottom = 12.dp))
            destinations.forEach { NavigationItem(it, selected, onSelect) }
            Spacer(Modifier.weight(1f))
            NavigationItem(settingsDestination, selected, onSelect)
        }
    }
}

@Composable
internal fun AppNavigationBar(selected: TopLevel, onSelect: (TopLevel) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .height(AppNavigationBarHeight)
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .selectableGroup()
            .automationTag(AutomationTags.appNavBar),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        destinations.forEach { NavigationItem(it, selected, onSelect, Modifier.weight(1f)) }
    }
}

/**
 * Settings at the top end of a top-level screen, for windows narrower than 600dp, where the bottom
 * bar has no room for it.
 */
@Composable
internal fun AppSettingsButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.settings_title)
    LavaTooltip(text = label) {
        LavaIconButton(
            onClick = onClick,
            contentDescription = label,
            modifier = modifier.automationTag(AutomationTags.appNavSettings),
        ) {
            Icon(Icons.Outlined.Settings, contentDescription = null)
        }
    }
}
