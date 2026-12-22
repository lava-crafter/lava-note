// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass

/**
 * The task editor in a dialog window. The focused window decides whether the system bars show, so
 * [hideSystemBars] keeps them hidden over an immersive screen (the workspace); over a screen that
 * shows them (Tasks) the dialog leaves them alone. It also decides how their icons look, so they get
 * the ones that show on the editor's surface.
 */
@Composable
internal fun TaskDetailHost(windowClass: LavaWindowClass, onDismiss: () -> Unit, hideSystemBars: Boolean = false, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val lightSurface = MaterialTheme.colorScheme.surface.luminance() > .5f
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as DialogWindowProvider).window
        DisposableEffect(window, hideSystemBars, lightSurface) {
            window.setDimAmount(0f)
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.isAppearanceLightStatusBars = lightSurface
            controller.isAppearanceLightNavigationBars = lightSurface
            if (hideSystemBars) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
            onDispose { }
        }
        CompositionLocalProvider(LocalDensity provides density) {
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val side = windowClass.width == LavaWindowWidthClass.EXPANDED && maxWidth >= 960.dp
                if (side) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .32f))
                    .clickable(onClick = onDismiss).testTag("task-detail-scrim"))
                Surface(Modifier.align(if (side) Alignment.CenterEnd else Alignment.Center)
                    .width(if (side) (maxWidth * .46f).coerceIn(420.dp, 640.dp) else maxWidth)
                    .fillMaxHeight().testTag("task-detail-panel"),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) { content() }
            }
        }
    }
}
