// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import com.lavacrafter.notes.BuildConfig
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LongNoteInkDiagnosticsTest {
    @Test
    fun experimentLoggingRequiresDebugBuildAndExperimentFlag() {
        assertEquals(
            BuildConfig.DEBUG && ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS,
            LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED,
        )
    }

    @Test
    fun longNoteExperimentLogCallsitesUseCentralDebugAndFlagGate() {
        val sourceRoot = projectRoot().resolve("app/src/main/java/com/lavacrafter/notes")
        val sourceText = buildString {
            Files.walk(sourceRoot).use { paths ->
                paths
                    .filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }
                    .forEach { path ->
                        appendLine(path)
                        appendLine(Files.readString(path))
                    }
            }
        }

        assertFalse(
            "Experiment logs must not be enabled by debug OR experiment flag, because that leaks when the flag is true in release builds.",
            sourceText.contains("BuildConfig.DEBUG || ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS"),
        )
        assertFalse(
            "Experiment log callsites should use LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED instead of the raw flag.",
            sourceText.contains("if (!ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS)"),
        )
        assertFalse(
            "Experiment log callsites should use LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED instead of the raw flag.",
            sourceText.contains("if (ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS)"),
        )
    }

    private fun projectRoot(): Path {
        return generateSequence(Paths.get("").toAbsolutePath()) { it.parent }
            .firstOrNull { Files.isDirectory(it.resolve("app/src/main/java")) }
            ?: Paths.get("").toAbsolutePath()
    }
}
