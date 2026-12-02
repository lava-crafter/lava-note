// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

private var materialLassoSelect: ImageVector? = null
private var materialInkEraser: ImageVector? = null

val MaterialInkEraser: ImageVector
    get() {
        materialInkEraser?.let { return it }

        return ImageVector.Builder(
            name = "MaterialInkEraser",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                fill = SolidColor(Color.Black),
                pathData = PathParser().parsePathString(
                    "M16.24 3.56a2 2 0 0 0-2.83 0L3.56 13.41a2 2 0 0 0 0 2.83L7.32 20H12l8.44-8.44a2 2 0 0 0 0-2.83l-4.2-5.17ZM10.83 18H8.15l-3.18-3.18 4.38-4.38L14.91 16l-4.08 2Zm5.49-3.49-5.56-5.56 4.07-4.07 4.76 4.76-3.27 4.87ZM13 20h8v-2h-6l-2 2Z"
                ).toNodes(),
            )
        }.build().also { materialInkEraser = it }
    }

val MaterialLassoSelect: ImageVector
    get() {
        materialLassoSelect?.let { return it }

        return ImageVector.Builder(
            name = "MaterialLassoSelect",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 960f,
            viewportHeight = 960f,
        ).apply {
            group(translationY = 960f) {
                addPath(
                    fill = SolidColor(Color.Black),
                    pathData = PathParser().parsePathString(
                        "m161-516-80-8q6-46 20.5-89.5T141-696l68 42q-20 31-31.5 66T161-516Zm36 316q-33-32-57-70.5T101-352l76-26q12 35 31 65.5t45 56.5l-56 56Zm110-552-42-68q39-25 82.5-39.5T437-880l8 80q-37 5-72 16.5T307-752ZM479-82q-35 0-69.5-5.5T343-106l26-76q27 9 54 14.5t56 5.5v80Zm226-626q-26-26-56.5-45T583-784l26-76q43 15 81.5 39t70.5 57l-56 56Zm86 594L679-226v104h-80v-240h240v80H735l112 112-56 56Zm8-368q0-29-5.5-56T779-592l76-26q13 32 18.5 66.5T879-482h-80Z"
                    ).toNodes(),
                )
            }
        }.build().also { materialLassoSelect = it }
    }
