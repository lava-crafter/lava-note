package com.lavacrafter.notes.pluginpoc

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import com.lavacrafter.plugin.api.PluginProtocol
import com.lavacrafter.plugin.api.poc.PocMathDocument
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

class PocDocumentStore(context: Context) {
    private val root = File(context.filesDir, "plugin-poc").apply { mkdirs() }
    private val file = AtomicFile(File(root, "document.json"))
    private var pending: Pair<Long, File>? = null
    data class Snapshot(val document: PocMathDocument, val revision: Long)

    @Synchronized
    fun snapshot(): Snapshot {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) {
            return Snapshot(PocMathDocument("sin(x)", 1.0, 1.0), 0)
        }
        val json = JSONObject(file.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
        val revision = json.getLong("revision")
        require(revision >= 0)
        return Snapshot(PocMathDocument.decode(json.getJSONObject("document").toString().toByteArray()), revision)
    }

    @Synchronized
    fun begin(base: Long, request: Long): ParcelFileDescriptor {
        check(snapshot().revision == base) { "CONFLICT" }
        check(pending == null) { "BUSY" }
        require(request > 0)
        val stage = File(root, "pending-$request.json")
        val fd = ParcelFileDescriptor.open(stage, ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY)
        pending = request to stage
        return fd
    }

    @Synchronized
    fun commit(base: Long, request: Long, length: Int, hash: String): Long {
        val stage = requireNotNull(pending?.takeIf { it.first == request }?.second) { "Unknown transaction" }
        try {
            check(snapshot().revision == base) { "CONFLICT" }
            require(length in 1..PluginProtocol.MAX_DOCUMENT_BYTES)
            val bytes = stage.inputStream().use { PocMathDocument.readBytes(it) }
            require(bytes.size == length)
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            require(actual == hash) { "Hash mismatch" }
            val document = PocMathDocument.decode(bytes)
            val revision = base + 1
            val json = JSONObject().put("revision", revision)
                .put("document", JSONObject(document.encode().toString(Charsets.UTF_8)))
            val stream = file.startWrite()
            try {
                stream.write(json.toString().toByteArray())
                file.finishWrite(stream)
            } catch (error: Throwable) {
                file.failWrite(stream)
                throw error
            }
            return revision
        } finally {
            stage.delete()
            pending = null
        }
    }

    @Synchronized
    fun cancelPending() {
        pending?.second?.delete()
        pending = null
    }
}
