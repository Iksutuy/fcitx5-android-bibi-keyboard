/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.alpha
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.wrapContent
import splitties.views.setPaddingDp

/** 面板条目内容摘要最多显示的行数；同时作为 [PhraseEntryUi] 摘要 TextView 的 `maxLines`。 */
const val PHRASE_SUMMARY_MAX_LINES: Int = 4

/** 面板条目内容摘要每行最多保留的 Unicode 码点数，避免把 8192 字符的长内容整段交给 TextView。 */
const val PHRASE_SUMMARY_MAX_CHARS_PER_LINE: Int = 128

/**
 * 生成常用语内容摘要：最多保留 [maxLines] 行、每行最多 [maxCharsPerLine] 个 Unicode 码点。
 *
 * 纯函数，保留原文中的空行与行尾换行语义；不 trim、不修改内容本身，只做展示截断，
 * 返回值绝不用于持久化或提交。按 Unicode 码点截断，不会拆开代理对（emoji、部分生僻字等）。
 *
 * @param content 原始常用语内容（可能包含换行）。
 * @param maxLines 最多保留的行数，必须大于 0。
 * @param maxCharsPerLine 每行最多保留的 Unicode 码点数，必须大于 0。
 * @return 用于展示的摘要文本；[content] 为空时返回空串。
 * @throws IllegalArgumentException 行数或每行码点上限非正时抛出。
 */
fun summarizePhraseContent(
    content: String,
    maxLines: Int = PHRASE_SUMMARY_MAX_LINES,
    maxCharsPerLine: Int = PHRASE_SUMMARY_MAX_CHARS_PER_LINE,
): String {
    require(maxLines > 0) { "maxLines must be positive" }
    require(maxCharsPerLine > 0) { "maxCharsPerLine must be positive" }
    if (content.isEmpty()) return ""
    val builder = StringBuilder()
    var lineStart = 0
    var emittedLines = 0
    while (lineStart <= content.length && emittedLines < maxLines) {
        val newline = content.indexOf('\n', lineStart)
        val lineEnd = if (newline < 0) content.length else newline
        if (emittedLines > 0) builder.append('\n')
        builder.append(takeCodePointPrefix(content, lineStart, lineEnd, maxCharsPerLine))
        emittedLines++
        if (newline < 0) break
        lineStart = newline + 1
    }
    return builder.toString()
}

/**
 * 取 [text] 中 `[start, end)` 区间的前 [maxCodePoints] 个 Unicode 码点，不拆分代理对。
 *
 * @param text 源文本。
 * @param start 行起点（含，UTF-16 索引）。
 * @param end 行终点（不含，UTF-16 索引）。
 * @param maxCodePoints 最多保留的码点数，必须大于 0。
 * @return 截断后的行文本；码点数不超过上限时返回原行。
 */
private fun takeCodePointPrefix(
    text: String,
    start: Int,
    end: Int,
    maxCodePoints: Int,
): String {
    var index = start
    var codePointCount = 0
    while (index < end && codePointCount < maxCodePoints) {
        val codePoint = text.codePointAt(index)
        index += Character.charCount(codePoint)
        codePointCount++
    }
    return text.substring(start, minOf(index, end))
}

/**
 * 常用语面板的单列条目视图：标题 + 内容摘要。
 *
 * 背景色、圆角与按压反馈沿用主题的条目样式模式（与剪贴板条目视觉一致，但独立实现，
 * 不依赖剪贴板数据层）。条目只负责展示，点击行为由 [PhraseAdapter] 回调给
 * `PhraseWindow.onFill`，本视图不持有任何常用语数据源。
 *
 * @param ctx 上下文。
 * @param theme 当前主题；所有颜色取自主题，不硬编码。
 */
class PhraseEntryUi(override val ctx: Context, private val theme: Theme) : Ui {

    companion object {
        /** 标题文字大小（sp）。 */
        private const val TITLE_TEXT_SIZE_SP = 14f

        /** 内容摘要文字大小（sp）。 */
        private const val SUMMARY_TEXT_SIZE_SP = 13f

        /** 内容摘要相对标题的透明度，形成主次层级。 */
        private const val SUMMARY_ALPHA = 0.75f

        /** 条目圆角（dp）。 */
        private const val CORNER_RADIUS_DP = 8

        /** 条目水平内边距（dp）。 */
        private const val PADDING_HORIZONTAL_DP = 10

        /** 条目垂直内边距（dp）。 */
        private const val PADDING_VERTICAL_DP = 8

        /** 标题与摘要间距（dp）。 */
        private const val TITLE_SUMMARY_GAP_DP = 2
    }

    /** 条目标题：单行、加粗、超长省略。 */
    val titleView = textView {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        textSize = TITLE_TEXT_SIZE_SP
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.keyTextColor)
    }

    /** 条目内容摘要：最多 [PHRASE_SUMMARY_MAX_LINES] 行、超长省略。 */
    val summaryView = textView {
        maxLines = PHRASE_SUMMARY_MAX_LINES
        ellipsize = TextUtils.TruncateAt.END
        textSize = SUMMARY_TEXT_SIZE_SP
        setTextColor(theme.keyTextColor.alpha(SUMMARY_ALPHA))
    }

    /** 标题 + 摘要的垂直内容容器。 */
    private val content = verticalLayout {
        setPaddingDp(PADDING_HORIZONTAL_DP, PADDING_VERTICAL_DP, PADDING_HORIZONTAL_DP, PADDING_VERTICAL_DP)
        add(titleView, lParams(matchParent, wrapContent))
        add(summaryView, lParams(matchParent, wrapContent) {
            topMargin = dp(TITLE_SUMMARY_GAP_DP)
        })
    }

    /** 条目根视图：主题背景 + 圆角 + 按压水波纹，点击由适配器绑定。 */
    override val root = CustomGestureView(ctx).apply {
        isClickable = true
        val radiusPx = ctx.dp(CORNER_RADIUS_DP).toFloat()
        foreground = RippleDrawable(
            ColorStateList.valueOf(theme.keyPressHighlightColor),
            null,
            GradientDrawable().apply {
                cornerRadius = radiusPx
                setColor(Color.WHITE)
            }
        )
        background = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(theme.clipboardEntryColor)
        }
        add(content, lParams(matchParent, wrapContent))
    }

    /**
     * 更新条目展示内容。
     *
     * @param title 条目标题（明文）。
     * @param summary 已由 [summarizePhraseContent] 截断的内容摘要（明文）。
     */
    fun setEntry(title: String, summary: String) {
        titleView.text = title
        summaryView.text = summary
    }

    /**
     * 同步清空标题/摘要文本并移除点击回调，释放条目明文引用并防止旧点击闭包残留。
     *
     * 由 [PhraseAdapter] 在条目清空、ViewHolder 回收或适配器解绑时调用；重新绑定会重新设置
     * 文本与点击回调。必须在主线程调用。
     */
    fun clear() {
        titleView.text = ""
        summaryView.text = ""
        root.setOnClickListener(null)
        root.setOnLongClickListener(null)
    }
}
