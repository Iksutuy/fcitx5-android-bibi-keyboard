/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordError
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ui.phrase.PhraseUnlockMessages
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.setPaddingDp

/**
 * 面板内解锁页：标题/加密组名、掩码圆点、提示/错误、取消与可选指纹按钮 + 自包含安全键盘。
 *
 * 只负责把 [PhraseInlineUnlockState] 渲染为主题化视图并转发点击；不访问 vault、不启动
 * Activity/不弹出对话框、不触碰输入连接。密码字符只保存在 [PhraseInlineUnlockController] 的
 * 固定缓冲中，本 UI 只渲染圆点数量，不读取密码内容；所有文案均来自双语字符串资源，颜色/尺寸
 * 来自 [Theme] 与常量。
 *
 * @param ctx 上下文。
 * @param theme 当前主题（背景、文字、强调色与按钮底色）。
 */
class PhraseInlineUnlockUi(
    override val ctx: Context,
    private val theme: Theme,
) : Ui {

    private companion object {
        /** 标题栏水平内边距（dp）。 */
        const val HEADER_HORIZONTAL_PADDING_DP = 12

        /** 标题栏顶部内边距（dp）。 */
        const val HEADER_TOP_PADDING_DP = 6

        /** 标题栏底部内边距（dp）。 */
        const val HEADER_BOTTOM_PADDING_DP = 2

        /** 掩码/提示/错误文本的水平内边距（dp）。 */
        const val CONTENT_HORIZONTAL_PADDING_DP = 16

        /** 掩码与提示之间的间距（dp）。 */
        const val TEXT_GAP_DP = 4

        /** 提示与错误之间的间距（dp）。 */
        const val ERROR_GAP_DP = 2

        /** 掩码行的最小高度（dp），避免输入前后键盘跳动。 */
        const val MASK_MIN_HEIGHT_DP = 24

        /** 键盘与错误/掩码之间的间距（dp）。 */
        const val KEYBOARD_TOP_MARGIN_DP = 6

        /** 指纹按钮顶部间距（dp）。 */
        const val FINGERPRINT_TOP_MARGIN_DP = 12

        /** 标题字号（sp）。 */
        const val TITLE_TEXT_SIZE_SP = 16f

        /** 正文/按钮字号（sp）。 */
        const val BODY_TEXT_SIZE_SP = 13f

        /** 掩码圆点字号（sp）。 */
        const val MASK_TEXT_SIZE_SP = 22f

        /** 掩码圆点字符（仅视觉占位，不含密码内容）。 */
        const val MASK_CHAR = "\u2022"

        /** 掩码圆点字距。 */
        const val MASK_LETTER_SPACING = 0.15f

        /** 单行最多渲染的圆点数，避免 64 位密码圆点超出面板宽度被裁剪；密码长度本身仍以 64 为上限。 */
        const val MAX_VISIBLE_MASK_DOTS = 24
    }

    /** 字符键回调（由窗口转发给状态机）。 */
    private var onCharacter: ((Char) -> Unit)? = null

    /** 退格键回调。 */
    private var onBackspace: (() -> Unit)? = null

    /** 确认键回调。 */
    private var onSubmit: (() -> Unit)? = null

    /** 取消按钮/取消键回调。 */
    private var onCancel: (() -> Unit)? = null

    /** 指纹次要按钮回调（仅“仅指纹包装”模式可见）。 */
    private var onFingerprint: (() -> Unit)? = null

    /** 当前渲染的分组与模式；变化时复位键盘页/Shift。 */
    private var renderedKey: Pair<Long, PhraseInlineUnlockMode>? = null

    private val titleView = TextView(ctx).apply {
        setText(R.string.phrase_unlock_title)
        setTextColor(theme.keyTextColor)
        textSize = TITLE_TEXT_SIZE_SP
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    private val groupView = TextView(ctx).apply {
        setTextColor(theme.altKeyTextColor)
        textSize = BODY_TEXT_SIZE_SP
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private val cancelButton = Button(ctx).apply {
        setText(R.string.phrase_cancel)
        setTextColor(theme.keyTextColor)
        textSize = BODY_TEXT_SIZE_SP
        backgroundTintList = ColorStateList.valueOf(theme.clipboardEntryColor)
        setPaddingDp(
            HEADER_HORIZONTAL_PADDING_DP,
            0,
            HEADER_HORIZONTAL_PADDING_DP,
            0,
        )
        setOnClickListener { onCancel?.invoke() }
    }

    private val maskView = TextView(ctx).apply {
        gravity = Gravity.CENTER
        textSize = MASK_TEXT_SIZE_SP
        setTextColor(theme.keyTextColor)
        letterSpacing = MASK_LETTER_SPACING
        maxLines = 1
        includeFontPadding = false
        minHeight = ctx.dp(MASK_MIN_HEIGHT_DP)
        visibility = View.GONE
    }

    private val hintView = TextView(ctx).apply {
        gravity = Gravity.CENTER
        textSize = BODY_TEXT_SIZE_SP
        setTextColor(theme.altKeyTextColor)
        visibility = View.GONE
    }

    private val errorView = TextView(ctx).apply {
        gravity = Gravity.CENTER
        textSize = BODY_TEXT_SIZE_SP
        setTextColor(theme.accentKeyBackgroundColor)
        visibility = View.GONE
    }

    private val keyboard = PhraseUnlockKeyboard(
        ctx = ctx,
        theme = theme,
        onCharacter = { char -> onCharacter?.invoke(char) },
        onBackspace = { onBackspace?.invoke() },
        onConfirm = { onSubmit?.invoke() },
        onCancel = { onCancel?.invoke() },
    )

    private val fingerprintButton = Button(ctx).apply {
        setText(R.string.phrase_inline_unlock_use_fingerprint)
        setTextColor(theme.keyTextColor)
        textSize = BODY_TEXT_SIZE_SP
        backgroundTintList = ColorStateList.valueOf(theme.clipboardEntryColor)
        setPaddingDp(
            HEADER_HORIZONTAL_PADDING_DP,
            0,
            HEADER_HORIZONTAL_PADDING_DP,
            0,
        )
        visibility = View.GONE
        setOnClickListener { onFingerprint?.invoke() }
    }

    override val root: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingDp(
                HEADER_HORIZONTAL_PADDING_DP,
                HEADER_TOP_PADDING_DP,
                HEADER_HORIZONTAL_PADDING_DP,
                HEADER_BOTTOM_PADDING_DP,
            )
        }
        val titles = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                titleView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                groupView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        header.addView(
            titles,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            cancelButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            maskView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = ctx.dp(CONTENT_HORIZONTAL_PADDING_DP)
                rightMargin = ctx.dp(CONTENT_HORIZONTAL_PADDING_DP)
                topMargin = ctx.dp(TEXT_GAP_DP)
            },
        )
        addView(
            hintView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = ctx.dp(CONTENT_HORIZONTAL_PADDING_DP)
                rightMargin = ctx.dp(CONTENT_HORIZONTAL_PADDING_DP)
                topMargin = ctx.dp(TEXT_GAP_DP)
            },
        )
        addView(
            errorView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = ctx.dp(CONTENT_HORIZONTAL_PADDING_DP)
                rightMargin = ctx.dp(CONTENT_HORIZONTAL_PADDING_DP)
                topMargin = ctx.dp(ERROR_GAP_DP)
            },
        )
        addView(
            keyboard.root,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).apply {
                topMargin = ctx.dp(KEYBOARD_TOP_MARGIN_DP)
            },
        )
        addView(
            fingerprintButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = ctx.dp(FINGERPRINT_TOP_MARGIN_DP)
            },
        )
    }

    /**
     * 注入交互回调；窗口只在自身生命周期内转发到状态机。
     *
     * @param onCharacter 字符键。
     * @param onBackspace 退格键。
     * @param onSubmit 确认键。
     * @param onCancel 取消按钮/取消键。
     * @param onFingerprint 指纹次要按钮。
     */
    fun setListeners(
        onCharacter: (Char) -> Unit,
        onBackspace: () -> Unit,
        onSubmit: () -> Unit,
        onCancel: () -> Unit,
        onFingerprint: () -> Unit,
    ) {
        this.onCharacter = onCharacter
        this.onBackspace = onBackspace
        this.onSubmit = onSubmit
        this.onCancel = onCancel
        this.onFingerprint = onFingerprint
    }

    /**
     * 渲染指定解锁状态。
     *
     * @param state 状态机快照；[PhraseInlineUnlockState.Idle] 时清空内容（页面由 [PhraseUi] 隐藏）。
     * @param groupName 目标加密分组名称（仅用于显示）。
     */
    fun render(state: PhraseInlineUnlockState, groupName: String) {
        groupView.text = groupName
        when (state) {
            PhraseInlineUnlockState.Idle -> {
                renderedKey = null
                showMask(false)
                showHint(null)
                showError(null)
                showKeyboard(false)
                showFingerprint(false)
            }

            is PhraseInlineUnlockState.Opening -> {
                renderedKey = null
                showMask(false)
                showHint(ctx.getString(R.string.phrase_inline_unlock_opening))
                showError(null)
                showKeyboard(false)
                showFingerprint(false)
            }

            is PhraseInlineUnlockState.Failed -> {
                renderedKey = null
                showMask(false)
                showHint(null)
                showError(failureText(state.failure))
                showKeyboard(false)
                showFingerprint(false)
            }

            is PhraseInlineUnlockState.Ready -> {
                val key = state.groupId to state.mode
                if (renderedKey != key) {
                    renderedKey = key
                    keyboard.reset()
                }
                val passwordMode = state.passwordEntryEnabled
                val failure = state.failure?.let { failureText(it) }
                showMask(passwordMode, state.inputLength)
                // 有错误时用错误文案替代提示，避免窄面板下键盘被两行文字挤压。
                showHint(if (failure == null) ctx.getString(hintResFor(state.mode)) else null)
                showError(failure)
                showKeyboard(passwordMode)
                showFingerprint(state.fingerprintAvailable)
                if (passwordMode) {
                    keyboard.setConfirmLabel(
                        if (state.mode == PhraseInlineUnlockMode.SETUP_PASSWORD) {
                            R.string.phrase_password_set_and_unlock
                        } else {
                            R.string.phrase_unlock
                        }
                    )
                    keyboard.setTypingEnabled(!state.submitting && state.cooldownRemainingMs <= 0L)
                    keyboard.setConfirmEnabled(state.confirmEnabled)
                }
            }
        }
    }

    /**
     * 将失败类别映射为本地化文案；不包含任何密码/密文信息。
     *
     * @param failure 失败类别。
     * @return 可展示字符串。
     */
    private fun failureText(failure: PhraseInlineUnlockFailure): String = when (failure) {
        PhraseInlineUnlockFailure.EmptyPassword ->
            ctx.getString(R.string.phrase_password_empty)

        is PhraseInlineUnlockFailure.Invalid -> ctx.getString(
            when (failure.error) {
                PhrasePasswordError.TOO_SHORT -> R.string.phrase_unlock_error_password_too_short
                PhrasePasswordError.TOO_LONG -> R.string.phrase_unlock_error_password_too_long
                PhrasePasswordError.CONTAINS_WHITESPACE ->
                    R.string.phrase_unlock_error_password_contains_whitespace
                PhrasePasswordError.INVALID_CHARACTER ->
                    R.string.phrase_unlock_error_password_invalid_character
            }
        )

        PhraseInlineUnlockFailure.WrongPassword ->
            ctx.getString(R.string.phrase_unlock_error_wrong_password)

        is PhraseInlineUnlockFailure.WrongPasswordRemaining ->
            ctx.getString(R.string.phrase_password_wrong_attempts, failure.remainingAttempts)

        is PhraseInlineUnlockFailure.Cooldown -> ctx.getString(
            R.string.phrase_password_cooldown,
            PhraseInlineUnlockPolicy.cooldownSeconds(failure.remainingMs),
        )

        is PhraseInlineUnlockFailure.Vault -> ctx.getString(
            PhraseUnlockMessages.stringRes(PhraseUnlockMessages.fromVaultError(failure.error))
        )
    }

    /**
     * 选择模式提示文案。
     *
     * @param mode 面板内解锁模式。
     * @return 字符串资源 id。
     */
    private fun hintResFor(mode: PhraseInlineUnlockMode): Int = when (mode) {
        PhraseInlineUnlockMode.PASSWORD -> R.string.phrase_password_unlock_hint
        PhraseInlineUnlockMode.SETUP_PASSWORD -> R.string.phrase_password_set_hint
        PhraseInlineUnlockMode.FINGERPRINT_ONLY -> R.string.phrase_password_requires_fingerprint
    }

    /** 显示/隐藏掩码行并更新圆点数量（只显示数量，不保存/读取密码字符）。 */
    private fun showMask(visible: Boolean, length: Int = 0) {
        maskView.visibility = if (visible) View.VISIBLE else View.GONE
        maskView.text = if (visible) {
            MASK_CHAR.repeat(length.coerceIn(0, MAX_VISIBLE_MASK_DOTS))
        } else {
            ""
        }
    }

    /** 显示/隐藏提示文本。 */
    private fun showHint(text: String?) {
        if (text == null) {
            hintView.visibility = View.GONE
            hintView.text = ""
        } else {
            hintView.visibility = View.VISIBLE
            hintView.text = text
        }
    }

    /** 显示/隐藏错误文本。 */
    private fun showError(text: String?) {
        if (text == null) {
            errorView.visibility = View.GONE
            errorView.text = ""
        } else {
            errorView.visibility = View.VISIBLE
            errorView.text = text
        }
    }

    /** 显示/隐藏安全键盘。 */
    private fun showKeyboard(visible: Boolean) {
        keyboard.root.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** 显示/隐藏指纹次要按钮。 */
    private fun showFingerprint(visible: Boolean) {
        fingerprintButton.visibility = if (visible) View.VISIBLE else View.GONE
    }
}
