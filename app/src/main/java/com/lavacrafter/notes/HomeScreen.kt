package com.lavacrafter.notes

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable

/** Compatibility entry point for callers that still use the previous screen name. */
@Composable
fun HomeScreen(
    onNavigateToCanvas: (Long) -> Unit,
    onNavigateToSettings: () -> Unit,
    windowWidthSizeClass: WindowWidthSizeClass,
    viewModel: LibraryViewModel,
) = HomeRoute(
    onNavigateToCanvas = onNavigateToCanvas,
    onNavigateToSettings = onNavigateToSettings,
    windowWidthSizeClass = windowWidthSizeClass,
    viewModel = viewModel,
)
