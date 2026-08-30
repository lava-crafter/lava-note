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
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun academicFolderIconOptionsResolveByName() {
        assertEquals("math", folderIconOption("math").name)
        assertEquals("psychology", folderIconOption("psychology").name)
    }

    @Test
    fun legacyTreeKeepsStableOrderAndDepth() {
        val tree = buildFolderTree(folders)

        assertEquals(listOf(1L, 2L, 5L, 3L, 4L), tree.map { it.folder.id })
        assertEquals(listOf(0, 1, 2, 1, 0), tree.map { it.depth })
    }

    @Test
    fun sidebarTreeRetainsHierarchyForIndentationAndExpansion() {
        val tree = buildSidebarFolderTree(folders)
        val rootA = tree.single { it.folder.id == 1L }
        val childA = tree.single { it.folder.id == 2L }
        val grandchild = tree.single { it.folder.id == 5L }

        assertTrue(rootA.hasChildren)
        assertEquals(0, rootA.depth)
        assertEquals(emptyList<Long>(), rootA.ancestorIds)

        assertTrue(childA.hasChildren)
        assertEquals(1, childA.depth)
        assertEquals(listOf(1L), childA.ancestorIds)

        assertFalse(grandchild.hasChildren)
        assertEquals(2, grandchild.depth)
        assertEquals(listOf(1L, 2L), grandchild.ancestorIds)
    }

    @Test
    fun folderTreeGuideUsesFixedIndentationAndOnlyVerticalLevelIndicators() {
        assertEquals(
            FolderTreeGuideLayout(width = 28.dp, verticalLineX = null),
            folderTreeGuideLayout(0),
        )
        assertEquals(
            FolderTreeGuideLayout(width = 44.dp, verticalLineX = 8.dp),
            folderTreeGuideLayout(1),
        )
        assertEquals(
            FolderTreeGuideLayout(width = 60.dp, verticalLineX = 24.dp),
            folderTreeGuideLayout(2),
        )

        assertNull(folderTreeGuideLayout(0).verticalLineX)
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
