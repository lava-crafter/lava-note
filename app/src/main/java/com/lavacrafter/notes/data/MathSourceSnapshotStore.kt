// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.AtomicFile
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathObjectMetadata
import com.lavacrafter.notes.math.toRequest
import com.lavacrafter.notes.math.scalarProjections
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
internal class MathSourceSnapshotStore(
    proto: ProtoBuf,
    /**
     * Keeps a math source that cannot be read (undecodable, or an unknown older version) before
     * it is set aside: given the file and its recovery copies, it copies them into the note's quarantine.
     * With it, such a source reads as none, so the note opens without that math instead of not opening;
     * without it (tests), the read fails. A source from a newer app always fails the read (see [newerMathSnapshot]).
     */
    private val setAside: ((files: List<File>, detail: String) -> Unit)? = null,
) {
    private val snapshots = RecoverableCompressedSnapshotStore(proto)

    fun <T> transaction(file: File, action: () -> T): T = snapshots.transaction(file, action)

    private fun readRaw(file: File): MathSnapshot? = when (
        val result = snapshots.read(file, MathSnapshot.serializer(), MathSnapshot::version, READABLE_MATH_SNAPSHOT_VERSIONS)
    ) {
        SnapshotReadResult.Missing -> null
        is SnapshotReadResult.Unreadable -> unreadable(file, "Unreadable math source", result.cause)
        is SnapshotReadResult.UnsupportedVersion ->
            if (result.version > READABLE_MATH_SNAPSHOT_VERSIONS.max()) newerMathSnapshot(result.version, file)
            else unreadable(file, "Unsupported math source ${result.version}", null)
        is SnapshotReadResult.Present -> result.value
    }

    /** Under [transaction]: quarantined first (fsynced), then removed, so the next read finds no source. */
    private fun unreadable(file: File, detail: String, cause: Throwable?): MathSnapshot? {
        val aside = setAside ?: throw IOException(detail, cause)
        val files = listOf(file) + listOf(".new", ".bak", ".tmp").map { File(file.path + it) }.filter(File::isFile)
        aside(files, detail + (cause?.let { ": $it" } ?: ""))
        files.forEach { if (it.exists() && !it.delete()) throw IOException("Unable to set aside ${it.path}") }
        return null
    }

    private fun prepare(file: File, snapshot: MathSnapshot): MathSnapshot = canonical(snapshot,
        if (snapshot.version == 7) hash(file.readBytes()) else snapshot.legacySourceSha256)

    fun read(file: File): MathSnapshot? = transaction(file) { readRaw(file)?.let { prepare(file, it) } }

    fun write(file: File, proposed: MathSnapshot) = transaction(file) {
        val original = readRaw(file)
        val previous = original?.let { prepare(file, it) }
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
        if (original?.version == 8) {
            val bytes = file.readBytes()
            val retained = File(file.path + ".v8-original")
            if (retained.isFile) {
                if (!retained.readBytes().contentEquals(bytes)) throw IOException("Source v8 archive mismatch")
            } else retainOriginal(file, bytes, 8)
        }
        snapshots.write(file, MathSnapshot.serializer(), next)
    }

    fun userContent(snapshot: MathSnapshot): List<MathWidgetData> = canonical(snapshot, snapshot.legacySourceSha256).widgets.map { widget ->
        widget.copy(preciseGeoObjects = widget.toMathWidget().geoObjects.map { shape ->
            val metadata = shape.metadata?.let { original -> original.copy(calculationJson = null,
                scalarInputs = original.scalarInputs.mapValues { it.value.copy(calculationJson = null) },
                derivedValues = emptyMap(), solution = null) }
            when (shape) {
                is GeoObject.Point -> shape.copy(metadata = metadata)
                is GeoObject.LineSegment -> shape.copy(metadata = metadata)
                is GeoObject.Circle -> shape.copy(metadata = metadata)
                is GeoObject.FunctionGraph -> shape.copy(metadata = metadata)
                is GeoObject.Curve -> shape.copy(metadata = metadata, parameterStart = shape.parameterStart.copy(calculationJson = null),
                    parameterEnd = shape.parameterEnd.copy(calculationJson = null))
            }.toPreciseSnapshot()
        }, preciseDependency = widget.preciseDependency?.let { dependency -> dependency.copy(
            scalarInputs = dependency.scalarInputs.mapValues { it.value.copy(calculationJson = null) }) })
    }

    private fun canonical(snapshot: MathSnapshot, legacyHash: String): MathSnapshot {
        require(snapshot.version in READABLE_MATH_SNAPSHOT_VERSIONS)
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
                // An ID already taken by an earlier object (e.g. a copy that kept its source's identity) is given
                // up for a new one: failing here would fail every later save of the page.
                val derived = UUID.nameUUIDFromBytes("$sourceId/$widgetId/$index".toByteArray(Charsets.UTF_8)).toString()
                val id = sequenceOf(prior?.id?.takeIf { owned && runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }, derived)
                    .filterNotNull().firstOrNull(seenObjects::add)
                    ?: generateSequence { UUID.randomUUID().toString() }.first(seenObjects::add)
                val rawInputs = if (shape is GeoObject.Curve) prior?.rawInputs.orEmpty() + ("expression" to shape.rawInput)
                    else if (shape is GeoObject.FunctionGraph)
                    prior?.rawInputs.orEmpty() + ("expression" to (shape.rawInput ?: widget.preciseDependency?.takeIf { it.operation == com.lavacrafter.notes.math.MathEditorOperation.FUNCTION }?.expression
                        ?: widget.dependency?.takeIf { it.operation == com.lavacrafter.notes.math.MathEditorOperation.FUNCTION }?.expression ?: shape.expression))
                    else prior?.rawInputs.orEmpty()
                val calculation = if (shape is GeoObject.FunctionGraph) prior?.calculationFor(rawInputs.getValue("expression")) else null
                val projections = when (shape) {
                    is GeoObject.Point -> mapOf("x" to shape.x, "y" to shape.y)
                    is GeoObject.Circle -> mapOf("radius" to shape.radius)
                    else -> emptyMap()
                }
                val scalarInputs = prior?.scalarInputs.orEmpty().mapValues { (key, input) ->
                    input.normalized(projections[key] ?: input.projection, snapshot.sourceRevision)
                }
                val metadata = MathObjectMetadata(id, approximateCoordinates = prior?.approximateCoordinates ?: true,
                    rawInputs = rawInputs, calculationJson = calculation?.copy(revision = snapshot.sourceRevision)?.json()?.toString(),
                    sourceId = sourceId, widgetId = widgetId, scalarInputs = scalarInputs,
                    derivedValues = prior?.derivedValues.orEmpty(), exactRecipes = prior?.exactRecipes.orEmpty(), solution = prior?.solution)
                when (shape) {
                    is GeoObject.Point -> shape.copy(metadata = metadata)
                    is GeoObject.LineSegment -> shape.copy(metadata = metadata)
                    is GeoObject.Circle -> shape.copy(metadata = metadata)
                    is GeoObject.FunctionGraph -> shape.copy(metadata = metadata)
                    is GeoObject.Curve -> shape.copy(metadata = metadata,
                        parameterStart = shape.parameterStart.normalized(shape.parameterStart.projection, snapshot.sourceRevision),
                        parameterEnd = shape.parameterEnd.normalized(shape.parameterEnd.projection, snapshot.sourceRevision))
                }
            }
            val dependency = widget.preciseDependency?.let { definition ->
                val projections = definition.toRequest(null).scalarProjections()
                definition.copy(scalarInputs = definition.scalarInputs.mapValues { (key, input) ->
                    input.normalized(projections[key] ?: input.projection, snapshot.sourceRevision)
                })
            }
            widget.copy(id = widgetId, preciseGeoObjects = updated.map { it.toPreciseSnapshot() }, preciseDependency = dependency)
        }
        return snapshot.copy(version = requiredMathSourceVersion(widgets), sourceId = sourceId, widgets = widgets, legacySourceSha256 = legacyHash)
    }

    private fun retainOriginal(file: File, bytes: ByteArray, version: Int = 7) {
        val target = File(file.path + ".v$version-original")
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            // A failed fsync fails the write, as for every snapshot (storage PR2).
            output.fd.sync()
            atomic.finishWrite(output)
        } catch (failure: Throwable) {
            atomic.failWrite(output)
            throw failure
        }
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
