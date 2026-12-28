/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.data.theme.Theme

/**
 * 手写候选栏：横向可滚动候选列表，点击候选交给 [Listener] 提交；候选文本只来自识别结果，
 * 不写日志/偏好/剪贴板。
 *
 * 所有颜色来自当前键盘 [Theme]；高度、字号与间距为显式常量。
 *
 * @param ctx 上下文。
 * @param theme 当前键盘主题。
 */
class HandwritingCandidateBar(
    private val ctx: Context,
    private val theme: Theme,
) {
    /** 候选点击回调。 */
    interface Listener {
        /**
         * 用户点击候选。
         *
         * @param candidate 选中的候选。
         */
        fun onCandidateSelected(candidate: HandwritingCandidate)
    }

    /** 候选点击监听器；由 HandwritingUi/Window 注入。 */
    var listener: Listener? = null

    /** 屏幕密度，用于 dp 换算。 */
    private val density: Float = ctx.resources.displayMetrics.density

    /** 候选按钮容器。 */
    private val container = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /** 根视图：横向滚动容器。 */
    val root: HorizontalScrollView = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        contentDescription = ctx.getString(R.string.handwriting_candidate_bar_description)
        addView(container, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
        visibility = View.GONE
    }

    /**
     * 更新候选列表；空列表隐藏候选栏。
     *
     * @param candidates 识别候选（非空文本，保持后端顺序）。
     */
    fun setCandidates(candidates: List<HandwritingCandidate>) {
        container.removeAllViews()
        if (candidates.isEmpty()) {
            root.visibility = View.GONE
            return
        }
        root.visibility = View.VISIBLE
        candidates.forEach { candidate ->
            container.addView(createCandidateButton(candidate))
        }
    }

    /** 清空并隐藏候选栏。 */
    fun clear() {
        container.removeAllViews()
        root.visibility = View.GONE
    }

    /** 创建单个候选按钮；颜色取自主题、圆角/间距来自常量。 */
    private fun createCandidateButton(candidate: HandwritingCandidate): Button {
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(HandwritingCanvasMetrics.CANDIDATE_HEIGHT_DP),
        ).apply {
            marginEnd = dp(CANDIDATE_GAP_DP)
        }
        return Button(ctx).apply {
            isAllCaps = false
            text = candidate.text
            contentDescription = candidate.text
            setTextColor(theme.candidateTextColor)
            backgroundTintList = ColorStateList.valueOf(theme.keyBackgroundColor)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, CANDIDATE_TEXT_SIZE_SP)
            includeFontPadding = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(CANDIDATE_PADDING_HORIZONTAL_DP), 0, dp(CANDIDATE_PADDING_HORIZONTAL_DP), 0)
            layoutParams = params
            setOnClickListener { listener?.onCandidateSelected(candidate) }
        }
    }

    /** dp 转像素。 */
    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        /** 候选字号（sp）。 */
        private const val CANDIDATE_TEXT_SIZE_SP = 18f

        /** 候选按钮左右内边距（dp）。 */
        private const val CANDIDATE_PADDING_HORIZONTAL_DP = 12

        /** 候选按钮间距（dp）。 */
        private const val CANDIDATE_GAP_DP = 8
    }
}
