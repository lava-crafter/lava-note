package com.lavacrafter.notes.ui.adaptive

import android.app.Activity
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable

data class LavaWindowClass(
    val width: LavaWindowWidthClass,
)

enum class LavaWindowWidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED;

    companion object {
        fun fromMaterial3(widthSizeClass: WindowWidthSizeClass): LavaWindowWidthClass = when (widthSizeClass) {
            WindowWidthSizeClass.Compact -> COMPACT
            WindowWidthSizeClass.Medium -> MEDIUM
            else -> EXPANDED
        }
    }
}

@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
@Composable
fun calculateLavaWindowClass(activity: Activity): LavaWindowClass = LavaWindowClass(
    width = LavaWindowWidthClass.fromMaterial3(calculateWindowSizeClass(activity).widthSizeClass),
)

fun LavaWindowClass.toMaterial3WidthSizeClass(): WindowWidthSizeClass = when (width) {
    LavaWindowWidthClass.COMPACT -> WindowWidthSizeClass.Compact
    LavaWindowWidthClass.MEDIUM -> WindowWidthSizeClass.Medium
    LavaWindowWidthClass.EXPANDED -> WindowWidthSizeClass.Expanded
}
