// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.domain

import com.lavacrafter.notes.references.ObjectKinds

/** Product cardinality/role rules, separate from identities, resolution and task mutation. */
class TaskLinkPolicy(private val rules: Map<String, Rule>) {
    data class Rule(val supportedKinds: Set<String>, val maximum: Int? = null)
    fun supports(role: String, kind: String): Boolean = kind in rules[role]?.supportedKinds.orEmpty()
    fun validate(links: List<TaskLinkInput>) {
        links.groupBy { it.role }.forEach { (role, values) ->
            val rule = requireNotNull(rules[role]) { "Unsupported reference role" }
            require(rule.maximum == null || values.size <= rule.maximum)
            require(values.all { it.target.kind in rule.supportedKinds }) { "Unsupported target kind" }
        }
    }
    companion object {
        fun library() = TaskLinkPolicy(mapOf(
            TaskLinkRoles.DESCRIPTION to Rule(setOf(ObjectKinds.NOTE), 1),
            TaskLinkRoles.MATERIAL to Rule(setOf(ObjectKinds.NOTE, ObjectKinds.FOLDER)),
        ))
    }
}
