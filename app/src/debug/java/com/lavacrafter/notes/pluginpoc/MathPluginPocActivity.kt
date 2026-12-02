// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.graphics.*
import android.os.Bundle
import android.os.Process
import android.text.Editable
import android.text.TextWatcher
import android.text.InputFilter
import android.text.InputType
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lavacrafter.plugin.math.MathProtocol
import com.lavacrafter.notes.math.MathWidgetRenderer
import java.util.Locale
import kotlinx.coroutines.launch
import kotlin.math.min

class MathPluginPocActivity : ComponentActivity() {
    val model: MathPluginPocViewModel by viewModels()
    private lateinit var status: TextView
    private lateinit var formula: EditText
    private lateinit var graph: PlotView
    private var rendering = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(240, 245, 252))
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                view.setPadding(dp(12) + bars.left, bars.top, dp(12) + bars.right, bars.bottom)
                insets
            }
        }
        status = TextView(this).apply { contentDescription = "host-status"; textSize = 12f }
        root.addView(status)
        formula = EditText(this).apply {
            contentDescription = "formula-input"; hint = "公式 y = f(x)"
            setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(128))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ ->
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0); true
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!rendering) model.changeExpression(s.toString())
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        root.addView(formula)
        val exact = TextView(this).apply { contentDescription = "exact-result"; textSize = 15f; setTextIsSelectable(true) }
        root.addView(exact)
        root.addView(TextView(this).apply { text = "整数与分数按精确值计算；小数输入按近似值计算"; textSize = 11f })
        val buttons = GridLayout(this).apply { columnCount = 3 }
        fun button(text: String, action: () -> Unit): Button = Button(this).also {
            it.text = text; it.setOnClickListener { action() }; buttons.addView(it)
        }
        val save = button("保存到宿主") { model.save() }
        button("重连") { model.reconnect() }
        button("显示/隐藏") { model.toggleGraph() }
        button("宽度") { model.toggleWidth() }
        button("关闭") { model.save(close = true) }
        button("导出 PDF/预览") { model.export() }
        val tools = LinearLayout(this).apply { visibility = View.GONE }
        button("工具") { tools.visibility = if (tools.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        for (value in listOf("sin(x)", "x*x-2", "cos(x)", "收起工具")) {
            tools.addView(Button(this).apply { text = value; isAllCaps = false; setOnClickListener {
                if (value != "收起工具") model.changeExpression(value)
                tools.visibility = View.GONE
            } })
        }
        root.addView(buttons)
        root.addView(tools)
        val point = TextView(this).apply { contentDescription = "point-state" }
        root.addView(point)
        graph = PlotView().apply { contentDescription = "math-graph" }
        root.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        model.start(intent.getIntExtra("protocolMajor", MathProtocol.MAJOR))
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect {
                    status.text = "${it.status} · revision ${it.revision} · ${if (it.dirty) "未保存" else "源未修改"}\n宿主 PID ${Process.myPid()} · 插件 PID ${it.pluginPid} · 计算 ${it.evaluationCount}\n缓存 ${it.cacheHits}/${it.cacheEntries} · ${if (it.stale) "旧结果" else "当前结果"}"
                    exact.text = it.document.calculation?.let { result ->
                        "${if (it.exactStale) "旧结果 · " else ""}${com.lavacrafter.notes.math.MathRenderText.of(this@MathPluginPocActivity).status(result.status)}：${result.value?.plainText().orEmpty()}" +
                            (result.approximation?.let { value -> "\n近似 ≈ $value" } ?: "")
                    } ?: if (it.exactComputing) "正在计算精确结果" else "暂无精确结果"
                    formula.isEnabled = it.hasDocument
                    rendering = true
                    if (formula.text.toString() != it.document.expression) {
                        formula.setText(it.document.expression); formula.setSelection(formula.length())
                    }
                    rendering = false
                    save.isEnabled = it.hasDocument && !it.saving
                    point.text = String.format(Locale.US, "点 (%.2f, %.2f) · %s", it.document.pointX, it.document.pointY, it.lastInput)
                    graph.visibility = if (it.document.graphVisible) View.VISIBLE else View.GONE
                    val graphWidth = if (it.document.narrow) dp(250) else LinearLayout.LayoutParams.MATCH_PARENT
                    if (graph.layoutParams.width != graphWidth)
                        graph.layoutParams = graph.layoutParams.apply { width = graphWidth }
                    graph.state = it
                    graph.invalidate()
                    if (it.closed) finish()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this) {
            if (ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
                WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            } else model.save(close = true)
        }
    }

    private inner class PlotView : View(this@MathPluginPocActivity) {
        var state = PocHostState()
        private val renderer = MathWidgetRenderer()
        private var dragging = false
        private val scale get() = min(width / 10f, height / 6f).coerceAtLeast(1f)
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (w > 0 && h > 0) model.viewport(-w / (2.0 * scale), w / (2.0 * scale),
                -h / (2.0 * scale), h / (2.0 * scale), w)
        }
        override fun onDraw(canvas: Canvas) {
            val widget = PocRenderScene.plot(state, RectF(0f, 0f, width.toFloat(), height.toFloat()),
                RectF(-width / (2f * scale), -height / (2f * scale), width / (2f * scale), height / (2f * scale)))
            renderer.computedContent = mapOf(widget.id to PocRenderScene.content(state))
            renderer.drawBody(canvas, widget, 1f)
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!state.hasDocument) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val x = width / 2f + state.document.pointX.toFloat() * scale
                    val y = height / 2f - state.document.pointY.toFloat() * scale
                    dragging = kotlin.math.hypot(event.x - x, event.y - y) < dp(40)
                    if (dragging) parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> if (dragging) {
                    model.movePoint((event.x - width / 2f) / scale.toDouble(),
                        (height / 2f - event.y) / scale.toDouble(),
                        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) "Stylus" else "Touch")
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; parent.requestDisallowInterceptTouchEvent(false) }
            }
            return dragging || event.actionMasked == MotionEvent.ACTION_UP
        }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
