/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Point
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.phrase.PhraseException
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultException
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseRepositories
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcaster
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.broadcast.PunctuationComponent
import org.fcitx.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase.DisplayMetrics
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase.RealSize
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.handwriting.HandwritingPrivacyPolicy
import org.fcitx.fcitx5.android.input.handwriting.HandwritingRouteEvent
import org.fcitx.fcitx5.android.input.handwriting.HandwritingRouteRequest
import org.fcitx.fcitx5.android.input.handwriting.HandwritingWindow
import org.fcitx.fcitx5.android.input.handwriting.HandwritingWindowKind
import org.fcitx.fcitx5.android.input.handwriting.HandwritingWindowRoute
import org.fcitx.fcitx5.android.input.handwriting.HandwritingWindowRouter
import org.fcitx.fcitx5.android.input.phrase.PhraseAddError
import org.fcitx.fcitx5.android.input.phrase.PhraseAddField
import org.fcitx.fcitx5.android.input.phrase.PhraseAddOverlayController
import org.fcitx.fcitx5.android.input.phrase.PhraseAddOverlayInput
import org.fcitx.fcitx5.android.input.phrase.PhraseAddOverlayUi
import org.fcitx.fcitx5.android.input.phrase.PhraseAddSavePlan
import org.fcitx.fcitx5.android.input.phrase.PhraseLockReason
import org.fcitx.fcitx5.android.input.phrase.PhraseWindow
import org.fcitx.fcitx5.android.input.picker.emojiPicker
import org.fcitx.fcitx5.android.input.picker.emoticonPicker
import org.fcitx.fcitx5.android.input.picker.symbolPicker
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.input.preedit.PreeditComponent
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.ui.phrase.PhraseUiController
import org.fcitx.fcitx5.android.utils.unset
import org.fcitx.fcitx5.android.utils.windowManager
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.startToEndOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import timber.log.Timber

@SuppressLint("ViewConstructor")
class InputView(
    service: FcitxInputMethodService,
    fcitx: FcitxConnection,
    theme: Theme
) : BaseInputView(service, fcitx, theme) {

    private val keyBorder by ThemeManager.prefs.keyBorder

    private val customBackground = imageView {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private val placeholderOnClickListener = OnClickListener { }

    // use clickable view as padding, so MotionEvent can be split to padding view and keyboard view
    private val leftPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val rightPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val bottomPaddingSpace = view(::View) {
        // height as keyboardBottomPadding
        // bottomMargin as WindowInsets (Navigation Bar) offset
        setOnClickListener(placeholderOnClickListener)
    }

    private val scope = DynamicScope()
    private val broadcaster = InputBroadcaster()
    private val popup = PopupComponent()
    private val punctuation = PunctuationComponent()
    private val returnKeyDrawable = ReturnKeyDrawableComponent()
    private val preeditEmptyState = PreeditEmptyStateComponent()
    private val preedit = PreeditComponent()
    private val commonKeyActionListener = CommonKeyActionListener()
    private val windowManager = InputWindowManager()
    private val kawaiiBar = KawaiiBarComponent()
    private val horizontalCandidate = HorizontalCandidateComponent()
    private val keyboardWindow = KeyboardWindow()

    /** 手写窗口纯逻辑路由（enabled/敏感/当前窗口/会话 token/物理键盘/浮层）。 */
    private val handwritingRouter = HandwritingWindowRouter()

    /** 手写偏好（持久化开关/仅 Wi-Fi/语言；不保存笔迹）。 */
    private val handwritingPrefs = AppPrefs.getInstance().handwriting

    /** 当前挂载或最近一次挂载的手写窗口；detach/清理后置空。 */
    private var activeHandwritingWindow: HandwritingWindow? = null
    private val symbolPicker = symbolPicker()
    private val emojiPicker = emojiPicker()
    private val emoticonPicker = emoticonPicker()

    /** 新增常用语浮层宿主：挂在工具栏与 Fcitx 键盘之间，隐藏时高度为 0（不改变原布局）。 */
    private val phraseAddOverlayHost = FrameLayout(service).apply {
        clipChildren = true
    }

    /** 新增常用语浮层的纯 JVM 状态/草稿（只在内存，关闭/锁定/生命周期清理时清空）。 */
    private val phraseAddOverlayController = PhraseAddOverlayController()

    /** 新增常用语浮层卡片视图（首次打开时惰性创建，读取当前键盘 theme）。 */
    private val phraseAddOverlayUi by lazy {
        PhraseAddOverlayUi(service, theme).also { ui ->
            ui.listener = object : PhraseAddOverlayUi.Listener {
                override fun onFieldClicked(field: PhraseAddField) {
                    if (phraseAddOverlayController.focus(field)) renderPhraseAddOverlay()
                }

                override fun onGroupClicked(groupId: Long) {
                    if (phraseAddOverlayController.selectGroup(groupId)) {
                        markPhraseAddOverlayGroupIfLocked()
                        renderPhraseAddOverlay()
                    }
                }

                override fun onUnlockClicked() {
                    requestUnlockForPhraseAddOverlay()
                }

                override fun onSaveClicked() {
                    savePhraseAddOverlay()
                }

                override fun onCancelClicked() {
                    finishPhraseAddOverlay(reattachPanel = true)
                }
            }
            phraseAddOverlayHost.addView(ui.root)
        }
    }

    /** 浮层是否处于打开状态（流程计数、输入桥/锁监听/FLAG_SECURE 是否已登记）。 */
    private var phraseAddOverlayFlowActive: Boolean = false

    /** 是否已向会话控制器登记浮层锁监听。 */
    private var phraseAddOverlayLockListenerRegistered: Boolean = false

    /** 浮层是否正在执行关闭（等待 Fcitx reset 后注销输入桥/重新挂载面板）。 */
    private var phraseAddOverlayClosing: Boolean = false

    /** 浮层会话代次：关闭开始时递增，用于丢弃迟到保存结果。 */
    private var phraseAddOverlayGeneration: Long = 0L

    /** 关闭完成后是否重新挂载 PhraseWindow 刷新条目；生命周期清理会取消该请求。 */
    private var phraseAddOverlayReattachRequested: Boolean = false

    /** 关闭完成后重新挂载 PhraseWindow 时要选中的分组 id。 */
    private var phraseAddOverlayReattachGroupId: Long? = null

    /** 上次渲染的错误对象；变化时刷新 IME insets，保证错误行/解锁按钮高度变化后仍可触控。 */
    private var phraseAddOverlayRenderedError: PhraseAddError? = null

    /** 浮层输入接收器：只路由到内存草稿并刷新视图，绝不触碰宿主 InputConnection。 */
    private val phraseAddOverlayReceiver = object : PhraseAddOverlayInput.Receiver {
        override fun onCommitText(text: String) {
            if (phraseAddOverlayController.appendText(text)) renderPhraseAddOverlay()
        }

        override fun onBackspace() {
            if (phraseAddOverlayController.backspace()) renderPhraseAddOverlay()
        }

        override fun onReturn() {
            if (phraseAddOverlayController.returnKey()) renderPhraseAddOverlay()
        }
    }

    /** 会话锁定/清理事件：立即清空浮层草稿、视图与输入桥，不重新挂载面板。 */
    private val phraseAddOverlayLockListener: (PhraseLockReason, Boolean) -> Unit = { _, _ ->
        clearPhraseAddOverlayForLifecycle()
    }

    private fun setupScope() {
        scope += this@InputView.wrapToUniqueComponent()
        scope += service.wrapToUniqueComponent()
        scope += fcitx.wrapToUniqueComponent()
        scope += theme.wrapToUniqueComponent()
        scope += themedContext.wrapToUniqueComponent()
        scope += broadcaster
        scope += popup
        scope += punctuation
        scope += returnKeyDrawable
        scope += preeditEmptyState
        scope += preedit
        scope += commonKeyActionListener
        scope += windowManager
        scope += kawaiiBar
        scope += horizontalCandidate
        broadcaster.onScopeSetupFinished(scope)
    }

    private val keyboardPrefs = AppPrefs.getInstance().keyboard

    private val focusChangeResetKeyboard by keyboardPrefs.focusChangeResetKeyboard

    private val keyboardHeightPercent = keyboardPrefs.keyboardHeightPercent
    private val keyboardHeightPercentLandscape = keyboardPrefs.keyboardHeightPercentLandscape
    private val keyboardSidePadding = keyboardPrefs.keyboardSidePadding
    private val keyboardSidePaddingLandscape = keyboardPrefs.keyboardSidePaddingLandscape
    private val keyboardBottomPadding = keyboardPrefs.keyboardBottomPadding
    private val keyboardBottomPaddingLandscape = keyboardPrefs.keyboardBottomPaddingLandscape

    private val advancedPrefs = AppPrefs.getInstance().advanced
    private val keyboardHeightPercentBase = advancedPrefs.keyboardHeightPercentBase

    private val keyboardSizePrefs = listOf(
        keyboardHeightPercent,
        keyboardHeightPercentLandscape,
        keyboardSidePadding,
        keyboardSidePaddingLandscape,
        keyboardBottomPadding,
        keyboardBottomPaddingLandscape,
        keyboardHeightPercentBase,
    )

    private val keyboardHeightPx: Int
        get() {
            val baseType = keyboardHeightPercentBase.getValue()
            val base = when (baseType) {
                DisplayMetrics -> resources.displayMetrics.heightPixels
                RealSize -> Point().also {
                    @Suppress("DEPRECATION")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        context.display
                    } else {
                        context.windowManager.defaultDisplay
                    }.getRealSize(it)
                }.y
            }
            val percent = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardHeightPercentLandscape
                else -> keyboardHeightPercent
            }.getValue()
            Timber.d("keyboardHeightPx get(): baseType=${baseType}, base=${base}, percent=${percent}")
            return base * percent / 100
        }

    private val keyboardSidePaddingPx: Int
        get() {
            val value = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardSidePaddingLandscape
                else -> keyboardSidePadding
            }.getValue()
            return dp(value)
        }

    private val keyboardBottomPaddingPx: Int
        get() {
            val value = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardBottomPaddingLandscape
                else -> keyboardBottomPadding
            }.getValue()
            return dp(value)
        }

    @Keep
    private val onKeyboardSizeChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (keyboardSizePrefs.any { it.key == key }) {
            updateKeyboardSize()
        }
    }

    val keyboardView: View

    init {
        // MUST call before any operation
        setupScope()

        // restore punctuation mapping in case of InputView recreation
        fcitx.launchOnReady {
            punctuation.updatePunctuationMapping(it.statusAreaActionsCached)
        }

        // make sure KeyboardWindow's view has been created before it receives any broadcast
        windowManager.addEssentialWindow(keyboardWindow, createView = true)
        windowManager.addEssentialWindow(symbolPicker)
        windowManager.addEssentialWindow(emojiPicker)
        windowManager.addEssentialWindow(emoticonPicker)
        // show KeyboardWindow by default
        windowManager.attachWindow(KeyboardWindow)

        broadcaster.onImeUpdate(fcitx.runImmediately { inputMethodEntryCached })

        customBackground.imageDrawable = theme.backgroundDrawable(keyBorder)

        keyboardView = constraintLayout {
            // allow MotionEvent to be delivered to keyboard while pressing on padding views.
            // although it should be default for apps targeting Honeycomb (3.0, API 11) and higher,
            // but it's not the case on some devices ... just set it here
            isMotionEventSplittingEnabled = true
            add(customBackground, lParams {
                centerVertically()
                centerHorizontally()
            })
            add(kawaiiBar.view, lParams(matchParent, dp(KawaiiBarComponent.HEIGHT)) {
                topOfParent()
                centerHorizontally()
            })
            // 新增常用语浮层宿主：工具栏之下、Fcitx 键盘之上；隐藏时高度 0，键盘照常显示。
            add(phraseAddOverlayHost, lParams(matchParent, 0) {
                below(kawaiiBar.view)
            })
            add(leftPaddingSpace, lParams {
                below(kawaiiBar.view)
                startOfParent()
                bottomOfParent()
            })
            add(rightPaddingSpace, lParams {
                below(kawaiiBar.view)
                endOfParent()
                bottomOfParent()
            })
            add(windowManager.view, lParams {
                below(phraseAddOverlayHost)
                above(bottomPaddingSpace)
                /**
                 * set start and end constrain in [updateKeyboardSize]
                 */
            })
            add(bottomPaddingSpace, lParams {
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
                bottomOfParent()
            })
        }

        updateKeyboardSize()

        add(preedit.ui.root, lParams(matchParent, wrapContent) {
            above(keyboardView)
            centerHorizontally()
        })
        add(keyboardView, lParams(matchParent, wrapContent) {
            centerHorizontally()
            bottomOfParent()
        })
        add(popup.root, lParams(matchParent, matchParent) {
            centerVertically()
            centerHorizontally()
        })

        keyboardPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
        advancedPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
    }

    private fun updateKeyboardSize() {
        windowManager.view.updateLayoutParams {
            height = keyboardHeightPx
        }
        bottomPaddingSpace.updateLayoutParams {
            height = keyboardBottomPaddingPx
        }
        val sidePadding = keyboardSidePaddingPx
        if (sidePadding == 0) {
            // hide side padding space views when unnecessary
            leftPaddingSpace.visibility = GONE
            rightPaddingSpace.visibility = GONE
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToEnd = unset
                endToStart = unset
                startOfParent()
                endOfParent()
            }
        } else {
            leftPaddingSpace.visibility = VISIBLE
            rightPaddingSpace.visibility = VISIBLE
            leftPaddingSpace.updateLayoutParams {
                width = sidePadding
            }
            rightPaddingSpace.updateLayoutParams {
                width = sidePadding
            }
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToStart = unset
                endToEnd = unset
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
            }
        }
        preedit.ui.root.setPadding(sidePadding, 0, sidePadding, 0)
        kawaiiBar.view.setPadding(sidePadding, 0, sidePadding, 0)
        phraseAddOverlayHost.setPadding(sidePadding, 0, sidePadding, 0)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        bottomPaddingSpace.updateLayoutParams<LayoutParams> {
            bottomMargin = getNavBarBottomInset(insets)
        }
        return insets
    }

    /**
     * called when [InputView] is about to show, or restart
     */
    fun startInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean = false) {
        broadcaster.onStartInput(info, capFlags)
        returnKeyDrawable.updateDrawableOnEditorInfo(info)
        // Task 0 真机焦点恢复 spike 未通过前 PHRASE_INPUT_VIEW_RESTORE_ENABLED=false：
        // shouldRestorePhraseWindow() 恒为 false，始终按原逻辑回到 KeyboardWindow（失败回退安全）；
        // 目标绑定提交/手动打开面板仍可用，但 Activity 返回的 restore/搜索选中条目不会自动弹出；
        // 它们可能随返回后的锁定/过期/TTL 被清理，若仍保留则需用户手动打开面板才消费。
        // spike 通过后不能只改常量：需真机验收 + flag=true 下旧窗口 onDetached 受保护、新窗口
        // onAttached 成功消费 restore 的测试/验收。
        if (service.phraseSessionController.shouldRestorePhraseWindow()) {
            releaseHandwritingForLifecycle()
            windowManager.attachWindow(PhraseWindow())
            return
        }
        routeHandwriting(
            event = HandwritingRouteEvent.StartInput,
            info = info,
            capFlags = capFlags,
            physicalKeyboard = false,
            restarting = restarting,
            forceAttachKeyboard = false,
        )
    }

    /**
     * 更多菜单切换手写开关后重新路由（由服务 `rerouteHandwritingWindow` 调用；不启动 Activity）。
     *
     * @param info 当前新鲜 EditorInfo；null 时路由 fail-closed 回键盘。
     * @param capFlags 新鲜 CapabilityFlags。
     * @param physicalKeyboard 当前是否物理键盘模式。
     */
    internal fun applyHandwritingRouteForToggle(
        info: EditorInfo?,
        capFlags: CapabilityFlags,
        physicalKeyboard: Boolean,
    ) {
        routeHandwriting(
            event = HandwritingRouteEvent.Toggle,
            info = info,
            capFlags = capFlags,
            physicalKeyboard = physicalKeyboard,
            restarting = false,
            forceAttachKeyboard = true,
        )
    }

    /**
     * `onStartInput` 发现已有手写窗口时立即按新 EditorInfo/token 清理或重定向：
     * 敏感/TYPE_NULL/关闭/物理键盘/浮层 → 切回键盘；仍可用 → 替换为捕获新会话 token 的新窗口，
     * 清除旧会话笔迹，避免旧窗口在提交守卫下残留到 `onStartInputView`。
     *
     * @param info 新的 EditorInfo（可为 null，按 fail-closed 处理）。
     * @param capFlags 新的 CapabilityFlags。
     */
    internal fun onHandwritingStartInput(info: EditorInfo?, capFlags: CapabilityFlags) {
        val current = activeHandwritingWindow ?: return
        if (!windowManager.isAttached(current)) {
            current.releaseForLifecycle()
            activeHandwritingWindow = null
            return
        }
        routeHandwriting(
            event = HandwritingRouteEvent.StartInput,
            info = info,
            capFlags = capFlags,
            physicalKeyboard = !service.isVirtualKeyboardMode(),
            restarting = false,
            forceAttachKeyboard = true,
        )
    }

    /**
     * IME 窗口隐藏：释放当前手写窗口会话（保留窗口实例供 onWindowShown 重建）；幂等。
     */
    internal fun onHandwritingWindowHidden() {
        val current = activeHandwritingWindow ?: return
        if (!windowManager.isAttached(current)) {
            activeHandwritingWindow = null
            current.releaseForLifecycle()
            return
        }
        current.onWindowHidden()
    }

    /**
     * IME 窗口重新显示：若当前仍是手写窗口，则按最新 EditorInfo/token 重新路由并重建会话；
     * 已不满足条件时强制键盘。幂等。
     */
    internal fun onHandwritingWindowShown() {
        val current = activeHandwritingWindow ?: return
        if (!windowManager.isAttached(current)) {
            activeHandwritingWindow = null
            current.releaseForLifecycle()
            return
        }
        val info = service.currentInputEditorInfo
        val flags = info?.let { CapabilityFlags.fromEditorInfo(it) }
            ?: CapabilityFlags.DefaultFlags
        routeHandwriting(
            event = HandwritingRouteEvent.StartInput,
            info = info,
            capFlags = flags,
            physicalKeyboard = !service.isVirtualKeyboardMode(),
            restarting = true,
            forceAttachKeyboard = false,
        )
    }

    /** 物理键盘模式/输入视图被隐藏：释放手写会话并切回键盘，避免恢复时显示空画布。 */
    internal fun onHandwritingInputSuppressed() {
        val current = activeHandwritingWindow ?: return
        if (!windowManager.isAttached(current)) {
            activeHandwritingWindow = null
            current.releaseForLifecycle()
            return
        }
        current.releaseForLifecycle()
        activeHandwritingWindow = null
        windowManager.attachWindow(KeyboardWindow)
    }

    /** 当前是否正在显示手写窗口。 */
    internal fun isHandwritingWindowActive(): Boolean {
        val current = activeHandwritingWindow ?: return false
        return windowManager.isAttached(current)
    }

    /**
     * 返回键盘主路径（临时切回，不修改 enabled 偏好）：释放手写窗口、清理 active 引用并挂载键盘。
     * enabled 仍为 true 时，下一次 onStartInput/onStartInputView 或 InputView 主题重建会按 enabled
     * 重新进入手写；用户要长期停留在键盘需在更多菜单关闭手写开关。
     */
    internal fun backToKeyboardFromHandwriting() {
        val current = activeHandwritingWindow ?: return
        if (!windowManager.isAttached(current)) {
            activeHandwritingWindow = null
            current.releaseForLifecycle()
            return
        }
        current.releaseForLifecycle()
        activeHandwritingWindow = null
        windowManager.attachWindow(KeyboardWindow)
    }

    /** 输入会话结束：释放手写会话；若手写窗口仍挂载则切回键盘（保证下次显示不会停在空窗口）。 */
    internal fun onHandwritingFinishInput() {
        val current = activeHandwritingWindow
        activeHandwritingWindow = null
        if (current == null) return
        val attached = windowManager.isAttached(current)
        current.releaseForLifecycle()
        if (attached) {
            windowManager.attachWindow(KeyboardWindow)
        }
    }

    /** 生命周期释放（InputView 卸载/替换/服务销毁）：释放当前手写窗口会话与引用。 */
    internal fun releaseHandwritingForLifecycle() {
        val current = activeHandwritingWindow
        activeHandwritingWindow = null
        current?.releaseForLifecycle()
    }

    /**
     * 手写窗口路由核心：调用纯 JVM Router 并执行窗口切换。
     *
     * 关键守卫：
     * - `currentInputEditorInfo == null`/无会话 token/敏感/物理键盘/常用语浮层 → ShowKeyboard；
     * - 同会话手写窗口复用，否则新建窗口；
     * - 离开手写窗口时先释放其协程/后端，再挂载键盘（onDetached 幂等）。
     */
    private fun routeHandwriting(
        event: HandwritingRouteEvent,
        info: EditorInfo?,
        capFlags: CapabilityFlags,
        physicalKeyboard: Boolean,
        restarting: Boolean,
        forceAttachKeyboard: Boolean,
    ) {
        val tracked = activeHandwritingWindow
        val attached = tracked != null && windowManager.isAttached(tracked)
        if (tracked != null && !attached) {
            // 窗口已被更多菜单/主题重建/其他路径 detach：清理陈旧引用与残留会话。
            tracked.releaseForLifecycle()
            activeHandwritingWindow = null
        }
        val current = if (attached) tracked else null
        val currentWindow = when {
            attached -> HandwritingWindowKind.Handwriting
            windowManager.isAttached(keyboardWindow) -> HandwritingWindowKind.Keyboard
            else -> HandwritingWindowKind.Other
        }
        val request = HandwritingRouteRequest(
            enabled = handwritingPrefs.enabled.getValue(),
            editorInfoKnown = info != null && service.currentInputEditorInfo != null,
            sensitive = HandwritingPrivacyPolicy.isSensitive(info, capFlags),
            inputSessionToken = service.currentInputSessionToken(),
            currentWindow = currentWindow,
            activeHandwritingSessionToken = current?.sessionToken,
            physicalKeyboard = physicalKeyboard,
            phraseOverlayActive = PhraseAddOverlayInput.isActive(),
        )
        when (val route = handwritingRouter.route(event, request)) {
            is HandwritingWindowRoute.ShowHandwriting -> {
                val editorKey = HandwritingPrivacyPolicy.editorKeyOf(info)
                val token = request.inputSessionToken
                if (info == null || editorKey == null || token == null) {
                    showKeyboardWindow(
                        fromHandwriting = attached,
                        force = forceAttachKeyboard || event != HandwritingRouteEvent.StartInput ||
                            focusChangeResetKeyboard || !restarting,
                    )
                    return
                }
                if (!route.replace && attached && current != null) {
                    current.onWindowShown()
                } else {
                    current?.releaseForLifecycle()
                    val window = HandwritingWindow(
                        inputKey = editorKey,
                        capabilityFlags = capFlags,
                        sessionToken = token,
                        backToKeyboard = { backToKeyboardFromHandwriting() },
                        closeHandwriting = { service.setHandwritingEnabled(false) },
                        wifiOnly = { handwritingPrefs.wifiOnly.getValue() },
                        onWindowDetached = { detached ->
                            if (activeHandwritingWindow === detached) {
                                activeHandwritingWindow = null
                            }
                        },
                    )
                    activeHandwritingWindow = window
                    windowManager.attachWindow(window)
                }
            }
            HandwritingWindowRoute.ShowKeyboard -> {
                showKeyboardWindow(
                    fromHandwriting = attached,
                    force = forceAttachKeyboard || event != HandwritingRouteEvent.StartInput ||
                        focusChangeResetKeyboard || !restarting,
                )
            }
            HandwritingWindowRoute.Clear -> {
                if (attached) current?.releaseForLifecycle()
                activeHandwritingWindow = null
            }
        }
    }

    /**
     * 切回键盘窗口：若来自手写窗口则无条件释放并挂载键盘；否则按原有 `restarting` 语义决定是否
     * 重新挂载键盘（避免重启时无谓重建）。
     */
    private fun showKeyboardWindow(fromHandwriting: Boolean, force: Boolean) {
        if (fromHandwriting) {
            activeHandwritingWindow?.releaseForLifecycle()
            activeHandwritingWindow = null
            windowManager.attachWindow(KeyboardWindow)
            return
        }
        if (force) {
            windowManager.attachWindow(KeyboardWindow)
        }
    }

    override fun onStartHandleFcitxEvent() {
        val inputPanelData = fcitx.runImmediately { inputPanelCached }
        val inputMethodEntry = fcitx.runImmediately { inputMethodEntryCached }
        val statusAreaActions = fcitx.runImmediately { statusAreaActionsCached }
        arrayOf(
            FcitxEvent.InputPanelEvent(inputPanelData),
            FcitxEvent.IMChangeEvent(inputMethodEntry),
            FcitxEvent.StatusAreaEvent(
                FcitxEvent.StatusAreaEvent.Data(statusAreaActions, inputMethodEntry)
            )
        ).forEach { handleFcitxEvent(it) }
    }

    override fun handleFcitxEvent(it: FcitxEvent<*>) {
        when (it) {
            is FcitxEvent.CandidateListEvent -> {
                broadcaster.onCandidateUpdate(it.data)
            }
            is FcitxEvent.ClientPreeditEvent -> {
                preeditEmptyState.updatePreeditEmptyState(clientPreedit = it.data)
                broadcaster.onClientPreeditUpdate(it.data)
            }
            is FcitxEvent.InputPanelEvent -> {
                preeditEmptyState.updatePreeditEmptyState(preedit = it.data.preedit)
                broadcaster.onInputPanelUpdate(it.data)
            }
            is FcitxEvent.IMChangeEvent -> {
                broadcaster.onImeUpdate(it.data)
            }
            is FcitxEvent.StatusAreaEvent -> {
                punctuation.updatePunctuationMapping(it.data.actions)
                broadcaster.onStatusAreaUpdate(it.data.actions)
            }
            else -> {}
        }
    }

    fun updateSelection(start: Int, end: Int) {
        broadcaster.onSelectionUpdate(start, end)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        return kawaiiBar.handleInlineSuggestions(response)
    }

    // ---- IME 内新增常用语浮层 ----

    /**
     * 打开 IME 内新增常用语浮层（由 PhraseWindow 的 `+` 调用；不启动任何 Activity/Dialog）。
     *
     * 流程：登记浮层流程计数（保护旧 PhraseWindow detach 不锁定会话）→ 切回 Fcitx KeyboardWindow
     * 保持键盘可见 → 初始化控制器/卡片/输入接收器/锁监听 → 设置 FLAG_SECURE 并渲染。卡片显示在
     * 工具栏与键盘之间，输入经 [PhraseAddOverlayInput] 拦截 Fcitx 事件进入草稿。
     *
     * @param groupId 面板当前选中分组 id。
     * @param groups 可选分组（仅分组元数据）。
     * @return 成功打开返回 true；分组为空/已打开/正在关闭时返回 false。
     */
    internal fun openPhraseAddOverlay(groupId: Long?, groups: List<PhraseGroup>): Boolean {
        if (groups.isEmpty() || phraseAddOverlayController.isOpen || phraseAddOverlayClosing) return false
        if (PhraseAddOverlayInput.isActive()) return false
        val targetGroupId = groupId?.takeIf { id -> groups.any { it.id == id } }
            ?: groups.firstOrNull { !it.encrypted }?.id
            ?: groups.firstOrNull()?.id
            ?: return false
        PhraseUiController.selectGroup(targetGroupId)
        if (!phraseAddOverlayController.open(targetGroupId, groups)) return false
        // 物理键盘模式会隐藏 InputView（卡片随之不可见）：打开浮层前强制虚拟键盘模式。
        service.ensurePhraseAddOverlayVirtualKeyboard()
        phraseAddOverlayReattachRequested = false
        phraseAddOverlayReattachGroupId = null
        markPhraseAddOverlayGroupIfLocked()
        PhraseUiController.beginPhraseAddOverlayFlow()
        phraseAddOverlayFlowActive = true
        // 切回 Fcitx 键盘窗口：保持键盘可见，卡片位于键盘上方；旧 PhraseWindow.onDetached 由
        // 浮层流程计数保护，跳过关闭锁定，保留已解锁加密会话供保存使用。
        windowManager.attachWindow(KeyboardWindow)
        setPhraseAddOverlayHostHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        PhraseAddOverlayInput.register(this, phraseAddOverlayReceiver)
        if (!phraseAddOverlayLockListenerRegistered) {
            service.phraseSessionController.addLockListener(this, phraseAddOverlayLockListener)
            phraseAddOverlayLockListenerRegistered = true
        }
        applyPhraseAddOverlaySecurity(active = true)
        renderPhraseAddOverlay()
        return true
    }

    /** 按控制器当前状态刷新浮层卡片（草稿、分组、错误、保存中）。 */
    private fun renderPhraseAddOverlay() {
        val controller = phraseAddOverlayController
        if (!controller.isOpen) return
        phraseAddOverlayUi.render(
            title = controller.draft.titleText,
            content = controller.draft.contentText,
            focusedField = controller.draft.focusedField,
            groups = controller.groups,
            selectedGroupId = controller.selectedGroupId,
            error = controller.error,
            saving = controller.saving,
        )
        val renderedError = controller.error
        if (renderedError != phraseAddOverlayRenderedError) {
            phraseAddOverlayRenderedError = renderedError
            // post 到布局后再刷新，覆盖错误行/解锁按钮首次显示引起的高度变化。
            phraseAddOverlayHost.post { refreshImeInsetsForPhraseAddOverlay() }
        }
    }

    /**
     * 根据当前选中分组与 vault 状态标记加密组锁定错误（用于浮层内切换分组时立即提示并显示
     * “去解锁”操作）；普通/已解锁分组不在此设置错误。
     */
    private fun markPhraseAddOverlayGroupIfLocked() {
        val group = phraseAddOverlayController.groups
            .firstOrNull { it.id == phraseAddOverlayController.selectedGroupId } ?: return
        if (!group.encrypted) return
        val manager = PhraseVaultManager.peekInstance()
        if (manager == null || !manager.isUnlocked(group.id)) {
            phraseAddOverlayController.setError(PhraseAddError.GroupLocked)
        }
    }

    /**
     * “去解锁”操作：关闭浮层（清空草稿）并请求重新挂载的 PhraseWindow 自动进入该锁定加密组的
     * 既有面板内联解锁；解锁成功后由 PhraseWindow 提示用户重新点击 + 新增。
     */
    private fun requestUnlockForPhraseAddOverlay() {
        val controller = phraseAddOverlayController
        if (!controller.isOpen || controller.saving || phraseAddOverlayClosing) return
        val groupId = controller.selectedGroupId ?: return
        val group = controller.groups.firstOrNull { it.id == groupId } ?: return
        if (!group.encrypted) return
        val manager = PhraseVaultManager.peekInstance()
        if (manager != null && manager.isUnlocked(groupId)) {
            controller.clearError()
            renderPhraseAddOverlay()
            return
        }
        PhraseUiController.requestPhraseAddUnlock(groupId)
        finishPhraseAddOverlay(reattachPanel = true, savedGroupId = groupId)
    }

    /**
     * 保存浮层草稿：校验与分组/解锁判定后走既有仓库/加密管理器写入。
     *
     * 明文只存在于内存草稿与本协程局部变量；失败展示资源化错误并保留草稿，成功关闭浮层并立即
     * 重新挂载常用语面板刷新目标分组条目。写入过程不写 Intent/日志/SharedPreferences。
     */
    private fun savePhraseAddOverlay() {
        val controller = phraseAddOverlayController
        if (!controller.isOpen || controller.saving) return
        // 拼音/预编辑未提交时保存会丢失当前输入：拒绝保存并提示先完成或清空组合输入。
        if (service.hasPendingPhraseAddOverlayComposition()) {
            controller.setError(PhraseAddError.ComposingPending)
            renderPhraseAddOverlay()
            return
        }
        val manager = PhraseVaultManager.peekInstance()
        val unlockedGroupIds = manager?.let { vaultManager ->
            controller.groups
                .filter { it.encrypted && vaultManager.isUnlocked(it.id) }
                .map { it.id }
                .toSet()
        } ?: emptySet()
        when (val plan = controller.prepareSave(unlockedGroupIds)) {
            is PhraseAddSavePlan.Invalid -> {
                controller.setError(PhraseAddError.Validation(plan.error))
                renderPhraseAddOverlay()
            }
            PhraseAddSavePlan.GroupNotFound -> {
                controller.setError(PhraseAddError.GroupNotFound)
                renderPhraseAddOverlay()
            }
            is PhraseAddSavePlan.NeedsUnlock -> {
                controller.setError(PhraseAddError.GroupLocked)
                renderPhraseAddOverlay()
            }
            is PhraseAddSavePlan.Ready -> {
                if (!controller.beginSave()) return
                renderPhraseAddOverlay()
                val generation = phraseAddOverlayGeneration
                service.lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val repository = PhraseRepositories.getInstance(service)
                            val vaultManager = PhraseVaultManager.getInstance(service)
                            if (plan.encrypted) {
                                vaultManager.addEncryptedEntry(plan.group.id, plan.title, plan.content)
                                vaultManager.touch(plan.group.id)
                            } else {
                                repository.addPlainEntry(plan.group.id, plan.title, plan.content)
                            }
                        }
                        if (!isPhraseAddOverlayCurrent(generation)) return@launch
                        controller.finishSave()
                        finishPhraseAddOverlay(reattachPanel = true, savedGroupId = plan.group.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: PhraseException) {
                        if (!isPhraseAddOverlayCurrent(generation)) return@launch
                        controller.failSave(PhraseAddError.Validation(e.error))
                        renderPhraseAddOverlay()
                    } catch (e: PhraseVaultException) {
                        if (!isPhraseAddOverlayCurrent(generation)) return@launch
                        controller.failSave(
                            if (e.error == PhraseVaultError.NOT_UNLOCKED) {
                                PhraseAddError.GroupLocked
                            } else {
                                PhraseAddError.SaveFailed
                            }
                        )
                        renderPhraseAddOverlay()
                    } catch (e: Throwable) {
                        if (!isPhraseAddOverlayCurrent(generation)) return@launch
                        Timber.w("Phrase add overlay save failed: ${e.javaClass.simpleName}")
                        controller.failSave(PhraseAddError.SaveFailed)
                        renderPhraseAddOverlay()
                    }
                }
            }
        }
    }

    /** 迟到的保存结果是否仍属于当前打开且未关闭的浮层会话。 */
    private fun isPhraseAddOverlayCurrent(generation: Long): Boolean =
        generation == phraseAddOverlayGeneration &&
            phraseAddOverlayController.isOpen &&
            !phraseAddOverlayClosing

    /**
     * 关闭浮层（保存成功/取消）：立即清空草稿与卡片，保持输入桥处于关闭期吞掉 Fcitx reset 可能
     * 补发的提交，等待 reset 完成后注销输入桥/清理组合状态/清除 FLAG_SECURE，再重新挂载面板刷新。
     *
     * @param reattachPanel true 表示关闭后重新挂载 PhraseWindow 并刷新当前/目标分组条目。
     * @param savedGroupId 保存成功的目标分组 id；null 表示取消（沿用打开时/浮层内选中的分组）。
     */
    private fun finishPhraseAddOverlay(reattachPanel: Boolean, savedGroupId: Long? = null) {
        if (phraseAddOverlayClosing || phraseAddOverlayController.saving) return
        if (!phraseAddOverlayController.isOpen && !PhraseAddOverlayInput.isActive()) {
            if (reattachPanel) reattachPhrasePanel(savedGroupId)
            return
        }
        if (reattachPanel) {
            phraseAddOverlayReattachRequested = true
            phraseAddOverlayReattachGroupId =
                savedGroupId ?: phraseAddOverlayController.selectedGroupId
        } else {
            phraseAddOverlayReattachRequested = false
            phraseAddOverlayReattachGroupId = null
        }
        beginPhraseAddOverlayClose(refreshInsets = true)
    }

    /** 浮层激活/关闭期按物理 Back/Escape：显式取消浮层（清空草稿并重新挂载常用语面板）。 */
    internal fun cancelPhraseAddOverlayByBackKey() {
        if (!phraseAddOverlayController.isOpen && !PhraseAddOverlayInput.isActive()) return
        finishPhraseAddOverlay(reattachPanel = true)
    }

    /**
     * 统一关闭流程（保存成功/取消/Back/生命周期退出共用）：
     * 置关闭标记/代次 → 输入桥进入 closing（继续吞事件）→ 清草稿/卡片/锁监听 → 请求 Fcitx reset →
     * 等待 reset（带超时）并宽限一小段时间 → 注销输入桥 → 清服务组合态 → 清 FLAG_SECURE/流程计数，
     * 最后按请求重新挂载 PhraseWindow。生命周期清理不取消本协程，只取消 reattach 请求。
     */
    private fun beginPhraseAddOverlayClose(refreshInsets: Boolean) {
        if (phraseAddOverlayClosing) return
        phraseAddOverlayClosing = true
        phraseAddOverlayGeneration += 1L
        val closeGeneration = phraseAddOverlayGeneration
        // 先置 closing：清草稿/卡片期间及 reset 完成前，输入桥继续消费事件但丢弃内容。
        PhraseAddOverlayInput.beginClosing()
        clearPhraseAddOverlayState(refreshInsets)
        val resetJob = service.postFcitxJob { reset() }
        service.lifecycleScope.launch {
            try {
                withTimeoutOrNull(PHRASE_ADD_OVERLAY_CLOSE_TIMEOUT_MS) { resetJob.join() }
                delay(PHRASE_ADD_OVERLAY_CLOSE_GRACE_MS)
            } finally {
                // 生命周期清理不取消协程，只把 reattach 请求置 false；代次确保旧视图/旧会话
                // 的迟到结果不会清掉新 InputView 已注册的浮层状态。
                if (closeGeneration == phraseAddOverlayGeneration) {
                    PhraseAddOverlayInput.unregister(this@InputView)
                    // 新 InputView 可能已注册新浮层：桥仍激活时绝不重置其组合态/安全标记。
                    if (!PhraseAddOverlayInput.isActive()) {
                        service.clearPhraseComposingStateForOverlay()
                    }
                    applyPhraseAddOverlaySecurity(active = false)
                    endPhraseAddOverlayFlow()
                    phraseAddOverlayClosing = false
                    val shouldReattach = phraseAddOverlayReattachRequested &&
                        !PhraseAddOverlayInput.isActive()
                    val targetGroupId = phraseAddOverlayReattachGroupId
                    phraseAddOverlayReattachRequested = false
                    phraseAddOverlayReattachGroupId = null
                    if (shouldReattach) reattachPhrasePanel(targetGroupId)
                }
            }
        }
    }

    /**
     * 清空浮层草稿/视图/宿主高度并移除锁监听（不注销输入桥/流程计数/安全标记）。
     *
     * @param refreshInsets false 表示生命周期/卸载路径，不主动刷新 IME insets。
     */
    private fun clearPhraseAddOverlayState(refreshInsets: Boolean = true) {
        if (phraseAddOverlayController.isOpen) {
            phraseAddOverlayController.close()
            phraseAddOverlayUi.clearSensitive()
        }
        setPhraseAddOverlayHostHeight(0, refreshInsets = refreshInsets)
        if (phraseAddOverlayLockListenerRegistered) {
            service.phraseSessionController.removeLockListener(this)
            phraseAddOverlayLockListenerRegistered = false
        }
    }

    /**
     * 重新挂载常用语面板并刷新目标分组条目（仅当前仍停留在 Fcitx 键盘窗口时）。
     *
     * 面板挂载后立即读取仓库/已解锁会话，保存/取消后的新条目在本帧可见；不依赖下次打开面板。
     */
    private fun reattachPhrasePanel(groupId: Long?) {
        if (!windowManager.isAttached(keyboardWindow)) return
        groupId?.let { PhraseUiController.selectGroup(it) }
        windowManager.attachWindow(PhraseWindow())
    }

    /**
     * 服务/生命周期清理（InputView 卸载/替换、服务销毁、锁屏/锁定、窗口切换、键盘隐藏）：
     * 立即清空草稿/卡片/锁监听并取消重新挂载请求，然后走统一关闭流程（closing→reset→宽限期→
     * 注销桥→清组合态）；不直接注销输入桥，确保 reset 完成前事件仍被吞掉。
     */
    internal fun clearPhraseAddOverlayForLifecycle() {
        // 生命周期退出不重新挂载面板；若正在等待“去解锁”后的重新挂载，同时丢弃该请求。
        val hadPendingReattach = phraseAddOverlayReattachRequested
        phraseAddOverlayReattachRequested = false
        phraseAddOverlayReattachGroupId = null
        if (hadPendingReattach) PhraseUiController.clearPhraseAddUnlock()
        val hadOverlay = phraseAddOverlayController.isOpen ||
            PhraseAddOverlayInput.isActive() ||
            phraseAddOverlayFlowActive ||
            phraseAddOverlayClosing
        if (!hadOverlay) return
        if (!phraseAddOverlayClosing) {
            // 统一关闭流程：closing→清草稿→reset→宽限期→注销→清组合态；不在此直接注销桥。
            beginPhraseAddOverlayClose(refreshInsets = false)
        } else {
            // 已有正常关闭协程在等 reset：立即清草稿/卡片/锁监听，保留 reset 等待与桥关闭期。
            clearPhraseAddOverlayState(refreshInsets = false)
        }
    }

    /** 成对结束浮层流程计数（仅当前 InputView 登记过时执行）。 */
    private fun endPhraseAddOverlayFlow() {
        if (!phraseAddOverlayFlowActive) return
        phraseAddOverlayFlowActive = false
        PhraseUiController.endPhraseAddOverlayFlow()
    }

    /** 维护 IME 窗口截屏保护：浮层打开加 FLAG_SECURE，关闭且输入桥已注销时清除。 */
    private fun applyPhraseAddOverlaySecurity(active: Boolean) {
        val window = service.window?.window ?: return
        if (active) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else if (!PhraseAddOverlayInput.isActive()) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** 调整浮层宿主高度：0 隐藏（不占位），WRAP_CONTENT 显示卡片；并刷新 IME insets。 */
    private fun setPhraseAddOverlayHostHeight(newHeight: Int, refreshInsets: Boolean = true) {
        phraseAddOverlayHost.updateLayoutParams { height = newHeight }
        phraseAddOverlayHost.requestLayout()
        if (!refreshInsets) return
        refreshImeInsetsForPhraseAddOverlay()
        // 首次打开时高度/布局尚未完成，post 到下一帧再刷新一次，避免首帧 contentTopInsets 仍按旧高度。
        phraseAddOverlayHost.post { refreshImeInsetsForPhraseAddOverlay() }
    }

    /**
     * keyboardView 高度随卡片变化后刷新 IME insets（contentTopInsets/可触控区域），否则卡片可能
     * 落在旧触控区域外；仅在视图仍附着且输入视图处于显示状态时调用，避免键盘已隐藏/卸载时被
     * 误重新显示。
     */
    private fun refreshImeInsetsForPhraseAddOverlay() {
        if (isAttachedToWindow && service.isInputViewShown) {
            service.updateInputViewShown()
        }
    }

    override fun onDetachedFromWindow() {
        // InputView 卸载/替换不会触发当前 PhraseWindow.onDetached：由 Service 级清理释放物理键盘桥、
        // 内联解锁状态与 IME 窗口 FLAG_SECURE；传入 this 仅在它仍是当前 inputView 时生效，
        // 避免迟到的旧视图清理误伤新视图刚注册的状态。
        service.cleanupPhraseInlineUnlockForViewLifecycle(this)
        service.cleanupHandwritingForViewLifecycle(this)
        advancedPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        keyboardPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        // clear DynamicScope, implies that InputView should not be attached again after detached.
        scope.clear()
        super.onDetachedFromWindow()
    }

}

/** 浮层关闭等待 Fcitx reset 的超时（毫秒）：超时后仍注销输入桥并继续关闭流程。 */
private const val PHRASE_ADD_OVERLAY_CLOSE_TIMEOUT_MS = 500L

/** 浮层关闭在 reset 完成后的短暂宽限期（毫秒）：吞掉排队中的迟到提交事件。 */
private const val PHRASE_ADD_OVERLAY_CLOSE_GRACE_MS = 100L
