// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.SUPPORTED_FOLDER_ICON_NAMES
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.lavacrafter.notes.ui.design.lavaColorScheme
import com.lavacrafter.notes.data.ColorFamily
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
        val tree = buildSidebarFolderTree(folders, expandedFolderIds = setOf(1L, 2L))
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
    fun rowsStopIndentingAtTheSixthLevel() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 5, 5, 5, 5), (0..9).map(::folderTreeIndentLevels))
        assertEquals(12f, (folderTreeGuideX(1) - folderTreeGuideX(0)).value, 0.01f)
    }

    @Test
    fun onlyTheGuidesLeadingToTheOpenFolderAreMarked() {
        val tree = buildSidebarFolderTree(folders, expandedFolderIds = setOf(1L, 2L))
        // Root A, Child A, Grandchild, Child B, Root B
        fun marked(selected: Int) = tree.indices.map { selectedGuideLevels(tree, it, selected) }
        assertEquals(listOf(0, 1, 2, 0, 0), marked(2))
        assertEquals(listOf(0, 1, 1, 1, 0), marked(3))
        assertEquals(listOf(0, 0, 0, 0, 0), marked(-1))
    }

    @Test
    fun namesStayReadableOnTheOpenFoldersColour() {
        listOf(false, true).flatMap { dark -> ColorFamily.entries.map { "$it dark=$dark" to lavaColorScheme(dark, it) } }.forEach { (name, scheme) ->
            FolderIconColors.forEach { color ->
                val row = selectedFolderRowColor(Color(color.removePrefix("#").toLong(16) or 0xFF000000), scheme.surfaceContainerLow)
                val (lighter, darker) = listOf(row.luminance(), scheme.onSurface.luminance()).sortedDescending()
                assertTrue("$name $color", (lighter + 0.05f) / (darker + 0.05f) >= 4.5f)
            }
        }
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
    fun aFolderIsListedWhenEveryFolderAboveItIsExpanded() {
        fun listed(vararg expanded: Long) = buildSidebarFolderTree(folders, expanded.toSet()).map { it.folder.id }
        assertEquals(listOf(1L, 4L), listed())
        assertEquals(listOf(1L, 2L, 3L, 4L), listed(1L))
        assertEquals("the parent is collapsed", listOf(1L, 4L), listed(2L))
        assertEquals(listOf(1L, 2L, 5L, 3L, 4L), listed(1L, 2L, 999L))
    }

    private fun folder(id: Long, name: String, parentId: Long? = null): FolderEntity {
        return FolderEntity(id = id, name = name, parentId = parentId)
    }
}
