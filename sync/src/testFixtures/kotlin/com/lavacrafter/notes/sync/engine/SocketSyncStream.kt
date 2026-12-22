// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import java.io.InputStream
import java.io.OutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files

/**
 * One end of a connected pair of Unix sockets, which is what a session runs over on Android. The
 * streams call the channel directly: those of `java.nio.channels.Channels` share one lock on JDK 17,
 * so a blocked read would hold up every write.
 */
class SocketSyncStream(private val channel: SocketChannel) : SyncStream {
    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else channel.read(ByteBuffer.wrap(b, off, len))
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            val buffer = ByteBuffer.wrap(b, off, len)
            while (buffer.hasRemaining()) channel.write(buffer)
        }
    }

    val isOpen: Boolean get() = channel.isOpen

    override fun finishOutput() {
        channel.shutdownOutput()
    }

    override fun abort() {
        runCatching { channel.shutdownInput() }
        runCatching { channel.shutdownOutput() }
    }

    override fun close() = channel.close()

    companion object {
        fun pair(): Pair<SocketSyncStream, SocketSyncStream> {
            val directory = Files.createTempDirectory("sync")
            val path = directory.resolve("s")
            try {
                ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
                    val address = UnixDomainSocketAddress.of(path)
                    server.bind(address)
                    val one = SocketChannel.open(address)
                    return SocketSyncStream(one) to SocketSyncStream(server.accept())
                }
            } finally {
                Files.deleteIfExists(path)
                Files.deleteIfExists(directory)
            }
        }
    }
}
