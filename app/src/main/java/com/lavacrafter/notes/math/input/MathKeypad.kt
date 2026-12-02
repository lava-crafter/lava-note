// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lavacrafter.notes.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One key of the math keypad. */
sealed interface MathKey {
    data class Type(val key: String) : MathKey
    data class Function(val name: String) : MathKey
    data class Insert(val template: MathTemplate) : MathKey
    data object Left : MathKey
    data object Right : MathKey
    data object Up : MathKey
    data object Down : MathKey
    data object Backspace : MathKey
    /** A new piecewise row, or done outside one. */
    data object Enter : MathKey
    /** Edit the field's text as LaTeX with the system keyboard. */
    data object Raw : MathKey
    data object Hide : MathKey
}

/** The focused math field the keypad types into. */
interface MathKeypadTarget { fun key(key: MathKey) }

enum class MathKeypadPage { NUMBERS, FUNCTIONS, LETTERS, TEMPLATES }

/**
 * P7-D2: which field the keypad serves. Math fields register while focused; without a controller in
 * scope a math field falls back to a text field with the system keyboard.
 */
@Stable
class MathKeypadController {
    var target: MathKeypadTarget? by mutableStateOf(null)
    var page by mutableStateOf(MathKeypadPage.NUMBERS)
    val visible get() = target != null
    fun release(field: MathKeypadTarget) { if (target === field) target = null }
}

val LocalMathKeypad = staticCompositionLocalOf<MathKeypadController?> { null }

/**
 * A keypad for the fields in [content] (a dialog with its own window): shown below them while one is
 * focused. Give scrolling content `weight(1f, fill = false)` so the keypad stays on screen.
 */
@Composable
fun MathKeypadHost(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val controller = remember { MathKeypadController() }
    CompositionLocalProvider(LocalMathKeypad provides controller) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            if (controller.visible) MathKeypad(controller, compact = true)
        }
    }
}

/** The keypad: page tabs with LaTeX and hide, four rows of the page's keys, and the caret keys. */
@Composable
fun MathKeypad(controller: MathKeypadController, modifier: Modifier = Modifier, compact: Boolean = false) {
    val send: (MathKey) -> Unit = { key -> controller.target?.key(key) }
    Surface(tonalElevation = 6.dp, shadowElevation = if (compact) 0.dp else 10.dp,
        shape = if (compact) RoundedCornerShape(12.dp) else RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = modifier.testTag("math_keypad")) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp).then(if (compact) Modifier else Modifier.navigationBarsPadding()),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(MathKeypadPage.NUMBERS to "123", MathKeypadPage.FUNCTIONS to "f(x)", MathKeypadPage.LETTERS to "abc",
                    MathKeypadPage.TEMPLATES to stringResource(R.string.math_keypad_templates)).forEach { (page, label) ->
                    KeyButton(label, "math_keypad_page_${page.name.lowercase()}", selected = controller.page == page, tone = KeyTone.TAB) { controller.page = page }
                }
                KeyButton("LaTeX", "math_key_raw", tone = KeyTone.ACTION) { send(MathKey.Raw) }
                KeyButton("⌄", "math_key_hide", description = stringResource(R.string.math_keypad_hide), tone = KeyTone.ACTION) { send(MathKey.Hide) }
            }
            pageRows(controller.page).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { key -> KeyButton(key.label, "math_key_${key.id}", italic = key.italic, description = key.description?.let { stringResource(it) },
                        tone = if (key.key is MathKey.Type && key.label.singleOrNull()?.isDigit() == true) KeyTone.DIGIT else KeyTone.NORMAL) { send(key.key) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                KeyButton("←", "math_key_left", description = stringResource(R.string.math_keypad_left), tone = KeyTone.ACTION, repeat = true) { send(MathKey.Left) }
                KeyButton("→", "math_key_right", description = stringResource(R.string.math_keypad_right), tone = KeyTone.ACTION, repeat = true) { send(MathKey.Right) }
                KeyButton("↑", "math_key_up", description = stringResource(R.string.math_keypad_up), tone = KeyTone.ACTION) { send(MathKey.Up) }
                KeyButton("↓", "math_key_down", description = stringResource(R.string.math_keypad_down), tone = KeyTone.ACTION) { send(MathKey.Down) }
                KeyButton("⌫", "math_key_backspace", description = stringResource(R.string.math_keypad_backspace), tone = KeyTone.ACTION, repeat = true) { send(MathKey.Backspace) }
                KeyButton("⏎", "math_key_enter", description = stringResource(R.string.math_keypad_enter), tone = KeyTone.ACTION) { send(MathKey.Enter) }
            }
        }
    }
}

private class KeySpec(val label: String, val key: MathKey, val id: String, val italic: Boolean = false, val description: Int? = null)

private fun type(label: String, key: String = label, id: String = key, italic: Boolean = false) = KeySpec(label, MathKey.Type(key), id, italic)
private fun function(name: String) = KeySpec(name, MathKey.Function(name), name)
private fun template(label: String, template: MathTemplate, description: Int) = KeySpec(label, MathKey.Insert(template), template.name.lowercase(), description = description)

private fun pageRows(page: MathKeypadPage): List<List<KeySpec>> = when (page) {
    MathKeypadPage.NUMBERS -> listOf(
        listOf(type("x", italic = true), type("y", italic = true), template("x²", MathTemplate.SQUARE, R.string.math_template_square),
            template("xⁿ", MathTemplate.POWER, R.string.math_template_power), type("7"), type("8"), type("9"),
            template("÷", MathTemplate.FRACTION, R.string.math_template_fraction)),
        listOf(type("("), type(")", id = "close"), template("√", MathTemplate.SQRT, R.string.math_template_sqrt),
            template("|a|", MathTemplate.ABS, R.string.math_template_abs), type("4"), type("5"), type("6"), type("×", "*", "times")),
        listOf(type("<", id = "lt"), type(">", id = "gt"), type("≤", id = "le"), type("≥", id = "ge"),
            type("1"), type("2"), type("3"), type("−", "-", "minus")),
        listOf(type("π", id = "pi"), type("e", italic = true), type("θ", id = "theta", italic = true), type(",", id = "comma"),
            type("0"), type(".", id = "dot"), type("=", id = "equals"), type("+", id = "plus")),
    )
    MathKeypadPage.FUNCTIONS -> listOf(
        listOf(function("sin"), function("cos"), function("tan"), function("sec"), function("csc"), function("cot")),
        listOf(function("asin"), function("acos"), function("atan"), function("sinh"), function("cosh"), function("tanh")),
        listOf(function("ln"), KeySpec("log", MathKey.Insert(MathTemplate.LOG10), "log", description = R.string.math_template_log10), template("logₐ", MathTemplate.LOG_BASE, R.string.math_template_log_base), function("exp"),
            template("√", MathTemplate.SQRT, R.string.math_template_sqrt), template("ⁿ√", MathTemplate.NTH_ROOT, R.string.math_template_nth_root)),
        listOf(template("|a|", MathTemplate.ABS, R.string.math_template_abs), function("floor"), function("ceil"), function("round"), function("min"), function("max")),
    )
    MathKeypadPage.LETTERS -> listOf(
        "qwertyuiop".map { type(it.toString(), italic = true) },
        "asdfghjkl".map { type(it.toString(), italic = true) },
        "zxcvbnm".map { type(it.toString(), italic = true) } + listOf(type("θ", id = "theta", italic = true), type("π", id = "pi")),
        listOf(type("(" ), type(")", id = "close"), type(",", id = "comma"), type("=", id = "equals"), type("+", id = "plus"), type("−", "-", "minus"),
            type("×", "*", "times"), template("x²", MathTemplate.SQUARE, R.string.math_template_square)),
    )
    MathKeypadPage.TEMPLATES -> listOf(
        listOf(template("a/b", MathTemplate.FRACTION, R.string.math_template_fraction), template("xⁿ", MathTemplate.POWER, R.string.math_template_power),
            template("√", MathTemplate.SQRT, R.string.math_template_sqrt), template("ⁿ√", MathTemplate.NTH_ROOT, R.string.math_template_nth_root),
            template("|a|", MathTemplate.ABS, R.string.math_template_abs)),
        listOf(template("( )", MathTemplate.PAREN, R.string.math_template_paren), template("logₐ", MathTemplate.LOG_BASE, R.string.math_template_log_base),
            template("Σ", MathTemplate.SUM, R.string.math_template_sum), template("{ ⋯", MathTemplate.CASES, R.string.math_template_cases)),
        listOf(type("<", id = "lt"), type(">", id = "gt"), type("≤", id = "le"), type("≥", id = "ge"), type("=", id = "equals"), type(",", id = "comma")),
        listOf(type("π", id = "pi"), type("e", italic = true), type("θ", id = "theta", italic = true), type("t", italic = true),
            type("x", italic = true), type("y", italic = true)),
    )
}

private enum class KeyTone { NORMAL, DIGIT, ACTION, TAB }

/** A key that never takes focus (the field keeps it), with auto-repeat for caret and delete keys. */
@Composable
private fun RowScope.KeyButton(label: String, tag: String, italic: Boolean = false, description: String? = null, selected: Boolean = false,
    tone: KeyTone = KeyTone.NORMAL, repeat: Boolean = false, onKey: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val currentOnKey by androidx.compose.runtime.rememberUpdatedState(onKey)
    val colors = MaterialTheme.colorScheme
    val background = when {
        selected -> colors.primaryContainer
        tone == KeyTone.DIGIT -> colors.surface
        tone == KeyTone.ACTION || tone == KeyTone.TAB -> colors.surfaceVariant.copy(alpha = .55f)
        else -> colors.surfaceVariant.copy(alpha = .9f)
    }
    Box(contentAlignment = Alignment.Center, modifier = Modifier
        .weight(1f)
        .widthIn(min = 24.dp)
        .height(if (tone == KeyTone.TAB) 34.dp else 42.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(background)
        .indication(interaction, ripple())
        .testTag(tag)
        .semantics {
            role = Role.Button
            description?.let { contentDescription = it }
            if (tone == KeyTone.TAB) this.selected = selected
            onClick { onKey(); true }
        }
        .pointerInput(repeat) {
            detectTapGestures(onPress = { offset ->
                val press = PressInteraction.Press(offset)
                interaction.emit(press)
                var fired = 0
                val repeater = if (repeat) scope.launch { delay(400); while (true) { currentOnKey(); fired++; delay(60) } } else null
                val released = tryAwaitRelease()
                repeater?.cancel()
                interaction.emit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                if (released && fired == 0) currentOnKey()
            })
        }) {
        Text(label, fontSize = if (label.length > 4) 13.sp else 17.sp, fontFamily = FontFamily.Serif,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal, maxLines = 1,
            color = if (selected) colors.onPrimaryContainer else colors.onSurface)
    }
}
