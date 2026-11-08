package com.lavacrafter.notes.data.plugins;


import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class DocumentEnvelopeTest {
    @Test public void arbitraryPluginSchemaAndPayloadRoundTripWithoutMath() throws Exception {
        String id = UUID.randomUUID().toString();
        byte[] payload = "plain editor document".getBytes(StandardCharsets.UTF_8);
        DocumentEnvelope value = DocumentEnvelope.decode(new DocumentEnvelope("example.text/1", id, payload).encode());
        assertEquals(id, value.documentId); assertEquals("example.text/1", value.schema);
        assertArrayEquals(payload, value.payload);
    }
    @Test public void malformedIdentityVersionDigestAndBudgetAreRejected() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new DocumentEnvelope("bad", "id", new byte[0]));
        String id = UUID.randomUUID().toString();
        byte[] bytes = new DocumentEnvelope("example.text/1", id, new byte[] {1,2}).encode();
        bytes[bytes.length - 1] ^= 1;
        assertThrows(java.io.IOException.class, () -> DocumentEnvelope.decode(bytes));
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[DocumentEnvelope.MAX_BYTES * 2]);
        assertThrows(java.io.IOException.class, () -> DocumentEnvelope.readBytes(input));
        assertEquals(DocumentEnvelope.MAX_BYTES - 1, input.available());
    }
}
