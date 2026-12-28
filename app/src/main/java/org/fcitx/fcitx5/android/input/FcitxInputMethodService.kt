/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.LruCache
import android.util.Size
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.core.KeyStates
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.core.ScancodeMapping
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeSession
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.cursor.CursorRange
import org.fcitx.fcitx5.android.input.cursor.CursorTracker
import org.fcitx.fcitx5.android.input.handwriting.HandwritingCommitPolicy
import org.fcitx.fcitx5.android.input.handwriting.HandwritingPrivacyPolicy
import org.fcitx.fcitx5.android.input.phrase.InputSessionTracker
import org.fcitx.fcitx5.android.input.phrase.PendingPhraseFill
import org.fcitx.fcitx5.android.input.phrase.PhraseAddOverlayInput
import org.fcitx.fcitx5.android.input.phrase.PhraseAppBackgroundObserver
import org.fcitx.fcitx5.android.input.phrase.PhraseEditorKey
import org.fcitx.fcitx5.android.input.phrase.PhraseFillRequest
import org.fcitx.fcitx5.android.input.phrase.PhraseFillTakeResult
import org.fcitx.fcitx5.android.input.phrase.PhraseInlineUnlockHardwareInput
import org.fcitx.fcitx5.android.input.phrase.PhraseKeyboardHideAction
import org.fcitx.fcitx5.android.input.phrase.PhraseKeyboardHidePolicy
import org.fcitx.fcitx5.android.input.phrase.PhraseLockReason
import org.fcitx.fcitx5.android.input.phrase.PhraseSessionController
import org.fcitx.fcitx5.android.input.phrase.PhraseSessionLockPolicy
import org.fcitx.fcitx5.android.input.phrase.PhraseTarget
import org.fcitx.fcitx5.android.input.phrase.PhraseTargetVerifier
import org.fcitx.fcitx5.android.input.phrase.PhraseVaultSession
import org.fcitx.fcitx5.android.input.phrase.PhraseUiStateHooks
import org.fcitx.fcitx5.android.link.AsrkbClipboardSyncBridge
import org.fcitx.fcitx5.android.link.VoiceInputClient
import org.fcitx.fcitx5.android.ui.phrase.PhraseUiController
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.alpha
import org.fcitx.fcitx5.android.utils.forceShowSelf
import org.fcitx.fcitx5.android.utils.inputMethodManager
import org.fcitx.fcitx5.android.utils.isTypeNull
import org.fcitx.fcitx5.android.utils.monitorCursorAnchor
import org.fcitx.fcitx5.android.utils.styledColorOrDefault
import org.fcitx.fcitx5.android.utils.styledFloat
import org.fcitx.fcitx5.android.utils.withBatchEdit
import splitties.bitflags.hasFlag
import splitties.bitflags.minusFlag
import splitties.bitflags.withFlag
import splitties.dimensions.dp
import timber.log.Timber
import kotlin.math.max

class FcitxInputMethodService : LifecycleInputMethodService() {
    private val asrkbClipboardSyncBridge by lazy { AsrkbClipboardSyncBridge(this) }

    private lateinit var fcitx: FcitxConnection

    private var jobs = Channel<Job>(capacity = Channel.UNLIMITED)

    private val cachedKeyEvents = LruCache<Int, KeyEvent>(78)
    private var cachedKeyEventIndex = 0

    /**
     * Saves MetaState produced by hardware keyboard with "sticky" modifier keys, to clear them in order.
     * See also [InputConnection#clearMetaKeyStates(int)](https://developer.android.com/reference/android/view/inputmethod/InputConnection#clearMetaKeyStates(int))
     */
    private var lastMetaState: Int = 0

    private lateinit var pkgNameCache: PackageNameCache

    /** 常用语输入会话目标跟踪器；主线程读写，记录当前宿主包名/EditorInfo/连接身份。 */
    private val phraseInputTracker = InputSessionTracker()

    /** 最近一次观测到的 `InputConnection` 对象；用于给每个连接实例分配不复用的身份 token。 */
    private var phraseTrackedConnection: InputConnection? = null

    /** 当前输入连接身份 token；0 表示无连接或连接已清理。 */
    private var phraseTrackedConnectionToken: Long = 0L

    /** 下一个连接身份 token；单调递增且不复用，避免旧连接 token 被新连接误认为同一实例。 */
    private var phraseNextConnectionToken: Long = 1L

    /** 把 Task 4 `PhraseUiController` 适配为会话控制器的纯 JVM 钩子。 */
    private val phraseUiStateHooks = object : PhraseUiStateHooks {
        /** 委托查询常用语 Activity 流程计数（不携带明文/密码）。 */
        override fun isActivityFlowActive(): Boolean = PhraseUiController.isActivityFlowActive()

        /** 委托查询是否有待恢复面板请求。 */
        override fun isRestorePending(): Boolean = PhraseUiController.peekRestore() != null

        /** 清理搜索选中的条目引用（仅 id）。 */
        override fun clearSelection() {
            PhraseUiController.clearSelection()
        }

        /** 清理待恢复面板请求（仅分组 id/来源）。 */
        override fun clearRestore() {
            PhraseUiController.clearRestore()
        }
    }

    /**
     * 生产加密仓库适配器：只在 `PhraseVaultManager` 已创建时操作。
     *
     * 键盘隐藏/屏幕关闭等生命周期事件可能发生在用户从未使用常用语时；通过 `peekInstance()`
     * 避免为了锁定而打开 `phrasedb`/Keystore。未创建 manager 即没有 DEK/pending 会话。
     */
    private val phraseVaultSession = object : PhraseVaultSession {
        /** 锁定已创建的 manager 的全部会话；未创建时无操作。 */
        override fun lockAll() {
            PhraseVaultManager.peekInstance()?.lockAll()
        }

        /** 丢弃未完成的 pending 解锁上下文（不锁定已解锁会话）；未创建时无操作。 */
        override fun cancelPendingUnlocks() {
            PhraseVaultManager.peekInstance()?.cancelUnlock()
        }

        /** 清理已创建 manager 的过期会话/pending；未创建时无操作。 */
        override fun sweepExpired() {
            PhraseVaultManager.peekInstance()?.sweepExpired()
        }

        /** 续期指定加密分组会话；未创建 manager 时无操作。 */
        override fun touch(groupId: Long) {
            PhraseVaultManager.peekInstance()?.touch(groupId)
        }

        /** 查询剩余 TTL；未创建 manager 视为锁定/过期（0）。 */
        override fun remainingTtlMs(groupId: Long): Long =
            PhraseVaultManager.peekInstance()?.remainingTtlMs(groupId) ?: 0L
    }

    /**
     * 常用语填充目标绑定、Activity 恢复与加密会话生命周期控制器。
     *
     * 首次访问时创建（不在 `Application.onCreate`/direct-boot 提前初始化）；时钟使用单调
     * `SystemClock.elapsedRealtime`，与 `PhraseVault` 的动态 TTL（设置页“解锁后自动锁定”，
     * 默认“直到熄屏”即无限 TTL）及 `max(60s, auto-lock TTL)` 的恢复保护 TTL（无限 TTL 时
     * 收敛回 60 秒）对齐；同时注入自动锁定模式 provider，使“直到熄屏”下仅熄屏/锁屏、服务销毁
     * 等安全事件丢弃会话。Activity、面板与服务共享同一实例，不持有明文/DEK。
     */
    internal val phraseSessionController: PhraseSessionController by lazy {
        PhraseSessionController(
            clock = SystemClock::elapsedRealtime,
            pendingFill = PendingPhraseFill(clock = SystemClock::elapsedRealtime),
            vault = phraseVaultSession,
            currentTarget = { currentPhraseTarget() },
            uiState = phraseUiStateHooks,
            onSecretsInvalidated = { reason ->
                if (PhraseSessionLockPolicy.shouldForceClearSecrets(reason)) {
                    MonicaBridgeSession.clearAll()
                } else {
                    // 外部 Monica 授权页短暂置前台（APP_BACKGROUNDED/APP_SWITCHED 等）时保留握手与
                    // 一次性 authToken；锁屏/熄屏/服务销毁走上面的强制清理。
                    MonicaBridgeSession.clearForExternalActivityLock()
                }
            },
            shouldPreserveRestoreTarget = { MonicaBridgeSession.isExternalAuthorizationActive() },
            // 恢复保护 TTL 跟随设置页“解锁后自动锁定”：至少 60 秒，5/15 分钟设置下同步延长；
            // “直到熄屏”的无限 TTL 由 restoreTtlMsFor 收敛回 60 秒，避免恢复保护永不过期。
            restoreTtlMsProvider = {
                PhraseSessionController.restoreTtlMsFor(
                    AppPrefs.getInstance().phrase.autoLockTimeout.getValue().timeoutMs
                )
            },
            // 生命周期事件是否丢弃 vault 会话由自动锁定模式决定：
            // 默认“直到熄屏”仅熄屏/锁屏/服务销毁锁定，其他超时模式保持原行为。
            autoLockTimeoutProvider = {
                AppPrefs.getInstance().phrase.autoLockTimeout.getValue()
            },
        )
    }

    /** 本应用 Activity 前后台观察者：最后一个 Activity 停止且未 finish 时立即锁定。 */
    private val phraseAppBackgroundObserver = PhraseAppBackgroundObserver {
        phraseSessionController.onAppBackgrounded()
    }

    /** 屏幕关闭接收器：收到 `ACTION_SCREEN_OFF` 时无条件锁定加密会话并清理 pending。 */
    private val phraseScreenOffReceiver = object : BroadcastReceiver() {
        /**
         * 处理系统广播；只响应 [Intent.ACTION_SCREEN_OFF]，不读取/输出任何用户数据。
         *
         * @param context 接收器上下文（可为 null）。
         * @param intent 广播 Intent；action 非屏幕关闭时忽略。
         */
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                phraseSessionController.onScreenOff()
            }
        }
    }

    private lateinit var decorView: View
    private lateinit var contentView: FrameLayout
    private var inputView: InputView? = null
    private var candidatesView: CandidatesView? = null

    private val navbarMgr = NavigationBarManager()
    private val inputDeviceMgr = InputDeviceManager { isVirtualKeyboard ->
        postFcitxJob {
            setCandidatePagingMode(if (isVirtualKeyboard) 0 else 1)
        }
        currentInputConnection?.monitorCursorAnchor(!isVirtualKeyboard)
        if (isVirtualKeyboard) {
            hideStatusIcon()
        } else {
            showStatusIcon(StatusIconMapping.fromEntry(fcitx.runImmediately { inputMethodEntryCached }))
            // 物理键盘模式隐藏 InputView：释放手写会话并回到键盘，避免恢复时显示空画布。
            inputView?.onHandwritingInputSuppressed()
        }
        window.window?.let {
            navbarMgr.evaluate(it, isVirtualKeyboard)
        }
    }

    private var capabilityFlags = CapabilityFlags.DefaultFlags

    /** 当前手写窗口捕获的输入会话 token；提交候选时必须与最新会话 token 相等。 */
    private var handwritingSessionToken: Long? = null

    private val selection = CursorTracker()

    val currentInputSelection: CursorRange
        get() = selection.latest

    private val composing = CursorRange()

    /** 浮层激活时是否吞掉了 Back/Escape 的按下事件；对应抬起仍须消费，避免漏给宿主/引擎。 */
    private var phraseAddOverlayBackKeyHeld = false

    /** 手写窗口激活时是否吞掉了 Back 按下事件；对应抬起仍须消费，避免漏给宿主/引擎。 */
    private var handwritingBackKeyHeld = false
    private var composingText = FormattedText.Empty

    private fun resetComposingState() {
        composing.clear()
        composingText = FormattedText.Empty
    }

    private var cursorUpdateIndex: Int = 0

    private var highlightColor: Int = DefaultHighlightColor

    private val prefs = AppPrefs.getInstance()
    private val inlineSuggestions by prefs.keyboard.inlineSuggestions
    private val ignoreSystemCursor by prefs.advanced.ignoreSystemCursor

    private val recreateInputViewPrefs: Array<ManagedPreference<*>> = arrayOf(
        prefs.keyboard.expandKeypressArea,
        prefs.advanced.disableAnimation,
        prefs.advanced.ignoreSystemWindowInsets,
    )

    /**
     * 清理面板内解锁在 IME 视图/服务生命周期边界的进程级状态。
     *
     * 由 `InputView.onDetachedFromWindow`、[replaceInputView]、[onDestroy] 以及新 `PhraseWindow`
     * 挂载时调用；不依赖旧 `PhraseWindow.onDetached`（InputView 卸载/替换/配置/主题变化不会触发它）。
     * - 无条件清空物理按键桥并调用当前窗口注册的释放回调（取消解锁协程、清零密码缓冲并锁组）；
     * - 无条件清除 IME 窗口 `FLAG_SECURE`，不依赖某个窗口实例自己的布尔标记。
     *
     * @param sourceInputView 调用方 InputView；仅当它仍是当前 [inputView] 时执行，避免迟到的旧视图
     *   `onDetachedFromWindow` 清掉新视图刚注册的桥/状态。null 表示强制清理（替换/销毁/新窗口挂载）。
     */
    internal fun cleanupPhraseInlineUnlockForViewLifecycle(sourceInputView: InputView? = null) {
        if (sourceInputView != null && inputView !== sourceInputView) return
        PhraseInlineUnlockHardwareInput.releaseActive()
        // IME 内新增常用语浮层同样依赖 InputView 生命周期：走统一关闭流程（closing→清草稿→
        // reset→宽限期→注销→清组合态），reset 完成前输入桥继续吞掉事件，不能在此直接释放。
        inputView?.clearPhraseAddOverlayForLifecycle()
        window.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /**
     * 当前输入会话 token（只读 helper）；手写窗口打开时捕获、提交候选时复核。
     *
     * @return 当前 `InputSessionTracker` 的 inputSessionId；无会话返回 null。
     */
    internal fun currentInputSessionToken(): Long? = phraseInputTracker.current()?.inputSessionId

    /** 当前是否虚拟键盘模式（物理键盘模式下手写必须放弃并回键盘）。 */
    internal fun isVirtualKeyboardMode(): Boolean = inputDeviceMgr.isVirtualKeyboard

    /**
     * 记录手写窗口打开时捕获的会话 token。
     *
     * @param token 输入会话 token。
     */
    internal fun beginHandwritingSession(token: Long?) {
        handwritingSessionToken = token
    }

    /**
     * 结束手写会话 token（隐藏/返回/关闭/切换字段）；幂等，只有匹配当前 token 或强制清空时生效。
     *
     * @param token 释放方持有的 token；null 表示强制清空。
     */
    internal fun endHandwritingSession(token: Long?) {
        if (token == null || handwritingSessionToken == token) {
            handwritingSessionToken = null
        }
    }

    /**
     * 打开手写窗口前清理输入状态：清 Fcitx 组合态并关闭新增常用语浮层，避免把未提交 preedit
     * 或浮层草稿带入手写。
     */
    internal fun prepareHandwritingInputWindow() {
        clearPhraseAddOverlayForLifecycle()
        resetComposingState()
        postFcitxJob { reset() }
    }

    /**
     * 提交手写候选文本（守卫式提交，迟到/敏感/无连接/浮层激活一律拒绝）。
     *
     * 校验：打开窗口时捕获的会话 token 与当前 `InputSessionTracker` token 一致；新鲜
     * `currentInputEditorInfo` 经隐私策略非敏感；`currentInputConnection` 非空；新增常用语浮层
     * 未激活。失败返回 false 且不触碰宿主 `InputConnection`，由窗口保留笔迹/候选。
     *
     * @param text 候选文本。
     * @return 成功提交返回 true。
     */
    fun commitHandwriting(text: String): Boolean {
        val info = currentInputEditorInfo
        val flags = info?.let { CapabilityFlags.fromEditorInfo(it) } ?: CapabilityFlags.DefaultFlags
        val allowed = HandwritingCommitPolicy.canCommit(
            expectedSessionToken = handwritingSessionToken,
            currentSessionToken = phraseInputTracker.current()?.inputSessionId,
            sensitive = HandwritingPrivacyPolicy.isSensitive(info, flags),
            inputConnectionAvailable = currentInputConnection != null,
            phraseOverlayActive = PhraseAddOverlayInput.isActive(),
            text = text,
        )
        if (!allowed) return false
        commitText(text)
        return true
    }

    /**
     * 当前输入框是否允许手写（新鲜 EditorInfo + 隐私策略）；未知 EditorInfo/敏感返回 false。
     *
     * @return 允许手写返回 true。
     */
    internal fun currentInputAllowsHandwriting(): Boolean {
        val info = currentInputEditorInfo ?: return false
        val flags = CapabilityFlags.fromEditorInfo(info)
        return !HandwritingPrivacyPolicy.isSensitive(info, flags)
    }

    /**
     * 重新路由手写窗口（更多菜单开关切换后调用）：使用新鲜 EditorInfo/CapabilityFlags，
     * 当前窗口为状态栏/键盘/手写时均按纯路由结果切换；不启动 Activity。
     */
    internal fun rerouteHandwritingWindow() {
        val info = currentInputEditorInfo
        val flags = info?.let { CapabilityFlags.fromEditorInfo(it) } ?: CapabilityFlags.DefaultFlags
        if (info != null) {
            capabilityFlags = flags
        }
        inputView?.applyHandwritingRouteForToggle(
            info = info,
            capFlags = flags,
            physicalKeyboard = !isVirtualKeyboardMode(),
        )
    }

    /**
     * 持久化手写开关并立即路由（窗口内“关闭手写”按钮/更多开关）。
     *
     * @param enabled 是否开启手写。
     */
    internal fun setHandwritingEnabled(enabled: Boolean) {
        AppPrefs.getInstance().handwriting.enabled.setValue(enabled)
        rerouteHandwritingWindow()
    }

    /**
     * 手写窗口生命周期清理（InputView 卸载/替换/服务销毁）；传入 source 时只在仍是当前
     * InputView 时执行，避免旧视图迟到清理误伤新视图。
     *
     * @param sourceInputView 调用方 InputView；null 表示强制清理。
     */
    internal fun cleanupHandwritingForViewLifecycle(sourceInputView: InputView? = null) {
        if (sourceInputView != null && inputView !== sourceInputView) return
        handwritingSessionToken = null
        inputView?.releaseHandwritingForLifecycle()
    }

    /**
     * 打开 IME 内新增常用语浮层（委托当前 InputView；无视图/分组为空时返回 false）。
     *
     * @param groupId 面板当前选中分组 id。
     * @param groups 可选分组（只含分组元数据，不含明文条目）。
     * @return 浮层成功打开返回 true。
     */
    internal fun openPhraseAddOverlay(groupId: Long?, groups: List<PhraseGroup>): Boolean =
        inputView?.openPhraseAddOverlay(groupId, groups) == true

    /**
     * 浮层打开时强制切回虚拟键盘模式，避免物理键盘模式隐藏 InputView 导致卡片不可见。
     *
     * 由 `InputView.openPhraseAddOverlay` 在控制器成功打开后调用；onKeyDown/onViewClicked/
     * onUpdateEditorToolType/onStartInputView 在浮层激活期间同样禁止切回物理键盘模式。
     */
    internal fun ensurePhraseAddOverlayVirtualKeyboard() {
        inputDeviceMgr.forceVirtualKeyboardForOverlay()
    }

    /**
     * 浮层是否仍有未提交的 Fcitx 组合/预编辑文本（拼音未选词等）。
     *
     * 保存前用于拒绝保存并提示用户先完成或清空当前输入，避免未提交 preedit 被丢弃；
     * 只读取服务/引擎缓存，不触碰宿主 InputConnection。
     *
     * @return 存在非空组合文本返回 true。
     */
    internal fun hasPendingPhraseAddOverlayComposition(): Boolean {
        val panelPreedit = fcitx.runImmediately { inputPanelCached.preedit }
        val clientPreedit = fcitx.runImmediately { clientPreeditCached }
        // 浮层激活时服务不跟踪 preedit（ClientPreedit 被拦截），以引擎缓存为准，避免旧 composing 误报。
        return panelPreedit.isNotEmpty() || clientPreedit.isNotEmpty()
    }

    /**
     * 浮层关闭时复位服务内的组合状态跟踪（宿主从未收到 composing text，无需清理宿主）。
     */
    internal fun clearPhraseComposingStateForOverlay() {
        resetComposingState()
    }

    /**
     * 新增常用语浮层的生命周期清理：交给 InputView 统一关闭流程（closing→清草稿→reset→
     * 宽限期→注销→清组合态），不在此直接释放输入桥，确保 reset 完成前事件继续被吞掉。
     *
     * 由服务级清理（InputView 卸载/替换、onDestroy、窗口切换、锁屏/失焦等）调用。
     */
    internal fun clearPhraseAddOverlayForLifecycle() {
        inputView?.clearPhraseAddOverlayForLifecycle()
    }

    /**
     * 工具栏窗口切换通知：Fcitx 键盘窗口不再是当前窗口而浮层仍激活时立即清理浮层，
     * 避免卡片残留在剪贴板/表情/状态等其他窗口上方。
     *
     * @param keyboardWindow 新挂载窗口是否为 Fcitx 键盘窗口。
     */
    internal fun onPhraseAddOverlayHostWindowChanged(keyboardWindow: Boolean) {
        if (!keyboardWindow && PhraseAddOverlayInput.isActive()) {
            clearPhraseAddOverlayForLifecycle()
        }
    }

    private fun replaceInputView(theme: Theme): InputView {
        // 替换视图前无条件清理旧 InputView 可能遗留的按键桥、内联解锁状态与 FLAG_SECURE。
        cleanupPhraseInlineUnlockForViewLifecycle()
        cleanupHandwritingForViewLifecycle()
        val newInputView = InputView(this, fcitx, theme)
        setInputView(newInputView)
        inputDeviceMgr.setInputView(newInputView)
        inputView = newInputView
        rerouteHandwritingWindowAfterViewRebuild()
        return newInputView
    }

    /**
     * InputView 重建（主题/配置切换）后按持久化 enabled 与当前 EditorInfo 重新路由手写：
     * 键盘可见时 enabled=true 且输入可用则重新进入手写；关闭/敏感/TYPE_NULL/物理键盘/浮层
     * 则保持键盘。未显示输入视图时不提前挂载。
     */
    private fun rerouteHandwritingWindowAfterViewRebuild() {
        if (!isInputViewShown) return
        val info = currentInputEditorInfo ?: return
        val flags = CapabilityFlags.fromEditorInfo(info)
        capabilityFlags = flags
        inputView?.applyHandwritingRouteForToggle(info, flags, !isVirtualKeyboardMode())
    }

    private fun replaceCandidateView(theme: Theme): CandidatesView {
        val newCandidatesView = CandidatesView(this, fcitx, theme)
        // replace CandidatesView manually
        contentView.removeView(candidatesView)
        // put CandidatesView directly under content view
        contentView.addView(newCandidatesView)
        inputDeviceMgr.setCandidatesView(newCandidatesView)
        candidatesView = newCandidatesView
        return newCandidatesView
    }

    private fun replaceInputViews(theme: Theme) {
        navbarMgr.evaluate(window.window!!, inputDeviceMgr.isVirtualKeyboard)
        replaceInputView(theme)
        replaceCandidateView(theme)
    }

    @Keep
    private val recreateInputViewListener = ManagedPreference.OnChangeListener<Any> { _, _ ->
        replaceInputView(ThemeManager.activeTheme)
    }

    @Keep
    private val recreateCandidatesViewListener = ManagedPreferenceProvider.OnChangeListener {
        replaceCandidateView(ThemeManager.activeTheme)
    }

    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener {
        replaceInputViews(it)
    }

    /**
     * Post a fcitx operation to [jobs] to be executed
     *
     * Unlike `fcitx.runOnReady` or `fcitx.launchOnReady` where
     * subsequent operations can start if the prior operation is not finished (suspended),
     * [postFcitxJob] ensures that operations are executed sequentially.
     */
    fun postFcitxJob(block: suspend FcitxAPI.() -> Unit): Job {
        val job = fcitx.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            fcitx.runOnReady(block)
        }
        jobs.trySend(job)
        return job
    }

    override fun onCreate() {
        fcitx = FcitxDaemon.connect(javaClass.name)
        lifecycleScope.launch {
            jobs.consumeEach { it.join() }
        }
        lifecycleScope.launch {
            fcitx.runImmediately { eventFlow }.collect {
                handleFcitxEvent(it)
            }
        }
        pkgNameCache = PackageNameCache(this)
        recreateInputViewPrefs.forEach {
            it.registerOnChangeListener(recreateInputViewListener)
        }
        prefs.candidates.registerOnChangeListener(recreateCandidatesViewListener)
        ThemeManager.addOnChangedListener(onThemeChangeListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            postFcitxJob {
                SubtypeManager.syncWith(enabledIme())
            }
        }
        super.onCreate()
        registerPhraseSessionHooks()
        asrkbClipboardSyncBridge.create()
        decorView = window.window!!.decorView
        contentView = decorView.findViewById(android.R.id.content)
        /**
         * On Android 12 or older, `resources.configuration` or `onConfigurationChanged(newConfig)`
         * would reuse the Configuration object, causing `lastKnownConfig` to change before diff
         */
        lastKnownConfig = Configuration(resources.configuration)
    }

    /**
     * 注册常用语会话生命周期钩子：屏幕关闭广播、本应用 Activity 前后台观察与每秒超时 tick。
     *
     * 只注册轻量监听；不初始化常用语仓库/Keystore（vault 适配器通过 `peekInstance()` 惰性访问）。
     */
    private fun registerPhraseSessionHooks() {
        registerReceiver(phraseScreenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        application.registerActivityLifecycleCallbacks(phraseAppBackgroundObserver)
        lifecycleScope.launch {
            while (isActive) {
                delay(PHRASE_TIMEOUT_TICK_MS)
                phraseSessionController.onTimeoutTick()
            }
        }
    }

    /**
     * 反注册常用语会话生命周期钩子；与 [registerPhraseSessionHooks] 成对调用。
     *
     * 接收器未注册时忽略反注册异常（例如服务创建中途失败），不输出任何用户数据。
     */
    private fun unregisterPhraseSessionHooks() {
        application.unregisterActivityLifecycleCallbacks(phraseAppBackgroundObserver)
        try {
            unregisterReceiver(phraseScreenOffReceiver)
        } catch (e: IllegalArgumentException) {
            Timber.w("Phrase screen-off receiver was not registered")
        }
    }

    private fun handleFcitxEvent(event: FcitxEvent<*>) {
        // 新增常用语浮层激活时在正常提交/转发之前拦截：提交文本进入浮层草稿，退格/Return 路由给
        // 浮层；ClientPreedit/DeleteSurrounding 不外泄到宿主 InputConnection。候选/preedit UI 仍由
        // InputView/CandidatesView 各自消费事件流渲染。
        if (handlePhraseAddOverlayEvent(event)) return
        when (event) {
            is FcitxEvent.CommitStringEvent -> {
                commitText(event.data.text, event.data.cursor)
            }
            is FcitxEvent.KeyEvent -> event.data.let event@{
                if (it.states.virtual) {
                    // KeyEvent from virtual keyboard
                    when (it.sym.sym) {
                        FcitxKeyMapping.FcitxKey_BackSpace -> handleBackspaceKey()
                        FcitxKeyMapping.FcitxKey_Return -> handleReturnKey()
                        FcitxKeyMapping.FcitxKey_Left -> handleArrowKey(KeyEvent.KEYCODE_DPAD_LEFT)
                        FcitxKeyMapping.FcitxKey_Right -> handleArrowKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                        else -> if (it.unicode > 0) {
                            commitText(Character.toString(it.unicode))
                        } else {
                            Timber.w("Unhandled Virtual KeyEvent: $it")
                        }
                    }
                } else {
                    // KeyEvent from physical keyboard (or input method engine forwardKey)
                    // use cached event if available
                    cachedKeyEvents.remove(it.timestamp)?.let { keyEvent ->
                        /**
                         * intercept the KeyEvent which would cause the default [android.text.method.QwertyKeyListener]
                         * to show a Gingerbread-style CharacterPickerDialog
                         */
                        if (keyEvent.unicodeChar == KeyCharacterMap.PICKER_DIALOG_INPUT.code) {
                            currentInputConnection?.sendKeyEvent(
                                KeyEvent(
                                    keyEvent.downTime, keyEvent.eventTime,
                                    keyEvent.action, keyEvent.keyCode,
                                    keyEvent.repeatCount, keyEvent.metaState, -1,
                                    keyEvent.scanCode, keyEvent.flags, keyEvent.source
                                )
                            )
                            return@event
                        }
                        currentInputConnection?.sendKeyEvent(keyEvent)
                        if (KeyEvent.isModifierKey(keyEvent.keyCode)) {
                            when (keyEvent.action) {
                                KeyEvent.ACTION_DOWN -> {
                                    // save current metaState when modifier key down
                                    lastMetaState = keyEvent.metaState
                                }
                                KeyEvent.ACTION_UP -> {
                                    // only clear metaState that would be missing when this modifier key up
                                    currentInputConnection?.clearMetaKeyStates(lastMetaState xor keyEvent.metaState)
                                    lastMetaState = keyEvent.metaState
                                }
                            }
                        }
                        return@event
                    }
                    // simulate key event
                    val keyCode = it.sym.keyCode
                    if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                        // recognized keyCode
                        val eventTime = SystemClock.uptimeMillis()
                        if (it.up) {
                            sendUpKeyEvent(eventTime, keyCode, it.states.metaState)
                        } else {
                            sendDownKeyEvent(eventTime, keyCode, it.states.metaState)
                        }
                    } else {
                        // no matching keyCode, commit character once on key down
                        if (!it.up && it.unicode > 0) {
                            commitText(Character.toString(it.unicode))
                        } else {
                            Timber.w("Unhandled Fcitx KeyEvent: $it")
                        }
                    }
                }
            }
            is FcitxEvent.ClientPreeditEvent -> {
                updateComposingText(event.data)
            }
            is FcitxEvent.DeleteSurroundingEvent -> {
                val (before, after) = event.data
                handleDeleteSurrounding(before, after)
            }
            is FcitxEvent.IMChangeEvent -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val im = event.data.uniqueName
                    val subtype = SubtypeManager.subtypeOf(im) ?: return
                    skipNextSubtypeChange = im
                    // [^1]: notify system that input method subtype has changed
                    switchInputMethod(InputMethodUtil.componentName, subtype)
                }
                if (inputDeviceMgr.evaluateOnInputMethodActivate()) {
                    showStatusIcon(StatusIconMapping.fromEntry(event.data))
                }
            }
            is FcitxEvent.SwitchInputMethodEvent -> {
                val (reason) = event.data
                if (reason != FcitxEvent.SwitchInputMethodEvent.Reason.CapabilityChanged &&
                    reason != FcitxEvent.SwitchInputMethodEvent.Reason.Other
                ) {
                    if (inputDeviceMgr.evaluateOnInputMethodSwitch()) {
                        // show inputView for [CandidatesView] when input method switched by user
                        forceShowSelf()
                    }
                }
            }
            else -> {}
        }
    }

    /**
     * 浮层激活时消费一条 Fcitx 事件（在正常 commit/forward 之前调用）。
     *
     * @param event Fcitx 事件。
     * @return true 表示事件已被浮层消费/抑制，调用方必须直接返回且不得触碰宿主连接；
     *   false 表示浮层未激活，走原服务路径。
     */
    private fun handlePhraseAddOverlayEvent(event: FcitxEvent<*>): Boolean {
        if (!PhraseAddOverlayInput.isActive()) return false
        return when (event) {
            is FcitxEvent.CommitStringEvent -> {
                PhraseAddOverlayInput.consumeCommitText(event.data.text)
                true
            }
            is FcitxEvent.KeyEvent -> consumePhraseAddOverlayKeyEvent(event.data)
            // 组合预编辑由 InputView/CandidatesView 渲染；不写入宿主 InputConnection。
            is FcitxEvent.ClientPreeditEvent -> true
            // 绝不向宿主发送删除指令。
            is FcitxEvent.DeleteSurroundingEvent -> true
            else -> false
        }
    }

    /**
     * 浮层激活时消费 Fcitx 按键事件（虚拟键盘与物理键盘）。
     *
     * 组合态内由 Fcitx 自己处理退格/候选（不会产生这里的事件）；这里只处理引擎未消费、原本会
     * 提交给宿主的按键：退格删除浮层字段末尾一个码点，Return 换行/切字段，其余可打印字符追加到
     * 草稿，无法映射的按键一律消费。绝不调用 `sendKeyEvent`/`sendDownUpKeyEvents`/
     * `currentInputConnection`。
     *
     * @param data Fcitx KeyEvent 数据。
     * @return true 表示已消费（本函数只在浮层激活时调用）。
     */
    private fun consumePhraseAddOverlayKeyEvent(data: FcitxEvent.KeyEvent.Data): Boolean {
        val up = data.up
        if (data.states.virtual) {
            // 虚拟键盘未被引擎消费的按键（原本会提交宿主/发宿主按键）全部改为操作浮层草稿。
            when (data.sym.sym) {
                FcitxKeyMapping.FcitxKey_BackSpace -> PhraseAddOverlayInput.consumeBackspace()
                FcitxKeyMapping.FcitxKey_Return -> PhraseAddOverlayInput.consumeReturn()
                else -> if (data.unicode > 0) {
                    PhraseAddOverlayInput.consumeCommitText(Character.toString(data.unicode))
                }
            }
            return true
        }
        val cached = cachedKeyEvents.remove(data.timestamp)
        if (cached != null) {
            if (cached.action == KeyEvent.ACTION_DOWN) {
                when (cached.keyCode) {
                    KeyEvent.KEYCODE_DEL -> PhraseAddOverlayInput.consumeBackspace()
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> PhraseAddOverlayInput.consumeReturn()
                    else -> if (!KeyEvent.isModifierKey(cached.keyCode)) {
                        val unicode = cached.unicodeChar
                        if (unicode > 0) {
                            PhraseAddOverlayInput.consumeCommitText(Character.toString(unicode))
                        }
                    }
                }
            }
            return true
        }
        // 无缓存事件的模拟按键事件：按 keyCode/unicode 安全路由，绝不发送给宿主应用。
        if (!up) {
            when (data.sym.keyCode) {
                KeyEvent.KEYCODE_DEL -> PhraseAddOverlayInput.consumeBackspace()
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> PhraseAddOverlayInput.consumeReturn()
                KeyEvent.KEYCODE_UNKNOWN -> if (data.unicode > 0) {
                    PhraseAddOverlayInput.consumeCommitText(Character.toString(data.unicode))
                }
                else -> Unit
            }
        }
        return true
    }

    private fun handleDeleteSurrounding(before: Int, after: Int) {
        if (PhraseAddOverlayInput.isActive()) return
        val ic = currentInputConnection ?: return
        if (before > 0) {
            selection.predictOffset(-before)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ic.deleteSurroundingTextInCodePoints(before, after)
        } else {
            ic.deleteSurroundingText(before, after)
        }
    }

    private fun handleBackspaceKey() {
        if (PhraseAddOverlayInput.isActive()) return
        val lastSelection = selection.latest
        if (lastSelection.isNotEmpty()) {
            selection.predict(lastSelection.start)
        } else if (lastSelection.start > 0) {
            selection.predictOffset(-1)
        }
        // In practice nobody (apart from ourselves) would set `privateImeOptions` to our
        // `DeleteSurroundingFlag`, leading to a behavior of simulating backspace key pressing
        // in almost every EditText.
        if (currentInputEditorInfo.privateImeOptions != DeleteSurroundingFlag ||
            currentInputEditorInfo.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL
        ) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        if (lastSelection.isEmpty()) {
            if (lastSelection.start <= 0) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                currentInputConnection.deleteSurroundingTextInCodePoints(1, 0)
            } else {
                currentInputConnection.deleteSurroundingText(1, 0)
            }
        } else {
            currentInputConnection.commitText("", 0)
        }
    }

    private fun handleReturnKey() {
        if (PhraseAddOverlayInput.isActive()) return
        currentInputEditorInfo.run {
            if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL ||
                imeOptions.hasFlag(EditorInfo.IME_FLAG_NO_ENTER_ACTION)
            ) {
                VoiceInputClient.onReturnKey()
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                return
            }
            if (actionLabel?.isNotEmpty() == true && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
                VoiceInputClient.onEditorAction()
                currentInputConnection.performEditorAction(actionId)
                return
            }
            when (val action = imeOptions and EditorInfo.IME_MASK_ACTION) {
                EditorInfo.IME_ACTION_UNSPECIFIED,
                EditorInfo.IME_ACTION_NONE -> {
                    VoiceInputClient.onReturnKey()
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                }
                else -> {
                    VoiceInputClient.onEditorAction()
                    currentInputConnection.performEditorAction(action)
                }
            }
        }
    }

    private fun handleArrowKey(keyCode: Int) {
        if (PhraseAddOverlayInput.isActive()) return
        val type = currentInputEditorInfo.inputType and InputType.TYPE_MASK_CLASS
        val variation = currentInputEditorInfo.inputType and InputType.TYPE_MASK_VARIATION
        if (type == InputType.TYPE_NULL ||
            // confirm URL suggestion in browser location bar, see also https://bugzilla.mozilla.org/show_bug.cgi?id=1999915
            type == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_URI
        ) {
            sendDownUpKeyEvents(keyCode)
            return
        }
        val (start, end) = currentInputSelection
        val offset = if (start == end) 1 else 0
        val target = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> start - offset
            KeyEvent.KEYCODE_DPAD_RIGHT -> end + offset
            else -> return
        }
        currentInputConnection.setSelection(target, target)
    }

    fun commitText(text: String, cursor: Int = -1) {
        // 浮层激活时提交文本（含 CommitAction 直提交/候选选中）只进入浮层草稿，绝不写入宿主。
        if (PhraseAddOverlayInput.isActive()) {
            PhraseAddOverlayInput.consumeCommitText(text)
            return
        }
        val ic = currentInputConnection ?: return
        // when composing text equals commit content, finish composing text as-is
        if (composing.isNotEmpty() && composingText.toString() == text) {
            val c = if (cursor == -1) text.length else cursor
            val target = composing.start + c
            resetComposingState()
            ic.withBatchEdit {
                if (selection.current.start != target) {
                    selection.predict(target)
                    ic.setSelection(target, target)
                }
                ic.finishComposingText()
            }
            return
        }
        // committed text should replace composing (if any), replace selected range (if any),
        // or simply prepend before cursor
        val start = if (composing.isEmpty()) selection.latest.start else composing.start
        resetComposingState()
        if (cursor == -1) {
            selection.predict(start + text.length)
            ic.commitText(text, 1)
        } else {
            val target = start + cursor
            selection.predict(target)
            ic.withBatchEdit {
                commitText(text, 1)
                setSelection(target, target)
            }
        }
    }

    /**
     * 将常用语明文提交到当前输入连接（Task 3 兼容入口，**生产禁止使用**）。
     *
     * 该重载只检查 [currentInputConnection] 是否存在，不校验目标身份/一次性 handle，属于
     * 绕过目标绑定填充的旧入口，仅为 Task 3 兼容与静态回归保留；新代码必须使用
     * [commitPhrase] 的 [PhraseFillRequest] 重载。存在时复用 [commitText] 的提交逻辑（处理
     * 组合输入与选区），不复制提交实现，也不写入剪贴板。必须在主线程调用。
     *
     * @param text 待提交的明文；调用方保证其来自已校验的常用语条目。
     * @return 当前存在输入连接并已提交返回 true；无输入连接返回 false。
     */
    @Deprecated(
        message = "Bypasses target binding; use commitPhrase(text, request, confirmed)",
        level = DeprecationLevel.WARNING,
    )
    fun commitPhrase(text: String): Boolean {
        if (PhraseAddOverlayInput.isActive()) return false
        if (currentInputConnection == null) return false
        commitText(text)
        return true
    }

    /**
     * 将常用语明文提交到当前输入连接，并原子消费一次性目标绑定请求（Task 5 真实提交入口）。
     *
     * 仅当 [PhraseFillRequest] 仍为当前 pending、未过期/未被替换，且当前活跃连接与目标校验通过
     * （普通明文按包名+字段匹配；secret 需强目标或 `confirmed = true` 的显式确认）时才提交；
     * 否则失败并清理 pending（被拒绝/过期/不匹配时）。成功路径复用 [commitText] 处理组合输入与
     * 选区，不写剪贴板、不复制提交逻辑。必须在 IME 主线程调用，保证“校验—消费—提交”原子。
     *
     * @param text 待提交明文；由调用方在已解锁会话/内存条目中读取，不来自 Intent/SharedPreferences。
     * @param request 一次性填充请求（含 handle/target/generation）；handle 会被消费。
     * @param confirmed 用户是否已显式确认目标（仅 weak secret 需要）。
     * @return 已提交返回 true；请求无效/目标不匹配/无输入连接返回 false。
     */
    fun commitPhrase(text: String, request: PhraseFillRequest, confirmed: Boolean = false): Boolean {
        if (PhraseAddOverlayInput.isActive()) return false
        val current = currentPhraseTarget()
        val result = phraseSessionController.takeForCommit(request.handle, confirmed)
        if (result !is PhraseFillTakeResult.Accepted) return false
        val accepted = result.request
        if (accepted.handle != request.handle) return false
        if (currentInputConnection == null || current == null || current.connectionToken == 0L) {
            phraseSessionController.clearPendingFill()
            return false
        }
        if (!PhraseTargetVerifier.isSameHostField(accepted.target, current)) {
            phraseSessionController.clearPendingFill()
            return false
        }
        commitText(text)
        return true
    }

    /**
     * 读取当前常用语输入目标（宿主包名 + EditorInfo 指纹 + 当前连接身份）。
     *
     * 基于 `InputSessionTracker` 最近一次 `onStartInput`/`onStartInputView` 记录，并通过
     * [currentPhraseConnectionToken] 实时刷新连接 token：连接实例变化时强目标校验会自动降级为
     * 待确认，不会把旧目标当成同一连接。必须在主线程调用。
     *
     * @return 当前目标；尚未开始输入/已 finish 时返回 null。
     */
    private fun currentPhraseTarget(): PhraseTarget? {
        val tracked = phraseInputTracker.current() ?: return null
        val token = currentPhraseConnectionToken()
        return if (tracked.connectionToken == token) {
            tracked
        } else {
            phraseInputTracker.onConnectionChanged(token)
        }
    }

    /**
     * 获取当前 `InputConnection` 的进程内身份 token。
     *
     * 通过对象引用比较（`!==`）检测实例变化并分配单调递增、不复用的 token；连接为 null 时返回 0，
     * 目标校验会据此拒绝提交。必须在主线程调用。
     *
     * @return 当前连接身份；无连接返回 0。
     */
    private fun currentPhraseConnectionToken(): Long {
        val connection = currentInputConnection ?: return 0L
        if (connection !== phraseTrackedConnection) {
            phraseTrackedConnection = connection
            phraseTrackedConnectionToken = phraseNextConnectionToken
            phraseNextConnectionToken += 1L
        }
        return phraseTrackedConnectionToken
    }

    /** 清空当前连接跟踪，使下次连接（即使对象复用）获得新 token。 */
    private fun resetPhraseConnectionTracking() {
        phraseTrackedConnection = null
        phraseTrackedConnectionToken = 0L
    }

    /**
     * 解析当前宿主应用包名。
     *
     * 通过 `currentInputBinding.uid` + 包名缓存解析；绑定为空或解析失败时返回空串（目标不可填充）。
     *
     * @return 宿主包名；未知时为空串。
     */
    private fun currentPhraseHostPackage(): String {
        val uid = currentInputBinding?.uid ?: return ""
        return pkgNameCache.forUid(uid)
    }

    /**
     * 判断宿主包名是否为本应用（Fcitx）。
     *
     * @param packageName 宿主包名。
     * @return 非空且等于本应用包名时返回 true。
     */
    private fun currentPhraseIsOwnApp(packageName: String): Boolean =
        packageName.isNotEmpty() && packageName == applicationContext.packageName

    /**
     * 从 `EditorInfo` 构造字段身份指纹；`hintText` 只以 SHA-256 指纹形式保存。
     *
     * @param attribute 当前 EditorInfo。
     * @return 字段身份指纹。
     */
    private fun phraseEditorKeyOf(attribute: EditorInfo): PhraseEditorKey =
        PhraseEditorKey.from(
            inputType = attribute.inputType,
            fieldId = attribute.fieldId,
            imeOptions = attribute.imeOptions,
            hintText = attribute.hintText?.toString(),
        )

    /**
     * 在 `onStartInput` 时更新输入会话跟踪器并通知会话控制器。
     *
     * @param attribute 当前 EditorInfo。
     */
    private fun trackPhraseInputStart(attribute: EditorInfo) {
        val packageName = currentPhraseHostPackage()
        val target = phraseInputTracker.onStartInput(
            packageName = packageName,
            editorKey = phraseEditorKeyOf(attribute),
            connectionToken = currentPhraseConnectionToken(),
            isOwnApp = currentPhraseIsOwnApp(packageName),
        )
        phraseSessionController.onInputSessionStarted(target)
    }

    /**
     * 在 `onStartInputView` 时更新 EditorInfo（若变化）；未变化时不重复触发会话事件。
     *
     * @param info 当前 EditorInfo。
     */
    private fun trackPhraseEditorInfo(info: EditorInfo) {
        val packageName = currentPhraseHostPackage()
        val target = phraseInputTracker.onEditorInfoUpdated(
            packageName = packageName,
            editorKey = phraseEditorKeyOf(info),
            connectionToken = currentPhraseConnectionToken(),
            isOwnApp = currentPhraseIsOwnApp(packageName),
        ) ?: return
        phraseSessionController.onInputSessionStarted(target)
    }

    private fun sendDownKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0) {
        if (PhraseAddOverlayInput.isActive()) return
        currentInputConnection?.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                ScancodeMapping.keyCodeToScancode(keyEventCode),
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
    }

    private fun sendUpKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0) {
        if (PhraseAddOverlayInput.isActive()) return
        currentInputConnection?.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                ScancodeMapping.keyCodeToScancode(keyEventCode),
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
    }

    /**
     * 文本编辑窗口：向宿主发送一次删除键（浮层激活时拒绝，不触碰宿主 InputConnection）。
     */
    fun sendBackspaceKeyEvent() {
        if (PhraseAddOverlayInput.isActive()) return
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    /**
     * 文本编辑窗口：执行宿主上下文菜单动作（全选/剪切/复制/粘贴）；浮层激活时拒绝。
     *
     * @param actionId `android.R.id.*` 上下文菜单动作 id。
     */
    fun performHostContextMenuAction(actionId: Int) {
        if (PhraseAddOverlayInput.isActive()) return
        currentInputConnection?.performContextMenuAction(actionId)
    }

    fun deleteSelection() {
        if (PhraseAddOverlayInput.isActive()) return
        val lastSelection = selection.latest
        if (lastSelection.isEmpty()) return
        selection.predict(lastSelection.start)
        currentInputConnection?.commitText("", 1)
    }

    fun sendCombinationKeyEvents(
        keyEventCode: Int,
        alt: Boolean = false,
        ctrl: Boolean = false,
        shift: Boolean = false
    ) {
        if (PhraseAddOverlayInput.isActive()) return
        var metaState = 0
        val eventTime = SystemClock.uptimeMillis()
        if (alt) {
            metaState = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT, metaState)
        }
        if (ctrl) {
            metaState = metaState.withFlag(KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, metaState)
        }
        if (shift) {
            metaState = metaState.withFlag(KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, metaState)
        }
        sendDownKeyEvent(eventTime, keyEventCode, metaState)
        sendUpKeyEvent(eventTime, keyEventCode, metaState)
        if (shift) {
            metaState = metaState.minusFlag(KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, metaState)
        }
        if (ctrl) {
            metaState = metaState.minusFlag(KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, metaState)
        }
        if (alt) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT)
        }
    }

    fun applySelectionOffset(offsetStart: Int, offsetEnd: Int = 0) {
        if (PhraseAddOverlayInput.isActive()) return
        val lastSelection = selection.latest
        currentInputConnection?.also {
            val start = max(lastSelection.start + offsetStart, 0)
            val end = max(lastSelection.end + offsetEnd, 0)
            if (start > end) return
            selection.predict(start, end)
            it.setSelection(start, end)
        }
    }

    fun cancelSelection() {
        if (PhraseAddOverlayInput.isActive()) return
        val lastSelection = selection.latest
        if (lastSelection.isEmpty()) return
        val end = lastSelection.end
        selection.predict(end)
        currentInputConnection?.setSelection(end, end)
    }

    private lateinit var lastKnownConfig: Configuration

    override fun onConfigurationChanged(newConfig: Configuration) {
        postFcitxJob { reset() }
        /**
         * skip keyboard|keyboardHidden changes, because we have [inputDeviceMgr]
         * skip uiMode (system light/dark mode) changes, because we have [onThemeChangeListener]
         * to replace InputView(s) when needed
         * [android.inputmethodservice.InputMethodService.onConfigurationChanged] would call
         * resetStateForNewConfiguration() which calls initViews() causes InputView(s) to be replaced again
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/inputmethodservice/InputMethodService.java#1984
         */
        val f = ActivityInfo.CONFIG_KEYBOARD or
                ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
                ActivityInfo.CONFIG_UI_MODE
        val diff = lastKnownConfig.diff(newConfig)
        Timber.d("onConfigurationChanged diff=$diff")
        /**
         * perform `super.onConfigurationChanged` only when `newConfig` diff fall outside "skipped" flags
         * we have to calculate the mask ourselves because nobody knows how `handledConfigChanges` works
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/inputmethodservice/InputMethodService.java#1876
         */
        if (diff and f != diff) {
            super.onConfigurationChanged(newConfig)
        }
        lastKnownConfig = Configuration(newConfig)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        asrkbClipboardSyncBridge.windowShown()
        inputView?.onHandwritingWindowShown()
        highlightColor =
            styledColorOrDefault(android.R.attr.colorAccent, DefaultHighlightColor).alpha(0.4f)
        InputFeedbacks.syncSystemPrefs()
    }

    override fun onWindowHidden() {
        VoiceInputClient.onInputViewHidden()
        asrkbClipboardSyncBridge.windowHidden()
        phraseAddOverlayBackKeyHeld = false
        handwritingBackKeyHeld = false
        // 窗口隐藏：释放手写会话（保留窗口实例供 onWindowShown 重建），避免迟到候选提交。
        inputView?.onHandwritingWindowHidden()
        handwritingSessionToken = null
        // 键盘隐藏/切应用：先走统一关闭流程（closing→清草稿→reset→宽限期→注销→清组合态），
        // 避免明文/组合态残留或 reset 完成前漏给宿主。
        clearPhraseAddOverlayForLifecycle()
        // 键盘/IME 窗口隐藏：锁屏状态无条件锁定；否则内部 Activity 流程期间跳过，其余情况锁定。
        handlePhraseKeyboardOrDeviceLocked()
        super.onWindowHidden()
    }

    /**
     * 处理键盘隐藏事件：设备已锁屏时无条件锁定；否则交给会话控制器按内部 Activity 流程判断。
     *
     * 使用 [KeyguardManager.isDeviceLocked] 区分“锁屏导致的隐藏”与“正常键盘隐藏/启动内部
     * Activity 导致的隐藏”，只读取系统状态，不记录/输出用户数据。
     */
    private fun handlePhraseKeyboardOrDeviceLocked() {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val action = PhraseKeyboardHidePolicy.decide(keyguard?.isDeviceLocked == true)
        when (action) {
            PhraseKeyboardHideAction.LOCK_DEVICE -> phraseSessionController.onDeviceLocked()
            PhraseKeyboardHideAction.KEYBOARD_HIDDEN -> phraseSessionController.onKeyboardHidden()
        }
    }

    override fun onCreateInputView(): View? {
        replaceInputViews(ThemeManager.activeTheme)
        // We will call `setInputView` by ourselves. This is fine.
        return null
    }

    override fun setInputView(view: View) {
        super.setInputView(view)
        // input method layout has not changed in 11 years:
        // https://android.googlesource.com/platform/frameworks/base/+/ae3349e1c34f7aceddc526cd11d9ac44951e97b6/core/res/res/layout/input_method.xml
        // expand inputArea to fullscreen
        contentView.findViewById<FrameLayout>(android.R.id.inputArea)
            .updateLayoutParams<ViewGroup.LayoutParams> {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
        /**
         * expand InputView to fullscreen, since [android.inputmethodservice.InputMethodService.setInputView]
         * would set InputView's height to [ViewGroup.LayoutParams.WRAP_CONTENT]
         */
        view.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private var inputViewLocation = intArrayOf(0, 0)

    override fun onComputeInsets(outInsets: Insets) {
        if (inputDeviceMgr.isVirtualKeyboard) {
            inputView?.keyboardView?.getLocationInWindow(inputViewLocation)
            outInsets.apply {
                contentTopInsets = inputViewLocation[1]
                visibleTopInsets = inputViewLocation[1]
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        } else {
            val n = decorView.findViewById<View>(android.R.id.navigationBarBackground)?.height ?: 0
            val h = decorView.height - n
            outInsets.apply {
                contentTopInsets = h
                visibleTopInsets = h
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        }
    }

    // always show InputView since we delegate CandidatesView's visibility to it
    @SuppressLint("MissingSuperCall")
    override fun onEvaluateInputViewShown() = true

    fun superEvaluateInputViewShown() = super.onEvaluateInputViewShown()

    override fun onEvaluateFullscreenMode() = false

    private fun forwardKeyEvent(event: KeyEvent): Boolean {
        // reason to use a self increment index rather than timestamp:
        // KeyUp and KeyDown events actually can happen on the same time
        val timestamp = cachedKeyEventIndex++
        cachedKeyEvents.put(timestamp, event)
        val sym = KeySym.fromKeyEvent(event)
        if (sym != null) {
            val states = KeyStates.fromKeyEvent(event)
            val up = event.action == KeyEvent.ACTION_UP
            postFcitxJob {
                sendKey(sym, states, event.scanCode, up, timestamp)
            }
            return true
        }
        Timber.d("Skipped KeyEvent: $event")
        return false
    }

    /**
     * 浮层激活时 Back/Escape 是否应作为取消键处理（不转发宿主/引擎）。
     *
     * @param keyCode Android KeyEvent 键码。
     * @return Back 或 Escape 返回 true。
     */
    private fun isPhraseAddOverlayBackKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // 面板内解锁激活时：物理键盘按键全部由解锁页消费，绝不转发到宿主应用/InputConnection。
        if (PhraseInlineUnlockHardwareInput.dispatch(event)) return true
        val overlayActive = PhraseAddOverlayInput.isActive()
        if (overlayActive) {
            // 浮层激活：禁止 evaluateOnKeyDown 切到物理键盘模式隐藏 InputView；Back/Escape 按下
            // 即显式取消浮层，其余物理按键只转发 Fcitx 引擎/由关闭期桥消费，绝不漏给宿主。
            if (isPhraseAddOverlayBackKey(keyCode)) {
                phraseAddOverlayBackKeyHeld = true
                // Back/Escape：显式取消浮层并清空草稿（重新挂载常用语面板），不吞死；抬起仍消费。
                inputView?.cancelPhraseAddOverlayByBackKey()
                return true
            }
            forwardKeyEvent(event)
            return true
        }
        // 手写窗口 Back 仅 best-effort：临时返回键盘（不改 enabled），不承诺一定被 IME 截获。
        if (keyCode == KeyEvent.KEYCODE_BACK && inputView?.isHandwritingWindowActive() == true) {
            handwritingBackKeyHeld = true
            inputView?.backToKeyboardFromHandwriting()
            return true
        }
        // request to show floating CandidatesView when pressing physical keyboard
        if (inputDeviceMgr.evaluateOnKeyDown(event, this)) {
            postFcitxJob {
                focus(true)
            }
            forceShowSelf()
        }
        return forwardKeyEvent(event) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        // 解锁页激活时同样消费抬起事件，避免任何按键进入 Fcitx 引擎/宿主应用。
        if (PhraseInlineUnlockHardwareInput.dispatch(event)) return true
        val overlayActive = PhraseAddOverlayInput.isActive()
        if (overlayActive || (phraseAddOverlayBackKeyHeld && isPhraseAddOverlayBackKey(keyCode))) {
            val cancelKey = isPhraseAddOverlayBackKey(keyCode)
            if (cancelKey) {
                phraseAddOverlayBackKeyHeld = false
                return true
            }
            forwardKeyEvent(event)
            return true
        }
        // 手写窗口 Back 按下已被消费：对应抬起同样消费，避免漏给宿主/引擎。
        if (handwritingBackKeyHeld && keyCode == KeyEvent.KEYCODE_BACK) {
            handwritingBackKeyHeld = false
            return true
        }
        return forwardKeyEvent(event) || super.onKeyUp(keyCode, event)
    }

    // Added in API level 14, deprecated in 29
    // it's needed because editors still use it even on API 36
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onViewClicked(focusChanged: Boolean) {
        super.onViewClicked(focusChanged)
        // 浮层激活期间禁止切到物理键盘模式隐藏 InputView/卡片。
        if (!PhraseAddOverlayInput.isActive()) {
            inputDeviceMgr.evaluateOnViewClicked(this)
        }
    }

    @RequiresApi(34)
    override fun onUpdateEditorToolType(toolType: Int) {
        super.onUpdateEditorToolType(toolType)
        // 浮层激活期间禁止切到物理键盘模式（touch 事件也不改变 InputView 可见性）。
        if (!PhraseAddOverlayInput.isActive()) {
            inputDeviceMgr.evaluateOnUpdateEditorToolType(toolType, this)
        }
    }

    private var firstBindInput = true

    override fun onBindInput() {
        // 新的输入绑定：旧连接身份失效，避免新客户端复用旧 token 被误判为同一 InputConnection。
        resetPhraseConnectionTracking()
        phraseInputTracker.onFinishInput()
        val uid = currentInputBinding.uid
        val pkgName = pkgNameCache.forUid(uid)
        Timber.d("onBindInput: uid=$uid pkg=$pkgName")
        postFcitxJob {
            // ensure InputContext has been created before focusing it
            activate(uid, pkgName)
        }
        if (firstBindInput) {
            firstBindInput = false
            // only use input method from subtype for the first `onBindInput`, because
            // 1. fcitx has `ShareInputState` option, thus reading input method from subtype
            //    everytime would ruin `ShareInputState=Program`
            // 2. im from subtype should be read once, when user changes input method from other
            //    app to a subtype of ours via system input method picker (on 34+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val subtype = inputMethodManager.currentInputMethodSubtype ?: return
                val im = SubtypeManager.inputMethodOf(subtype)
                postFcitxJob {
                    activateIme(im)
                }
            }
        }
    }

    /**
     * When input method changes internally (eg. via language switch key or keyboard shortcut),
     * we want to notify system that subtype has changed (see [^1]), then ignore the incoming
     * [onCurrentInputMethodSubtypeChanged] callback.
     * Input method should only be changed when user changes subtype in system input method picker
     * manually.
     */
    private var skipNextSubtypeChange: String? = null

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val im = SubtypeManager.inputMethodOf(newSubtype)
            Timber.d("onCurrentInputMethodSubtypeChanged: im=$im")
            // don't change input method if this "subtype change" was our notify to system
            // see [^1]
            if (skipNextSubtypeChange == im) {
                skipNextSubtypeChange = null
                return
            }
            postFcitxJob {
                activateIme(im)
            }
        }
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        VoiceInputClient.onStartInput(attribute, restarting)
        // update selection as soon as possible
        // sometimes when restarting input, onUpdateSelection happens before onStartInput, and
        // initialSel{Start,End} is outdated. but it's the client app's responsibility to send
        // right cursor position, try to workaround this would simply introduce more bugs.
        selection.resetTo(attribute.initialSelStart, attribute.initialSelEnd)
        phraseAddOverlayBackKeyHeld = false
        handwritingBackKeyHeld = false
        // 先启动浮层统一关闭（bridge closing 吞事件 + reset），桥仍激活时组合态由关闭流程
        // 在 reset/宽限期后统一清理，避免提前清空导致宿主收到残留 preedit。
        clearPhraseAddOverlayForLifecycle()
        if (!PhraseAddOverlayInput.isActive()) resetComposingState()
        val flags = CapabilityFlags.fromEditorInfo(attribute)
        capabilityFlags = flags
        // EditorInfo may change between onStartInput and onStartInputView
        inputDeviceMgr.notifyOnStartInput(attribute)
        Timber.d("onStartInput: initialSel=${selection.current}, restarting=$restarting")
        // 记录宿主包名/EditorInfo/连接身份并通知会话控制器；任何会话变化先校验/清理待填充请求。
        trackPhraseInputStart(attribute)
        // 已有手写窗口时在 onStartInput 即按新 EditorInfo/token 清理或重定向（敏感/TYPE_NULL/
        // 关闭/物理键盘/浮层回键盘；仍可用则替换为新会话窗口），不等 onStartInputView。
        handwritingSessionToken = null
        inputView?.onHandwritingStartInput(attribute, flags)
        val isNullType = attribute.isTypeNull()
        // wait until InputContext created/activated
        postFcitxJob {
            if (restarting) {
                // when input restarts in the same editor, focus out to clear previous state
                focus(false)
                // try focus out before changing CapabilityFlags,
                // to avoid confusing state of different text fields
            }
            // EditorInfo can be different in onStartInput and onStartInputView,
            // especially in browsers
            setCapFlags(flags)
            // for hardware keyboard, focus to allow switching input methods before onStartInputView
            if (!isNullType) {
                focus(true)
            }
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        Timber.d("onStartInputView: restarting=$restarting")
        // 浏览器等场景 EditorInfo 可能在 onStartInput 与 onStartInputView 之间变化；先更新目标，
        // 再让 InputView.startInput 决定是否恢复 PhraseWindow / 进入手写。
        trackPhraseEditorInfo(info)
        // 重新计算能力位，保证手写隐私判定与 KawaiiBar/引擎能力标志使用同一份新鲜 EditorInfo。
        capabilityFlags = CapabilityFlags.fromEditorInfo(info)
        postFcitxJob {
            focus(true)
        }
        if (inputDeviceMgr.evaluateOnStartInputView(
                info,
                this,
                forceVirtualKeyboard = PhraseAddOverlayInput.isActive(),
            )
        ) {
            // because onStartInputView will always be called after onStartInput,
            // editorInfo and capFlags should be up-to-date
            inputView?.startInput(info, capabilityFlags, restarting)
        } else {
            // 物理键盘模式隐藏 InputView：释放手写会话，下次虚拟键盘显示时重新路由。
            inputView?.onHandwritingInputSuppressed()
            if (currentInputConnection?.monitorCursorAnchor() != true) {
                if (!decorLocationUpdated) {
                    updateDecorLocation()
                }
                // anchor CandidatesView to bottom-left corner in case InputConnection does not
                // support monitoring CursorAnchorInfo
                candidatesView?.updateCursorAnchor(contentSize)
            }
            showStatusIcon(StatusIconMapping.fromEntry(fcitx.runImmediately { inputMethodEntryCached }))
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        // onUpdateSelection can left behind when user types quickly enough, eg. long press backspace
        cursorUpdateIndex += 1
        Timber.d("onUpdateSelection: old=[$oldSelStart,$oldSelEnd] new=[$newSelStart,$newSelEnd] cand=[$candidatesStart,$candidatesEnd]")
        handleCursorUpdate(
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
            cursorUpdateIndex
        )
        inputView?.updateSelection(newSelStart, newSelEnd)
        VoiceInputClient.onEditorEvent(this)
    }

    private val contentSize = floatArrayOf(0f, 0f)
    private val decorLocation = floatArrayOf(0f, 0f)
    private val decorLocationInt = intArrayOf(0, 0)
    private var decorLocationUpdated = false

    private fun updateDecorLocation() {
        contentSize[0] = contentView.width.toFloat()
        contentSize[1] = contentView.height.toFloat()
        decorView.getLocationOnScreen(decorLocationInt)
        decorLocation[0] = decorLocationInt[0].toFloat()
        decorLocation[1] = decorLocationInt[1].toFloat()
        // contentSize and decorLocation can be completely wrong,
        // when measuring right after the very first onStartInputView() of an IMS' lifecycle
        if (contentSize[0] > 0 && contentSize[1] > 0) {
            decorLocationUpdated = true
        }
    }

    private val anchorPosition = floatArrayOf(0f, 0f, 0f, 0f)

    override fun onUpdateCursorAnchorInfo(info: CursorAnchorInfo) {
        val bounds = info.getCharacterBounds(0)
        if (bounds != null) {
            // anchor to start of composing span instead of insertion mark if available
            val horizontal =
                if (candidatesView?.layoutDirection == View.LAYOUT_DIRECTION_RTL) bounds.right else bounds.left
            anchorPosition[0] = horizontal
            anchorPosition[1] = bounds.bottom
            anchorPosition[2] = horizontal
            anchorPosition[3] = bounds.top
        } else {
            anchorPosition[0] = info.insertionMarkerHorizontal
            anchorPosition[1] = info.insertionMarkerBottom
            anchorPosition[2] = info.insertionMarkerHorizontal
            anchorPosition[3] = info.insertionMarkerTop
        }
        // avoid calling `decorView.getLocationOnScreen` repeatedly
        if (!decorLocationUpdated) {
            updateDecorLocation()
        }
        if (anchorPosition.any(Float::isNaN)) {
            // anchor candidates view to bottom-left corner in case CursorAnchorInfo is invalid
            candidatesView?.updateCursorAnchor(contentSize)
            return
        }
        // params of `Matrix.mapPoints` must be [x0, y0, x1, y1]
        info.matrix.mapPoints(anchorPosition)
        val (xOffset, yOffset) = decorLocation
        anchorPosition[0] -= xOffset
        anchorPosition[1] -= yOffset
        anchorPosition[2] -= xOffset
        anchorPosition[3] -= yOffset
        candidatesView?.updateCursorAnchor(anchorPosition, contentSize)
    }

    private fun handleCursorUpdate(
        newSelStart: Int,
        newSelEnd: Int,
        newComposingStart: Int,
        newComposingEnd: Int,
        updateIndex: Int
    ) {
        if (PhraseAddOverlayInput.isActive()) {
            // 浮层激活：只记录宿主选区，绝不 restore composing region 或驱动引擎光标。
            selection.resetTo(newSelStart, newSelEnd)
            return
        }
        if (selection.consume(newSelStart, newSelEnd)) {
            // try restore composing range in case it was dropped by InputFilter
            // but only when prediction matches, since InputFilter can also change editor content
            // ref:
            // https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/widget/Editor.java#2083
            // https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/widget/TextView.java#7351
            if (newComposingStart == -1 && newComposingEnd == -1 && composing.isNotEmpty()) {
                currentInputConnection?.setComposingRegion(composing.start, composing.end)
            }
            return // do nothing if prediction matches
        } else {
            // cursor update can't match any prediction: it's treated as a user input
            selection.resetTo(newSelStart, newSelEnd)
        }
        // skip selection range update, we only care about selection cursor (zero width) here
        if (newSelStart != newSelEnd) return
        // do reset if composing is empty && input panel is not empty
        if (composing.isEmpty()) {
            postFcitxJob {
                if (!isEmpty()) {
                    Timber.d("handleCursorUpdate: reset")
                    reset()
                }
            }
            return
        }
        // check if cursor inside composing text
        if (composing.contains(newSelStart)) {
            if (ignoreSystemCursor) return
            // fcitx cursor position is relative to client preedit (composing text)
            val position = newSelStart - composing.start
            // move fcitx cursor when cursor position changed
            if (position != composingText.cursor) {
                // cursor in InvokeActionEvent counts by "UTF-8 characters"
                val codePointPosition = composingText.codePointCountUntil(position)
                postFcitxJob {
                    if (updateIndex != cursorUpdateIndex) return@postFcitxJob
                    Timber.d("handleCursorUpdate: move fcitx cursor to $codePointPosition")
                    moveCursor(codePointPosition)
                }
            }
        } else {
            Timber.d("handleCursorUpdate: focus out/in")
            resetComposingState()
            // cursor outside composing range, finish composing as-is
            currentInputConnection?.finishComposingText()
            // `fcitx.reset()` here would commit preedit after new cursor position
            // since we have `ClientUnfocusCommit`, focus out and in would do the trick
            postFcitxJob {
                focusOutIn()
            }
        }
    }

    // because setComposingText(text, cursor) can only put cursor at end of composing,
    // sometimes onUpdateSelection would receive event with wrong cursor position.
    // those events need to be filtered.
    // because of https://android.googlesource.com/platform/frameworks/base.git/+/refs/tags/android-11.0.0_r45/core/java/android/view/inputmethod/BaseInputConnection.java#851
    // it's not possible to set cursor inside composing text
    private fun updateComposingText(text: FormattedText) {
        if (PhraseAddOverlayInput.isActive()) return
        val ic = currentInputConnection ?: return
        val lastSelection = selection.latest
        ic.beginBatchEdit()
        if (composingText.spanEquals(text)) {
            // composing text content is up-to-date
            // update cursor only when it's not empty AND cursor position is valid
            if (text.length > 0 && text.cursor >= 0) {
                val p = text.cursor + composing.start
                if (p != lastSelection.start) {
                    Timber.d("updateComposingText: set Android selection ($p, $p)")
                    ic.setSelection(p, p)
                    selection.predict(p)
                }
            }
        } else {
            // composing text content changed
            Timber.d("updateComposingText: '$text' lastSelection=$lastSelection")
            if (text.isEmpty()) {
                if (composing.isEmpty()) {
                    // do not reset saved selection range when incoming composing
                    // and saved composing range are both empty:
                    // composing.start is invalid when it's empty.
                    selection.predict(lastSelection.start)
                } else {
                    // clear composing text, put cursor at start of original composing
                    selection.predict(composing.start)
                    composing.clear()
                }
                ic.setComposingText("", 1)
            } else {
                val start = if (composing.isEmpty()) lastSelection.start else composing.start
                composing.update(start, start + text.length)
                // skip cursor reposition when:
                // - preedit cursor is at the end
                // - cursor position is invalid
                if (text.cursor == text.length || text.cursor < 0) {
                    selection.predict(composing.end)
                    ic.setComposingText(text.toSpannedString(highlightColor), 1)
                } else {
                    val p = text.cursor + composing.start
                    selection.predict(p)
                    ic.setComposingText(text.toSpannedString(highlightColor), 1)
                    ic.setSelection(p, p)
                }
            }
            Timber.d("updateComposingText: composing=$composing")
        }
        composingText = text
        ic.endBatchEdit()
    }

    /**
     * Finish composing text and leave cursor position as-is.
     * Also updates internal composing state of [FcitxInputMethodService].
     */
    fun finishComposing() {
        if (PhraseAddOverlayInput.isActive()) return
        val ic = currentInputConnection ?: return
        if (composing.isEmpty()) return
        composing.clear()
        composingText = FormattedText.Empty
        ic.finishComposingText()
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        // ignore inline suggestion when disabled by user || using physical keyboard with floating candidates view
        if (!inlineSuggestions || !inputDeviceMgr.isVirtualKeyboard) return null
        val theme = ThemeManager.activeTheme
        val chipDrawable =
            if (theme.isDark) R.drawable.bkg_inline_suggestion_dark else R.drawable.bkg_inline_suggestion_light
        val chipBg = Icon.createWithResource(this, chipDrawable).setTint(theme.keyTextColor)
        val style = InlineSuggestionUi.newStyleBuilder()
            .setSingleIconChipStyle(
                ViewStyle.Builder()
                    .setBackgroundColor(Color.TRANSPARENT)
                    .setPadding(0, 0, 0, 0)
                    .build()
            )
            .setChipStyle(
                ViewStyle.Builder()
                    .setBackground(chipBg)
                    .setPadding(dp(10), 0, dp(10), 0)
                    .build()
            )
            .setTitleStyle(
                TextViewStyle.Builder()
                    .setLayoutMargin(dp(4), 0, dp(4), 0)
                    .setTextColor(theme.keyTextColor)
                    .setTextSize(14f)
                    .build()
            )
            .setSubtitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(theme.altKeyTextColor)
                    .setTextSize(12f)
                    .build()
            )
            .setStartIconStyle(
                ImageViewStyle.Builder()
                    .setTintList(ColorStateList.valueOf(theme.altKeyTextColor))
                    .build()
            )
            .setEndIconStyle(
                ImageViewStyle.Builder()
                    .setTintList(ColorStateList.valueOf(theme.altKeyTextColor))
                    .build()
            )
            .build()
        val styleBundle = UiVersions.newStylesBuilder()
            .addStyle(style)
            .build()
        val spec = InlinePresentationSpec
            .Builder(Size(0, 0), Size(Int.MAX_VALUE, Int.MAX_VALUE))
            .setStyle(styleBundle)
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(InlineSuggestionsRequest.SUGGESTION_COUNT_UNLIMITED)
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!inlineSuggestions || !inputDeviceMgr.isVirtualKeyboard) return false
        return inputView?.handleInlineSuggestions(response) == true
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        Timber.d("onFinishInputView: finishingInput=$finishingInput")
        handwritingBackKeyHeld = false
        inputView?.onHandwritingWindowHidden()
        clearPhraseAddOverlayForLifecycle()
        // 键盘隐藏的锁定统一在 onWindowHidden 处理（避免 onFinishInputView/onWindowHidden 双次
        // 通知）；焦点丢失由 onFinishInput -> onFocusLost 处理。
        VoiceInputClient.onInputViewHidden()
        decorLocationUpdated = false
        inputDeviceMgr.onFinishInputView()
        if (!PhraseAddOverlayInput.isActive()) {
            currentInputConnection?.apply {
                finishComposingText()
                monitorCursorAnchor(false)
            }
            resetComposingState()
        }
        postFcitxJob {
            focusOutIn()
        }
        hideStatusIcon()
        showingDialog?.dismiss()
    }

    override fun onFinishInput() {
        Timber.d("onFinishInput")
        phraseAddOverlayBackKeyHeld = false
        handwritingBackKeyHeld = false
        clearPhraseAddOverlayForLifecycle()
        // 手写窗口：结束会话、释放协程/后端并切回键盘；提交 token 立即失效。
        inputView?.onHandwritingFinishInput()
        handwritingSessionToken = null
        // 输入会话结束/焦点丢失：清空连接身份与跟踪目标；非内部 Activity 流程时锁定加密会话。
        resetPhraseConnectionTracking()
        phraseInputTracker.onFinishInput()
        phraseSessionController.onFocusLost()
        VoiceInputClient.onFinishInput()
        postFcitxJob {
            focus(false)
        }
        capabilityFlags = CapabilityFlags.DefaultFlags
    }

    override fun onUnbindInput() {
        // 输入连接解绑（IME 切换/客户端解绑）：先走浮层统一关闭，再通知会话控制器并清空本地跟踪。
        clearPhraseAddOverlayForLifecycle()
        cleanupHandwritingForViewLifecycle()
        phraseSessionController.onInputUnbound()
        resetPhraseConnectionTracking()
        phraseInputTracker.onFinishInput()
        cachedKeyEvents.evictAll()
        cachedKeyEventIndex = 0
        cursorUpdateIndex = 0
        // currentInputBinding can be null on some devices under some special Multi-screen mode
        val uid = currentInputBinding?.uid ?: return
        Timber.d("onUnbindInput: uid=$uid")
        postFcitxJob {
            deactivate(uid)
        }
    }

    override fun onDestroy() {
        // InputView/Service 销毁路径不保证经过 PhraseWindow.onDetached：先无条件清理按键桥、
        // 内联解锁状态与 IME 窗口 FLAG_SECURE。
        cleanupPhraseInlineUnlockForViewLifecycle()
        cleanupHandwritingForViewLifecycle()
        // IME 服务销毁：无条件清空会话/待填充/恢复状态，并反注册本服务的生命周期钩子。
        phraseSessionController.onServiceDestroyed()
        unregisterPhraseSessionHooks()
        VoiceInputClient.onServiceDestroyed(this)
        asrkbClipboardSyncBridge.destroy()
        recreateInputViewPrefs.forEach {
            it.unregisterOnChangeListener(recreateInputViewListener)
        }
        prefs.candidates.unregisterOnChangeListener(recreateCandidatesViewListener)
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        super.onDestroy()
        // Fcitx might be used in super.onDestroy()
        FcitxDaemon.disconnect(javaClass.name)
    }

    private var showingDialog: Dialog? = null

    fun showDialog(dialog: Dialog) {
        showingDialog?.dismiss()
        dialog.window?.also {
            it.attributes.apply {
                token = decorView.windowToken
                type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            }
            it.addFlags(
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            )
            it.setDimAmount(styledFloat(android.R.attr.backgroundDimAmount))
        }
        dialog.setOnDismissListener {
            showingDialog = null
        }
        dialog.show()
        showingDialog = dialog
    }

    @Suppress("ConstPropertyName")
    companion object {
        const val DefaultHighlightColor = 0x008577  // material_deep_teal_500
        const val DeleteSurroundingFlag = "org.fcitx.fcitx5.android.DELETE_SURROUNDING"

        /** 常用语加密会话超时检查间隔（毫秒）；用于动态 TTL（默认“直到熄屏”即无限 TTL，未注入设置时兜底 60 秒）过期与过期 pending 清理。 */
        private const val PHRASE_TIMEOUT_TICK_MS = 1_000L
    }
}
