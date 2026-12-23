// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.note

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoType

// The content objects of a note. docs/sync-objects.proto is their schema and a test keeps the two in
// step; docs/sync-objects.md has the rules. Fields are declared in the order of their numbers, which is the
// order they are written in. Every default here is the proto3 default of its type, so
// that a field left out and a field holding its default are the same bytes. Encode and decode them
// with NoteObjectCodec only: it normalizes the content, which these classes do not.

/** One page. [strokes] and [math] are in drawing order, [images] in ID order. */
@Serializable
@SerialName("PageObject")
data class PageObject(
    /** The oldest format version that can represent this content; the codec sets it. */
    @ProtoNumber(1) val format: Int = 0,
    @ProtoNumber(2) val meta: PageMeta = PageMeta(),
    @ProtoNumber(3) val strokes: List<PageElement> = emptyList(),
    @ProtoNumber(4) val images: List<PageElement> = emptyList(),
    @ProtoNumber(5) val math: List<PageElement> = emptyList(),
)

/**
 * One stroke, image or math widget: its ID, unique within its kind on the page, and the canonical
 * encoding of the rest of it. Two versions of an element are equal exactly when their payloads are.
 */
@Serializable
@SerialName("Element")
class PageElement(
    @ProtoNumber(1) val id: Long = 0L,
    @ProtoNumber(2) val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is PageElement && id == other.id && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * id.hashCode() + payload.contentHashCode()

    override fun toString(): String = "PageElement($id, ${payload.size} bytes)"
}

/** What a page is without its content. A page keeps [createdAt] for life. */
@Serializable
@SerialName("PageMeta")
data class PageMeta(
    @ProtoNumber(1) val kind: PageKind = PageKind.STANDARD,
    @ProtoNumber(2) val width: Float = 0f,
    @ProtoNumber(3) val height: Float = 0f,
    @ProtoNumber(4) val background: PageBackground = PageBackground(),
    @ProtoNumber(5) @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
@SerialName("PageKind")
enum class PageKind {
    @ProtoNumber(0) STANDARD,
    @ProtoNumber(1) PDF,
}

@Serializable
@SerialName("Background")
data class PageBackground(
    @ProtoNumber(1) val kind: BackgroundKind = BackgroundKind.BLANK,
    @ProtoNumber(2) @SerialName("template_id") val templateId: String? = null,
    /** Sorted by the UTF-8 bytes of the name. */
    @ProtoNumber(3) val params: List<BackgroundParam> = emptyList(),
    @ProtoNumber(4) @SerialName("asset_path") val assetPath: String? = null,
    @ProtoNumber(5) @SerialName("pdf_page_index") val pdfPageIndex: Int? = null,
    @ProtoNumber(6) @SerialName("pdf_width") val pdfWidth: Float? = null,
    @ProtoNumber(7) @SerialName("pdf_height") val pdfHeight: Float? = null,
    @ProtoNumber(8) @SerialName("pdf_metrics_version") val pdfMetricsVersion: Int = 0,
)

@Serializable
@SerialName("BackgroundKind")
enum class BackgroundKind {
    @ProtoNumber(0) BLANK,
    @ProtoNumber(1) LINED,
    @ProtoNumber(2) GRID,
    @ProtoNumber(3) DOT,
    @ProtoNumber(4) CUSTOM_IMAGE,
    @ProtoNumber(5) PDF_PAGE,
}

@Serializable
@SerialName("BackgroundParam")
data class BackgroundParam(
    @ProtoNumber(1) val name: String = "",
    @ProtoNumber(2) val value: String = "",
)

/** The order of a branch's pages. */
@Serializable
@SerialName("PageListObject")
data class PageListObject(
    /** As [PageObject.format]. */
    @ProtoNumber(1) val format: Int = 0,
    @ProtoNumber(2) val pages: List<PageListEntry> = emptyList(),
)

/** [createdAt] tells two versions of one page from two pages that took the same ID on two devices. */
@Serializable
@SerialName("PageListEntry")
data class PageListEntry(
    @ProtoNumber(1) @SerialName("page_id") val pageId: Long = 0L,
    @ProtoNumber(2) @SerialName("created_at") val createdAt: Long = 0L,
)

/** The size and background of new pages, and the note's branches in order. */
@Serializable
@SerialName("NoteMetaObject")
data class NoteMetaObject(
    /** As [PageObject.format]. */
    @ProtoNumber(1) val format: Int = 0,
    @ProtoNumber(2) @SerialName("default_width") val defaultWidth: Float = 0f,
    @ProtoNumber(3) @SerialName("default_height") val defaultHeight: Float = 0f,
    @ProtoNumber(4) @SerialName("default_background") val defaultBackground: PageBackground = PageBackground(),
    @ProtoNumber(5) val branches: List<BranchInfo> = emptyList(),
)

@Serializable
@SerialName("Branch")
data class BranchInfo(
    @ProtoNumber(1) @SerialName("branch_id") val branchId: String = "",
    @ProtoNumber(2) @SerialName("display_name") val displayName: String = "",
    @ProtoNumber(3) @SerialName("created_at") val createdAt: Long = 0L,
    @ProtoNumber(4) @SerialName("source_branch_id") val sourceBranchId: String? = null,
    @ProtoNumber(5) val icon: String? = null,
    @ProtoNumber(6) val color: String? = null,
)

/** The note's math workspace as one value: the app's canonical encoding, not looked into here. */
@Serializable
@SerialName("NoteMathObject")
class NoteMathObject(
    /** As [PageObject.format]. */
    @ProtoNumber(1) val format: Int = 0,
    @ProtoNumber(2) val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is NoteMathObject && format == other.format && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * format + payload.contentHashCode()
}

/** The payload of a stroke's [PageElement]. [columns] hold one value per point. */
data class StrokePayload(val style: StrokeStyle, val columns: StrokeColumns)

@Serializable
@SerialName("StrokeStyle")
data class StrokeStyle(
    /** ARGB. */
    @ProtoNumber(1) @ProtoType(ProtoIntegerType.FIXED) val color: Int = 0,
    @ProtoNumber(2) val width: Float = 0f,
    @ProtoNumber(3) @SerialName("tool_type") val toolType: Int = 0,
    @ProtoNumber(4) @SerialName("pen_mode") val penMode: Int = 0,
    @ProtoNumber(5) val epsilon: Float = 0f,
    /** 0: unknown. */
    @ProtoNumber(6) @SerialName("unit_length_cm") val unitLengthCm: Float = 0f,
    @ProtoNumber(7) val space: StrokeSpace = StrokeSpace.DOCUMENT,
    @ProtoNumber(8) @SerialName("min_pressure") val minPressure: Float = 0f,
    @ProtoNumber(9) @SerialName("max_pressure") val maxPressure: Float = 0f,
    @ProtoNumber(10) @SerialName("min_width_ratio") val minWidthRatio: Float = 0f,
)

@Serializable
@SerialName("StrokeSpace")
enum class StrokeSpace {
    /** Points are in document coordinates. */
    @ProtoNumber(0) DOCUMENT,

    /** Points are relative to the page's corner. */
    @ProtoNumber(1) PAGE,
}

/** The points of a stroke, one array per value. A tilt or orientation of [NONE] means the pen reported none. */
class StrokeColumns(
    val x: FloatArray,
    val y: FloatArray,
    val pressure: FloatArray,
    /** Milliseconds. */
    val time: LongArray,
    val tilt: FloatArray,
    val orientation: FloatArray,
) {
    val size: Int get() = x.size

    init {
        require(listOf(y.size, pressure.size, time.size, tilt.size, orientation.size).all { it == x.size }) {
            "a stroke's columns differ in length"
        }
    }

    override fun equals(other: Any?): Boolean = other is StrokeColumns && x.contentEquals(other.x) && y.contentEquals(other.y) &&
        pressure.contentEquals(other.pressure) && time.contentEquals(other.time) && tilt.contentEquals(other.tilt) &&
        orientation.contentEquals(other.orientation)

    override fun hashCode(): Int = 31 * x.contentHashCode() + y.contentHashCode()

    companion object {
        const val NONE = -1f
    }
}

/** The payload of an image's [PageElement]. */
@Serializable
@SerialName("ImagePayload")
data class ImagePayload(
    @ProtoNumber(1) @SerialName("source_path") val sourcePath: String = "",
    @ProtoNumber(2) val x: Float = 0f,
    @ProtoNumber(3) val y: Float = 0f,
    @ProtoNumber(4) val width: Float = 0f,
    @ProtoNumber(5) val height: Float = 0f,
    @ProtoNumber(6) @SerialName("intrinsic_width") val intrinsicWidth: Int = 0,
    @ProtoNumber(7) @SerialName("intrinsic_height") val intrinsicHeight: Int = 0,
    @ProtoNumber(8) @SerialName("rotation_degrees") val rotationDegrees: Float = 0f,
    @ProtoNumber(9) @SerialName("crop_left") val cropLeft: Float = 0f,
    @ProtoNumber(10) @SerialName("crop_top") val cropTop: Float = 0f,
    @ProtoNumber(11) @SerialName("crop_right") val cropRight: Float = 0f,
    @ProtoNumber(12) @SerialName("crop_bottom") val cropBottom: Float = 0f,
)

/** What a stroke's payload is on the wire. A column without values is left out. */
@Serializable
@SerialName("StrokePayload")
internal class StrokeMessage(
    @ProtoNumber(1) val style: StrokeStyle = StrokeStyle(),
    /** Little-endian 32-bit floats. */
    @ProtoNumber(2) val x: ByteArray? = null,
    @ProtoNumber(3) val y: ByteArray? = null,
    @ProtoNumber(4) val pressure: ByteArray? = null,
    /** Zigzag varints: the first time, then each difference to the time before. */
    @ProtoNumber(5) val time: ByteArray? = null,
    /** Left out when no point has a tilt. */
    @ProtoNumber(6) val tilt: ByteArray? = null,
    /** Left out when no point has an orientation. */
    @ProtoNumber(7) val orientation: ByteArray? = null,
)

/** Reads only the format version of an object, whatever else a newer version put into it. */
@Serializable
internal class ObjectFormat(@ProtoNumber(1) val format: Int = 0)
