// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.references

/** Versionable identities, deliberately independent of tasks and Room entities. */
@kotlinx.serialization.Serializable
data class ObjectIdentity(val kind: String, val id: String)

object ObjectKinds {
    const val TASK = "task.v1"
    /** A library note by its UUID (`NoteEntity.uuid`), which is the same on every device and in every backup. */
    const val NOTE = "note.v2"
    /** A library folder by its UUID (`FolderEntity.uuid`). */
    const val FOLDER = "folder.v2"
    /**
     * A note by its local Room ID, used before notes had UUIDs. A Room ID only means something in the database that
     * assigned it (another device, or a restored backup, numbers its notes differently), so it never names a note any
     * more: the database upgrade rewrote every valid legacy reference whose note still existed, and the ones left
     * resolve as missing. Drafts and old backups still carry legacy identities and are converted when read.
     */
    const val LEGACY_NOTE = "note.v1"
    /** A folder by its local Room ID; see [LEGACY_NOTE]. */
    const val LEGACY_FOLDER = "folder.v1"
}

data class ObjectReference(
    val id: String,
    val source: ObjectIdentity,
    val target: ObjectIdentity,
    val role: String,
    val invalidated: Boolean = false,
)

enum class TargetAvailability { ACTIVE, IN_TRASH, MISSING, UNSUPPORTED }
data class ResolvedTarget(val identity: ObjectIdentity, val title: String?, val availability: TargetAvailability)

/** New kinds register adapters, not branches in task business logic. Opening belongs to the UI adapter. */
interface TargetResolver {
    val kind: String
    suspend fun resolve(identity: ObjectIdentity): ResolvedTarget
}

/** Navigation adapters implement this with the existing workspace/library, not with a task pane. */
interface TargetOpener {
    val kind: String
    suspend fun open(target: ResolvedTarget)
}

/** UI-scoped dispatch: re-resolve immediately before using the existing navigation adapter. */
class TargetOpeners(private val resolvers: TargetResolvers, openers: List<TargetOpener>) {
    private val adapters = openers.associateBy { it.kind }.also { require(it.size == openers.size) }
    suspend fun open(identity: ObjectIdentity) {
        val resolved = resolvers.resolve(identity)
        require(resolved.availability == TargetAvailability.ACTIVE) { "Target is unavailable" }
        requireNotNull(adapters[identity.kind]) { "Opening this target kind is unsupported" }.open(resolved)
    }
    suspend fun open(reference: ObjectReference) {
        require(!reference.invalidated) { "Reference is invalidated" }
        open(reference.target)
    }
}

class TargetResolvers(resolvers: List<TargetResolver>) {
    private val adapters = resolvers.associateBy { it.kind }.also { require(it.size == resolvers.size) }
    suspend fun resolve(identity: ObjectIdentity): ResolvedTarget = adapters[identity.kind]?.resolve(identity)
        ?: ResolvedTarget(identity, null, TargetAvailability.UNSUPPORTED)
    suspend fun resolve(reference: ObjectReference): ResolvedTarget = if (reference.invalidated)
        ResolvedTarget(reference.target, null, TargetAvailability.MISSING) else resolve(reference.target)
}

interface ReverseReferenceQuery {
    suspend fun referencesTo(target: ObjectIdentity): List<ObjectReference>
}

/** Permanent deletion invalidates identities; it never guesses a replacement by name or ID. */
interface TargetLifecycle {
    suspend fun invalidate(target: ObjectIdentity)

    /** For stores that can handle many targets more cheaply than one by one. */
    suspend fun invalidateAll(targets: List<ObjectIdentity>) { targets.forEach { invalidate(it) } }
}

/** Relation stores register adapters here; callers never need to know source kinds or table layouts. */
class TargetLifecycles(private val stores: List<TargetLifecycle>) : TargetLifecycle {
    override suspend fun invalidate(target: ObjectIdentity) { stores.forEach { it.invalidate(target) } }
    override suspend fun invalidateAll(targets: List<ObjectIdentity>) { stores.forEach { it.invalidateAll(targets) } }
}
