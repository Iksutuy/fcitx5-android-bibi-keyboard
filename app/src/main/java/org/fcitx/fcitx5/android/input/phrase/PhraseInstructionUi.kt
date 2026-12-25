/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.widget.Button
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp
import splitties.resources.drawable
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable

/**
 * 常用语面板的说明类视图：空组、加密组锁定、加载/解密错误。
 *
 * 空态/错误态只展示图标与文案；锁定态额外提供解锁按钮，点击回调由 `PhraseWindow` 注入并拉起
 * `PhraseUnlockActivity`（真实接线，不放置无响应按钮）。所有文案来自字符串资源。
 *
 * @param ctx 上下文。
 * @param theme 当前主题；图标着色与文字颜色取自主题。
 */
sealed class PhraseInstructionUi(override val ctx: Context, protected val theme: Theme) : Ui {

    companion object {
        /** 说明图标边长（dp）。 */
        private const val ICON_SIZE_DP = 72

        /** 图标距离面板顶部的间距（dp）。 */
        private const val ICON_TOP_MARGIN_DP = 24

        /** 标题/正文与上一元素的间距（dp）。 */
        private const val MESSAGE_GAP_DP = 16

        /** 附加说明与标题的间距（dp）。 */
        private const val DETAIL_GAP_DP = 8

        /** 锁定态解锁按钮与说明文案的间距（dp）。 */
        private const val ACTION_GAP_DP = 16
    }

    /** 空组（或没有任何分组）时的说明视图。 */
    class Empty(ctx: Context, theme: Theme) : PhraseInstructionUi(ctx, theme) {

        /** 常用语图标的占位图标，使用主题次要文字色着色。 */
        private val icon = imageView {
            imageDrawable = drawable(R.drawable.ic_phrase_24)!!.apply {
                setTint(theme.altKeyTextColor)
            }
        }

        /** 空态说明文案。 */
        private val message = textView {
            setText(R.string.phrase_empty)
            setTextColor(theme.keyTextColor)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        override val root = constraintLayout {
            add(icon, lParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP)) {
                topOfParent(dp(ICON_TOP_MARGIN_DP))
                startOfParent()
                endOfParent()
            })
            add(message, lParams(wrapContent, wrapContent) {
                below(icon, dp(MESSAGE_GAP_DP))
                startOfParent()
                endOfParent()
            })
        }
    }

    /** 加密分组未解锁时的锁定说明视图；不展示任何条目，提供真实接线的解锁按钮。 */
    class Locked(ctx: Context, theme: Theme) : PhraseInstructionUi(ctx, theme) {

        /** 锁图标。 */
        private val icon = imageView {
            imageDrawable = drawable(R.drawable.ic_baseline_lock_24)!!.apply {
                setTint(theme.altKeyTextColor)
            }
        }

        /** 锁定状态标题。 */
        private val title = textView {
            setText(R.string.phrase_locked)
            setTextColor(theme.keyTextColor)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        /** 解锁后可见的附加说明。 */
        private val detail = textView {
            setText(R.string.phrase_locked_instruction)
            setTextColor(theme.altKeyTextColor)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        /** 解锁按钮点击回调；由 [setOnUnlockClickListener] 设置。 */
        private var onUnlockClick: (() -> Unit)? = null

        /** 解锁按钮；使用主题文字/条目底色，点击回调由 `PhraseWindow` 注入。 */
        private val unlockButton = Button(ctx).apply {
            setText(R.string.phrase_unlock)
            setTextColor(theme.keyTextColor)
            backgroundTintList = ColorStateList.valueOf(theme.clipboardEntryColor)
            setOnClickListener { onUnlockClick?.invoke() }
        }

        /**
         * 设置解锁按钮点击监听。
         *
         * @param listener 点击回调；由 `PhraseWindow` 拉起 `PhraseUnlockActivity`。
         */
        fun setOnUnlockClickListener(listener: () -> Unit) {
            onUnlockClick = listener
        }

        override val root = constraintLayout {
            add(icon, lParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP)) {
                topOfParent(dp(ICON_TOP_MARGIN_DP))
                startOfParent()
                endOfParent()
            })
            add(title, lParams(wrapContent, wrapContent) {
                below(icon, dp(MESSAGE_GAP_DP))
                startOfParent()
                endOfParent()
            })
            add(detail, lParams(wrapContent, wrapContent) {
                below(title, dp(DETAIL_GAP_DP))
                startOfParent()
                endOfParent()
            })
            add(unlockButton, lParams(wrapContent, wrapContent) {
                below(detail, dp(ACTION_GAP_DP))
                startOfParent()
                endOfParent()
            })
        }
    }

    /** 加载或解密失败的说明视图；错误类别由 [setError] 更新为对应文案。 */
    class Error(ctx: Context, theme: Theme) : PhraseInstructionUi(ctx, theme) {

        /** 错误图标。 */
        private val icon = imageView {
            imageDrawable = drawable(R.drawable.ic_baseline_error_24)!!.apply {
                setTint(theme.altKeyTextColor)
            }
        }

        /** 错误文案；默认展示加载失败，由 [setError] 切换。 */
        private val message = textView {
            setText(R.string.phrase_error_load)
            setTextColor(theme.keyTextColor)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        override val root = constraintLayout {
            add(icon, lParams(dp(ICON_SIZE_DP), dp(ICON_SIZE_DP)) {
                topOfParent(dp(ICON_TOP_MARGIN_DP))
                startOfParent()
                endOfParent()
            })
            add(message, lParams(wrapContent, wrapContent) {
                below(icon, dp(MESSAGE_GAP_DP))
                startOfParent()
                endOfParent()
            })
        }

        /**
         * 按错误类别更新说明文案。
         *
         * 只映射预定义类别到字符串资源，不展示任何异常消息，避免敏感数据进入界面。
         *
         * @param error 面板错误类别。
         */
        fun setError(error: PhrasePanelError) {
            message.setText(
                when (error) {
                    PhrasePanelError.LoadFailed -> R.string.phrase_error_load
                    PhrasePanelError.DecryptFailed -> R.string.phrase_error_decrypt
                }
            )
        }
    }
}
