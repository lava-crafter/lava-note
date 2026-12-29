// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.data.tasks.TaskSchema
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.ResolvedTarget
import com.lavacrafter.notes.references.TargetAvailability
import com.lavacrafter.notes.references.TargetResolver
import com.lavacrafter.notes.references.TargetResolvers
import com.lavacrafter.notes.sync.engine.MergeOutcome
import com.lavacrafter.notes.sync.engine.MergeRequest
import com.lavacrafter.notes.sync.engine.MergeSide
import com.lavacrafter.notes.sync.engine.SyncIndex
import com.lavacrafter.notes.sync.engine.SyncSession
import com.lavacrafter.notes.sync.engine.WriteResult
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import com.lavacrafter.notes.sync.task.SyncLink
import com.lavacrafter.notes.sync.task.TaskLibraryCodec
import com.lavacrafter.notes.sync.task.TaskLibraryConflict
import com.lavacrafter.notes.sync.task.TaskLibraryObject
import com.lavacrafter.notes.sync.wire.WireFrame
import com.lavacrafter.notes.tasks.domain.NewTask
import com.lavacrafter.notes.tasks.domain.TagSelection
import com.lavacrafter.notes.tasks.domain.TaskBatchOperation
import com.lavacrafter.notes.tasks.domain.TaskLinkInput
import com.lavacrafter.notes.tasks.domain.TaskLinkRoles
import com.lavacrafter.notes.tasks.domain.TaskProjection
import com.lavacrafter.notes.tasks.domain.TaskReminder
import com.lavacrafter.notes.tasks.domain.TaskRepository
import com.lavacrafter.notes.tasks.domain.TaskScopes
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.domain.TaskSort
import com.lavacrafter.notes.tasks.domain.TaskTime
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskLibrarySyncTypeTest {
    private val databases = ArrayList<AppDatabase>()
    private var now = 1_700_000_000_000L

    /** One device: a database, the app's repository on it, and its sync state. */
    private inner class Replica(val id: String, number: Long) {
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) = TaskSchema.initialize(db)
            }).build().also(databases::add)
        val time = TaskTime(object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = Instant.ofEpochMilli(now++)
        }) { ZoneOffset.UTC }
        val store = RoomTaskStore(database)
        val tasks = TaskRepository(store, time, TargetResolvers(listOf(object : TargetResolver {
            override val kind = ObjectKinds.NOTE
            override suspend fun resolve(identity: ObjectIdentity) = ResolvedTarget(identity, "note", TargetAvailability.ACTIVE)
        })))
        val conflicts = ArrayList<TaskLibraryConflict>()
        val replacedBoards = ArrayList<Pair<String, String>>()
        val type = TaskLibrarySyncType(store, { from, to -> replacedBoards += from to to }) { conflicts += it }
        val state = InMemorySyncStateStore(number, number + 100)
        val index = SyncIndex(state, id) { now++ }

        fun snapshot(): TaskSnapshot = runBlocking { store.snapshot() }
        fun content(): ByteArray = TaskLibraryCodec.encode(snapshot().toSyncObject())
        fun edit(change: suspend TaskRepository.() -> Unit) {
            runBlocking { tasks.change() }
            index.scan(type.inventory()) { true }
        }
    }

    @After fun close() = databases.forEach { it.close() }

    /** A session over an in-memory pipe that loses the connection after [limit] frames; returns how many merges it made. */
    private fun sync(a: Replica, b: Replica, limit: Int = Int.MAX_VALUE): Int {
        val sessions = listOf(a, b).map { it.index.scan(it.type.inventory()) { true }; SyncSession(it.id, it.state, it.index, it.type) }
        val inbox = listOf(ArrayDeque<WireFrame>(), ArrayDeque<WireFrame>())
        sessions.forEachIndexed { i, session -> inbox[1 - i] += session.start() }
        var frames = 0
        while (frames++ < limit) {
            val to = inbox.indexOfFirst { it.isNotEmpty() }.takeIf { it >= 0 } ?: break
            inbox[1 - to] += sessions[to].receive(inbox[to].removeFirst())
        }
        if (limit == Int.MAX_VALUE) sessions.forEach { assertEquals(it.failure, SyncSession.Status.FINISHED, it.status) }
        return sessions.sumOf { it.stats.merges }
    }

    @Test
    fun whatIsWrittenReadsBackAsTheSameBytesAndShowsTheSame() = runBlocking {
        val a = Replica("a", 1)
        val b = Replica("b", 2)
        val editor = Editor(a, Random(7))
        repeat(120) { editor.step() }
        val content = a.content()
        assertEquals(WriteResult.WRITTEN, b.type.write(TaskLibraryObject.KEY, ContentHash.of(b.content()), content))
        assertArrayEquals(content, b.content())
        val shown = TaskProjection(a.time)
        for (board in a.snapshot().boards.keys) {
            fun columns(replica: Replica) = shown.board(replica.snapshot(), board).map { column -> column.key to column.tasks.map { it.task } }
            assertEquals(columns(a), columns(b))
        }
    }

    @Test
    fun namesCanBeSwapped() = runBlocking {
        val a = Replica("a", 1)
        a.store.transaction { before ->
            val (ready, ideas) = before.tags.getValue("status-1") to before.tags.getValue("status-0")
            val (status, category) = before.groups.getValue("status") to before.groups.getValue("category")
            val third = before.tags.getValue("status-2")
            before.copy(
                // Two swap, and a third takes a name on the way: 0 -> 1 -> 2 -> new.
                tags = before.tags + (ideas.id to ideas.copy(name = ready.name)) + (ready.id to ready.copy(name = third.name)) + (third.id to third.copy(name = "later")),
                groups = before.groups + (status.id to status.copy(name = category.name)) + (category.id to category.copy(name = status.name)),
            ) to Unit
        }
        val after = a.snapshot()
        assertEquals(listOf("ready", "in progress", "later", "done"), (0..3).map { after.tags.getValue("status-$it").name })
        assertEquals("category", after.groups.getValue("status").name)
        assertEquals("status", after.groups.getValue("category").name)
    }

    @Test
    fun tagsAndGroupsHaveTheSameOrderOnBothDevices() {
        val a = Replica("a", 1)
        val b = Replica("b", 2)
        fun shown(replica: Replica) = replica.snapshot().let { state ->
            state.groups.values.map { group -> group.name to state.tags.values.filter { it.groupId == group.id }.map { it.name } }
        }
        a.edit {
            val priority = createGroup("Priority", TagSelection.SINGLE)
            for (name in listOf("low", "middle", "high")) createTag(priority, name)
            createTag("status", "waiting")
        }
        sync(a, b)
        assertEquals(listOf("status", "category", "Priority"), shown(b).map { it.first })
        assertEquals(listOf("low", "middle", "high"), shown(b).last().second)
        assertEquals(shown(a), shown(b))

        // One device changes the order alone, the other adds a tag.
        val priority = b.snapshot().groups.values.last().id
        runBlocking {
            b.store.transaction { before -> before.copy(tags = before.tags.mapValues { (_, tag) -> tag.copy(position = -tag.position) }) to Unit }
        }
        a.edit { createTag(priority, "urgent") }
        assertEquals(1, sync(a, b))
        assertEquals(listOf("high", "urgent", "middle", "low"), shown(a).last().second)
        assertEquals(shown(a), shown(b))

        val sequences = listOf(a, b).map { it.state.localSequence }
        assertEquals(0, sync(a, b))
        assertEquals("syncing again changes nothing", sequences, listOf(a, b).map { it.state.localSequence })
    }

    @Test
    fun aLibraryTheAppWouldNotAcceptIsNotWritten() {
        val a = Replica("a", 1)
        a.edit { create(NewTask("kept")) }
        val before = a.content()
        val hash = ContentHash.of(before)
        val library = a.snapshot().toSyncObject()
        val invalid = listOf(
            library.copy(tasks = library.tasks.map { it.copy(title = " ") }),
            library.copy(tasks = library.tasks.map { it.copy(tagIds = listOf("missing")) }),
            library.copy(tasks = library.tasks.map { it.copy(boardIds = listOf(library.roles.globalBoardId)) }),
            library.copy(boards = emptyList()),
            library.copy(boards = library.boards.map { board -> board.copy(layouts = board.layouts.map { it.copy(scope = "dates") }) }),
        )
        for (content in invalid) assertEquals("$content", WriteResult.DEFERRED, a.type.write(TaskLibraryObject.KEY, hash, TaskLibraryCodec.encode(content)))
        assertEquals(WriteResult.DEFERRED, a.type.write(TaskLibraryObject.KEY, hash, null))
        assertEquals(WriteResult.DEFERRED, a.type.write(TaskLibraryObject.KEY, hash, byteArrayOf(1, 2, 3)))
        val other = TaskLibraryCodec.encode(library.copy(tasks = emptyList(), boards = library.boards.map { board -> board.copy(layouts = board.layouts.map { it.copy(orders = emptyList()) }) }))
        assertEquals(WriteResult.STALE, a.type.write(TaskLibraryObject.KEY, ContentHash.of(other), other))
        assertEquals(WriteResult.STALE, a.type.write(TaskLibraryObject.KEY, null, other))
        assertNull(a.type.read(TaskLibraryObject.KEY, ContentHash.of(other)))
        assertArrayEquals(before, a.content())
        assertEquals(WriteResult.WRITTEN, a.type.write(TaskLibraryObject.KEY, hash, other))
        assertTrue(a.snapshot().tasks.isEmpty())
    }

    @Test
    fun aLinkBrokenHereIsNotBrokenOnTheOtherDevice() {
        val a = Replica("a", 1)
        val b = Replica("b", 2)
        val note = ObjectIdentity(ObjectKinds.NOTE, "n1")
        a.edit { create(NewTask("task", links = listOf(TaskLinkInput(note, TaskLinkRoles.MATERIAL)))) }
        sync(a, b)
        a.edit { invalidate(note) }
        sync(a, b)
        assertEquals(true, a.snapshot().references.single().invalidated)
        assertEquals(false, b.snapshot().references.single().invalidated)
        b.edit { updateTitle(b.snapshot().tasks.keys.single(), "renamed") }
        sync(a, b)
        assertEquals("renamed", a.snapshot().tasks.values.single().title)
        assertEquals("still broken here", true, a.snapshot().references.single().invalidated)
    }

    @Test
    fun aLinkToALocalIdOfAnotherDeviceIsBroken() {
        val a = Replica("a", 1)
        a.edit { create(NewTask("task")) }
        val library = a.snapshot().toSyncObject()
        val linked = library.copy(tasks = library.tasks.map { it.copy(links = listOf(SyncLink("l", TaskLinkRoles.MATERIAL, ObjectKinds.LEGACY_NOTE, "5"))) })
        assertTrue(linked.toSnapshot(a.snapshot()).references.single().invalidated)
    }

    @Test
    fun conflictsAreReportedOnceTheMergeIsInPlace() {
        for (newerOnA in listOf(true, false)) {
            val a = Replica("a", 1)
            val b = Replica("b", 2)
            a.edit { create(NewTask("task")) }
            sync(a, b)
            val id = a.snapshot().tasks.keys.single()
            val (first, second) = if (newerOnA) b to a else a to b
            first.edit { updateTitle(id, "older") }
            second.edit { updateTitle(id, "newer") }
            assertEquals(1, sync(a, b))
            for (replica in listOf(a, b)) assertEquals("newer", replica.snapshot().tasks.getValue(id).title)
            // The smaller device ID merges; also when its own version is the result.
            assertEquals(listOf(TaskLibraryConflict(TaskLibraryConflict.Record.TASK, id, "title", "newer", "older")), a.conflicts)
            assertTrue(b.conflicts.isEmpty())
        }
    }

    @Test
    fun conflictsOfAMergeThatWasNotWrittenAreNotReported() {
        val a = Replica("a", 1)
        a.edit { create(NewTask("task")) }
        val base = a.content()
        val id = a.snapshot().tasks.keys.single()
        val library = a.snapshot().toSyncObject()
        fun titled(title: String, at: Long) = TaskLibraryCodec.encode(library.copy(tasks = library.tasks.map { it.copy(title = title, updatedAt = at) }))
        val mine = titled("mine", now + 1)
        val outcome = a.type.merge(MergeRequest(TaskLibraryObject.KEY, true, base, MergeSide(mine, 1, "a"), MergeSide(titled("theirs", now + 2), 2, "b"), false))
        assertEquals(WriteResult.STALE, a.type.write(TaskLibraryObject.KEY, ContentHash.of(mine), (outcome as MergeOutcome.Merged).content))
        assertTrue(a.conflicts.isEmpty())
        assertEquals("task", a.snapshot().tasks.getValue(id).title)
    }

    /** Another device could have edited the task meanwhile, and the newer change wins. */
    @Test
    fun aTaskIsNotNewerBecauseSomethingItUsesChanged() = runBlocking {
        val a = Replica("a", 1)
        val b = Replica("b", 2)
        val notes = listOf("n1", "n2").map { ObjectIdentity(ObjectKinds.NOTE, it) }
        a.edit { create(NewTask("task", tagIds = setOf("category-0"), links = notes.map { TaskLinkInput(it, TaskLinkRoles.MATERIAL) })) }
        val id = a.snapshot().tasks.keys.single()
        a.edit { complete(id) }
        sync(a, b)
        b.edit { updateTitle(id, "older") }
        a.edit { updateTitle(id, "newer") }
        val edited = b.snapshot().tasks.getValue(id).updatedAtUtcMillis
        b.edit { deleteTag("category-0") }
        b.edit { invalidate(notes[0]) }
        TaskTargetLifecycle(b.database).invalidate(notes[1])
        b.edit { replaceRoles("status-1", "status-0", deleteTagIds = setOf("status-3")) }
        assertEquals(edited, b.snapshot().tasks.getValue(id).updatedAtUtcMillis)
        assertTrue(b.snapshot().references.all { it.invalidated })
        sync(a, b)
        for (replica in listOf(a, b)) {
            assertEquals("newer", replica.snapshot().tasks.getValue(id).title)
            assertTrue(replica.snapshot().isCompleted(id))
        }
    }

    @Test
    fun aLibraryThatContradictsItselfIsLeftForLater() {
        val a = Replica("a", 1)
        a.edit { create(NewTask("task")) }
        val base = a.content()
        val library = a.snapshot().toSyncObject()
        val mine = TaskLibraryCodec.encode(library.copy(tasks = library.tasks.map { it.copy(title = "mine") }))
        val invalid = listOf(
            library.copy(tasks = library.tasks.map { it.copy(tagIds = listOf("missing")) }),
            library.copy(groups = library.groups.drop(1)),
            library.copy(groups = emptyList()),
            library.copy(boards = emptyList()),
        ).map(TaskLibraryCodec::encode) + byteArrayOf(8, 1, 18, 100, 10, 100)
        for ((i, theirs) in invalid.withIndex()) {
            fun merge(ancestor: ByteArray, remote: ByteArray) =
                a.type.merge(MergeRequest(TaskLibraryObject.KEY, true, ancestor, MergeSide(mine, 1, "a"), MergeSide(remote, 2, "b"), false))
            assertEquals("$i", MergeOutcome.Deferred, merge(base, theirs))
            assertEquals("$i as ancestor", MergeOutcome.Deferred, merge(theirs, base))
        }
    }

    @Test
    fun aNewIdOfTheBoardOfAllTasksIsReported() {
        val a = Replica("a", 1)
        fun write(library: TaskLibraryObject) =
            assertEquals(WriteResult.WRITTEN, a.type.write(TaskLibraryObject.KEY, ContentHash.of(a.content()), TaskLibraryCodec.encode(library)))
        val library = a.snapshot().toSyncObject()
        write(library.copy(roles = library.roles.copy(globalBoardId = "other"), boards = library.boards.map { if (it.id == "global") it.copy(id = "other") else it }))
        assertEquals(listOf("global" to "other"), a.replacedBoards)
        a.edit { create(NewTask("task")) }
        write(a.snapshot().toSyncObject().let { l -> l.copy(tasks = l.tasks.map { it.copy(title = "x") }) })
        assertEquals(1, a.replacedBoards.size)
    }

    @Test
    fun devicesConvergeUnderRandomEditsAndLostConnections() {
        for (seed in 0 until 6) {
            val random = Random(seed)
            val replicas = listOf("a", "b", "c").mapIndexed { i, id -> Replica(id, seed * 10L + i + 1) }
            val editors = replicas.map { Editor(it, random) }
            repeat(8) {
                editors.forEach { editor -> repeat(random.nextInt(5)) { editor.step() } }
                val (x, y) = replicas.shuffled(random)
                sync(x, y, if (random.nextInt(3) == 0) random.nextInt(12) else Int.MAX_VALUE)
            }
            repeat(3) { for ((x, y) in listOf(0 to 1, 1 to 2, 0 to 2)) sync(replicas[x], replicas[y]) }
            for (replica in replicas) {
                assertArrayEquals("seed $seed: ${replica.id}", replicas[0].content(), replica.content())
                TaskRepository.validate(replica.snapshot())
            }
            val sequences = replicas.map { it.state.localSequence }
            for ((x, y) in listOf(0 to 1, 1 to 2, 0 to 2)) assertEquals(0, sync(replicas[x], replicas[y]))
            assertEquals("seed $seed: syncing again changes nothing", sequences, replicas.map { it.state.localSequence })
        }
    }

    private suspend fun TaskRepository.updateTitle(id: String, title: String) = saveTitle(this, id, title)

    /** Random use of the app's repository. What the app refuses, such as a name that is taken, changes nothing. */
    private inner class Editor(private val replica: Replica, private val random: Random) {
        fun step() {
            try {
                replica.edit { if (random.nextInt(12) == 0) reorder() else change() }
            } catch (_: IllegalArgumentException) {
            }
        }

        /** The app has no action for it, but a merge can leave any order. */
        private suspend fun reorder() = replica.store.transaction { before ->
            val positions = before.tags.keys.shuffled(random).withIndex().associate { (index, id) -> id to index.toLong() }
            val groups = before.groups.keys.shuffled(random).withIndex().associate { (index, id) -> id to index.toLong() }
            before.copy(
                tags = before.tags.mapValues { (id, tag) -> tag.copy(position = positions.getValue(id)) },
                groups = before.groups.mapValues { (id, group) -> group.copy(position = groups.getValue(id)) },
            ) to Unit
        }

        private suspend fun TaskRepository.change() {
            val state = replica.snapshot()
            val board = state.boards.keys.random(random)
            val group = state.groups.keys.random(random)
            val tag = state.tags.values.random(random)
            val name = listOf("Math", "status", "done", "sport", "home", "work").random(random)
            val task = state.tasks.values.filter { it.deletedAtUtcMillis == null }.randomOrNull(random)?.id
            when (random.nextInt(if (task == null) 9 else 21)) {
                0, 1 -> create(NewTask("task ${now}", tagIds = setOf(tag.id).filterTo(HashSet()) { tag.enabled }), board)
                2 -> createGroup(name, TagSelection.entries.random(random))
                3 -> createTag(group, name, "#123456")
                4 -> updateTag(tag.id, name, random.nextInt(4) != 0)
                5 -> renameGroup(group, name)
                6 -> createBoard("board $name", if (random.nextBoolean()) TaskScopes.DATES else TaskScopes.tags(group))
                7 -> classifyBoard(board, TaskScopes.tags(group))
                8 -> setSort(board, TaskSort.entries.random(random))
                9 -> saveTitle(this, task!!, "title $now")
                10 -> batch(setOf(task!!), listOf(TaskBatchOperation.AddTags(setOf(tag.id))))
                11 -> batch(setOf(task!!), listOf(TaskBatchOperation.RemoveTags(setOf(tag.id))))
                12 -> batch(setOf(task!!), listOf(TaskBatchOperation.AddToBoard(board)))
                13 -> batch(setOf(task!!), listOf(TaskBatchOperation.SetDue(now, random.nextBoolean())))
                14 -> complete(task!!)
                15 -> reopen(task!!)
                16 -> delete(setOf(task!!))
                17 -> state.tasks.values.firstOrNull { it.deletedAtUtcMillis != null }?.let {
                    if (random.nextBoolean()) permanentlyDelete(setOf(it.id)) else restore(setOf(it.id))
                }
                18 -> if (random.nextBoolean()) deleteTag(tag.id) else deleteGroup(group)
                19 -> if (random.nextBoolean()) deleteBoard(board) else setLinks(task!!, listOf(TaskLinkInput(ObjectIdentity(ObjectKinds.NOTE, "n${random.nextInt(3)}"), TaskLinkRoles.DESCRIPTION)))
                else -> replica.store.transaction { before ->
                    val reminder = TaskReminder("${replica.id}-$now", task!!, now, "remind")
                    before.copy(reminders = before.reminders + (reminder.id to reminder)) to Unit
                }
            }
        }
    }
}

private suspend fun saveTitle(tasks: TaskRepository, id: String, title: String) {
    val task = tasks.snapshot().tasks.getValue(id)
    tasks.updateContent(
        id,
        com.lavacrafter.notes.tasks.domain.TaskContent(title, task.description, task.descriptionFormat, task.materials, task.materialsFormat, task.materialsEnabled),
    )
}
