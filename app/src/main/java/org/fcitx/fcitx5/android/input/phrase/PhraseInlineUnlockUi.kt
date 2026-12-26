/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordError
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.ui.phrase.PhraseUnlockMessages
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.setPaddingDp

/**
 * 面板内解锁页：标题/加密组名、掩码圆点、提示/错误、取消、可选指纹按钮、“完整解锁页”次要出口
 * 与自包含安全键盘（ASCII 主路径）。
 *
 * 只负责把 [PhraseInlineUnlockState] 渲染为主题化视图并转发点击；不访问 vault、不直接启动
 * Activity/不弹出对话框、不触碰输入连接（“完整解锁页”/指纹出口仅回调窗口，由窗口显式启动既有
 * 透明解锁页）。密码字符只保存在 [PhraseInlineUnlockController] 的固定缓冲中，本 UI 只渲染
 * 圆点数量（超过 24 个时追加省略号提示），不读取密码内容；所有文案均来自双语字符串资源，
 * 颜色/尺寸来自 [Theme] 与常量。错误文案使用 popupBackground/popupText 主题配对，保证对比度。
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

        /** 次要操作行（指纹/完整解锁页）顶部间距（dp）。 */
        const val ACTIONS_TOP_MARGIN_DP = 6

        /** 次要操作按钮之间/边缘间距（dp）。 */
        const val ACTION_BUTTON_GAP_DP = 4

        /** 次要操作按钮水平内边距（dp）。 */
        const val ACTION_BUTTON_HORIZONTAL_PADDING_DP = 8

        /** 错误提示圆角（dp）。 */
        const val ERROR_CORNER_RADIUS_DP = 8

        /** 错误提示水平内边距（dp）。 */
        const val ERROR_HORIZONTAL_PADDING_DP = 10

        /** 错误提示垂直内边距（dp）。 */
        const val ERROR_VERTICAL_PADDING_DP = 4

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

    /** 指纹次要按钮回调（`CONFIGURED_FINGERPRINT` 与 `FINGERPRINT_ONLY` 模式可见）。 */
    private var onFingerprint: (() -> Unit)? = null

    /** “完整解锁页”次要出口回调（非 ASCII 密码/需要系统完整解锁时使用）。 */
    private var onFullUnlock: (() -> Unit)? = null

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
        // 使用主题 popupBackground/popupText 配对，保证浅色/深色主题下错误提示对比度。
        setTextColor(theme.popupTextColor)
        background = GradientDrawable().apply {
            cornerRadius = ctx.dp(ERROR_CORNER_RADIUS_DP).toFloat()
            setColor(theme.popupBackgroundColor)
        }
        setPaddingDp(
            ERROR_HORIZONTAL_PADDING_DP,
            ERROR_VERTICAL_PADDING_DP,
            ERROR_HORIZONTAL_PADDING_DP,
            ERROR_VERTICAL_PADDING_DP,
        )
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

    /** 次要操作按钮统一样式（主题底色/文字色、允许两行避免窄屏截断）。 */
    private fun createActionButton(@StringRes labelRes: Int, onClick: () -> Unit): Button =
        Button(ctx).apply {
            setText(labelRes)
            setTextColor(theme.keyTextColor)
            textSize = BODY_TEXT_SIZE_SP
            backgroundTintList = ColorStateList.valueOf(theme.clipboardEntryColor)
            maxLines = 2
            minimumWidth = 0
            minimumHeight = 0
            setPaddingDp(
                ACTION_BUTTON_HORIZONTAL_PADDING_DP,
                ERROR_VERTICAL_PADDING_DP,
                ACTION_BUTTON_HORIZONTAL_PADDING_DP,
                ERROR_VERTICAL_PADDING_DP,
            )
            visibility = View.GONE
            setOnClickListener { onClick() }
        }

    private val fingerprintButton = createActionButton(
        R.string.phrase_inline_unlock_use_fingerprint,
        onClick = { onFingerprint?.invoke() },
    )

    private val fullUnlockButton = createActionButton(
        R.string.phrase_inline_use_full_unlock,
        onClick = { onFullUnlock?.invoke() },
    )

    /** 次要操作行：指纹（可选）+ 完整解锁页出口。 */
    private val actionsRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(
            fingerprintButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = ctx.dp(ACTION_BUTTON_GAP_DP)
                rightMargin = ctx.dp(ACTION_BUTTON_GAP_DP)
            },
        )
        addView(
            fullUnlockButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = ctx.dp(ACTION_BUTTON_GAP_DP)
                rightMargin = ctx.dp(ACTION_BUTTON_GAP_DP)
            },
        )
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
            actionsRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = ctx.dp(ACTIONS_TOP_MARGIN_DP)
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
     * @param onFingerprint 指纹次要按钮（`CONFIGURED_FINGERPRINT` / `FINGERPRINT_ONLY`）。
     * @param onFullUnlock “完整解锁页”次要出口（非 ASCII 密码/系统完整解锁）。
     */
    fun setListeners(
        onCharacter: (Char) -> Unit,
        onBackspace: () -> Unit,
        onSubmit: () -> Unit,
        onCancel: () -> Unit,
        onFingerprint: () -> Unit,
        onFullUnlock: () -> Unit,
    ) {
        this.onCharacter = onCharacter
        this.onBackspace = onBackspace
        this.onSubmit = onSubmit
        this.onCancel = onCancel
        this.onFingerprint = onFingerprint
        this.onFullUnlock = onFullUnlock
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
                showFullUnlock(false)
            }

            is PhraseInlineUnlockState.Opening -> {
                renderedKey = null
                showMask(false)
                showHint(ctx.getString(R.string.phrase_inline_unlock_opening))
                showError(null)
                showKeyboard(false)
                showFingerprint(false)
                // Opening 也可能因读取超时/挂起需要退出：提供完整解锁页出口。
                showFullUnlock(true)
            }

            is PhraseInlineUnlockState.Failed -> {
                renderedKey = null
                showMask(false)
                showHint(null)
                showError(failureText(state.failure))
                showKeyboard(false)
                showFingerprint(false)
                showFullUnlock(true)
            }

            is PhraseInlineUnlockState.Ready -> {
                val key = state.groupId to state.mode
                if (renderedKey != key) {
                    renderedKey = key
                    keyboard.reset()
                }
                val passwordMode = state.passwordEntryEnabled
                val failure = state.failure?.let { failureText(it) }
                val hint = when {
                    state.submitting -> ctx.getString(R.string.phrase_inline_verifying)
                    failure != null -> null
                    state.confirming -> ctx.getString(R.string.phrase_password_confirm_hint)
                    else -> ctx.getString(hintResFor(state.mode))
                }
                showMask(passwordMode, state.inputLength)
                showHint(hint)
                showError(failure)
                showKeyboard(passwordMode)
                showFingerprint(state.fingerprintAvailable)
                // 非 ASCII 密码/需要系统完整解锁时始终有明确出口（即使密码键盘不可用）。
                showFullUnlock(true)
                if (passwordMode) {
                    keyboard.setConfirmLabel(
                        when {
                            // SETUP 进入第二轮或已提交校验时保持“设置并解锁”，避免提交中退回“下一步”。
                            state.mode == PhraseInlineUnlockMode.SETUP_PASSWORD &&
                                (state.confirming || state.submitting) ->
                                R.string.phrase_password_set_and_unlock

                            state.mode == PhraseInlineUnlockMode.SETUP_PASSWORD ->
                                R.string.phrase_inline_next

                            else -> R.string.phrase_unlock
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

        PhraseInlineUnlockFailure.Mismatch ->
            ctx.getString(R.string.phrase_password_mismatch)

        PhraseInlineUnlockFailure.Timeout ->
            ctx.getString(R.string.phrase_inline_unlock_timeout)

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
        PhraseInlineUnlockMode.SETUP_PASSWORD -> R.string.phrase_inline_setup_ascii_hint
        PhraseInlineUnlockMode.FINGERPRINT_ONLY -> R.string.phrase_password_requires_fingerprint
    }

    /** 显示/隐藏掩码行并更新圆点数量（只显示数量，不保存/读取密码字符）。 */
    private fun showMask(visible: Boolean, length: Int = 0) {
        maskView.visibility = if (visible) View.VISIBLE else View.GONE
        maskView.text = if (visible) {
            val dots = MASK_CHAR.repeat(length.coerceIn(0, MAX_VISIBLE_MASK_DOTS))
            val truncated = length > MAX_VISIBLE_MASK_DOTS
            if (truncated) {
                dots + ctx.getString(R.string.phrase_inline_mask_ellipsis)
            } else {
                dots
            }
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

    /** 显示/隐藏指纹次要按钮，并在按钮全部隐藏时收起操作行。 */
    private fun showFingerprint(visible: Boolean) {
        fingerprintButton.visibility = if (visible) View.VISIBLE else View.GONE
        updateActionsRowVisibility()
    }

    /** 显示/隐藏“完整解锁页”次要出口，并在按钮全部隐藏时收起操作行。 */
    private fun showFullUnlock(visible: Boolean) {
        fullUnlockButton.visibility = if (visible) View.VISIBLE else View.GONE
        updateActionsRowVisibility()
    }

    /** 任一次要按钮可见时显示操作行，否则隐藏避免占用键盘高度。 */
    private fun updateActionsRowVisibility() {
        val anyVisible = fingerprintButton.visibility == View.VISIBLE ||
            fullUnlockButton.visibility == View.VISIBLE
        actionsRow.visibility = if (anyVisible) View.VISIBLE else View.GONE
    }
}
