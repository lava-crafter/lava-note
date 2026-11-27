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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderHierarchyTest {
    @Test
    fun orderedTreeAndQueriesUseStablePreorder() {
        val hierarchy = FolderHierarchy(
            listOf(
                folder(id = 2, name = "Beta"),
                folder(id = 1, name = "Alpha"),
                folder(id = 3, name = "Zulu", parentId = 1),
                folder(id = 4, name = "apple", parentId = 1),
                folder(id = 5, name = "Nested", parentId = 4),
            )
        )

        assertEquals(listOf(1L, 4L, 5L, 3L, 2L), hierarchy.orderedTree().map { it.folder.id })
        assertEquals(listOf(0, 1, 2, 1, 0), hierarchy.orderedTree().map { it.depth })
        assertEquals(listOf(1L, 2L), hierarchy.roots().map(FolderEntity::id))
        assertEquals(listOf(1L, 4L, 5L, 3L), hierarchy.subtree(1).map(FolderEntity::id))
        assertEquals(listOf(4L, 5L, 3L), hierarchy.descendants(1).map(FolderEntity::id))
        assertEquals(listOf(4L, 3L), hierarchy.children(1).map(FolderEntity::id))
        assertEquals(listOf(1L, 4L), hierarchy.ancestors(5).map(FolderEntity::id))
        assertEquals(2, hierarchy.depth(5))
        assertEquals(2, hierarchy.subtreeMaxRelativeDepth(1))
        assertEquals(0, hierarchy.subtreeMaxRelativeDepth(5))
        assertEquals(folder(id = 3, name = "Zulu", parentId = 1), hierarchy.folder(3))
        assertNull(hierarchy.folder(999))
    }

    @Test
    fun siblingFoldersUseNaturalNameOrder() {
        val hierarchy = FolderHierarchy(
            listOf(
                folder(id = 1, name = "10"),
                folder(id = 2, name = "2"),
                folder(id = 3, name = "1"),
                folder(id = 4, name = "Unit 10", parentId = 2),
                folder(id = 5, name = "unit 9", parentId = 2),
            )
        )

        assertEquals(listOf(3L, 2L, 5L, 4L, 1L), hierarchy.orderedTree().map { it.folder.id })
    }

    @Test
    fun moveDepthCheckAccountsForEntireSubtree() {
        val hierarchy = FolderHierarchy(
            listOf(
                folder(id = 10, name = "Source"),
                folder(id = 11, name = "Source child", parentId = 10),
                folder(id = 12, name = "Source grandchild", parentId = 11),
                folder(id = 20, name = "Target"),
                folder(id = 21, name = "Target child", parentId = 20),
                folder(id = 22, name = "Target grandchild", parentId = 21),
            )
        )

        assertFalse(hierarchy.wouldExceedDepthLimit(folderId = 10, targetParentId = null, maxDepth = 3))
        assertTrue(hierarchy.wouldExceedDepthLimit(folderId = 10, targetParentId = null, maxDepth = 2))
        assertFalse(hierarchy.wouldExceedDepthLimit(folderId = 10, targetParentId = 22, maxDepth = 6))
        assertTrue(hierarchy.wouldExceedDepthLimit(folderId = 10, targetParentId = 22, maxDepth = 5))
        assertTrue(hierarchy.wouldExceedDepthLimit(folderId = 10, targetParentId = 10, maxDepth = 10))
        assertTrue(hierarchy.wouldExceedDepthLimit(folderId = 10, targetParentId = 12, maxDepth = 10))
        assertTrue(hierarchy.wouldExceedDepthLimit(folderId = 10, targetParentId = 999, maxDepth = 10))
        assertTrue(hierarchy.isSelfOrDescendant(folderId = 10, candidateId = 12))
        assertFalse(hierarchy.isSelfOrDescendant(folderId = 10, candidateId = 22))
    }

    @Test
    fun malformedParentsAndCyclesRemainFiniteAndVisible() {
        val hierarchy = FolderHierarchy(
            listOf(
                folder(id = 1, name = "Orphan", parentId = 999),
                folder(id = 2, name = "Self", parentId = 2),
                folder(id = 3, name = "Cycle A", parentId = 4),
                folder(id = 4, name = "Cycle B", parentId = 3),
            )
        )

        val nodes = hierarchy.orderedTree()
        assertEquals(listOf(1L, 2L, 3L, 4L), nodes.map { it.folder.id })
        assertEquals(4, nodes.map { it.folder.id }.distinct().size)
        assertEquals(listOf(0, 0, 0, 1), nodes.map { it.depth })
        assertEquals(listOf(1L, 2L, 3L), hierarchy.roots().map(FolderEntity::id))
        assertEquals(listOf(3L, 4L), hierarchy.subtree(3).map(FolderEntity::id))
        assertEquals(1, hierarchy.subtreeMaxRelativeDepth(3))
    }

    @Test
    fun missingDeletionBatchRestoresOnlySelectedRoot() {
        val hierarchy = FolderHierarchy(
            listOf(
                folder(id = 1, name = "Root", deletedAt = 1),
                folder(id = 2, name = "Child", parentId = 1, deletedAt = 1),
            )
        )

        assertEquals(listOf(1L), hierarchy.restorableSubtree(1).map(FolderEntity::id))
    }

    @Test
    fun independentlyDeletedAncestorStopsBatchRestore() {
        val hierarchy = FolderHierarchy(
            listOf(
                folder(id = 1, name = "Root", deletedAt = 1, deletionBatchId = "batch"),
                folder(id = 2, name = "Child", parentId = 1, deletedAt = 2, deletionBatchId = "other"),
                folder(id = 3, name = "Grandchild", parentId = 2, deletedAt = 1, deletionBatchId = "batch"),
            )
        )

        assertEquals(listOf(1L), hierarchy.restorableSubtree(1).map(FolderEntity::id))
    }

    @Test
    fun activeLocationRequiresCompleteLiveAcyclicChainWithinDepthLimit() {
        val depthEleven = (1L..11L).map { id ->
            folder(id = id, name = "Depth $id", parentId = id.takeIf { it > 1 }?.minus(1))
        }
        val hierarchy = FolderHierarchy(
            listOf(
                folder(id = 20, name = "Deleted", deletedAt = 1),
                folder(id = 21, name = "Under deleted", parentId = 20),
                folder(id = 30, name = "Orphan", parentId = 999),
                folder(id = 40, name = "Cycle A", parentId = 41),
                folder(id = 41, name = "Cycle B", parentId = 40),
            ) + depthEleven
        )

        assertTrue(hierarchy.isActiveLocation(null))
        assertTrue(hierarchy.isActiveLocation(1))
        assertTrue(hierarchy.isActiveLocation(10))
        assertFalse(hierarchy.isActiveLocation(21))
        assertFalse(hierarchy.isActiveLocation(30))
        assertFalse(hierarchy.isActiveLocation(40))
        assertFalse(hierarchy.isActiveLocation(11))
    }

    private fun folder(
        id: Long,
        name: String,
        parentId: Long? = null,
        deletedAt: Long? = null,
        deletionBatchId: String? = null,
    ): FolderEntity {
        return FolderEntity(
            id = id,
            name = name,
            parentId = parentId,
            deletedAt = deletedAt,
            deletionBatchId = deletionBatchId,
        )
    }
}
