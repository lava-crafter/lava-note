package com.lavacrafter.notes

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
import com.lavacrafter.notes.library.SUPPORTED_FOLDER_ICON_NAMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderUiModelsTest {
    private val folders = listOf(
        folder(id = 4, name = "Root B"),
        folder(id = 3, name = "Child B", parentId = 1),
        folder(id = 1, name = "Root A"),
        folder(id = 5, name = "Grandchild", parentId = 2),
        folder(id = 2, name = "Child A", parentId = 1),
    )

    @Test
    fun folderIconOptionsMatchRepositoryValidationRules() {
        assertEquals(SUPPORTED_FOLDER_ICON_NAMES, FolderIconOptions.map { it.name }.toSet())
    }

    @Test
    fun legacyTreeKeepsStableOrderAndDepth() {
        val tree = buildFolderTree(folders)

        assertEquals(listOf(1L, 2L, 5L, 3L, 4L), tree.map { it.folder.id })
        assertEquals(listOf(0, 1, 2, 1, 0), tree.map { it.depth })
    }

    @Test
    fun sidebarTreeContainsGuideAndSiblingMetadata() {
        val tree = buildSidebarFolderTree(folders)
        val rootA = tree.single { it.folder.id == 1L }
        val childA = tree.single { it.folder.id == 2L }
        val grandchild = tree.single { it.folder.id == 5L }
        val childB = tree.single { it.folder.id == 3L }
        val rootB = tree.single { it.folder.id == 4L }

        assertTrue(rootA.hasChildren)
        assertFalse(rootA.isLastSibling)
        assertEquals(emptyList<Long>(), rootA.ancestorIds)
        assertEquals(emptyList<Boolean>(), rootA.ancestorGuideMask)

        assertTrue(childA.hasChildren)
        assertFalse(childA.isLastSibling)
        assertEquals(listOf(1L), childA.ancestorIds)
        assertEquals(listOf(true), childA.ancestorGuideMask)

        assertFalse(grandchild.hasChildren)
        assertTrue(grandchild.isLastSibling)
        assertEquals(listOf(1L, 2L), grandchild.ancestorIds)
        assertEquals(listOf(true, true), grandchild.ancestorGuideMask)

        assertTrue(childB.isLastSibling)
        assertEquals(listOf(true), childB.ancestorGuideMask)
        assertTrue(rootB.isLastSibling)
    }

    @Test
    fun moveTargetsExcludeSourceDescendantsAndDepthOverflow() {
        val deepFolders = buildList {
            add(folder(id = 10, name = "Source"))
            add(folder(id = 11, name = "Source Child", parentId = 10))
            add(folder(id = 20, name = "Allowed"))
            var parentId = 30L
            add(folder(id = parentId, name = "Deep 1"))
            for (level in 2..9) {
                val id = 29L + level
                add(folder(id = id, name = "Deep $level", parentId = parentId))
                parentId = id
            }
        }

        val targetIds = buildMoveFolderTargets(deepFolders, sourceFolderId = 10L)
            .map { it.folder.id }

        assertFalse(10L in targetIds)
        assertFalse(11L in targetIds)
        assertTrue(20L in targetIds)
        assertFalse(38L in targetIds)
    }

    @Test
    fun collapsedFolderOnlyHidesItsOwnDescendants() {
        assertEquals(
            listOf(1L, 2L, 3L, 4L),
            buildSidebarFolderTree(folders, collapsedFolderIds = setOf(2L)).map { it.folder.id },
        )
        assertEquals(
            listOf(1L, 4L),
            buildSidebarFolderTree(folders, collapsedFolderIds = setOf(1L)).map { it.folder.id },
        )
        assertEquals(
            listOf(1L, 2L, 5L, 3L, 4L),
            buildSidebarFolderTree(folders, collapsedFolderIds = setOf(999L)).map { it.folder.id },
        )
    }

    private fun folder(id: Long, name: String, parentId: Long? = null): FolderEntity {
        return FolderEntity(id = id, name = name, parentId = parentId)
    }
}
