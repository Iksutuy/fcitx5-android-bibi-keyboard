/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton

/**
 * 手写窗口视图组合：候选栏 + 模型/错误状态卡片 + 画布 + 操作按钮栏（撤销/清空/识别/返回键盘/
 * 关闭手写）。整体放在 [ScrollView] 中，窗口高度不足时可滚动；颜色、圆角、图标、文案全部来自
 * 主题/资源，不启动 Activity、不画黑色全屏背景。
 *
 * 只负责视图与状态渲染，不直接调用后端/服务；所有事件转发给 [Listener]（由 HandwritingWindow
 * 绑定 Controller/Service）。
 *
 * @param ctx 上下文（IME 主题上下文）。
 * @param theme 当前键盘主题。
 */
class HandwritingUi(
    override val ctx: Context,
    private val theme: Theme,
) : splitties.views.dsl.core.Ui {

    /** 手写 UI 事件监听器。 */
    interface Listener {
        /** 画布落笔。 */
        fun onStrokeStart(x: Float, y: Float, t: Long)

        /** 画布移动。 */
        fun onStrokeMove(x: Float, y: Float, t: Long)

        /** 画布抬手。 */
        fun onStrokeEnd()

        /** 画布取消手势。 */
        fun onStrokeCancel()

        /** 画布尺寸变化。 */
        fun onCanvasSizeChanged(width: Int, height: Int)

        /** 当前可绘制 stroke。 */
        fun strokes(): List<List<HandwritingInkPoint>>

        /** 撤销。 */
        fun onUndo()

        /** 清空。 */
        fun onClear()

        /** 显式识别。 */
        fun onRecognizeNow()

        /** 返回键盘（临时切回，不改 enabled）。 */
        fun onBackToKeyboard()

        /** 关闭手写（置 enabled=false）。 */
        fun onCloseHandwriting()

        /** 模型卡片下载/重试动作。 */
        fun onModelAction()

        /** 模型卡片下载中取消动作。 */
        fun onModelCancel()

        /** 模型卡片“仅 Wi-Fi 下载”开关变化。 */
        fun onWifiOnlyChanged(wifiOnly: Boolean)

        /** 候选被选中。 */
        fun onCandidateSelected(candidate: HandwritingCandidate)
    }

    /** 事件监听器；由 HandwritingWindow 注入。 */
    var listener: Listener? = null

    /** 屏幕密度。 */
    private val density: Float = ctx.resources.displayMetrics.density

    /** 主线程 Handler：用于临时错误提示自动消失。 */
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 临时错误自动隐藏任务。 */
    private val clearTransientErrorRunnable = Runnable { hideStatusCard() }

    /** 笔迹变化检测器：外部清空/提交后驱动 Canvas 重绘。 */
    private val inkRenderDetector = HandwritingInkRenderDetector()

    /** 避免程序化同步 CheckBox 时触发监听器。 */
    private var suppressWifiToggleCallback: Boolean = false

    /** 手写画布（背景为圆角主题色，笔迹色取主题）。 */
    val canvas = HandwritingCanvas(ctx, inkColor = theme.keyTextColor).apply {
        contentDescription = ctx.getString(R.string.handwriting_canvas_description)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(HandwritingCanvasMetrics.CANVAS_CORNER_RADIUS_DP).toFloat()
            setColor(theme.keyBackgroundColor)
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(HandwritingCanvasMetrics.CANVAS_HEIGHT_DP),
        ).apply {
            topMargin = dp(CANVAS_VERTICAL_MARGIN_DP)
            bottomMargin = dp(CANVAS_VERTICAL_MARGIN_DP)
        }
        listener = object : HandwritingCanvas.Listener {
            override fun onStrokeStart(x: Float, y: Float, t: Long) {
                this@HandwritingUi.listener?.onStrokeStart(x, y, t)
            }

            override fun onStrokeMove(x: Float, y: Float, t: Long) {
                this@HandwritingUi.listener?.onStrokeMove(x, y, t)
            }

            override fun onStrokeEnd() {
                this@HandwritingUi.listener?.onStrokeEnd()
            }

            override fun onStrokeCancel() {
                this@HandwritingUi.listener?.onStrokeCancel()
            }

            override fun onUndo() {
                this@HandwritingUi.listener?.onUndo()
            }

            override fun onClear() {
                this@HandwritingUi.listener?.onClear()
            }

            override fun onCanvasSizeChanged(width: Int, height: Int) {
                this@HandwritingUi.listener?.onCanvasSizeChanged(width, height)
            }

            override fun strokes(): List<List<HandwritingInkPoint>> =
                this@HandwritingUi.listener?.strokes() ?: emptyList()
        }
        isEnabled = false
    }

    /** 候选栏。 */
    val candidateBar = HandwritingCandidateBar(ctx, theme).apply {
        listener = object : HandwritingCandidateBar.Listener {
            override fun onCandidateSelected(candidate: HandwritingCandidate) {
                this@HandwritingUi.listener?.onCandidateSelected(candidate)
            }
        }
    }

    /** 状态/模型卡片中的主文案。 */
    private val statusText = TextView(ctx).apply {
        setTextColor(theme.keyTextColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, STATUS_TEXT_SIZE_SP)
        maxLines = HandwritingCanvasMetrics.STATUS_MAX_LINES
        includeFontPadding = false
    }

    /** 状态/模型卡片中的次要说明（如仅 Wi-Fi）。 */
    private val statusDetail = TextView(ctx).apply {
        setTextColor(theme.candidateLabelColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, STATUS_DETAIL_SIZE_SP)
        includeFontPadding = false
        visibility = View.GONE
    }

    /** 模型卡片主操作按钮（下载/重试/取消下载）；点击行为按当前卡片在 renderStatus 设置。 */
    private val modelActionButton = Button(ctx).apply {
        isAllCaps = false
        setTextColor(theme.keyTextColor)
        backgroundTintList = ColorStateList.valueOf(theme.clipboardEntryColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, ACTION_TEXT_SIZE_SP)
        includeFontPadding = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(ACTION_PADDING_HORIZONTAL_DP), 0, dp(ACTION_PADDING_HORIZONTAL_DP), 0)
        visibility = View.GONE
    }

    /** 模型卡片“仅 Wi-Fi 下载”开关（模型未下载/失败时可修改并持久化到 prefs）。 */
    private val wifiOnlyToggle = CheckBox(ctx).apply {
        setText(R.string.handwriting_model_download_wifi_only)
        setTextColor(theme.candidateLabelColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, STATUS_DETAIL_SIZE_SP)
        includeFontPadding = false
        buttonTintList = ColorStateList.valueOf(theme.keyTextColor)
        visibility = View.GONE
        setOnCheckedChangeListener { _, checked ->
            if (!suppressWifiToggleCallback) {
                if (checked) {
                    statusDetail.setText(R.string.handwriting_model_download_wifi_only)
                    statusDetail.visibility = View.VISIBLE
                } else {
                    statusDetail.visibility = View.GONE
                }
                this@HandwritingUi.listener?.onWifiOnlyChanged(checked)
            }
        }
    }

    /** 状态卡片容器（文案 + 操作按钮）。 */
    private val statusContainer = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setPadding(0, dp(STATUS_VERTICAL_PADDING_DP), 0, dp(STATUS_VERTICAL_PADDING_DP))
        addView(
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(statusText, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ))
                addView(statusDetail, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ))
                addView(wifiOnlyToggle, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(
            modelActionButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(HandwritingCanvasMetrics.ACTION_BAR_HEIGHT_DP),
            ).apply { marginStart = dp(STATUS_ACTION_GAP_DP) },
        )
    }

    /** 撤销按钮。 */
    private val undoButton = ToolButton(ctx, R.drawable.ic_baseline_undo_24, theme).apply {
        contentDescription = ctx.getString(R.string.undo)
        setOnClickListener { canvas.undo() }
        layoutParams = actionButtonParams()
    }

    /** 清空按钮。 */
    private val clearButton = ToolButton(ctx, R.drawable.ic_baseline_delete_24, theme).apply {
        contentDescription = ctx.getString(R.string.clear)
        setOnClickListener { canvas.clear() }
        layoutParams = actionButtonParams()
    }

    /** 显式识别按钮。 */
    private val recognizeButton = ToolButton(ctx, R.drawable.ic_baseline_check_24, theme).apply {
        contentDescription = ctx.getString(R.string.handwriting_recognize)
        setOnClickListener { this@HandwritingUi.listener?.onRecognizeNow() }
        layoutParams = actionButtonParams()
    }

    /** 返回键盘按钮（临时切回，不改 enabled）。 */
    private val backToKeyboardButton = ToolButton(ctx, R.drawable.ic_baseline_keyboard_24, theme).apply {
        contentDescription = ctx.getString(R.string.back_to_keyboard)
        setOnClickListener { this@HandwritingUi.listener?.onBackToKeyboard() }
        layoutParams = actionButtonParams()
    }

    /** 关闭手写按钮（置 enabled=false）。 */
    private val closeHandwritingButton = ToolButton(ctx, R.drawable.ic_baseline_close_24, theme).apply {
        contentDescription = ctx.getString(R.string.handwriting_close)
        setOnClickListener { this@HandwritingUi.listener?.onCloseHandwriting() }
        layoutParams = actionButtonParams()
    }

    /** 操作按钮行。 */
    private val actionRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(undoButton)
        addView(clearButton)
        addView(recognizeButton)
        addView(backToKeyboardButton)
        addView(closeHandwritingButton)
    }

    /** 内容列。 */
    private val content = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(candidateBar.root, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(HandwritingCanvasMetrics.CANDIDATE_HEIGHT_DP),
        ))
        addView(statusContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        addView(canvas)
        addView(actionRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(HandwritingCanvasMetrics.ACTION_BAR_HEIGHT_DP),
        ))
    }

    override val root: ScrollView = ScrollView(ctx).apply {
        setBackgroundColor(theme.keyboardColor)
        setFillViewport(true)
        setPadding(dp(CONTENT_HORIZONTAL_PADDING_DP), 0, dp(CONTENT_HORIZONTAL_PADDING_DP), 0)
        addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }

    /**
     * 渲染手写状态、模型状态与隐私/插件可用性。
     *
     * @param state 当前手写状态机状态。
     * @param modelState 当前模型状态（非 READY 时显示模型卡片）。
     * @param wifiOnly 当前是否仅 Wi-Fi 下载（展示条件说明）。
     * @param sensitive 是否敏感输入（防御性显示敏感提示并禁用画布）。
     * @param pluginUnavailable 插件后端初始化失败时显示安装/启用提示。
     */
    fun render(
        state: HandwritingState,
        modelState: HandwritingModelState,
        wifiOnly: Boolean,
        sensitive: Boolean,
        pluginUnavailable: Boolean = false,
    ) {
        mainHandler.removeCallbacks(clearTransientErrorRunnable)
        val strokes = this@HandwritingUi.listener?.strokes() ?: emptyList()
        val hasInk = strokes.any { it.isNotEmpty() }
        val pluginErrorState = state is HandwritingState.Error &&
            (state.error == HandwritingError.PLUGIN_UNAVAILABLE ||
                state.error == HandwritingError.UNSUPPORTED)
        val unavailableModel = modelState == HandwritingModelState.UNSUPPORTED ||
            modelState == HandwritingModelState.GMS_UNAVAILABLE
        val interactive = !sensitive && !pluginUnavailable && !pluginErrorState && !unavailableModel
        canvas.isEnabled = interactive
        val inkButtonsEnabled = interactive && hasInk
        undoButton.setEnabledWithAlpha(inkButtonsEnabled)
        clearButton.setEnabledWithAlpha(inkButtonsEnabled)
        recognizeButton.setEnabledWithAlpha(
            inkButtonsEnabled && modelState == HandwritingModelState.READY,
        )
        backToKeyboardButton.setEnabledWithAlpha(true)
        closeHandwritingButton.setEnabledWithAlpha(true)

        if (state is HandwritingState.Candidates && interactive) {
            candidateBar.setCandidates(state.candidates)
        } else {
            candidateBar.clear()
        }

        val tokens = strokes.map { it as Any }
        val counts = IntArray(strokes.size) { strokes[it].size }
        if (inkRenderDetector.hasInkChanged(tokens, counts)) {
            canvas.invalidateInk()
        }

        val spec = HandwritingStatusResolver.resolve(
            state = state,
            modelState = modelState,
            wifiOnly = wifiOnly,
            hasInk = hasInk,
            sensitive = sensitive,
            pluginUnavailable = pluginUnavailable,
        )
        renderStatus(spec, wifiOnly)
    }

    /** 插件后端初始化失败：显示安装/启用插件提示并禁用画布。 */
    fun renderPluginUnavailable() {
        render(
            state = HandwritingState.Idle,
            modelState = HandwritingModelState.GMS_UNAVAILABLE,
            wifiOnly = false,
            sensitive = false,
            pluginUnavailable = true,
        )
    }

    /** 防御性敏感提示：敏感字段不应进入手写窗口，如中途变化则立即禁用。 */
    fun renderSensitiveUnavailable() {
        render(
            state = HandwritingState.Idle,
            modelState = HandwritingModelState.READY,
            wifiOnly = false,
            sensitive = true,
        )
    }

    /** 提交候选失败时临时显示错误文案（保留候选/笔迹）；超过超时时间自动隐藏。 */
    fun showTransientError(textRes: Int) {
        mainHandler.removeCallbacks(clearTransientErrorRunnable)
        statusContainer.visibility = View.VISIBLE
        statusText.setText(textRes)
        statusText.setTextColor(theme.accentKeyBackgroundColor)
        statusDetail.visibility = View.GONE
        modelActionButton.visibility = View.GONE
        wifiOnlyToggle.visibility = View.GONE
        mainHandler.postDelayed(
            clearTransientErrorRunnable,
            HandwritingCanvasMetrics.TRANSIENT_ERROR_TIMEOUT_MS,
        )
    }

    /** 窗口释放/隐藏时清理视觉效果与按钮状态，不回调 Listener。 */
    fun resetVisuals() {
        mainHandler.removeCallbacks(clearTransientErrorRunnable)
        candidateBar.clear()
        hideStatusCard()
        canvas.clearVisuals()
        inkRenderDetector.reset()
        canvas.isEnabled = false
        undoButton.setEnabledWithAlpha(false)
        clearButton.setEnabledWithAlpha(false)
        recognizeButton.setEnabledWithAlpha(false)
        backToKeyboardButton.setEnabledWithAlpha(true)
        closeHandwritingButton.setEnabledWithAlpha(true)
    }

    /** 隐藏状态卡片并重置所有状态卡片子视图。 */
    private fun hideStatusCard() {
        statusContainer.visibility = View.GONE
        statusText.text = ""
        statusDetail.visibility = View.GONE
        modelActionButton.visibility = View.GONE
        wifiOnlyToggle.visibility = View.GONE
    }

    /** 将 [HandwritingStatusSpec] 应用到视图。 */
    private fun renderStatus(spec: HandwritingStatusSpec?, wifiOnly: Boolean) {
        if (spec == null) {
            hideStatusCard()
            return
        }
        statusContainer.visibility = View.VISIBLE
        statusText.setText(spec.textRes)
        statusText.setTextColor(
            if (spec.error) theme.accentKeyBackgroundColor else theme.keyTextColor,
        )
        if (spec.detailRes != null) {
            statusDetail.setText(spec.detailRes)
            statusDetail.visibility = View.VISIBLE
        } else {
            statusDetail.visibility = View.GONE
        }
        val showWifiToggle = spec.actionRes == R.string.handwriting_model_download ||
            spec.actionRes == R.string.handwriting_model_retry
        if (showWifiToggle) {
            suppressWifiToggleCallback = true
            wifiOnlyToggle.isChecked = wifiOnly
            suppressWifiToggleCallback = false
            wifiOnlyToggle.visibility = View.VISIBLE
        } else {
            wifiOnlyToggle.visibility = View.GONE
        }
        val actionRes = spec.actionRes
        if (actionRes != null) {
            modelActionButton.setText(actionRes)
            modelActionButton.visibility = View.VISIBLE
            if (spec.actionIsCancel) {
                modelActionButton.setOnClickListener {
                    this@HandwritingUi.listener?.onModelCancel()
                }
            } else {
                modelActionButton.setOnClickListener {
                    this@HandwritingUi.listener?.onModelAction()
                }
            }
        } else {
            modelActionButton.visibility = View.GONE
        }
    }

    /** 设置按钮可用态并同步透明度。 */
    private fun ToolButton.setEnabledWithAlpha(enabled: Boolean) {
        isEnabled = enabled
        alpha = if (enabled) 1f else HandwritingCanvasMetrics.DISABLED_ALPHA
    }

    /** 操作按钮等宽布局参数。 */
    private fun actionButtonParams(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        0,
        ViewGroup.LayoutParams.MATCH_PARENT,
        1f,
    )

    /** dp 转像素。 */
    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        /** 状态主文案字号（sp）。 */
        private const val STATUS_TEXT_SIZE_SP = 14f

        /** 状态次要文案字号（sp）。 */
        private const val STATUS_DETAIL_SIZE_SP = 12f

        /** 模型操作按钮文案字号（sp）。 */
        private const val ACTION_TEXT_SIZE_SP = 14f

        /** 内容左右内边距（dp）。 */
        private const val CONTENT_HORIZONTAL_PADDING_DP = 8

        /** 画布上下间距（dp）。 */
        private const val CANVAS_VERTICAL_MARGIN_DP = 4

        /** 状态卡片上下内边距（dp）。 */
        private const val STATUS_VERTICAL_PADDING_DP = 6

        /** 状态卡片与操作按钮间距（dp）。 */
        private const val STATUS_ACTION_GAP_DP = 8

        /** 模型操作按钮左右内边距（dp）。 */
        private const val ACTION_PADDING_HORIZONTAL_DP = 12
    }
}
