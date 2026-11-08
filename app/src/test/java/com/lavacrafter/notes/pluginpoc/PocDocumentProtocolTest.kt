package com.lavacrafter.notes.pluginpoc

import com.lavacrafter.plugin.math.MathProtocol
import com.lavacrafter.plugin.math.MathEditorDraft
import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PocDocumentProtocolTest {
    @Test fun documentRoundTripPreservesInputAndDoubleCoordinates() {
        val value = MathEditorDraft("x*x-2", 16_777.125, 1.0 / 3.0)
        val restored = MathEditorDraft.decode(value.encode())
        assertEquals(value.expression, restored.expression)
        assertEquals(value.pointX, restored.pointX, 0.0)
        assertEquals(value.pointY, restored.pointY, 0.0)
    }

    @Test fun unsupportedSchemaAndNonFiniteCoordinatesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { MathEditorDraft("x", Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) {
            MathEditorDraft.decode("""{"schema":"math-editor/9","expression":"x","pointX":0,"pointY":0}""".toByteArray())
        }
    }

    @Test fun fdReadStopsAtTheDocumentBudget() {
        val input = ByteArrayInputStream(ByteArray(MathProtocol.MAX_EDITOR_BYTES * 4))
        assertThrows(java.io.IOException::class.java) { MathEditorDraft.readBytes(input) }
        assertEquals(MathProtocol.MAX_EDITOR_BYTES * 3 - 1, input.available())
    }

}
