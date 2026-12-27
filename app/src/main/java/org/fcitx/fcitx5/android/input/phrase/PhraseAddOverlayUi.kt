/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.phrase.PhraseDialogPalette
import org.fcitx.fcitx5.android.ui.phrase.PhraseDialogStyle
import org.fcitx.fcitx5.android.ui.phrase.PhraseErrorMessages
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui

/**
 * IME 窗口内的新增常用语卡片（自包含视图，不启动 Activity/Dialog，不依赖系统 EditText）。
 *
 * 卡片由 `InputView` 挂载在 Fcitx 键盘上方；输入文本全部来自 [PhraseAddOverlayInput] 拦截的
 * Fcitx committed text（支持拼音候选、中文、emoji），本 UI 只渲染草稿并转发点击：
 * - 标题/内容为只读 `TextView`，聚焦字段用强调色描边并在末尾显示主题色光标；点击切换焦点；
 * - 分组为横向可滚动的主题化 chip 行，点击切换保存目标分组（不关闭浮层、不丢草稿）；切换到
 *   未解锁的加密组时显示错误与“去解锁”操作；
 * - 保存/取消按钮、错误文案（资源化，不展示异常 message/用户输入）；保存中禁用按钮并显示
 *   “保存中…”；preedit 未提交时提示先完成或清空输入；
 * - 卡片根容器限制最大高度并支持纵向滚动，避免小屏/横屏时卡片+键盘超出屏幕；
 * - 所有颜色/圆角/描边来自当前键盘 [Theme] 经 [PhraseDialogStyle.palette] 映射；不硬编码色值。
 *
 * 不包含任何明文持久化：草稿只保存在调用方 [PhraseAddOverlayController]/[PhraseAddDraftModel]
 * 的内存中；[clearSensitive] 在关闭/锁定/生命周期清理时清空视图文本。
 *
 * @param ctx 上下文（IME Service）。
 * @param theme 当前键盘主题。
 */
class PhraseAddOverlayUi(
    override val ctx: Context,
    private val theme: Theme,
) : Ui {

    /** 浮层交互回调；由宿主（`InputView`）注入真实实现。 */
    interface Listener {
        /** 点击标题/内容字段切换聚焦。 */
        fun onFieldClicked(field: PhraseAddField)

        /** 点击分组 chip 切换目标分组。 */
        fun onGroupClicked(groupId: Long)

        /** 点击错误行的“去解锁”操作（目标加密组未解锁）。 */
        fun onUnlockClicked()

        /** 点击保存。 */
        fun onSaveClicked()

        /** 点击取消。 */
        fun onCancelClicked()
    }

    private companion object {
        /** 卡片与键盘区域左右边缘的间距（dp）。 */
        const val CARD_MARGIN_HORIZONTAL_DP = 8

        /** 卡片与工具栏/键盘的上下间距（dp）。 */
        const val CARD_MARGIN_VERTICAL_DP = 6

        /** 卡片内边距（dp）。 */
        const val CARD_PADDING_HORIZONTAL_DP = 10
        const val CARD_PADDING_VERTICAL_DP = 8

        /** 卡片最大高度上限（dp）与按屏幕高度自适应比例；超出后在卡片内纵向滚动。 */
        const val CARD_MAX_HEIGHT_DP = 260
        const val CARD_MIN_MAX_HEIGHT_DP = 120
        const val CARD_MAX_HEIGHT_SCREEN_RATIO = 0.35f

        /** 卡片标题字号（sp）。 */
        const val TITLE_TEXT_SIZE_SP = 15f

        /** 字段/按钮/分组字号（sp）。 */
        const val FIELD_TEXT_SIZE_SP = 15f
        const val BUTTON_TEXT_SIZE_SP = 14f
        const val GROUP_TEXT_SIZE_SP = 13f
        const val ERROR_TEXT_SIZE_SP = 12f

        /** 字段/按钮/分组的内边距与最小高度（dp）。 */
        const val FIELD_PADDING_HORIZONTAL_DP = 10
        const val FIELD_PADDING_VERTICAL_DP = 8
        const val CONTENT_FIELD_HEIGHT_DP = 50
        const val ACTION_MIN_HEIGHT_DP = 40
        const val ACTION_MIN_WIDTH_DP = 64
        const val ACTION_PADDING_HORIZONTAL_DP = 16
        const val CHIP_PADDING_HORIZONTAL_DP = 10
        const val CHIP_PADDING_VERTICAL_DP = 5
        const val CHIP_GAP_DP = 6

        /** 聚焦字段描边宽度（dp）。 */
        const val FOCUS_STROKE_DP = 2
        const val NORMAL_STROKE_DP = 1

        /** 只读字段末尾的视觉光标字符（不进入草稿，仅显示）。 */
        const val CURSOR_CHAR = "▏"
    }

    /** 交互回调；由宿主设置。 */
    var listener: Listener? = null

    /** 当前键盘主题映射出的浮层配色；Theme 变化时 InputView 重建，本视图随之重建。 */
    private val palette: PhraseDialogPalette = PhraseDialogStyle.palette(
        theme = theme,
        keyRadiusDp = ThemeManager.prefs.keyRadius.getValue(),
        keyBorder = ThemeManager.prefs.keyBorder.getValue(),
    )

    /** 卡片标题“新增常用语”。 */
    private val titleView = TextView(ctx).apply {
        setText(R.string.phrase_add)
        setTextColor(palette.titleText)
        textSize = TITLE_TEXT_SIZE_SP
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** 标题输入字段：只读展示草稿标题，点击聚焦。 */
    private val titleField = TextView(ctx).apply {
        contentDescription = ctx.getString(R.string.phrase_edit_title_label)
        setTextColor(palette.fieldText)
        textSize = FIELD_TEXT_SIZE_SP
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        minHeight = ctx.dp(ACTION_MIN_HEIGHT_DP)
        setPadding(
            ctx.dp(FIELD_PADDING_HORIZONTAL_DP),
            ctx.dp(FIELD_PADDING_VERTICAL_DP),
            ctx.dp(FIELD_PADDING_HORIZONTAL_DP),
            ctx.dp(FIELD_PADDING_VERTICAL_DP),
        )
        isClickable = true
        isFocusable = false
        background = fieldBackground(focused = false)
        setOnClickListener { listener?.onFieldClicked(PhraseAddField.TITLE) }
    }

    /** 内容输入字段：只读展示多行草稿，点击聚焦。 */
    private val contentField = TextView(ctx).apply {
        contentDescription = ctx.getString(R.string.phrase_edit_content_label)
        setTextColor(palette.fieldText)
        textSize = FIELD_TEXT_SIZE_SP
        includeFontPadding = false
        setPadding(
            ctx.dp(FIELD_PADDING_HORIZONTAL_DP),
            ctx.dp(FIELD_PADDING_VERTICAL_DP),
            ctx.dp(FIELD_PADDING_HORIZONTAL_DP),
            ctx.dp(FIELD_PADDING_VERTICAL_DP),
        )
        isClickable = true
        isFocusable = false
        setOnClickListener { listener?.onFieldClicked(PhraseAddField.CONTENT) }
    }

    /** 内容滚动容器：固定高度、内部滚动，长内容自动滚到底部显示最新输入。 */
    private val contentScroll = ScrollView(ctx).apply {
        isFillViewport = false
        isVerticalScrollBarEnabled = true
        background = fieldBackground(focused = false)
        isClickable = true
        setOnClickListener { listener?.onFieldClicked(PhraseAddField.CONTENT) }
        addView(
            contentField,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    /** 分组标签“分组”。 */
    private val groupLabel = TextView(ctx).apply {
        setText(R.string.phrase_edit_group_label)
        setTextColor(palette.labelText)
        textSize = GROUP_TEXT_SIZE_SP
        includeFontPadding = false
        maxLines = 1
    }

    /** 分组 chip 容器（横向）。 */
    private val groupChips = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /** 分组 chip 横向滚动区。 */
    private val groupScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(
            groupChips,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    /** 分组行：标签 + 横向滚动 chip。 */
    private val groupRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            groupLabel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = ctx.dp(CHIP_GAP_DP) },
        )
        addView(
            groupScroll,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
    }

    /** 校验/保存错误提示（资源化文案，默认隐藏）。 */
    private val errorView = TextView(ctx).apply {
        setTextColor(palette.errorText)
        textSize = ERROR_TEXT_SIZE_SP
        includeFontPadding = false
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    /** 加密组未解锁时的“去解锁”操作按钮；仅 `GroupLocked` 错误显示。 */
    private val unlockButton = createActionButton(
        textRes = R.string.phrase_add_go_unlock,
        primary = false,
        onClick = { listener?.onUnlockClicked() },
    ).apply { visibility = View.GONE }

    /** 错误行：左侧错误文案、右侧“去解锁”操作（默认整行隐藏）。 */
    private val errorRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(
            errorView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(
            unlockButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ctx.dp(ACTION_MIN_HEIGHT_DP),
            ).apply { leftMargin = ctx.dp(CHIP_GAP_DP) },
        )
    }

    /** 取消按钮（次要样式）。 */
    private val cancelButton = createActionButton(
        textRes = R.string.phrase_cancel,
        primary = false,
        onClick = { listener?.onCancelClicked() },
    )

    /** 保存按钮（强调样式）。 */
    private val saveButton = createActionButton(
        textRes = R.string.phrase_save,
        primary = true,
        onClick = { listener?.onSaveClicked() },
    )

    /** 底部按钮行：取消在左、保存在右，整体靠右。 */
    private val buttonRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        addView(
            cancelButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ctx.dp(ACTION_MIN_HEIGHT_DP),
            ).apply { rightMargin = ctx.dp(CHIP_GAP_DP) },
        )
        addView(
            saveButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ctx.dp(ACTION_MIN_HEIGHT_DP),
            ),
        )
    }

    /** 卡片内容：标题、字段、分组、错误行与按钮，由带高度上限的卡片滚动容器包裹。 */
    private val cardContent = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(
            ctx.dp(CARD_PADDING_HORIZONTAL_DP),
            ctx.dp(CARD_PADDING_VERTICAL_DP),
            ctx.dp(CARD_PADDING_HORIZONTAL_DP),
            ctx.dp(CARD_PADDING_VERTICAL_DP),
        )
        addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            titleField,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = ctx.dp(4) },
        )
        addView(
            contentScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ctx.dp(CONTENT_FIELD_HEIGHT_DP),
            ).apply { topMargin = ctx.dp(6) },
        )
        addView(
            groupRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = ctx.dp(6) },
        )
        addView(
            errorRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = ctx.dp(4) },
        )
        addView(
            buttonRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = ctx.dp(6) },
        )
    }

    /** 卡片根容器：最大高度上限 + 纵向滚动，小屏/横屏时卡片+键盘不超出屏幕。 */
    private val cardScroll = MaxHeightScrollView(ctx, maxCardHeightPx()).apply {
        isFillViewport = false
        isVerticalScrollBarEnabled = true
        isClickable = true
        background = cardBackground()
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            setMargins(
                ctx.dp(CARD_MARGIN_HORIZONTAL_DP),
                ctx.dp(CARD_MARGIN_VERTICAL_DP),
                ctx.dp(CARD_MARGIN_HORIZONTAL_DP),
                ctx.dp(CARD_MARGIN_VERTICAL_DP),
            )
        }
        addView(
            cardContent,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    /** 整张卡片：主题底色/圆角/描边；点击卡片本身不关闭浮层。 */
    override val root: View = cardScroll

    /** 卡片最大高度（px）：取固定上限与屏幕高度比例的较小值，并保底最小可用高度。 */
    private fun maxCardHeightPx(): Int {
        val adaptive = (ctx.resources.displayMetrics.heightPixels * CARD_MAX_HEIGHT_SCREEN_RATIO).toInt()
        return minOf(ctx.dp(CARD_MAX_HEIGHT_DP), maxOf(ctx.dp(CARD_MIN_MAX_HEIGHT_DP), adaptive))
    }

    /** 上次渲染的 groups 引用与选中组，避免每次输入都重建 chip 行。 */
    private var renderedGroups: List<PhraseGroup>? = null
    private var renderedSelectedGroupId: Long? = null
    private var renderedGroupSelectionValid: Boolean = false

    /**
     * 渲染草稿、分组、错误与保存状态。
     *
     * @param title 当前标题草稿。
     * @param content 当前内容草稿。
     * @param focusedField 当前接收 IME 输入的字段。
     * @param groups 可选分组。
     * @param selectedGroupId 当前目标分组 id。
     * @param error 当前错误（为 null 隐藏错误行）。
     * @param saving 是否正在保存（禁用按钮并显示保存中文案）。
     */
    fun render(
        title: String,
        content: String,
        focusedField: PhraseAddField,
        groups: List<PhraseGroup>,
        selectedGroupId: Long?,
        error: PhraseAddError?,
        saving: Boolean,
    ) {
        val titleFocused = focusedField == PhraseAddField.TITLE
        titleField.background = fieldBackground(titleFocused)
        if (title.isEmpty()) {
            titleField.text = ctx.getString(R.string.phrase_edit_title_hint)
            titleField.setTextColor(palette.fieldHint)
        } else {
            titleField.text = cursorText(title, titleFocused)
            titleField.setTextColor(palette.fieldText)
        }

        val contentFocused = focusedField == PhraseAddField.CONTENT
        contentScroll.background = fieldBackground(contentFocused)
        if (content.isEmpty()) {
            contentField.text = ctx.getString(R.string.phrase_edit_content_hint)
            contentField.setTextColor(palette.fieldHint)
        } else {
            contentField.text = cursorText(content, contentFocused)
            contentField.setTextColor(palette.fieldText)
        }
        contentScroll.post { contentScroll.fullScroll(View.FOCUS_DOWN) }

        renderGroups(groups, selectedGroupId)

        val showUnlock = error == PhraseAddError.GroupLocked
        if (error != null) {
            errorRow.visibility = View.VISIBLE
            errorView.visibility = View.VISIBLE
            errorView.text = errorText(error)
        } else {
            errorRow.visibility = View.GONE
            errorView.visibility = View.GONE
            errorView.text = ""
        }
        unlockButton.visibility = if (showUnlock) View.VISIBLE else View.GONE
        unlockButton.isEnabled = !saving
        unlockButton.alpha = if (saving) DISABLED_ALPHA else 1f

        cancelButton.isEnabled = !saving
        cancelButton.alpha = if (saving) DISABLED_ALPHA else 1f
        saveButton.isEnabled = !saving
        saveButton.alpha = if (saving) DISABLED_ALPHA else 1f
        saveButton.text = ctx.getString(
            if (saving) R.string.phrase_add_saving else R.string.phrase_save
        )
    }

    /**
     * 清空视图中的草稿文本、错误与分组 chip（关闭/锁定/生命周期清理时调用）。
     *
     * 只清视图引用，不触碰控制器（由宿主统一清空模型）。
     */
    fun clearSensitive() {
        titleField.text = ""
        contentField.text = ""
        contentScroll.scrollTo(0, 0)
        cardScroll.scrollTo(0, 0)
        errorView.text = ""
        errorView.visibility = View.GONE
        errorRow.visibility = View.GONE
        unlockButton.visibility = View.GONE
        groupChips.removeAllViews()
        renderedGroups = null
        renderedSelectedGroupId = null
        renderedGroupSelectionValid = false
    }

    /** 按分组列表与选中组渲染 chip 行；引用与选中项未变化时跳过重建。 */
    private fun renderGroups(groups: List<PhraseGroup>, selectedGroupId: Long?) {
        if (renderedGroupSelectionValid &&
            renderedGroups === groups &&
            renderedSelectedGroupId == selectedGroupId
        ) {
            return
        }
        renderedGroups = groups
        renderedSelectedGroupId = selectedGroupId
        renderedGroupSelectionValid = true
        groupChips.removeAllViews()
        groups.forEach { group ->
            val selected = group.id == selectedGroupId
            val chip = TextView(ctx).apply {
                text = group.name
                textSize = GROUP_TEXT_SIZE_SP
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (selected) palette.accentText else palette.fieldText)
                setPadding(
                    ctx.dp(CHIP_PADDING_HORIZONTAL_DP),
                    ctx.dp(CHIP_PADDING_VERTICAL_DP),
                    ctx.dp(CHIP_PADDING_HORIZONTAL_DP),
                    ctx.dp(CHIP_PADDING_VERTICAL_DP),
                )
                background = chipBackground(selected)
                isClickable = true
                isFocusable = false
                setOnClickListener { listener?.onGroupClicked(group.id) }
            }
            groupChips.addView(
                chip,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { rightMargin = ctx.dp(CHIP_GAP_DP) },
            )
        }
    }

    /** 把错误码映射为双语字符串资源，不显示异常 message 或用户输入。 */
    private fun errorText(error: PhraseAddError): String = when (error) {
        is PhraseAddError.Validation -> ctx.getString(PhraseErrorMessages.stringRes(error.error))
        PhraseAddError.GroupLocked -> ctx.getString(R.string.phrase_add_unlock_required)
        PhraseAddError.ComposingPending -> ctx.getString(R.string.phrase_add_composing_pending)
        PhraseAddError.GroupNotFound -> ctx.getString(R.string.phrase_error_group_not_found)
        PhraseAddError.SaveFailed -> ctx.getString(R.string.phrase_error_save)
    }

    /**
     * 构造只读字段的显示文本：聚焦且非空时在末尾追加主题色光标字符。
     *
     * 光标只存在于展示文本，不写入草稿模型。
     */
    private fun cursorText(text: String, focused: Boolean): CharSequence {
        if (!focused || text.isEmpty()) return text
        val builder = SpannableStringBuilder(text)
        builder.append(CURSOR_CHAR)
        val start = builder.length - CURSOR_CHAR.length
        builder.setSpan(
            ForegroundColorSpan(palette.accentBackground),
            start,
            builder.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return builder
    }

    /** 创建主题化文字按钮（取消/保存），最小触控高度 40dp。 */
    private fun createActionButton(
        @StringRes textRes: Int,
        primary: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(ctx).apply {
        setText(textRes)
        textSize = BUTTON_TEXT_SIZE_SP
        gravity = Gravity.CENTER
        includeFontPadding = false
        minHeight = ctx.dp(ACTION_MIN_HEIGHT_DP)
        minWidth = ctx.dp(ACTION_MIN_WIDTH_DP)
        setPadding(
            ctx.dp(ACTION_PADDING_HORIZONTAL_DP),
            0,
            ctx.dp(ACTION_PADDING_HORIZONTAL_DP),
            0,
        )
        isClickable = true
        isFocusable = false
        setTextColor(if (primary) palette.accentText else palette.secondaryText)
        background = buttonBackground(primary)
        setOnClickListener { onClick() }
    }

    /** 卡片背景：键盘底色 + 圆角；开启 keyBorder 时绘制描边。 */
    private fun cardBackground(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(palette.keyRadiusDp).toFloat()
        setColor(palette.cardBackground)
        if (palette.cardBorderEnabled) {
            setStroke(ctx.dp(NORMAL_STROKE_DP), palette.cardBorder)
        }
    }

    /** 字段背景：普通按键底色 + 圆角；聚焦时用强调色加粗描边。 */
    private fun fieldBackground(focused: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(palette.keyRadiusDp).toFloat()
        setColor(palette.fieldBackground)
        setStroke(
            ctx.dp(if (focused) FOCUS_STROKE_DP else NORMAL_STROKE_DP),
            if (focused) palette.accentBackground else palette.fieldStroke,
        )
    }

    /** 按钮背景：主按钮用强调色，次按钮用普通按键底色并描边。 */
    private fun buttonBackground(primary: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(palette.keyRadiusDp).toFloat()
        if (primary) {
            setColor(palette.accentBackground)
        } else {
            setColor(palette.secondaryBackground)
            setStroke(ctx.dp(NORMAL_STROKE_DP), palette.fieldStroke)
        }
    }

    /** 分组 chip 背景：选中用强调色，未选中用输入框底色并描边。 */
    private fun chipBackground(selected: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(palette.keyRadiusDp).toFloat()
        if (selected) {
            setColor(palette.accentBackground)
        } else {
            setColor(palette.fieldBackground)
            setStroke(ctx.dp(NORMAL_STROKE_DP), palette.fieldStroke)
        }
    }
}

/** 保存中按钮的禁用透明度。 */
private const val DISABLED_ALPHA = 0.5f

/**
 * 带最大高度上限的纵向 ScrollView：卡片内容超过上限时在卡片内部滚动，而不是把 IME 窗口推出屏幕。
 *
 * @param context 上下文。
 * @param maxHeightPx 最大高度（px）。
 */
private class MaxHeightScrollView(
    context: Context,
    private val maxHeightPx: Int,
) : ScrollView(context) {

    /** 测量时把高度约束为至多 [maxHeightPx]。 */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val capped = View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST)
        super.onMeasure(widthMeasureSpec, capped)
    }
}
