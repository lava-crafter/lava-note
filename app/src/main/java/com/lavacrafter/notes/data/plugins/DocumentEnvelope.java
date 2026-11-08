package com.lavacrafter.notes.data.plugins;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.UUID;

public final class DocumentEnvelope {
    public static final int MAX_PAYLOAD_BYTES = 1024 * 1024;
    public static final int MAX_BYTES = MAX_PAYLOAD_BYTES + 512;
    private static final byte[] MAGIC = "LAVA-DOC/1\n".getBytes(StandardCharsets.US_ASCII);
    public final String schema;
    public final String documentId;
    public final byte[] payload;

    public DocumentEnvelope(String schema, String documentId, byte[] payload) {
        if (schema.length() > 100 || !schema.matches("[a-z][a-z0-9.\\-]*/[1-9][0-9]*"))
            throw new IllegalArgumentException("Invalid document schema");
        requireUuid(documentId);
        if (payload.length > MAX_PAYLOAD_BYTES) throw new IllegalArgumentException("Document exceeds budget");
        this.schema = schema; this.documentId = documentId; this.payload = payload.clone();
    }

    public static void requireUuid(String value) {
        if (!UUID.fromString(value).toString().equals(value)) throw new IllegalArgumentException("Noncanonical UUID");
    }

    public byte[] encode() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(output);
        data.write(MAGIC); data.writeUTF(schema); data.writeUTF(documentId);
        data.writeInt(payload.length); data.write(digest(payload)); data.write(payload); data.flush();
        return output.toByteArray();
    }

    public static DocumentEnvelope decode(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("Document exceeds budget");
        DataInputStream data = new DataInputStream(new ByteArrayInputStream(bytes));
        byte[] magic = new byte[MAGIC.length]; data.readFully(magic);
        if (!Arrays.equals(magic, MAGIC)) throw new IOException("Unsupported document envelope");
        String schema = data.readUTF(), id = data.readUTF(); int length = data.readInt();
        if (length < 0 || length > MAX_PAYLOAD_BYTES) throw new IOException("Invalid payload length");
        byte[] hash = new byte[32]; data.readFully(hash);
        byte[] payload = new byte[length]; data.readFully(payload);
        if (data.read() != -1 || !MessageDigest.isEqual(hash, digest(payload))) throw new IOException("Corrupt document envelope");
        return new DocumentEnvelope(schema, id, payload);
    }

    public static byte[] readBytes(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); byte[] buffer = new byte[4096];
        while (output.size() <= MAX_BYTES) {
            int count = input.read(buffer, 0, Math.min(buffer.length, MAX_BYTES + 1 - output.size()));
            if (count < 0) return output.toByteArray();
            output.write(buffer, 0, count);
        }
        throw new IOException("Document exceeds budget");
    }

    private static byte[] digest(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException error) { throw new AssertionError(error); }
    }
}
