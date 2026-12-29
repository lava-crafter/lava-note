// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.model

import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 of an object's canonical bytes. Equal hashes mean equal content. */
class ContentHash private constructor(private val bytes: ByteArray) : Comparable<ContentHash> {

    fun toByteArray(): ByteArray = bytes.copyOf()

    fun toHex(): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** True when [content] hashes to this value. */
    fun matches(content: ByteArray): Boolean = MessageDigest.isEqual(bytes, sha256(content))

    override fun equals(other: Any?): Boolean = other is ContentHash && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun compareTo(other: ContentHash): Int = compareUnsigned(bytes, other.bytes)

    override fun toString(): String = toHex().take(12)

    companion object {
        const val SIZE_BYTES = 32

        fun of(content: ByteArray): ContentHash = ContentHash(sha256(content))

        /** The hash of what is left of [input], read in pieces. */
        fun of(input: InputStream): ContentHash {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) return ContentHash(digest.digest())
                digest.update(buffer, 0, count)
            }
        }

        /** Null unless [hex] is a hash as [toHex] writes it. */
        fun fromHexOrNull(hex: String): ContentHash? {
            if (hex.length != 2 * SIZE_BYTES || hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
            return ContentHash(ByteArray(SIZE_BYTES) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() })
        }

        fun fromBytes(bytes: ByteArray): ContentHash {
            require(bytes.size == SIZE_BYTES) { "content hash must be $SIZE_BYTES bytes, was ${bytes.size}" }
            return ContentHash(bytes.copyOf())
        }

        private fun sha256(content: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(content)
    }
}
