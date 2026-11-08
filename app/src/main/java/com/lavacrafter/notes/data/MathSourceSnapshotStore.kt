package com.lavacrafter.notes.data

import android.util.AtomicFile
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathObjectMetadata
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
internal class MathSourceSnapshotStore(proto: ProtoBuf) {
    private val snapshots = RecoverableCompressedSnapshotStore(proto)

    fun <T> transaction(file: File, action: () -> T): T = snapshots.transaction(file, action)

    fun read(file: File): MathSnapshot? = transaction(file) {
        when (val result = snapshots.read(file, MathSnapshot.serializer(), MathSnapshot::version, setOf(7, 8))) {
            SnapshotReadResult.Missing -> null
            is SnapshotReadResult.Unreadable -> throw IOException("Unreadable math source", result.cause)
            is SnapshotReadResult.UnsupportedVersion -> throw IOException("Unsupported math source ${result.version}")
            is SnapshotReadResult.Present -> {
                val originalHash = if (result.value.version == 7) hash(file.readBytes()) else result.value.legacySourceSha256
                canonical(result.value, originalHash)
            }
        }
    }

    fun write(file: File, proposed: MathSnapshot) = transaction(file) {
        val previous = read(file)
        val sourceId = previous?.sourceId ?: proposed.sourceId.ifEmpty { UUID.randomUUID().toString() }
        val originalHash = previous?.legacySourceSha256 ?: proposed.legacySourceSha256
        val next = canonical(proposed.copy(sourceId = sourceId,
            sourceRevision = Math.addExact(previous?.sourceRevision ?: 0, 1)), originalHash)
        if (file.isFile && originalHash.isNotEmpty() && previous?.sourceRevision == 0L) {
            val retained = File(file.path + ".v7-original")
            if (retained.isFile) {
                if (hash(retained.readBytes()) != originalHash) throw IOException("Legacy source archive mismatch")
            } else {
                val bytes = file.readBytes()
                if (hash(bytes) != originalHash) throw IOException("Legacy source archive is missing")
                retainOriginal(file, bytes)
            }
        }
        snapshots.write(file, MathSnapshot.serializer(), next)
    }

    fun userContent(snapshot: MathSnapshot): List<MathWidgetData> = canonical(snapshot, snapshot.legacySourceSha256).widgets.map { widget ->
        widget.copy(preciseGeoObjects = widget.toMathWidget().geoObjects.map { shape ->
            val metadata = shape.metadata?.copy(calculationJson = null)
            when (shape) {
                is GeoObject.Point -> shape.copy(metadata = metadata)
                is GeoObject.LineSegment -> shape.copy(metadata = metadata)
                is GeoObject.Circle -> shape.copy(metadata = metadata)
                is GeoObject.FunctionGraph -> shape.copy(metadata = metadata)
            }.toPreciseSnapshot()
        })
    }

    private fun canonical(snapshot: MathSnapshot, legacyHash: String): MathSnapshot {
        require(snapshot.version == 7 || snapshot.version == 8)
        require(snapshot.sourceRevision >= 0)
        val sourceId = snapshot.sourceId.ifEmpty {
            require(legacyHash.isNotEmpty()) { "Math source identity is missing" }
            UUID.nameUUIDFromBytes("lava.math/v7/$legacyHash".toByteArray(Charsets.UTF_8)).toString()
        }
        require(UUID.fromString(sourceId).toString() == sourceId)
        val seenWidgets = hashSetOf<Long>()
        val seenObjects = hashSetOf<String>()
        var nextWidgetId = snapshot.widgets.maxOfOrNull { it.id.coerceAtLeast(0) } ?: 0
        val widgets = snapshot.widgets.map { widget ->
            val widgetId = widget.id.takeIf { it > 0 && seenWidgets.add(it) }
                ?: Math.addExact(nextWidgetId, 1).also { nextWidgetId = it; seenWidgets.add(it) }
            val objects = widget.toMathWidget().geoObjects
            val updated = objects.mapIndexed { index, shape ->
                val prior = shape.metadata
                val owned = prior != null && (prior.sourceId.isEmpty() || prior.sourceId == sourceId) &&
                    (prior.widgetId == 0L || prior.widgetId == widgetId)
                val id = prior?.id?.takeIf { owned }
                    ?: UUID.nameUUIDFromBytes("$sourceId/$widgetId/$index".toByteArray(Charsets.UTF_8)).toString()
                require(UUID.fromString(id).toString() == id && seenObjects.add(id)) { "Duplicate math object identity" }
                val rawInputs = if (shape is GeoObject.FunctionGraph)
                    prior?.rawInputs.orEmpty() + ("expression" to (shape.rawInput ?: widget.preciseDependency?.takeIf { it.operation == com.lavacrafter.notes.math.MathEditorOperation.FUNCTION }?.expression
                        ?: widget.dependency?.takeIf { it.operation == com.lavacrafter.notes.math.MathEditorOperation.FUNCTION }?.expression ?: shape.expression))
                    else prior?.rawInputs.orEmpty()
                val calculation = if (shape is GeoObject.FunctionGraph) prior?.calculationFor(rawInputs.getValue("expression")) else null
                val metadata = MathObjectMetadata(id, approximateCoordinates = prior?.approximateCoordinates ?: true,
                    rawInputs = rawInputs, calculationJson = calculation?.copy(revision = snapshot.sourceRevision)?.json()?.toString(),
                    sourceId = sourceId, widgetId = widgetId)
                when (shape) {
                    is GeoObject.Point -> shape.copy(metadata = metadata)
                    is GeoObject.LineSegment -> shape.copy(metadata = metadata)
                    is GeoObject.Circle -> shape.copy(metadata = metadata)
                    is GeoObject.FunctionGraph -> shape.copy(metadata = metadata)
                }
            }
            widget.copy(id = widgetId, preciseGeoObjects = updated.map { it.toPreciseSnapshot() })
        }
        return snapshot.copy(version = 8, sourceId = sourceId, widgets = widgets, legacySourceSha256 = legacyHash)
    }

    private fun retainOriginal(file: File, bytes: ByteArray) {
        val target = File(file.path + ".v7-original")
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            try { output.fd.sync() } catch (_: java.io.SyncFailedException) {}
            atomic.finishWrite(output)
        } catch (failure: Throwable) {
            atomic.failWrite(output)
            throw failure
        }
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
