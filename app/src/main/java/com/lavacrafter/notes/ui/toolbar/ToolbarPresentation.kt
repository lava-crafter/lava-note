package com.lavacrafter.notes.ui.toolbar

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import androidx.compose.ui.unit.Dp
import com.lavacrafter.notes.model.ToolType
import kotlin.math.floor

/** The amount of Quick Color information that is shown inline. */
internal enum class QuickColorPresentation {
    FULL_5,
    COMPACT_3,
    ACTIVE_1,
    HIDDEN,
}

/** Presentation derived from the configured actions and the toolbar's current constraint. */
internal data class ToolbarPresentationPlan(
    val inlineActions: List<ToolbarAction>,
    val overflowActions: List<ToolbarAction>,
    val quickColorPresentation: QuickColorPresentation,
    val requiresScrollFallback: Boolean = false,
)

/**
 * Resolves toolbar content without changing [ToolbarLayoutConfig].
 *
 * Every normal plan reserves a complete [slotSize] slot for the overflow action whenever an
 * action is moved out of the inline presentation.  Actions are removed from the least stable
 * tier first, but the surviving actions are always emitted in their configured order.
 */
internal fun resolveToolbarPresentation(
    configuredActions: List<ToolbarAction>,
    selectedToolType: ToolType,
    availableMainAxis: Dp,
    slotSize: Dp = ToolbarActionHitSize,
    selectedQuickColorIndex: Int? = null,
    lastQuickColorIndex: Int? = null,
    quickColorCount: Int = 5,
): ToolbarPresentationPlan {
    val actions = configuredActions.toList()
    val colorCount = quickColorCount.coerceAtLeast(0)
    val hasWritingAction = actions.any { it.isWritingAction() }
    val capacity = toolbarSlotCapacity(availableMainAxis, slotSize)

    fun colorSlots(presentation: QuickColorPresentation): Int = when {
        !hasWritingAction -> 0
        presentation == QuickColorPresentation.FULL_5 -> colorCount.coerceAtMost(5)
        presentation == QuickColorPresentation.COMPACT_3 -> colorCount.coerceAtMost(3)
        presentation == QuickColorPresentation.ACTIVE_1 -> colorCount.coerceAtMost(1)
        else -> 0
    }

    fun plan(
        inlineIndices: Set<Int>,
        presentation: QuickColorPresentation,
        requiresScrollFallback: Boolean = false,
    ): ToolbarPresentationPlan {
        val inline = actions.indices.filter { it in inlineIndices }.map(actions::get)
        val overflow = actions.indices.filter { it !in inlineIndices }.map(actions::get)
        val effectivePresentation = if (
            presentation != QuickColorPresentation.HIDDEN &&
            inline.none { it.isWritingAction() }
        ) {
            QuickColorPresentation.HIDDEN
        } else {
            presentation
        }
        return ToolbarPresentationPlan(
            inlineActions = inline,
            overflowActions = overflow,
            quickColorPresentation = effectivePresentation,
            requiresScrollFallback = requiresScrollFallback,
        )
    }

    fun fits(inlineCount: Int, presentation: QuickColorPresentation, hasOverflow: Boolean): Boolean {
        val requiredSlots = inlineCount + colorSlots(presentation) + if (hasOverflow) 1 else 0
        return requiredSlots <= capacity
    }

    if (actions.isEmpty()) {
        return plan(emptySet(), QuickColorPresentation.HIDDEN)
    }

    val allIndices = actions.indices.toSet()

    // Prefer the richest color presentation while every configured action remains inline.
    val richPresentations = if (hasWritingAction && colorCount > 0) {
        listOf(
            QuickColorPresentation.FULL_5,
            QuickColorPresentation.COMPACT_3,
            QuickColorPresentation.ACTIVE_1,
        )
    } else {
        emptyList()
    }
    richPresentations.forEach { presentation ->
        if (fits(actions.size, presentation, hasOverflow = false)) {
            return plan(allIndices, presentation)
        }
    }

    // If the actions themselves fit, spend lower-priority slots to keep one useful color active.
    // Tier 1 is deliberately not removed for this step: a color must not displace the normal
    // high-frequency actions merely because one extra slot would make it visible.
    if (fits(actions.size, QuickColorPresentation.HIDDEN, hasOverflow = false)) {
        if (hasWritingAction && colorCount > 0) {
            val activeCandidate = removeActionsUntil(
                actions = actions,
                selectedToolType = selectedToolType,
                initialIndices = allIndices,
                canRemove = { tier -> tier >= 2 },
            ) { inlineCount -> fits(inlineCount, QuickColorPresentation.ACTIVE_1, hasOverflow = true) }
            if (activeCandidate != null && activeCandidate.size < actions.size) {
                return plan(activeCandidate, QuickColorPresentation.ACTIVE_1)
            }
        }
        return plan(allIndices, QuickColorPresentation.HIDDEN)
    }

    // At smaller sizes, first retain as many stable actions as the slot budget allows.  The
    // overflow button is part of that budget, so moving exactly one action does not magically
    // create room for another visible slot.
    val hiddenCandidate = removeActionsUntil(
        actions = actions,
        selectedToolType = selectedToolType,
        initialIndices = allIndices,
        canRemove = { tier -> tier > 0 },
    ) { inlineCount -> fits(inlineCount, QuickColorPresentation.HIDDEN, hasOverflow = true) }

    if (hiddenCandidate != null) {
        val hasOverflow = hiddenCandidate.size < actions.size
        if (
            hasOverflow &&
            hasWritingAction &&
            colorCount > 0 &&
            fits(hiddenCandidate.size, QuickColorPresentation.ACTIVE_1, hasOverflow = true)
        ) {
            return plan(hiddenCandidate, QuickColorPresentation.ACTIVE_1)
        }
        return plan(hiddenCandidate, QuickColorPresentation.HIDDEN)
    }

    // The protected actions plus an overflow slot cannot fit.  Keep every action at its real
    // target size and let the caller scroll the main axis rather than hiding an action or
    // shrinking a target below its configured toolbar size.
    return plan(allIndices, QuickColorPresentation.HIDDEN, requiresScrollFallback = true)
}

/** Number of complete toolbar slots available on the measured main axis. */
internal fun toolbarSlotCapacity(
    availableMainAxis: Dp,
    slotSize: Dp = ToolbarActionHitSize,
): Int {
    val available = availableMainAxis.value
    val slot = slotSize.value
    if (!available.isFinite() || !slot.isFinite() || available <= 0f || slot <= 0f) {
        return if (available == Float.POSITIVE_INFINITY && slot > 0f) Int.MAX_VALUE else 0
    }
    return floor(available / slot).toInt().coerceAtLeast(0)
}

/** Resolves the original Quick Color indices used by the compact toolbar presentation. */
internal fun resolveQuickColorIndices(
    presentation: QuickColorPresentation,
    colorCount: Int,
    selectedIndex: Int? = null,
    lastIndex: Int? = null,
): List<Int> {
    val count = colorCount.coerceAtLeast(0)
    if (count == 0) return emptyList()

    return when (presentation) {
        QuickColorPresentation.FULL_5 -> (0 until count.coerceAtMost(5)).toList()
        QuickColorPresentation.COMPACT_3 -> compactQuickColorIndices(
            colorCount = count,
            selectedIndex = selectedIndex?.takeIf { it in 0 until count }
                ?: lastIndex?.takeIf { it in 0 until count },
        )
        QuickColorPresentation.ACTIVE_1 -> listOf(
            selectedIndex?.takeIf { it in 0 until count }
                ?: lastIndex?.takeIf { it in 0 until count }
                ?: 0,
        )
        QuickColorPresentation.HIDDEN -> emptyList()
    }
}

/** Chooses a centered three-color window, preserving the original palette order. */
internal fun compactQuickColorIndices(
    colorCount: Int,
    selectedIndex: Int?,
): List<Int> {
    val count = colorCount.coerceAtLeast(0)
    if (count == 0) return emptyList()
    val visibleCount = count.coerceAtMost(3)
    if (count <= visibleCount) return (0 until count).toList()

    val validSelectedIndex = selectedIndex?.takeIf { it in 0 until count }
    val start = if (validSelectedIndex == null) {
        0
    } else {
        (validSelectedIndex - 1).coerceIn(0, count - visibleCount)
    }
    return (start until start + visibleCount).toList()
}

private fun removeActionsUntil(
    actions: List<ToolbarAction>,
    selectedToolType: ToolType,
    initialIndices: Set<Int>,
    canRemove: (tier: Int) -> Boolean,
    fits: (inlineCount: Int) -> Boolean,
): Set<Int>? {
    val remaining = initialIndices.toMutableSet()
    while (!fits(remaining.size)) {
        val candidate = remaining
            .asSequence()
            .map { index -> index to actionPriority(actions[index], selectedToolType) }
            .filter { (_, tier) -> canRemove(tier) }
            .maxWithOrNull(compareBy<Pair<Int, Int>> { it.second }.thenBy { it.first })
            ?: return null
        remaining.remove(candidate.first)
    }
    return remaining
}

private fun actionPriority(action: ToolbarAction, selectedToolType: ToolType): Int {
    if (action == ToolbarAction.PEN || action == ToolbarAction.ERASER) return 0
    if (action.toToolType() == selectedToolType) return 0
    return when (action) {
        ToolbarAction.HIGHLIGHTER,
        ToolbarAction.UNDO,
        ToolbarAction.REDO,
        -> 1

        ToolbarAction.LASSO,
        ToolbarAction.SHAPES,
        -> 2

        else -> 3
    }
}

private fun ToolbarAction.isWritingAction(): Boolean =
    this == ToolbarAction.PEN || this == ToolbarAction.HIGHLIGHTER

private fun ToolbarAction.toToolType(): ToolType? = when (this) {
    ToolbarAction.PEN -> ToolType.PEN
    ToolbarAction.HIGHLIGHTER -> ToolType.HIGHLIGHTER
    ToolbarAction.ERASER -> ToolType.ERASER
    ToolbarAction.LASSO -> ToolType.LASSO
    ToolbarAction.SHAPES -> ToolType.SHAPES
    else -> null
}
