// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.insertTextAtCursor
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.math.MathInputKeyboardOptions
import kotlinx.coroutines.delay
import kotlin.math.max

/** What a math field holds between compositions: the raw text (the value), its formula, and the mode. */
@Stable
private class MathFieldSession(initial: String) {
    var text by mutableStateOf(initial)
    var edit by mutableStateOf(MathEditState.fromText(initial))
    var raw by mutableStateOf(edit == null)
    var focusOnShow = false

    /** A value set from outside (a reset, another field) replaces the formula. */
    fun sync(value: String) {
        if (value == text) return
        text = value
        edit = MathEditState.fromText(value)
        raw = edit == null
    }
}

/**
 * P7-D2: the native math input. Shows the value as a typeset formula with a caret, edited with the
 * math keypad of the nearest [LocalMathKeypad] (the system keyboard does not open); the value is the
 * plugin's raw dialect text, written only when the user edits, so an unchanged field keeps its stored
 * text. Text the formula model cannot show, the LaTeX key, or no keypad in scope give a plain text
 * field with the system keyboard (with the LaTeX [preview] above it). Tests set the whole text (SetText) or insert at the caret.
 */
@Composable
fun MathTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    readOnly: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    /** Show the LaTeX preview above the text while the field is in raw mode (the function box). */
    preview: Boolean = false,
    /** Must be filled: with [LocalMathMarkMissing], an empty field is marked too (not only empty boxes in it). */
    required: Boolean = false,
) {
    val keypad = LocalMathKeypad.current
    val markMissing = LocalMathMarkMissing.current
    val session = remember { MathFieldSession(value) }
    session.sync(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val emit: (String) -> Unit = { text -> if (text != session.text) { session.text = text; currentOnValueChange(text) } }
    if (keypad == null || session.raw || session.edit == null) {
        val focus = remember { FocusRequester() }
        if (preview) com.lavacrafter.notes.math.LatexFormulaPreview(session.text)
        OutlinedTextField(value = session.text, onValueChange = emit, modifier = modifier.focusRequester(focus),
            label = label, placeholder = placeholder, supportingText = supportingText,
            isError = isError || (markMissing && required && session.text.isBlank()), readOnly = readOnly,
            enabled = enabled, singleLine = singleLine, keyboardOptions = MathInputKeyboardOptions,
            trailingIcon = if (keypad == null || readOnly) null else ({
                val formula = MathEditState.fromText(session.text)
                IconButton(onClick = { session.edit = formula; session.raw = false; session.focusOnShow = true }, enabled = formula != null) {
                    Icon(Icons.Default.Functions, contentDescription = stringResource(R.string.math_keypad_formula))
                }
            }))
        LaunchedEffect(Unit) { if (session.focusOnShow) { session.focusOnShow = false; focus.requestFocus() } }
        return
    }
    FormulaField(session, keypad, emit, modifier, label, placeholder, supportingText, isError, readOnly, enabled, markMissing, required)
}

/**
 * User feedback: after an attempt to create with something missing, the dialog provides true: empty boxes
 * of every formula field (and empty [MathTextField]s marked required) get a red background.
 */
val LocalMathMarkMissing = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
private fun FormulaField(session: MathFieldSession, keypad: MathKeypadController, emit: (String) -> Unit, modifier: Modifier,
    label: (@Composable () -> Unit)?, placeholder: (@Composable () -> Unit)?, supportingText: (@Composable () -> Unit)?,
    isError: Boolean, readOnly: Boolean, enabled: Boolean, markMissing: Boolean, required: Boolean) {
    val edit = session.edit ?: return
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focus = remember { FocusRequester() }
    val bring = remember { BringIntoViewRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val metrics = remember { PaintMathMetrics() }
    val colors = MaterialTheme.colorScheme
    val otherwise = stringResource(R.string.math_cases_otherwise)
    val fontSize = with(density) { 20.sp.toPx() }
    // An empty required field shows its one box once missing parts are marked.
    val markEmpty = markMissing && required
    val layout = remember(edit.root, fontSize, otherwise, markEmpty) { MathFormulaLayout.of(edit.root, fontSize, metrics, otherwise, placeholderWhenEmpty = markEmpty) }
    val currentLayout by rememberUpdatedState(layout)
    val editable = enabled && !readOnly

    fun apply(next: MathEditState) { session.edit = next; emit(next.text) }
    fun setText(text: String) {
        val parsed = MathEditState.fromText(text)
        if (parsed != null) session.edit = parsed else { session.raw = true; session.focusOnShow = focused }
        emit(text)
    }
    fun key(key: MathKey) {
        val state = session.edit ?: return
        when (key) {
            is MathKey.Type -> apply(state.type(key.key))
            is MathKey.Function -> apply(state.function(key.name))
            is MathKey.Insert -> apply(state.template(key.template))
            MathKey.Left -> apply(state.moveLeft())
            MathKey.Right -> apply(state.moveRight())
            MathKey.Up, MathKey.Down -> {
                val moved = state.moveVertical(down = key == MathKey.Down)
                val x = currentLayout.caret(state.cursor)?.x
                val placed = if (x != null && moved.cursor.path != state.cursor.path) currentLayout.nearest(moved.cursor.path, x) else null
                apply(if (placed != null) moved.copy(cursor = placed) else moved)
            }
            MathKey.Backspace -> apply(state.backspace())
            // P8-4: outside a piecewise function, on to the next field; the keypad closes only after the last.
            MathKey.Enter -> state.newCasesRow()?.let(::apply)
                ?: run { if (!focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Next)) focusManager.clearFocus() }
            MathKey.Raw -> { session.raw = true; session.focusOnShow = true }
            MathKey.Hide -> focusManager.clearFocus()
        }
    }
    val currentKey by rememberUpdatedState(::key)
    val target = remember { object : MathKeypadTarget { override fun key(key: MathKey) = currentKey(key) } }

    LaunchedEffect(focused) {
        if (focused) {
            keypad.target = target
            keyboard?.hide()
            delay(120) // the keypad appears and the panel shrinks first
            bring.bringIntoView()
        } else keypad.release(target)
    }
    // A formula that grows (a new piecewise row, a fraction) stays in view inside a scrolling panel.
    LaunchedEffect(layout.height, focused) { if (focused) { delay(30); bring.bringIntoView() } }
    DisposableEffect(Unit) { onDispose { keypad.release(target) } }
    LaunchedEffect(Unit) { if (session.focusOnShow) { session.focusOnShow = false; focus.requestFocus() } }

    var caretOn by remember { mutableStateOf(true) }
    LaunchedEffect(focused, edit) { caretOn = true; while (focused) { delay(530); caretOn = !caretOn } }

    Box(modifier
        .defaultMinSize(minWidth = OutlinedTextFieldDefaults.MinWidth, minHeight = OutlinedTextFieldDefaults.MinHeight)
        .bringIntoViewRequester(bring)
        .semantics(mergeDescendants = true) {
            editableText = AnnotatedString(session.text)
            if (editable) {
                setText { setText(it.text); true }
                insertTextAtCursor { text -> session.edit?.insertText(text.text)?.let(::apply) ?: setText(session.text + text.text); true }
            }
        }
        .focusRequester(focus)
        .focusable(editable, interaction)
        .pointerInput(editable) { detectTapGestures { if (editable) focus.requestFocus() } }) {
        OutlinedTextFieldDefaults.DecorationBox(
            value = if (edit.root.isEmpty) "" else session.text,
            innerTextField = {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val viewport = constraints.maxWidth.toFloat()
                    val scroll = rememberScrollState()
                    val padX = with(density) { 2.dp.toPx() }
                    val line = metrics.ascent(fontSize) + metrics.descent(fontSize)
                    val baseline = max(layout.ascent, metrics.ascent(fontSize))
                    val height = baseline + max(layout.descent, metrics.descent(fontSize))
                    val width = max(viewport, layout.width + padX * 2 + with(density) { 4.dp.toPx() })
                    val caret = layout.caret(edit.cursor)
                    LaunchedEffect(caret?.x, focused, viewport) {
                        val x = (caret?.x ?: return@LaunchedEffect) + padX
                        val margin = with(density) { 16.dp.toPx() }
                        if (x - margin < scroll.value) scroll.animateScrollTo((x - margin).toInt().coerceAtLeast(0))
                        else if (x + margin > scroll.value + viewport) scroll.animateScrollTo((x + margin - viewport).toInt())
                    }
                    // P8-4: the caret itself is kept in view (a tall formula can grow under the keypad).
                    val caretBring = remember { BringIntoViewRequester() }
                    LaunchedEffect(caret, focused) {
                        if (!focused || caret == null) return@LaunchedEffect
                        delay(40)
                        val margin = with(density) { 12.dp.toPx() }
                        caretBring.bringIntoView(androidx.compose.ui.geometry.Rect(padX + caret.x - margin, baseline + caret.top - margin,
                            padX + caret.x + margin, baseline + caret.bottom + margin))
                    }
                    Box(Modifier.horizontalScroll(scroll, enabled = layout.width + padX * 2 > viewport)) {
                        Canvas(Modifier
                            .bringIntoViewRequester(caretBring)
                            .width(with(density) { width.toDp() })
                            .height(with(density) { max(height, line).toDp() })
                            .pointerInput(layout, editable) {
                                detectTapGestures { tap ->
                                    if (!editable) return@detectTapGestures
                                    focus.requestFocus()
                                    session.edit?.let { apply(it.copy(cursor = layout.hitTest(tap.x - padX, tap.y - baseline))) }
                                }
                            }) {
                            // P8-4: the slot holding the caret is lightly shaded, so the part being edited is visible.
                            val active = if (focused) layout.rows[edit.cursor.path]?.takeIf { edit.cursor.path.isNotEmpty() } else null
                            if (active != null) {
                                val pad = 2.dp.toPx()
                                val topLeft = Offset(padX + active.left - pad, baseline + active.top - pad / 2)
                                val size = androidx.compose.ui.geometry.Size(active.right - active.left + pad * 2, active.bottom - active.top + pad)
                                val corner = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx())
                                drawRoundRect(colors.onSurface.copy(alpha = .07f), topLeft, size, corner)
                            }
                            drawIntoCanvas { layout.draw(it.nativeCanvas, padX, baseline, metrics,
                                (if (enabled) colors.onSurface else colors.onSurface.copy(alpha = .38f)).toArgb(), colors.onSurfaceVariant.toArgb(),
                                // User feedback: only the empty boxes turn red (clearly), not the whole field.
                                placeholderColor = (if (markMissing) colors.error.copy(alpha = .7f) else colors.onSurfaceVariant.copy(alpha = .3f)).toArgb()) }
                            if (focused && caretOn && caret != null) {
                                drawLine(if (isError) colors.error else colors.primary, Offset(padX + caret.x, baseline + caret.top),
                                    Offset(padX + caret.x, baseline + caret.bottom), strokeWidth = 2.dp.toPx())
                            }
                        }
                    }
                }
            },
            enabled = enabled,
            singleLine = true,
            visualTransformation = VisualTransformation.None,
            interactionSource = interaction,
            isError = isError,
            label = label,
            placeholder = placeholder,
            supportingText = supportingText,
        )
    }
}
