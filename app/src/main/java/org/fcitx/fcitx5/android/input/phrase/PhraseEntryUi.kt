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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.alpha
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.wrapContent
import splitties.views.setPaddingDp

/**
 * 旧多行摘要（[summarizePhraseContent]）的默认行数，保留给兼容调用与既有单测；
 * 面板条目折叠态现已改用单行 [PhraseContentPreview]，不再读取本常量。
 */
const val PHRASE_SUMMARY_MAX_LINES: Int = 4

/** 面板条目内容摘要每行最多保留的 Unicode 码点数，避免把 8192 字符的长内容整段交给 TextView。 */
const val PHRASE_SUMMARY_MAX_CHARS_PER_LINE: Int = 128

/**
 * 生成常用语内容摘要：最多保留 [maxLines] 行、每行最多 [maxCharsPerLine] 个 Unicode 码点。
 *
 * 兼容旧调用与既有单测；面板/管理/搜索条目现统一使用单行、含加密遮罩的
 * [PhraseContentPreview]。本函数仍为纯函数，保留原文中的空行与行尾换行语义，不用于持久化。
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

        /** 折叠态条目固定高度（dp）：由 [bind] 显式写入 LayoutParams.height，避免字体/空内容导致高低差。 */
        private const val COLLAPSED_MIN_HEIGHT_DP = 56

        /** 折叠态标题/摘要最大行数：统一单行省略，避免长内容撑高卡片。 */
        private const val COLLAPSED_MAX_LINES = 1

        /** 展开态操作按钮文字大小（sp）。 */
        private const val ACTION_TEXT_SIZE_SP = 12f

        /** 展开态操作按钮水平内边距（dp）。 */
        private const val ACTION_HORIZONTAL_PADDING_DP = 8

        /** 展开态操作按钮垂直内边距（dp）。 */
        private const val ACTION_VERTICAL_PADDING_DP = 8

        /** 展开态操作按钮最小触控高度（dp）：满足 48dp 可点区域要求。 */
        private const val ACTION_MIN_HEIGHT_DP = 48

        /** 展开态操作按钮圆角（dp）。 */
        private const val ACTION_CORNER_RADIUS_DP = 6

        /** 展开态操作按钮间距（dp）。 */
        private const val ACTION_BUTTON_GAP_DP = 6

        /** 展开态操作行与摘要的间距（dp）。 */
        private const val ACTION_ROW_TOP_MARGIN_DP = 6
    }

    /** 条目标题：折叠态单行加粗省略，展开态显示完整标题；预留 1 行最小高度保证空标题/大字体一致。 */
    val titleView = textView {
        minLines = COLLAPSED_MAX_LINES
        maxLines = COLLAPSED_MAX_LINES
        ellipsize = TextUtils.TruncateAt.END
        textSize = TITLE_TEXT_SIZE_SP
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.keyTextColor)
    }

    /** 条目内容摘要：折叠态固定单行省略（[COLLAPSED_MAX_LINES]），展开态由 [bind] 放开完整显示。 */
    val summaryView = textView {
        maxLines = COLLAPSED_MAX_LINES
        minLines = COLLAPSED_MAX_LINES
        ellipsize = TextUtils.TruncateAt.END
        textSize = SUMMARY_TEXT_SIZE_SP
        setTextColor(theme.keyTextColor.alpha(SUMMARY_ALPHA))
    }

    /** 展开态操作按钮：编辑（保留原编辑页接线，不丢失编辑能力）。 */
    private val editButton =
        actionButton(R.string.phrase_edit, theme.keyBackgroundColor, theme.keyTextColor)

    /** 展开态操作按钮：删除（保留原删除二次确认接线）。 */
    private val deleteButton =
        actionButton(R.string.phrase_delete, theme.accentKeyBackgroundColor, theme.accentKeyTextColor)

    /** 展开态操作按钮：收起当前展开条目。 */
    private val collapseButton =
        actionButton(R.string.phrase_collapse, theme.keyBackgroundColor, theme.keyTextColor)

    /** 展开态操作行：仅展开时可见，点击按钮不触发条目填充。 */
    private val actionRow = horizontalLayout {
        gravity = Gravity.END
        visibility = View.GONE
        add(editButton, lParams(wrapContent, wrapContent))
        add(deleteButton, lParams(wrapContent, wrapContent) {
            marginStart = dp(ACTION_BUTTON_GAP_DP)
        })
        add(collapseButton, lParams(wrapContent, wrapContent) {
            marginStart = dp(ACTION_BUTTON_GAP_DP)
        })
    }

    /** 标题 + 摘要 + 展开操作的垂直内容容器。 */
    private val content = verticalLayout {
        setPaddingDp(PADDING_HORIZONTAL_DP, PADDING_VERTICAL_DP, PADDING_HORIZONTAL_DP, PADDING_VERTICAL_DP)
        add(titleView, lParams(matchParent, wrapContent))
        add(summaryView, lParams(matchParent, wrapContent) {
            topMargin = dp(TITLE_SUMMARY_GAP_DP)
        })
        add(actionRow, lParams(matchParent, wrapContent) {
            topMargin = dp(ACTION_ROW_TOP_MARGIN_DP)
        })
    }

    /**
     * 条目根视图：主题背景 + 圆角 + 按压水波纹，折叠态最小高度固定以统一条目尺寸；
     * 点击/长按由适配器绑定。
     */
    override val root = CustomGestureView(ctx).apply {
        isClickable = true
        minimumHeight = ctx.dp(COLLAPSED_MIN_HEIGHT_DP)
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
     * 创建展开态操作按钮：主题色圆角文字按钮，点击区域留足内边距。
     *
     * @param textRes 按钮文案资源。
     * @param backgroundColor 背景色（来自主题）。
     * @param foreground 文字色（来自主题）。
     * @return 可点击按钮视图。
     */
    private fun actionButton(@StringRes textRes: Int, backgroundColor: Int, foreground: Int): TextView =
        textView {
            text = ctx.getString(textRes)
            setTextColor(foreground)
            textSize = ACTION_TEXT_SIZE_SP
            isClickable = true
            isFocusable = true
            gravity = Gravity.CENTER
            minimumHeight = ctx.dp(ACTION_MIN_HEIGHT_DP)
            setPaddingDp(
                ACTION_HORIZONTAL_PADDING_DP,
                ACTION_VERTICAL_PADDING_DP,
                ACTION_HORIZONTAL_PADDING_DP,
                ACTION_VERTICAL_PADDING_DP,
            )
            this.background = GradientDrawable().apply {
                cornerRadius = ctx.dp(ACTION_CORNER_RADIUS_DP).toFloat()
                setColor(backgroundColor)
            }
        }

    /**
     * 绑定条目展示状态：折叠/展开切换单行与全文，并由加密折叠态设置无障碍“内容已隐藏”说明。
     *
     * @param title 条目标题（明文）。
     * @param summary 已由 [PhraseContentPreview] 生成的折叠摘要或展开全文（明文）。
     * @param expanded 是否处于长按展开态。
     * @param encryptedContentHidden 是否为加密分组折叠态（仅设置 contentDescription，不改变文本）。
     */
    fun bind(title: String, summary: String, expanded: Boolean, encryptedContentHidden: Boolean) {
        titleView.text = title
        summaryView.text = summary
        titleView.minLines = COLLAPSED_MAX_LINES
        titleView.maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_MAX_LINES
        titleView.ellipsize = if (expanded) null else TextUtils.TruncateAt.END
        summaryView.maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_MAX_LINES
        summaryView.ellipsize = if (expanded) null else TextUtils.TruncateAt.END
        val collapsedHeight = collapsedHeightPx()
        root.minimumHeight = if (expanded) 0 else collapsedHeight
        val params = root.layoutParams ?: ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        params.height = if (expanded) ViewGroup.LayoutParams.WRAP_CONTENT else collapsedHeight
        root.layoutParams = params
        summaryView.contentDescription = if (!expanded && encryptedContentHidden) {
            ctx.getString(R.string.phrase_encrypted_content_hidden)
        } else {
            null
        }
        actionRow.visibility = if (expanded) View.VISIBLE else View.GONE
    }

    /**
     * 计算折叠态高度：至少 56dp，并按系统 fontScale 等比放大，避免大字体时固定高度裁切文字；
     * 同一 fontScale 下所有条目高度一致（空标题/空内容也不塌陷）。
     *
     * @return 折叠态高度（像素）。
     */
    private fun collapsedHeightPx(): Int {
        val base = ctx.dp(COLLAPSED_MIN_HEIGHT_DP)
        val fontScale = ctx.resources.configuration.fontScale
        return maxOf(base, (base * fontScale).toInt())
    }

    /**
     * 兼容旧调用：按折叠态绑定普通摘要。
     *
     * @param title 条目标题（明文）。
     * @param summary 已截断的内容摘要（明文）。
     */
    fun setEntry(title: String, summary: String) {
        bind(title, summary, expanded = false, encryptedContentHidden = false)
    }

    /**
     * 绑定展开态编辑/删除/收起操作；收起回调由适配器在点击条目主体或操作按钮时调用。
     *
     * @param onEdit 编辑按钮回调。
     * @param onDelete 删除按钮回调。
     * @param onCollapse 收起按钮/展开态条目点击回调。
     */
    fun setActionListeners(onEdit: () -> Unit, onDelete: () -> Unit, onCollapse: () -> Unit) {
        editButton.setOnClickListener { onEdit() }
        deleteButton.setOnClickListener { onDelete() }
        collapseButton.setOnClickListener { onCollapse() }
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
        summaryView.contentDescription = null
        actionRow.visibility = View.GONE
        editButton.setOnClickListener(null)
        deleteButton.setOnClickListener(null)
        collapseButton.setOnClickListener(null)
        root.setOnClickListener(null)
        root.setOnLongClickListener(null)
    }
}
