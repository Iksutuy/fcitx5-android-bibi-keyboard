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
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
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
 * 面板内解锁页：紧凑标题栏（标题/加密组名/取消/“完整解锁页”次要出口）、可选指纹次要行、
 * 掩码圆点、提示/错误与自包含安全键盘（ASCII 主路径）。
 *
 * 布局与高度策略（解决真机反馈的按键裁切/行高过小/底部大块空白）：
 * - 根视图是 `ScrollView(fillViewport = true)`，内容竖直排列；不再把“完整解锁页”和指纹按钮
 *   放在键盘下方，而是移入标题栏/紧凑次要行，避免挤压键盘和产生底部空白；
 * - 键盘高度由 [PhraseInlineUnlockLayoutSizing.keyboardHeightPx] 按“面板可用高度 - 标题/提示等
 *   占用”计算：空间充足时键盘恰好铺满剩余高度（无底部空白），空间不足时保持
 *   [PhraseUnlockKeyboardSizing.minimumHeightPx] 的最小高度并允许页面滚动，保证字符不被裁切；
 * - 键盘自身按可用高度自适应缩放字号/行高/内边距/圆角；面板高度变化（旋转、分屏、键盘高度
 *   设置）通过布局监听重新分配高度。
 *
 * 只负责把 [PhraseInlineUnlockState] 渲染为主题化视图并转发点击；不访问 vault、不直接启动
 * Activity/不弹出对话框、不触碰输入连接（“完整解锁页”/指纹出口仅回调窗口，由窗口显式启动既有
 * 透明解锁页）。密码字符只保存在 [PhraseInlineUnlockController] 的固定缓冲中，本 UI 只渲染
 * 圆点数量（超过 24 个时追加省略号提示），不读取密码内容；所有文案均来自双语字符串资源，
 * 颜色/尺寸来自 [Theme] 与常量。错误文案使用 popupBackground/popupText 主题配对，保证对比度。
 * 提示按是否已知密码长度区分“输入完整密码自动解锁”与旧密码“输入后点解锁”说明；自动提交中沿用
 * “正在验证…”提示并禁用输入，解锁按钮保留为无障碍/手动兜底；输入错误前缀不渲染错误。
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
        const val HEADER_HORIZONTAL_PADDING_DP = 10

        /** 标题栏顶部内边距（dp）。 */
        const val HEADER_TOP_PADDING_DP = 4

        /** 标题栏底部内边距（dp）。 */
        const val HEADER_BOTTOM_PADDING_DP = 2

        /** 标题与右侧次要按钮之间的间距（dp）。 */
        const val HEADER_ITEM_GAP_DP = 8

        /** 掩码/提示/错误文本的水平内边距（dp）。 */
        const val CONTENT_HORIZONTAL_PADDING_DP = 12

        /** 掩码与提示之间的间距（dp）。 */
        const val TEXT_GAP_DP = 2

        /** 提示与错误之间的间距（dp）。 */
        const val ERROR_GAP_DP = 2

        /** 掩码行的最小高度（dp），避免输入前后键盘跳动。 */
        const val MASK_MIN_HEIGHT_DP = 22

        /** 键盘与提示/错误之间的间距（dp）。 */
        const val KEYBOARD_TOP_MARGIN_DP = 4

        /** 指纹次要行水平内边距（dp）。 */
        const val ACTION_ROW_HORIZONTAL_PADDING_DP = 10

        /** 指纹次要行底部内边距（dp）。 */
        const val ACTION_ROW_BOTTOM_PADDING_DP = 2

        /** 次要按钮之间/与标题栏边缘的间距（dp）。 */
        const val ACTION_BUTTON_GAP_DP = 4

        /** 次要按钮水平内边距（dp）。 */
        const val ACTION_BUTTON_HORIZONTAL_PADDING_DP = 8

        /** 次要按钮垂直内边距（dp）。 */
        const val ACTION_BUTTON_VERTICAL_PADDING_DP = 2

        /** 紧凑次要按钮的最小触控目标（dp）；视觉仍为紧凑文字按钮，但可点击区不小于该值。 */
        const val ACTION_TOUCH_TARGET_DP = 40

        /** 错误提示圆角（dp）。 */
        const val ERROR_CORNER_RADIUS_DP = 8

        /** 错误提示水平内边距（dp）。 */
        const val ERROR_HORIZONTAL_PADDING_DP = 10

        /** 错误提示垂直内边距（dp）。 */
        const val ERROR_VERTICAL_PADDING_DP = 4

        /** 标题字号（sp）。 */
        const val TITLE_TEXT_SIZE_SP = 15f

        /** 正文/按钮/提示字号（sp）。 */
        const val BODY_TEXT_SIZE_SP = 12f

        /** 掩码圆点字号（sp）。 */
        const val MASK_TEXT_SIZE_SP = 20f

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
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private val groupView = TextView(ctx).apply {
        setTextColor(theme.altKeyTextColor)
        textSize = BODY_TEXT_SIZE_SP
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    /**
     * 创建紧凑次要按钮（主题底色/文字色、单行省略），用于取消/指纹/完整解锁页。
     *
     * 视觉保持 12sp 紧凑文字按钮，但最小宽度/高度均设为 [ACTION_TOUCH_TARGET_DP]（40dp，
     * 落在 32–48dp 触控目标范围内），避免标题栏按钮难以点中。
     *
     * @param labelRes 双语字符串资源。
     * @param onClick 点击回调。
     * @return 紧凑按钮。
     */
    private fun createCompactActionButton(@StringRes labelRes: Int, onClick: () -> Unit): Button =
        Button(ctx).apply {
            setText(labelRes)
            setTextColor(theme.keyTextColor)
            textSize = BODY_TEXT_SIZE_SP
            backgroundTintList = ColorStateList.valueOf(theme.clipboardEntryColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minimumWidth = ctx.dp(ACTION_TOUCH_TARGET_DP)
            minimumHeight = ctx.dp(ACTION_TOUCH_TARGET_DP)
            setPaddingDp(
                ACTION_BUTTON_HORIZONTAL_PADDING_DP,
                ACTION_BUTTON_VERTICAL_PADDING_DP,
                ACTION_BUTTON_HORIZONTAL_PADDING_DP,
                ACTION_BUTTON_VERTICAL_PADDING_DP,
            )
            setOnClickListener { onClick() }
        }

    private val cancelButton = createCompactActionButton(
        R.string.phrase_cancel,
        onClick = { onCancel?.invoke() },
    )

    /** “完整解锁页”出口放在标题栏内，始终可达且不占用键盘下方空间。 */
    private val fullUnlockButton = createCompactActionButton(
        R.string.phrase_inline_use_full_unlock,
        onClick = { onFullUnlock?.invoke() },
    ).apply { visibility = View.GONE }

    private val fingerprintButton = createCompactActionButton(
        R.string.phrase_inline_unlock_use_fingerprint,
        onClick = { onFingerprint?.invoke() },
    ).apply { visibility = View.GONE }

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

    /** 标题栏：标题/组名占满左侧，右侧为“完整解锁页”与取消（紧凑按钮）。 */
    private val header = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingDp(
            HEADER_HORIZONTAL_PADDING_DP,
            HEADER_TOP_PADDING_DP,
            HEADER_HORIZONTAL_PADDING_DP,
            HEADER_BOTTOM_PADDING_DP,
        )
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
        addView(
            titles,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(
            fullUnlockButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = ctx.dp(HEADER_ITEM_GAP_DP)
            },
        )
        addView(
            cancelButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = ctx.dp(ACTION_BUTTON_GAP_DP)
            },
        )
    }

    /** 指纹次要行（仅指纹可用时显示，位于标题栏下方、提示/键盘上方）。 */
    private val fingerprintRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPaddingDp(
            ACTION_ROW_HORIZONTAL_PADDING_DP,
            0,
            ACTION_ROW_HORIZONTAL_PADDING_DP,
            ACTION_ROW_BOTTOM_PADDING_DP,
        )
        visibility = View.GONE
        addView(
            fingerprintButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    /** 键盘隐藏时占位，避免指纹/错误页内容缩在顶部并保留面板高度的视觉完整。 */
    private val bottomSpacer = View(ctx).apply {
        visibility = View.GONE
    }

    /** 滚动内容容器：标题栏、指纹行、掩码/提示/错误、键盘与占位。 */
    private val content = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            fingerprintRow,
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
                minimumKeyboardHeightPx(),
            ).apply {
                topMargin = ctx.dp(KEYBOARD_TOP_MARGIN_DP)
            },
        )
        addView(
            bottomSpacer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
    }

    /** 根视图：可滚动面板；内容不足一屏时填满，键盘高度不足时允许滚动查看。 */
    override val root: View = ScrollView(ctx).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    init {
        // 切页后行数可能变化（Symbols 3 行），重新计算最小键盘高度并分配剩余空间。
        keyboard.onModeChanged = { scheduleKeyboardHeightUpdate() }
        // 布局完成后再分配键盘高度，避免在 layout 过程中直接修改 LayoutParams 触发重复布局告警。
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scheduleKeyboardHeightUpdate()
        }
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scheduleKeyboardHeightUpdate()
        }
        // ScrollView(fillViewport) 会把 content 撑到视口高度：长提示变短提示时 content 边界不变，
        // content 监听不会触发。因此额外监听所有非键盘 chrome 子视图的布局变化（标题/指纹行/
        // 掩码/提示/错误），保证底部空白能重新分配给键盘。
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            if (child === keyboard.root || child === bottomSpacer) continue
            child.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                scheduleKeyboardHeightUpdate()
            }
        }
    }

    /** 在布局完成后的下一次主线程循环重新分配键盘高度（避免在 layout 期间修改 LayoutParams）。 */
    private fun scheduleKeyboardHeightUpdate() {
        root.post { updateKeyboardHeight() }
    }

    /**
     * 读取缩放后的密度（1sp 对应像素），与 [PhraseUnlockKeyboard] 保持一致。
     *
     * @return sp -> px 的换算系数。
     */
    private fun scaledDensity(): Float {
        val dm = ctx.resources.displayMetrics
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, dm)
            .coerceAtLeast(dm.density)
    }

    /**
     * 键盘不裁切字符所需的最小高度（像素），按当前字符页实际行数计算。
     *
     * @return 当前页的最小键盘高度。
     */
    private fun minimumKeyboardHeightPx(): Int {
        val dm = ctx.resources.displayMetrics
        return PhraseUnlockKeyboardSizing.minimumHeightPx(
            density = dm.density,
            scaledDensity = scaledDensity(),
            rowCount = keyboard.currentRowCount,
        )
    }

    /**
     * 计算除键盘外当前可见内容（含外边距）占用的高度，用于把剩余高度全部分配给键盘。
     *
     * @return 标题/指纹行/掩码/提示/错误等占用高度（像素）。
     */
    private fun chromeHeightPx(): Int {
        var total = 0
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            val params = child.layoutParams as? LinearLayout.LayoutParams ?: continue
            if (child === keyboard.root) {
                // 键盘上边距仍占用面板高度，必须计入；否则内容总高度会超出面板几个 dp。
                total += params.topMargin + params.bottomMargin
                continue
            }
            if (child.visibility != View.VISIBLE) continue
            total += child.measuredHeight + params.topMargin + params.bottomMargin
        }
        return total
    }

    /**
     * 按当前面板高度重新分配键盘高度。
     *
     * 空间充足时键盘铺满剩余高度（消除底部空白）；不足时保持最小可用高度，页面滚动兜底。
     * 只在高度真正变化时更新布局参数，避免布局回调死循环。
     */
    private fun updateKeyboardHeight() {
        if (keyboard.root.visibility != View.VISIBLE) return
        val panelHeight = root.height
        if (panelHeight <= 0) return
        val target = PhraseInlineUnlockLayoutSizing.keyboardHeightPx(
            panelHeightPx = panelHeight,
            chromeHeightPx = chromeHeightPx(),
            minimumKeyboardHeightPx = minimumKeyboardHeightPx(),
        )
        val params = keyboard.root.layoutParams as? LinearLayout.LayoutParams ?: return
        if (params.height == target) return
        params.height = target
        keyboard.root.layoutParams = params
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
                    state.confirming -> ctx.getString(R.string.phrase_inline_setup_confirm_hint)
                    else -> ctx.getString(hintResFor(state))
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
     * 选择模式提示文案；密码模式按是否已具备自动提交条件区分“自动解锁”与旧密码“手动解锁”
     * 提示，避免旧密码（无长度元数据）用户误以为输入完成即可解锁。
     *
     * @param state 当前就绪状态（含模式与自动提交武装标记）。
     * @return 字符串资源 id。
     */
    private fun hintResFor(state: PhraseInlineUnlockState.Ready): Int = when (state.mode) {
        PhraseInlineUnlockMode.PASSWORD -> if (state.autoSubmitArmed) {
            R.string.phrase_inline_password_auto_hint
        } else {
            R.string.phrase_inline_password_manual_hint
        }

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
        scheduleKeyboardHeightUpdate()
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
        scheduleKeyboardHeightUpdate()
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
        scheduleKeyboardHeightUpdate()
    }

    /**
     * 显示/隐藏安全键盘，并在隐藏时用占位视图撑满剩余高度。
     *
     * 键盘显示时请求重新分配高度（首次显示/从 Opening 进入 Ready 时需要），隐藏时恢复占位。
     */
    private fun showKeyboard(visible: Boolean) {
        keyboard.root.visibility = if (visible) View.VISIBLE else View.GONE
        bottomSpacer.visibility = if (visible) View.GONE else View.VISIBLE
        scheduleKeyboardHeightUpdate()
    }

    /** 显示/隐藏指纹次要按钮及所在紧凑行。 */
    private fun showFingerprint(visible: Boolean) {
        fingerprintButton.visibility = if (visible) View.VISIBLE else View.GONE
        fingerprintRow.visibility = if (visible) View.VISIBLE else View.GONE
        scheduleKeyboardHeightUpdate()
    }

    /** 显示/隐藏标题栏内的“完整解锁页”出口。 */
    private fun showFullUnlock(visible: Boolean) {
        fullUnlockButton.visibility = if (visible) View.VISIBLE else View.GONE
        scheduleKeyboardHeightUpdate()
    }
}
