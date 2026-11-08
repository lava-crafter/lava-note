package com.lavacrafter.notes.pluginpoc

import android.content.ContextWrapper
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.api.poc.PocMathDocument
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PocDocumentProtocolTest {
    @Test fun documentRoundTripPreservesInputAndDoubleCoordinates() {
        val value = PocMathDocument("x*x-2", 16_777.125, 1.0 / 3.0)
        val restored = PocMathDocument.decode(value.encode())
        assertEquals(value.expression, restored.expression)
        assertEquals(value.pointX, restored.pointX, 0.0)
        assertEquals(value.pointY, restored.pointY, 0.0)
    }

    @Test fun unsupportedSchemaAndNonFiniteCoordinatesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { PocMathDocument("x", Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) {
            PocMathDocument.decode("""{"schema":"math-poc/9","expression":"x","pointX":0,"pointY":0}""".toByteArray())
        }
    }

    @Test fun fdReadStopsAtTheDocumentBudget() {
        val input = ByteArrayInputStream(ByteArray(PluginProtocol.MAX_DOCUMENT_BYTES * 4))
        assertThrows(java.io.IOException::class.java) { PocMathDocument.readBytes(input) }
        assertEquals(PluginProtocol.MAX_DOCUMENT_BYTES * 3 - 1, input.available())
    }

    @Test fun commitReopensAndStaleOrCorruptWritesDoNotReplaceIt() {
        val base = RuntimeEnvironment.getApplication()
        val root = File(base.cacheDir, "poc-store-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir(): File = root }
        try {
            val store = PocDocumentStore(context)
            val bytes = PocMathDocument("x*x-2", 2.0, 3.0).encode()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(store.begin(0, 1)).use { it.write(bytes) }
            assertEquals(1L, store.commit(0, 1, bytes.size, hash))
            assertEquals("x*x-2", PocDocumentStore(context).snapshot().document.expression)
            assertThrows(IllegalStateException::class.java) { store.begin(0, 2) }
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(store.begin(1, 3)).use { it.write(bytes) }
            assertThrows(IllegalArgumentException::class.java) { store.commit(1, 3, bytes.size, "invalid") }
            assertEquals(1L, store.snapshot().revision)
        } finally { root.deleteRecursively() }
    }
}
