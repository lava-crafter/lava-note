// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R

/** The canvas "More options" button's label in the device language (the tests ran only in English before). */
internal fun moreOptionsLabel(): String =
    InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.canvas_more_options)
