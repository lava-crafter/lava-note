package com.lavacrafter.notes.library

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

import com.lavacrafter.notes.data.FolderEntity
import java.util.ArrayDeque
import java.util.Locale

/**
 * Immutable, cycle-safe view of the folder hierarchy.
 *
 * Invalid parent ids are treated as top-level links. Cyclic components are emitted as synthetic
 * top-level trees so callers always receive every folder exactly once.
 */
internal class FolderHierarchy(folders: List<FolderEntity>) {
    private val folderComparator = compareBy<FolderEntity> {
        it.name.lowercase(Locale.ROOT)
    }.thenBy { it.id }

    private val foldersById: Map<Long, FolderEntity> = folders.associateBy(FolderEntity::id)

    private val parentById: Map<Long, Long?> = foldersById.values.associate { folder ->
        folder.id to folder.parentId?.takeIf { parentId ->
            parentId != folder.id && foldersById.containsKey(parentId)
        }
    }

    private val childrenByParent: Map<Long?, List<FolderEntity>> = foldersById.values
        .groupBy { folder -> parentById[folder.id] }
        .mapValues { (_, children) -> children.sortedWith(folderComparator) }

    private val displayNodes: List<FolderHierarchyNode> = buildDisplayNodes()
    private val displayNodesById: Map<Long, FolderHierarchyNode> =
        displayNodes.associateBy { node -> node.folder.id }

    fun folder(folderId: Long): FolderEntity? = foldersById[folderId]

    /** True when [folder] was trashed in the same batch as its trashed parent, so restoring the parent restores it too. */
    fun sharesTrashBatchWithParent(folder: FolderEntity): Boolean {
        val batch = folder.deletionBatchId ?: return false
        val parent = folder.parentId?.let(foldersById::get) ?: return false
        return parent.deletedAt != null && parent.deletionBatchId == batch
    }

    /** Validate the actual parent chain, not the cycle-tolerant display tree. Root is always active. */
    fun isActiveLocation(folderId: Long?, maxDepth: Int = MAX_FOLDER_DEPTH): Boolean {
        var current = folderId
        val seen = hashSetOf<Long>()
        while (current != null) {
            if (!seen.add(current) || seen.size > maxDepth) return false
            val folder = foldersById[current] ?: return false
            if (folder.deletedAt != null) return false
            current = folder.parentId
        }
        return true
    }

    fun roots(): List<FolderEntity> = displayNodes
        .asSequence()
        .filter { node -> node.depth == 0 }
        .map { node -> node.folder }
        .toList()

    fun orderedTree(): List<FolderHierarchyNode> = displayNodes

    fun children(folderId: Long): List<FolderEntity> = childrenByParent[folderId].orEmpty()

    fun subtree(folderId: Long): List<FolderEntity> {
        if (!foldersById.containsKey(folderId)) return emptyList()

        val result = ArrayList<FolderEntity>()
        val visited = hashSetOf<Long>()

        fun append(currentId: Long) {
            if (!visited.add(currentId)) return
            val current = foldersById[currentId] ?: return
            result += current
            childrenByParent[currentId].orEmpty().forEach { child -> append(child.id) }
        }

        append(folderId)
        return result
    }

    fun descendants(folderId: Long): List<FolderEntity> = subtree(folderId).drop(1)

    /** Only this deletion batch's still-attached, connected tree may be restored together. */
    fun restorableSubtree(folderId: Long): List<FolderEntity> {
        val root = folder(folderId)?.takeIf { it.deletedAt != null } ?: return emptyList()
        val result = arrayListOf(root)
        val restoredIds = hashSetOf(root.id)
        val batch = root.deletionBatchId ?: return result // Missing history is never guessed.
        subtree(folderId).drop(1).forEach { child ->
            if (child.deletedAt != null && child.deletionBatchId == batch && child.parentId in restoredIds) {
                result += child
                restoredIds += child.id
            }
        }
        return result
    }

    /** Returns ancestors from the display root toward the direct parent. */
    fun ancestors(folderId: Long): List<FolderEntity> {
        if (!foldersById.containsKey(folderId)) return emptyList()

        val result = ArrayList<FolderEntity>()
        val visited = hashSetOf(folderId)
        var currentId = parentById[folderId]
        while (currentId != null && visited.add(currentId)) {
            val current = foldersById[currentId] ?: break
            result += current
            currentId = parentById[currentId]
        }
        result.reverse()
        return result
    }

    /** Zero-based depth in the stable display tree. */
    fun depth(folderId: Long): Int? = displayNodesById[folderId]?.depth

    /** Zero-based maximum depth below [folderId], where a leaf has relative depth zero. */
    fun subtreeMaxRelativeDepth(folderId: Long): Int? {
        if (!foldersById.containsKey(folderId)) return null

        var maxDepth = 0
        val visited = hashSetOf<Long>()
        val pending = ArrayDeque<Pair<Long, Int>>()
        pending.addLast(folderId to 0)
        while (pending.isNotEmpty()) {
            val (currentId, relativeDepth) = pending.removeLast()
            if (!visited.add(currentId)) continue
            maxDepth = maxOf(maxDepth, relativeDepth)
            childrenByParent[currentId].orEmpty().asReversed().forEach { child ->
                pending.addLast(child.id to relativeDepth + 1)
            }
        }
        return maxDepth
    }

    fun isSelfOrDescendant(folderId: Long, candidateId: Long): Boolean {
        return subtree(folderId).any { folder -> folder.id == candidateId }
    }

    /**
     * Conservatively reports whether moving [folderId] below [targetParentId] violates [maxDepth].
     * Missing folders and self/descendant targets are treated as invalid and therefore return true.
     */
    fun wouldExceedDepthLimit(
        folderId: Long,
        targetParentId: Long?,
        maxDepth: Int,
    ): Boolean {
        if (maxDepth <= 0 || !foldersById.containsKey(folderId)) return true
        if (targetParentId != null) {
            if (!foldersById.containsKey(targetParentId)) return true
            if (isSelfOrDescendant(folderId, targetParentId)) return true
        }

        val relativeDepth = subtreeMaxRelativeDepth(folderId) ?: return true
        val movedRootLevel = targetParentId?.let { parentId ->
            val parentDepth = depth(parentId) ?: return true
            parentDepth + 2
        } ?: 1
        return movedRootLevel + relativeDepth > maxDepth
    }

    private fun buildDisplayNodes(): List<FolderHierarchyNode> {
        if (foldersById.isEmpty()) return emptyList()

        data class PendingNode(
            val folder: FolderEntity,
            val displayParentId: Long?,
            val depth: Int,
        )

        val pendingNodes = ArrayList<PendingNode>(foldersById.size)
        val visited = linkedSetOf<Long>()

        fun appendFolder(folder: FolderEntity, displayParentId: Long?, depth: Int) {
            if (!visited.add(folder.id)) return
            pendingNodes += PendingNode(
                folder = folder,
                displayParentId = displayParentId,
                depth = depth,
            )
            childrenByParent[folder.id].orEmpty().forEach { child ->
                appendFolder(child, displayParentId = folder.id, depth = depth + 1)
            }
        }

        childrenByParent[null].orEmpty().forEach { root ->
            appendFolder(root, displayParentId = null, depth = 0)
        }
        foldersById.values.sortedWith(folderComparator).forEach { folder ->
            appendFolder(folder, displayParentId = null, depth = 0)
        }

        val displayChildrenByParent = pendingNodes.groupBy { node -> node.displayParentId }
        val result = ArrayList<FolderHierarchyNode>(pendingNodes.size)

        fun appendDisplaySiblings(
            siblings: List<PendingNode>,
            ancestorIds: List<Long>,
        ) {
            siblings.forEach { pending ->
                val children = displayChildrenByParent[pending.folder.id].orEmpty()
                result += FolderHierarchyNode(
                    folder = pending.folder,
                    depth = pending.depth,
                    hasChildren = children.isNotEmpty(),
                    ancestorIds = ancestorIds,
                )
                appendDisplaySiblings(
                    siblings = children,
                    ancestorIds = ancestorIds + pending.folder.id,
                )
            }
        }

        appendDisplaySiblings(
            siblings = displayChildrenByParent[null].orEmpty(),
            ancestorIds = emptyList(),
        )
        return result
    }
}

internal data class FolderHierarchyNode(
    val folder: FolderEntity,
    val depth: Int,
    val hasChildren: Boolean,
    val ancestorIds: List<Long>,
)
