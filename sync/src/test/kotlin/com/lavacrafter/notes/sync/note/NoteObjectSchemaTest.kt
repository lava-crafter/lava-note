// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.schemaDeclarations
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.schema.ProtoBufSchemaGenerator
import org.junit.Assert.assertEquals
import org.junit.Test

/** docs/sync-objects.proto must describe exactly what the object classes encode, as WireSchemaTest does for the frames. */
class NoteObjectSchemaTest {

    @Test
    fun publishedSchemaMatchesTheObjectClasses() {
        val generated = ProtoBufSchemaGenerator.generateSchemaText(
            listOf(
                PageObject.serializer(), PageListObject.serializer(), NoteMetaObject.serializer(), NoteMathObject.serializer(),
                StrokeMessage.serializer(), ImagePayload.serializer(),
            ).map { it.descriptor },
            "lavanote.objects.v1",
        )
        val path = System.getProperty("lava.sync.objectSchema") ?: error("lava.sync.objectSchema is not set")
        assertEquals(
            "docs/sync-objects.proto does not match the object classes. Generated:\n$generated",
            schemaDeclarations(generated),
            schemaDeclarations(File(path).readText()),
        )
    }
}
