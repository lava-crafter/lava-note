// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.references

data class PresentedTarget(val label: String, val kindLabel: String, val availability: TargetAvailability)
interface TargetPresentationAdapter {
    val kind: String
    fun present(target: ResolvedTarget): PresentedTarget
}

/** Presentation registration is independent of sources, tasks, and the number of target kinds. */
class TargetPresentations(adapters: List<TargetPresentationAdapter>) {
    private val adapters = adapters.associateBy { it.kind }.also { require(it.size == adapters.size) }
    fun present(target: ResolvedTarget): PresentedTarget = adapters[target.identity.kind]?.present(target)
        ?: PresentedTarget(target.title ?: target.identity.id, target.identity.kind, target.availability)
}
