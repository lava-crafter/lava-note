// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.math.compute.toHostCalculation
import com.lavacrafter.plugin.math.MathResult

internal fun MathResult.toHost(): MathCalculation = toHostCalculation()
