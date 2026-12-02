// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

private const val MIN_SPLIT_RATIO = 0.1f
private const val MAX_SPLIT_RATIO = 0.9f

data class WorkspaceLayoutPath(val childIndices: List<Int> = emptyList())

data class PaneParent(
    val path: WorkspaceLayoutPath,
    val split: WorkspaceLayoutNode.Split,
    val paneIsFirst: Boolean,
)

fun WorkspaceLayoutNode.leafPaneIdsInVisualOrder(): List<PaneId> = buildList {
    fun visit(node: WorkspaceLayoutNode) {
        when (node) {
            is WorkspaceLayoutNode.Pane -> add(node.paneId)
            is WorkspaceLayoutNode.Split -> {
                visit(node.first)
                visit(node.second)
            }
        }
    }
    visit(this@leafPaneIdsInVisualOrder)
}

fun WorkspaceLayoutNode.visiblePaneCount(): Int = leafPaneIdsInVisualOrder().size

fun WorkspaceLayoutNode.findPaneParent(paneId: PaneId): PaneParent? {
    fun find(node: WorkspaceLayoutNode, path: List<Int>): PaneParent? {
        if (node !is WorkspaceLayoutNode.Split) return null
        if ((node.first as? WorkspaceLayoutNode.Pane)?.paneId == paneId) {
            return PaneParent(WorkspaceLayoutPath(path), node, paneIsFirst = true)
        }
        if ((node.second as? WorkspaceLayoutNode.Pane)?.paneId == paneId) {
            return PaneParent(WorkspaceLayoutPath(path), node, paneIsFirst = false)
        }
        return find(node.first, path + 0) ?: find(node.second, path + 1)
    }
    return find(this, emptyList())
}

fun WorkspaceLayoutNode.replacePaneWithSplit(
    paneId: PaneId,
    direction: SplitDirection,
    newPaneId: PaneId,
    ratio: Float = 0.5f,
): WorkspaceLayoutNode? {
    val clampedRatio = ratio.coerceIn(MIN_SPLIT_RATIO, MAX_SPLIT_RATIO)
    fun replace(node: WorkspaceLayoutNode): Pair<WorkspaceLayoutNode, Boolean> = when (node) {
        is WorkspaceLayoutNode.Pane -> {
            if (node.paneId != paneId) node to false else {
                val newPane = WorkspaceLayoutNode.Pane(newPaneId)
                val orientation = when (direction) {
                    SplitDirection.Left, SplitDirection.Right -> SplitOrientation.Horizontal
                    SplitDirection.Top, SplitDirection.Bottom -> SplitOrientation.Vertical
                }
                val newFirst = direction == SplitDirection.Left || direction == SplitDirection.Top
                WorkspaceLayoutNode.Split(
                    orientation = orientation,
                    ratio = clampedRatio,
                    first = if (newFirst) newPane else node,
                    second = if (newFirst) node else newPane,
                ) to true
            }
        }
        is WorkspaceLayoutNode.Split -> {
            val (first, replacedFirst) = replace(node.first)
            if (replacedFirst) node.copy(first = first) to true else {
                val (second, replacedSecond) = replace(node.second)
                node.copy(second = second) to replacedSecond
            }
        }
    }
    val (updated, replaced) = replace(this)
    return updated.takeIf { replaced }
}

fun WorkspaceLayoutNode.removePaneAndCollapseParent(paneId: PaneId): WorkspaceLayoutNode? {
    if (paneId !in leafPaneIdsInVisualOrder()) return this
    fun remove(node: WorkspaceLayoutNode): WorkspaceLayoutNode? = when (node) {
        is WorkspaceLayoutNode.Pane -> if (node.paneId == paneId) null else node
        is WorkspaceLayoutNode.Split -> {
            val first = remove(node.first)
            val second = remove(node.second)
            when {
                first == null -> second
                second == null -> first
                else -> node.copy(first = first, second = second)
            }
        }
    }
    return remove(this)
}

fun WorkspaceLayoutNode.updateSplitRatio(
    path: WorkspaceLayoutPath,
    ratio: Float,
): WorkspaceLayoutNode {
    fun update(node: WorkspaceLayoutNode, depth: Int): WorkspaceLayoutNode {
        if (depth == path.childIndices.size) {
            return (node as? WorkspaceLayoutNode.Split)?.copy(
                ratio = ratio.coerceIn(MIN_SPLIT_RATIO, MAX_SPLIT_RATIO),
            ) ?: node
        }
        val split = node as? WorkspaceLayoutNode.Split ?: return node
        return when (path.childIndices[depth]) {
            0 -> split.copy(first = update(split.first, depth + 1))
            1 -> split.copy(second = update(split.second, depth + 1))
            else -> split
        }
    }
    return update(this, 0)
}

fun WorkspaceLayoutNode.allowedSplitDirections(paneId: PaneId): Set<SplitDirection> {
    if (paneId !in leafPaneIdsInVisualOrder()) return emptySet()
    return when (visiblePaneCount()) {
        1 -> SplitDirection.entries.toSet()
        2 -> when ((this as? WorkspaceLayoutNode.Split)?.orientation) {
            SplitOrientation.Horizontal -> setOf(SplitDirection.Top, SplitDirection.Bottom)
            SplitOrientation.Vertical -> setOf(SplitDirection.Left, SplitDirection.Right)
            null -> emptySet()
        }
        else -> emptySet()
    }
}

fun WorkspaceLayoutNode.validateLayoutInvariants(): Boolean {
    val panes = leafPaneIdsInVisualOrder()
    if (panes.isEmpty() || panes.size > MAX_VISIBLE_PANES || panes.distinct().size != panes.size) return false
    fun valid(node: WorkspaceLayoutNode, isRoot: Boolean): Boolean = when (node) {
        is WorkspaceLayoutNode.Pane -> true
        is WorkspaceLayoutNode.Split -> {
            node.ratio in MIN_SPLIT_RATIO..MAX_SPLIT_RATIO &&
                valid(node.first, false) && valid(node.second, false) &&
                if (panes.size == 3 && !isRoot) {
                    node.orientation != (this as? WorkspaceLayoutNode.Split)?.orientation
                } else true
        }
    }
    return valid(this, true)
}
