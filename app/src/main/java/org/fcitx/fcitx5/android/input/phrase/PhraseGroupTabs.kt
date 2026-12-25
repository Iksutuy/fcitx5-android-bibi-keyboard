/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.alpha
import org.fcitx.fcitx5.android.utils.pressHighlightDrawable
import splitties.dimensions.dp
import splitties.resources.drawable
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import splitties.views.setPaddingDp

/**
 * 常用语面板顶部的分组 tab 条：横向可滚动，每个 tab 显示组名与固定加密组的锁图标，
 * 当前选中项高亮。
 *
 * 仅负责分组展示与点击回调；分组切换、锁定态判断与解锁入口由 `PhraseWindow` 处理
 * （解锁入口在 Task 4 接入，本组件不提供按钮）。所有颜色取自主题，不硬编码用户可见文本。
 *
 * @param ctx 上下文。
 * @param theme 当前主题。
 */
class PhraseGroupTabs(override val ctx: Context, private val theme: Theme) : Ui {

    companion object {
        /** 组名文字大小（sp）。 */
        private const val LABEL_TEXT_SIZE_SP = 14f

        /** 选中 tab 的文字/图标透明度。 */
        private const val ACTIVE_ALPHA = 1f

        /** 未选中 tab 的文字/图标透明度。 */
        private const val INACTIVE_ALPHA = 0.6f

        /** tab 水平内边距（dp）。 */
        private const val TAB_HORIZONTAL_PADDING_DP = 12

        /** tab 垂直内边距（dp）。 */
        private const val TAB_VERTICAL_PADDING_DP = 8

        /** 锁图标边长（dp）。 */
        private const val LOCK_ICON_SIZE_DP = 14

        /** 锁图标与组名的间距（dp）。 */
        private const val LOCK_ICON_SPACING_DP = 4

        /** tab 圆角（dp）。 */
        private const val TAB_CORNER_RADIUS_DP = 8

        /** 相邻 tab 间距（dp）。 */
        private const val TAB_SPACING_DP = 4
    }

    /** 横向排列 tab 的容器。 */
    private val container = horizontalLayout {
        gravity = Gravity.CENTER_VERTICAL
    }

    /** 可横向滚动的 tab 条根视图。 */
    override val root = view(::HorizontalScrollView) {
        isHorizontalScrollBarEnabled = false
        add(container, lParams(wrapContent, wrapContent))
    }

    /** 当前展示的分组快照，用于判断是否需要重建 tab。 */
    private var groups: List<PhraseGroup> = emptyList()

    /** 当前已创建的 tab 视图列表，与 [groups] 一一对应。 */
    private val tabs = mutableListOf<TabUi>()

    /** 分组 tab 点击回调；由 `PhraseWindow` 注入。 */
    private var onGroupClickListener: ((PhraseGroup) -> Unit)? = null

    /**
     * 设置分组 tab 点击监听。
     *
     * @param listener 点击某个分组 tab 时回调对应分组；传入 null 取消监听。
     */
    fun setOnGroupClickListener(listener: ((PhraseGroup) -> Unit)?) {
        onGroupClickListener = listener
    }

    /**
     * 更新分组列表与当前选中项。
     *
     * 分组内容未变化时只更新高亮状态，不重建子视图；分组变化时重建全部 tab。
     *
     * @param groups 分组列表（普通组在前、固定加密组在后）。
     * @param selectedGroupId 当前选中的分组 id；不在列表中时没有 tab 高亮。
     */
    fun setGroups(groups: List<PhraseGroup>, selectedGroupId: Long?) {
        if (groups != this.groups) {
            rebuild(groups)
        }
        tabs.forEach { it.setActive(it.group.id == selectedGroupId) }
    }

    /** 重建全部 tab 子视图。 */
    private fun rebuild(newGroups: List<PhraseGroup>) {
        groups = newGroups
        tabs.clear()
        container.removeAllViews()
        newGroups.forEachIndexed { index, group ->
            val tab = TabUi(group)
            tabs.add(tab)
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (index > 0) leftMargin = ctx.dp(TAB_SPACING_DP)
            }
            container.addView(tab.root, params)
        }
    }

    /**
     * 单个分组 tab 的视图与选中样式。
     *
     * @property group 该 tab 对应的分组展示模型。
     */
    private inner class TabUi(val group: PhraseGroup) : Ui {

        override val ctx: Context = this@PhraseGroupTabs.ctx

        /** 组名文本，单行省略。 */
        private val label = textView {
            text = group.name
            textSize = LABEL_TEXT_SIZE_SP
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(theme.keyTextColor)
        }

        /** 固定加密组的锁图标；普通组不加入视图树。 */
        private val lockIcon = imageView {
            imageDrawable = drawable(R.drawable.ic_baseline_lock_24)!!.apply {
                setTint(theme.altKeyTextColor)
            }
            contentDescription = ctx.getString(R.string.phrase_group_encrypted)
        }

        /** tab 内容：组名 +（加密组）锁图标。 */
        private val content = horizontalLayout {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingDp(
                TAB_HORIZONTAL_PADDING_DP,
                TAB_VERTICAL_PADDING_DP,
                TAB_HORIZONTAL_PADDING_DP,
                TAB_VERTICAL_PADDING_DP,
            )
            add(label, lParams(wrapContent, wrapContent))
            if (group.encrypted) {
                add(lockIcon, lParams(dp(LOCK_ICON_SIZE_DP), dp(LOCK_ICON_SIZE_DP)) {
                    leftMargin = dp(LOCK_ICON_SPACING_DP)
                    gravity = Gravity.CENTER_VERTICAL
                })
            }
        }

        /** tab 根视图：可点击、带按压高亮。 */
        override val root = view(::CustomGestureView) {
            isClickable = true
            foreground = pressHighlightDrawable(theme.keyPressHighlightColor)
            add(content, lParams(wrapContent, wrapContent) {
                gravity = Gravity.CENTER
            })
            setOnClickListener {
                onGroupClickListener?.invoke(group)
            }
        }

        /**
         * 应用选中/未选中样式：文字与锁图标透明度变化，选中项显示圆角背景。
         *
         * @param active 是否当前选中。
         */
        fun setActive(active: Boolean) {
            val color = theme.keyTextColor.alpha(if (active) ACTIVE_ALPHA else INACTIVE_ALPHA)
            label.setTextColor(color)
            lockIcon.imageDrawable?.setTint(color)
            root.background = GradientDrawable().apply {
                cornerRadius = ctx.dp(TAB_CORNER_RADIUS_DP).toFloat()
                setColor(if (active) theme.clipboardEntryColor else Color.TRANSPARENT)
            }
        }
    }
}
