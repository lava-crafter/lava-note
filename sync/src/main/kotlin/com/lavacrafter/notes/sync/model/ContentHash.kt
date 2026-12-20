// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.model

import java.security.MessageDigest

/** SHA-256 of an object's canonical bytes. Equal hashes mean equal content. */
class ContentHash private constructor(private val bytes: ByteArray) : Comparable<ContentHash> {

    fun toByteArray(): ByteArray = bytes.copyOf()

    fun toHex(): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** True when [content] hashes to this value. */
    fun matches(content: ByteArray): Boolean = MessageDigest.isEqual(bytes, sha256(content))

    override fun equals(other: Any?): Boolean = other is ContentHash && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun compareTo(other: ContentHash): Int = java.util.Arrays.compareUnsigned(bytes, other.bytes)

    override fun toString(): String = toHex().take(12)

    companion object {
        const val SIZE_BYTES = 32

        fun of(content: ByteArray): ContentHash = ContentHash(sha256(content))

        fun fromBytes(bytes: ByteArray): ContentHash {
            require(bytes.size == SIZE_BYTES) { "content hash must be $SIZE_BYTES bytes, was ${bytes.size}" }
            return ContentHash(bytes.copyOf())
        }

        private fun sha256(content: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(content)
    }
}
