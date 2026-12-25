// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.paper

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.DEFAULT_LINE_SPACING_PX
import com.lavacrafter.notes.data.LINE_SPACING_PARAM
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.lineSpacingPx
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.model.CanvasOrientation
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import java.text.NumberFormat

/** Line spacings to choose from, in page units (1/96 inch): 6, 7, 8.5, 10 and 12 mm. */
internal val LineSpacingsPx = listOf(23f, 26f, DEFAULT_LINE_SPACING_PX, 38f, 45f)

/** A side of a page of one's own, in page units: up to more than A0. The lines of much larger pages take too long to draw. */
private val PageSidePx = 100f..5000f

/** The format whose page has [size], or null for a size of the user's own. */
internal fun paperConfigOf(size: PageSizeData): CanvasConfig? = CanvasFormat.entries.firstNotNullOfOrNull { format ->
    CanvasOrientation.entries.map { CanvasConfig(format, it) }.firstOrNull { config ->
        config.dimensions?.let { it.width.toFloat() == size.width && it.height.toFloat() == size.height } == true
    }
}

/**
 * What a [PaperPicker] shows. Starts as [initial] and keeps everything of it that is not changed.
 * [initialConfig] is only needed for what the size does not tell: that the canvas has no bounds, which
 * can then be chosen too. Its pages still have the size of [initial].
 */
@Stable
internal class PaperPickerState(
    private val initial: NotePageDefaults,
    val initialConfig: CanvasConfig? = paperConfigOf(initial.defaultPageSize),
) {
    val offersInfinite = initialConfig?.format == CanvasFormat.INFINITE

    var kind by mutableStateOf(initial.defaultBackground.kind)

    /** Null while the size is the user's own, which is then in [widthText] and [heightText]. */
    var config by mutableStateOf(initialConfig)
        private set
    var widthText by mutableStateOf(initial.defaultPageSize.width.sizeText())
    var heightText by mutableStateOf(initial.defaultPageSize.height.sizeText())
    var spacingPx by mutableFloatStateOf(initial.defaultBackground.lineSpacingPx())
    var advanced by mutableStateOf(config == null)

    /** An infinite canvas has no orientation. */
    fun chooseFormat(format: CanvasFormat) =
        choose(if (format == CanvasFormat.INFINITE) CanvasConfig(format) else CanvasConfig(format, orientation()))

    fun chooseOrientation(orientation: CanvasOrientation) {
        val current = config
        if (current != null) {
            choose(current.copy(orientation = orientation))
        } else if (orientation != orientation()) {
            widthText = heightText.also { heightText = widthText }
        }
    }

    fun chooseOwnSize() {
        config = null
        advanced = true
    }

    fun orientation(): CanvasOrientation = config?.orientation ?: size().let { size ->
        if (size != null && size.width > size.height) CanvasOrientation.LANDSCAPE else CanvasOrientation.PORTRAIT
    }

    private fun choose(config: CanvasConfig) {
        this.config = config
        val size = config.dimensions?.let { PageSizeData(it.width.toFloat(), it.height.toFloat()) } ?: initial.defaultPageSize
        widthText = size.width.sizeText()
        heightText = size.height.sizeText()
    }

    private fun size(): PageSizeData? {
        val width = widthText.trim().toFloatOrNull() ?: return null
        val height = heightText.trim().toFloatOrNull() ?: return null
        // A size from before there were limits can stay.
        val unchanged = width == initial.defaultPageSize.width && height == initial.defaultPageSize.height
        return if (unchanged || width in PageSidePx && height in PageSidePx) PageSizeData(width, height) else null
    }

    /** The paper chosen; null while the size is not valid. */
    val paper: NotePageDefaults?
        get() = size()?.let { size ->
            val background = initial.defaultBackground
            // A spacing that was not touched is left as it was, also when it was not set.
            val params = if (spacingPx == background.lineSpacingPx()) background.params else background.params + (LINE_SPACING_PARAM to spacingPx.toString())
            NotePageDefaults(size, background.copy(kind = kind, params = params))
        }

    /** Puts back what was chosen in a state made from the same settings. */
    fun restore(kind: PageBackgroundKind, config: CanvasConfig?, widthText: String, heightText: String, spacingPx: Float, advanced: Boolean) {
        this.kind = kind
        this.config = config
        this.widthText = widthText
        this.heightText = heightText
        this.spacingPx = spacingPx
        this.advanced = advanced
    }

    private fun Float.sizeText() = if (this == toInt().toFloat()) toInt().toString() else toString()
}

@Composable
internal fun rememberPaperPickerState(initial: NotePageDefaults): PaperPickerState = remember(initial) { PaperPickerState(initial) }

/** Paper, size and orientation, with the line spacing and a size of one's own under "Advanced". */
@Composable
internal fun PaperPicker(state: PaperPickerState, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.canvas_template), style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PaperKinds.forEach { (kind, label) ->
                PaperKindTile(kind, stringResource(label), state.kind == kind, enabled, Modifier.weight(1f)) { state.kind = kind }
            }
        }
        Text(stringResource(R.string.canvas_size), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
            if (state.offersInfinite) {
                Choice(stringResource(R.string.settings_canvas_infinite), state.config?.format == CanvasFormat.INFINITE, enabled, "paper-size:infinite") {
                    state.chooseFormat(CanvasFormat.INFINITE)
                }
            }
            PaperFormats.forEach { (format, label) ->
                Choice(stringResource(label), state.config?.format == format, enabled, "paper-size:${format.name.lowercase()}") { state.chooseFormat(format) }
            }
            Choice(stringResource(R.string.canvas_custom), state.config == null, enabled, "paper-size:custom", state::chooseOwnSize)
        }
        val hasOrientation = enabled && state.config?.format != CanvasFormat.INFINITE
        LavaSegmentedSelector(
            options = listOf(
                LavaSegment(CanvasOrientation.PORTRAIT, stringResource(R.string.paper_portrait), enabled = hasOrientation),
                LavaSegment(CanvasOrientation.LANDSCAPE, stringResource(R.string.paper_landscape), enabled = hasOrientation),
            ),
            selected = state.orientation(),
            onSelectionChange = state::chooseOrientation,
            optionModifier = { Modifier.testTag("paper-orientation:${it.name.lowercase()}") },
        )
        LavaButton(
            onClick = { state.advanced = !state.advanced },
            style = LavaButtonStyle.Text,
            modifier = Modifier.testTag("paper-advanced"),
        ) {
            Text(stringResource(R.string.paper_advanced))
            Icon(if (state.advanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, contentDescription = null)
        }
        if (state.advanced) AdvancedPaper(state, enabled)
    }
}

@Composable
private fun AdvancedPaper(state: PaperPickerState, enabled: Boolean) {
    if (state.config == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val number = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            OutlinedTextField(
                value = state.widthText, onValueChange = { state.widthText = it }, singleLine = true, enabled = enabled, keyboardOptions = number,
                isError = state.paper == null, label = { Text(stringResource(R.string.canvas_default_width)) },
                modifier = Modifier.weight(1f).testTag("paper-width"),
            )
            OutlinedTextField(
                value = state.heightText, onValueChange = { state.heightText = it }, singleLine = true, enabled = enabled, keyboardOptions = number,
                isError = state.paper == null, label = { Text(stringResource(R.string.canvas_default_height)) },
                modifier = Modifier.weight(1f).testTag("paper-height"),
            )
        }
    }
    val hasLines = state.kind != PageBackgroundKind.BLANK
    Text(stringResource(R.string.paper_line_spacing), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
        // A spacing from elsewhere stays among the choices.
        (LineSpacingsPx + state.spacingPx).distinct().sorted().forEach { spacing ->
            Choice(lineSpacingLabel(spacing), state.spacingPx == spacing, enabled && hasLines, "paper-spacing:${spacing.toInt()}") { state.spacingPx = spacing }
        }
    }
}

@Composable
internal fun lineSpacingLabel(spacingPx: Float): String {
    // Half millimetres are as exact as anyone chooses a ruling.
    val halfMillimetres = Math.round(spacingPx * 25.4f / 96f * 2f) / 2.0
    return stringResource(R.string.paper_millimetres, NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(halfMillimetres))
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = when {
            !enabled -> colors.onSurface.copy(alpha = 0.38f)
            selected -> colors.onSecondaryContainer
            else -> colors.onSurface
        },
        modifier = Modifier
            .padding(vertical = 4.dp)
            .testTag(tag)
            .lavaFocusIndicator()
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .border(1.dp, if (selected) colors.secondaryContainer else colors.outlineVariant, MaterialTheme.shapes.small)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
private fun PaperKindTile(
    kind: PageBackgroundKind,
    label: String,
    isSelected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier
            .automationTag(AutomationTags.canvasPageDefaultsTemplate(kind.name.lowercase()))
            .lavaFocusIndicator()
            .clip(MaterialTheme.shapes.small)
            .selectable(selected = isSelected, enabled = enabled, onClick = onSelect)
            .border(if (isSelected) 2.dp else 1.dp, if (isSelected) colors.primary else colors.outlineVariant, MaterialTheme.shapes.small)
            .padding(8.dp)
            // One radio button named by the label alone.
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.RadioButton
                selected = isSelected
                onClick(label = label) { onSelect(); true }
                if (!enabled) disabled()
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // A corner of the page: at the scale of a whole one the lines would run together.
        PaperPreview(NotePageDefaults(PageSizeData(180f, 180f)).let { it.copy(defaultBackground = it.defaultBackground.copy(kind = kind)) }, Modifier.size(44.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** The page as it will look, filling [modifier]'s size. White in the dark theme too, like the page itself. */
@Composable
internal fun PaperPreview(paper: NotePageDefaults, modifier: Modifier = Modifier) {
    val line = Color(0xFF9AA7B4)
    Canvas(modifier.background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        val scale = size.width / paper.defaultPageSize.width
        // Closer lines would only make a grey area.
        val step = (paper.defaultBackground.lineSpacingPx() * scale).coerceAtLeast(3f)
        val kind = paper.defaultBackground.kind
        val stroke = 1f
        var y = step
        while (y < size.height && kind != PageBackgroundKind.BLANK) {
            if (kind == PageBackgroundKind.DOT) {
                var x = step
                while (x < size.width) {
                    drawCircle(line, radius = 1.2f, center = Offset(x, y))
                    x += step
                }
            } else {
                drawLine(line, Offset(0f, y), Offset(size.width, y), stroke)
            }
            y += step
        }
        if (kind == PageBackgroundKind.GRID) {
            var x = step
            while (x < size.width) {
                drawLine(line, Offset(x, 0f), Offset(x, size.height), stroke)
                x += step
            }
        }
    }
}

/** [PaperPreview] of the whole page inside a square of [side]. */
@Composable
internal fun PaperPagePreview(paper: NotePageDefaults, side: Dp, modifier: Modifier = Modifier) {
    val ratio = (paper.defaultPageSize.width / paper.defaultPageSize.height).coerceIn(0.2f, 5f)
    val width = if (ratio < 1f) side * ratio else side
    PaperPreview(paper, modifier.width(width).height(width / ratio))
}

private val PaperKinds: List<Pair<PageBackgroundKind, Int>> = listOf(
    PageBackgroundKind.BLANK to R.string.canvas_template_blank,
    PageBackgroundKind.LINED to R.string.canvas_template_lined,
    PageBackgroundKind.GRID to R.string.canvas_template_graph,
    PageBackgroundKind.DOT to R.string.canvas_template_dots,
)

private val PaperFormats: List<Pair<CanvasFormat, Int>> = listOf(
    CanvasFormat.A4 to R.string.paper_a4,
    CanvasFormat.US_LETTER to R.string.paper_us_letter,
    CanvasFormat.US_LEGAL to R.string.paper_us_legal,
)
