package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent

internal typealias WorkspaceChromeContent = @Composable BoxScope.() -> Unit

@Composable
internal fun WorkspaceChromeHost(
    sidebarContent: CanvasSidebarContent?,
    chromeContent: WorkspaceChromeContent?,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        sidebarContent?.invoke(this)
        chromeContent?.invoke(this)
    }
}
