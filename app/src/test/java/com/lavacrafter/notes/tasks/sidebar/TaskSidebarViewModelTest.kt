// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class TaskSidebarViewModelTest {
    private class Store : TaskStore {
        val data = MutableStateFlow(TaskDefaults.snapshot())
        override suspend fun snapshot() = data.value
        override fun observe() = data
        override suspend fun <T> transaction(block: suspend (TaskSnapshot) -> Pair<TaskSnapshot, T>): T {
            val (next, result) = block(data.value); data.value = next; return result
        }
    }
    private suspend fun await(test: () -> Boolean) = withTimeout(5_000) {
        while (!test()) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); delay(1) }
    }
    private val note = ObjectIdentity(ObjectKinds.NOTE, "1")
    /** These tests name note N by the identity "N"; the app looks the UUID up. */
    private val identityById: suspend (Long) -> ObjectIdentity? = { ObjectIdentity(ObjectKinds.NOTE, it.toString()) }

    @Test fun rolesDeduplicateAndCompletionRemainingAndRealtimeMutations() = runBlocking {
        val store = Store(); val resolver = object : TargetResolver {
            override val kind = ObjectKinds.NOTE
            override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, null, TargetAvailability.ACTIVE)
        }
        val repo = TaskRepository(store, targets = TargetResolvers(listOf(resolver)))
        val task = repo.create(NewTask("Linked")); repo.setLinks(task, listOf(
            TaskLinkInput(note, TaskLinkRoles.DESCRIPTION), TaskLinkInput(note, TaskLinkRoles.MATERIAL)))
        val board = repo.createBoard("School", TaskScopes.tags(repo.snapshot().roles.statusGroupId))
        repo.batch(setOf(task), listOf(TaskBatchOperation.AddToBoard(board)))
        val vm = TaskSidebarViewModel(repo, repo, TargetResolvers(emptyList()), identityById); val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            vm.bindNote(1); await { !vm.state.value.loading && vm.state.value.entries.isNotEmpty() }
            val entry = vm.state.value.entries.single()
            assertEquals(setOf(TaskLinkRoles.DESCRIPTION, TaskLinkRoles.MATERIAL), entry.roles)
            assertEquals(setOf(repo.snapshot().roles.globalBoardId, board), entry.boards.map { it.id }.toSet())
            vm.complete(task); await { vm.state.value.entries.isEmpty() && !vm.state.value.loading }
            vm.setIncludeCompleted(true); await { vm.state.value.entries.singleOrNull()?.completed == true }
            vm.setMode(TaskSidebarMode.REMAINING); await { !vm.state.value.loading && vm.state.value.entries.isEmpty() }
            vm.setMode(TaskSidebarMode.RELATED); vm.reopen(task)
            await { vm.state.value.entries.singleOrNull()?.completed == false }
            val unrelated = repo.create(NewTask("Unlinked"))
            vm.setMode(TaskSidebarMode.REMAINING)
            await { vm.state.value.entries.any { it.task.id == unrelated } }
            assertTrue(vm.state.value.entries.any { it.task.id == task })
            vm.setMode(TaskSidebarMode.RELATED)
            await { !vm.state.value.loading && vm.state.value.entries.size == 1 }
            repo.setLinks(task, emptyList())
            await { !vm.state.value.loading && vm.state.value.entries.isEmpty() }
        } finally { owner.clear() }
    }

    @Test fun noteSwitchClearsOldEntriesAndFolderMaterialsAreNotExpanded() = runBlocking {
        val store = Store(); val repoResolvers = listOf(ObjectKinds.FOLDER, ObjectKinds.NOTE).map { kind -> object : TargetResolver {
            override val kind = kind
            override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, null, TargetAvailability.ACTIVE)
        } }
        val repo = TaskRepository(store, targets = TargetResolvers(repoResolvers))
        val task = repo.create(NewTask("Folder linked"))
        val folder = ObjectIdentity(ObjectKinds.FOLDER, "folder")
        repo.setLinks(task, listOf(TaskLinkInput(note, TaskLinkRoles.MATERIAL), TaskLinkInput(folder, TaskLinkRoles.MATERIAL)))
        var resolveCalls = 0
        val resolver = object : TargetResolver {
            override val kind = ObjectKinds.FOLDER
            override suspend fun resolve(identity: ObjectIdentity): ResolvedTarget {
                resolveCalls++
                return ResolvedTarget(identity, null, TargetAvailability.ACTIVE)
            }
        }
        val refs = repo.snapshot().references.map { if (it.target == folder) it.copy(invalidated = true) else it }.toSet()
        store.data.value = store.data.value.copy(references = refs)
        val vm = TaskSidebarViewModel(repo, repo, TargetResolvers(listOf(resolver)), identityById); val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            vm.bindNote(1); await { !vm.state.value.loading && vm.state.value.entries.isNotEmpty() }
            assertTrue(vm.state.value.entries.single().otherTargets.isEmpty())
            assertEquals(1, vm.state.value.entries.single().materialCount)
            assertEquals(0, resolveCalls)
            vm.setExpanded(task, true)
            await { !vm.state.value.loading && vm.state.value.entries.single().otherTargets.isNotEmpty() }
            assertEquals(TargetAvailability.MISSING, vm.state.value.entries.single().otherTargets.single().target.availability)
            assertEquals(0, resolveCalls)
            vm.setExpanded(task, false); await { !vm.state.value.loading && vm.state.value.entries.single().otherTargets.isEmpty() }
            vm.bindNote(2)
            assertEquals(2L, vm.state.value.noteId)
            assertTrue(vm.state.value.entries.isEmpty())
            await { !vm.state.value.loading }
            assertTrue(vm.state.value.entries.isEmpty())
        } finally { owner.clear() }
    }

    @Test fun lateTargetResolutionCannotPublishPreviousNoteAndTargetChangesRefreshTitles() = runBlocking {
        val store = Store()
        val active = object : TargetResolver {
            override val kind = ObjectKinds.NOTE
            override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, identity.id, TargetAvailability.ACTIVE)
        }
        val repo = TaskRepository(store, targets = TargetResolvers(listOf(active)))
        val first = repo.create(NewTask("A"))
        val second = repo.create(NewTask("B"))
        val material = ObjectIdentity(ObjectKinds.NOTE, "3")
        repo.setLinks(first, listOf(TaskLinkInput(note, TaskLinkRoles.DESCRIPTION), TaskLinkInput(material, TaskLinkRoles.MATERIAL)))
        repo.setLinks(second, listOf(TaskLinkInput(ObjectIdentity(ObjectKinds.NOTE, "2"), TaskLinkRoles.DESCRIPTION), TaskLinkInput(material, TaskLinkRoles.MATERIAL)))
        val gate = CompletableDeferred<Unit>(); var blocked = false; var title = "Original material"
        val changing = object : TargetResolver {
            override val kind = ObjectKinds.NOTE
            override suspend fun resolve(identity: ObjectIdentity): ResolvedTarget {
                if (identity == material && !gate.isCompleted) { blocked = true; withContext(NonCancellable) { gate.await() } }
                return ResolvedTarget(identity, title, TargetAvailability.ACTIVE)
            }
        }
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val vm = TaskSidebarViewModel(repo, repo, TargetResolvers(listOf(changing)), identityById, changes)
        val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            vm.bindNote(1); await { !vm.state.value.loading && vm.state.value.entries.size == 1 }
            vm.setExpanded(first, true); await { blocked }
            vm.bindNote(2)
            assertTrue(vm.state.value.entries.isEmpty())
            gate.complete(Unit)
            await { !vm.state.value.loading && vm.state.value.entries.singleOrNull()?.task?.id == second }
            assertTrue(vm.state.value.expandedTaskIds.isEmpty())
            vm.setExpanded(second, true)
            await { vm.state.value.entries.single().otherTargets.singleOrNull()?.target?.title == title }
            title = "Renamed material"; changes.emit(Unit)
            await { vm.state.value.entries.single().otherTargets.singleOrNull()?.target?.title == title }
        } finally { gate.complete(Unit); owner.clear() }
    }

    @Test fun reverseQueryAdapterIgnoresUnknownSourcesAndDeletedTasks() = runBlocking {
        val store = Store(); val repo = TaskRepository(store, targets = TargetResolvers(emptyList()))
        val id = repo.create(NewTask("Active")); val deleted = repo.create(NewTask("Deleted")); repo.delete(setOf(deleted))
        var requested: ObjectIdentity? = null
        val query = object : ReverseReferenceQuery {
            override suspend fun referencesTo(target: ObjectIdentity): List<ObjectReference> {
                requested = target
                return listOf(
                    ObjectReference("one", ObjectIdentity(ObjectKinds.TASK, id), target, TaskLinkRoles.DESCRIPTION),
                    ObjectReference("future", ObjectIdentity("note-source.future", id), target, "future-role"),
                    ObjectReference("deleted", ObjectIdentity(ObjectKinds.TASK, deleted), target, TaskLinkRoles.DESCRIPTION),
                    ObjectReference("invalid", ObjectIdentity(ObjectKinds.TASK, id), target, TaskLinkRoles.MATERIAL, true))
            }
        }
        val vm = TaskSidebarViewModel(repo, query, TargetResolvers(emptyList()), identityById)
        val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            vm.bindNote(1); await { !vm.state.value.loading && vm.state.value.entries.isNotEmpty() }
            assertEquals(note, requested)
            assertEquals(id, vm.state.value.entries.single().task.id)
            assertEquals(setOf(TaskLinkRoles.DESCRIPTION), vm.state.value.entries.single().roles)
        } finally { owner.clear() }
    }

    @Test fun failedStaleActionRemainsVisibleAfterAutomaticRefresh() = runBlocking {
        val store = Store(); val repo = TaskRepository(store, targets = TargetResolvers(emptyList()))
        val id = repo.create(NewTask("Stale action"))
        val vm = TaskSidebarViewModel(repo, repo, TargetResolvers(emptyList()), identityById)
        val owner = ViewModelStore().also { it.put("vm", vm) }
        try {
            vm.bindNote(1); vm.setMode(TaskSidebarMode.REMAINING)
            await { !vm.state.value.loading && vm.state.value.entries.size == 1 }
            repo.delete(setOf(id)); vm.complete(id)
            await { !vm.state.value.loading && vm.state.value.busy.isEmpty() && vm.state.value.entries.isEmpty() }
            assertNotNull(vm.state.value.error)
            assertFalse(repo.snapshot().isCompleted(id))
            vm.refresh(); await { !vm.state.value.loading }
            assertNotNull(vm.state.value.error)
            vm.dismissError(); assertNull(vm.state.value.error)
        } finally { owner.clear() }
    }
}
