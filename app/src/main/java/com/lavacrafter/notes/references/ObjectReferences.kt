package com.lavacrafter.notes.references

/** Versionable identities, deliberately independent of tasks and Room entities. */
data class ObjectIdentity(val kind: String, val id: String)

object ObjectKinds {
    const val TASK = "task.v1"
    const val NOTE = "note.v1"
    const val FOLDER = "folder.v1"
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
}

/** Relation stores register adapters here; callers never need to know source kinds or table layouts. */
class TargetLifecycles(private val stores: List<TargetLifecycle>) : TargetLifecycle {
    override suspend fun invalidate(target: ObjectIdentity) { stores.forEach { it.invalidate(target) } }
}
