/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeSession
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.phrase.PhraseAutoLockTimeout
import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseCryptoException
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultPolicy
import org.fcitx.fcitx5.android.data.phrase.db.PhraseRepositories
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.ui.phrase.PhraseActivityContract
import org.fcitx.fcitx5.android.ui.phrase.PhraseActivitySource
import org.fcitx.fcitx5.android.ui.phrase.PhraseUiController
import org.fcitx.fcitx5.android.ui.phrase.PhraseUnlockMessages
import splitties.views.dsl.core.withTheme
import timber.log.Timber

/**
 * 常用语面板窗口（Task 3 最小真实实现）。
 *
 * 职责边界：
 * - 从 [PhraseRepositories] 观察分组、从 [PhraseVaultManager.entries] 读取当前分组的可展示条目；
 *   普通组直接读取明文条目，加密组只在 `isUnlocked` 为 true 时收集解密结果，锁定/过期时立即
 *   清空适配器并显示锁定态；
 * - 状态归约全部交给 [PhrasePanelReducer]，窗口只负责数据加载、生命周期与把快照渲染到 [PhraseUi]；
 * - 点击条目经 [onFill] 通过 [PhraseSessionController.offerFill] 绑定当前输入目标并生成一次性请求，
 *   再由 [FcitxInputMethodService.commitPhrase] 校验目标/消费 handle 后提交；weak secret 弹出显式
 *   确认（显示目标应用与条目标题）；返回 false 时提示“请先聚焦输入框”；不写剪贴板；
 * - 加密组条目点击前重新校验解锁会话并 `touch` 续期，过期则回到锁定态，绝不提交残留明文；
 * - 面板关闭（[onDetached]）时取消所有在途解锁/校验协程并清零密码缓冲，调用
 *   `cancelUnlock()` 丢弃 pending 解锁上下文（不锁定已解锁会话），再按设置 `lockOnPanelClose`
 *   （默认开启）与自动锁定模式决定是否 `lockAll()`：选择“直到熄屏”（默认）或关闭该开关时仅
 *   清理 UI/待填充状态，不锁定 vault 会话；只有其他超时模式且开关开启时才立即 `lockAll()`；
 *   锁屏/熄屏/服务销毁仍无条件锁定；
 * - Task 4 接线：标题栏扩展提供管理/搜索入口（`PhraseManageActivity`/`PhraseSearchActivity`）与
 *   IME 内新增浮层入口（`PhraseAddOverlayInput` + `InputView` 键盘上方卡片，不启动 Activity）；
 *   条目长按提供编辑/删除（删除需确认，编辑仍走既有 `PhraseEditActivity`）；启动内部 Activity 前
 *   登记 `PhraseUiController` 待恢复分组并调用 [PhraseSessionController.onInternalActivityLaunched]
 *   记录宿主目标；
 * - 面板内解锁（用户已批准的改进）：锁定分组 tab 与锁定态解锁按钮进入 [PhraseInlineUnlockController]
 *   驱动的页内解锁，不弹 AlertDialog/不收起输入法；密码由 [PhraseUnlockKeyboard] 输入到固定缓冲
 *   （可打印非空白 ASCII；空组需二次输入确认），成功经既有 `unlockWithPassword`/
 *   `initializeWithPassword` 校验后刷新条目。已知备用密码长度（非敏感 UX 元数据）时，输入达到
 *   该长度即自动提交一次（屏幕安全键盘与物理键盘共用 `onInlineCharacter` 路径）；旧密码无元
 *   数据时首次仍需手动“解锁”，成功解锁后由 `PhraseVaultManager` 记录长度，下次自动解锁；空组
 *   SETUP 第二轮达到首轮长度时自动比较并提交，首轮仍由用户手动点“下一步”。
 *   `CONFIGURED_FINGERPRINT` 与 `FINGERPRINT_ONLY` 提供
 *   指纹次要按钮，所有模式提供“完整解锁页”次要出口：二者显式启动既有透明 `PhraseUnlockActivity`
 *   （系统 BiometricPrompt/系统键盘非 ASCII 密码只能经 Activity 完成）；面板内密码提交路径不启动
 *   Activity。内联解锁期间 IME 服务消费全部物理按键（ASCII/退格/Enter 路由到本状态机，绝不
 *   转发宿主应用），IME 窗口开启 `FLAG_SECURE`，退出/卸载时清零密码缓冲；
 * - 旧窗口 detach 与 Activity 流程协调：Activity 运行中或仍有待恢复请求时跳过面板 detach 的
 *   `cancelUnlock()`（仅清 pending）与 `lockAll()`，避免取消进行中的 pending handle 或清掉刚
 *   解锁的会话；返回后面板
 *   消费待恢复分组与搜索选中条目；正常关闭面板仅在有限超时模式且开关开启时锁定，“直到熄屏”
 *   模式只清理 UI 状态。键盘隐藏/锁屏/后台/超时的全局策略由 [PhraseSessionController] 与 IME
 *   Service 生命周期接线补齐。
 *
 * 线程：UI 与状态字段只在主线程读写；仓库/解密在 IO 调度器执行，结果回到主线程渲染。
 * 安全：不记录条目内容/标题/密文/密钥；不把标题/内容放入 Intent；窗口销毁时取消协程并清空条目引用。
 */
class PhraseWindow : InputWindow.ExtendedInputWindow<PhraseWindow>() {

    companion object {
        /** 加密会话锁定状态轮询间隔（毫秒）：会话过期后尽快清空已显示的明文。 */
        private const val VAULT_LOCK_POLL_INTERVAL_MS = 1_000L
    }

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val theme by manager.theme()

    private val snackbarCtx by lazy {
        context.withTheme(R.style.InputViewSnackbarTheme)
    }
    private var snackbarInstance: Snackbar? = null

    private val adapter by lazy {
        PhraseAdapter(
            theme = theme,
            onEntryClick = { entry -> onFill(entry) },
            onEntryLongClick = { entry -> onEntryLongPress(entry) },
            onEntryEdit = { entry -> onEntryEditRequested(entry) },
            onEntryDelete = { entry -> onEntryDeleteRequested(entry) },
            onEntryCollapse = { entry -> collapseEntry(entry) },
        )
    }

    private val ui by lazy {
        PhraseUi(context, theme).apply {
            entryList.adapter = this@PhraseWindow.adapter
            groupTabs.setOnGroupClickListener { group -> onGroupTabClicked(group) }
            setOnExtensionClickListeners(
                onManage = { launchManage() },
                onSearch = { launchSearch() },
                onAdd = { openAddOverlay() },
            )
            setOnUnlockClickListener { onUnlockRequested() }
            // 面板内解锁：安全键盘与页内按钮只驱动本地状态机，不启动 Activity/AlertDialog。
            unlockUi.setListeners(
                onCharacter = { char -> onInlineCharacter(char) },
                onBackspace = { onInlineBackspace() },
                onSubmit = { submitInlineUnlock() },
                onCancel = { cancelInlineUnlock() },
                onFingerprint = { onInlineFingerprintRequested() },
                onFullUnlock = { onInlineFullUnlockRequested() },
            )
        }
    }

    /** 当前显示在 IME 窗口上的对话框（条目长按菜单/删除确认）；卸载时关闭，避免泄漏明文标题。 */
    private var activeDialog: AlertDialog? = null

    /** 面板内解锁状态机（密码缓冲、本地校验、提交代次与迟到结果隔离）。 */
    private val inlineUnlock = PhraseInlineUnlockController()

    /** 读取分组解锁方式（密码包装/节流状态）的协程。 */
    private var inlineUnlockJob: Job? = null

    /** 面板内密码校验协程。 */
    private var inlineSubmitJob: Job? = null

    /** 密码冷却剩余时间轮询协程。 */
    private var inlineCooldownJob: Job? = null

    /** 面板内解锁无操作超时清理协程。 */
    private var inlineIdleTimeoutJob: Job? = null

    private var repository: PhraseRepository? = null
    private var vaultManager: PhraseVaultManager? = null

    private var groups: List<PhraseGroup> = emptyList()
    private var selectedGroupId: Long? = null
    private var loadedGroupId: Long? = null
    private var entries: List<PhraseEntry> = emptyList()
    private var vaultLocked: Boolean = false
    private var panelError: PhrasePanelError? = null

    /** 当前唯一长按展开的条目 id；null 表示全部折叠。切换分组/锁定/清空时重置。 */
    private var expandedEntryId: Long? = null

    /** 由新增浮层“去解锁”进入的内联解锁目标分组；成功后提示用户重新点击 + 新增。 */
    private var pendingAddUnlockPromptGroupId: Long? = null

    private var groupsJob: Job? = null
    private var entriesJob: Job? = null
    private var lockWatchJob: Job? = null

    /** 搜索/管理 Activity 返回后消费选中条目的协程；卸载/锁定时取消。 */
    private var selectionJob: Job? = null

    /** 本次窗口挂载是否已处理搜索选中条目（避免 groups 多次发射重复消费）。 */
    private var restoredSelectionHandled: Boolean = false

    /** 会话控制器（目标绑定填充、Activity 返回恢复与锁定清理）。 */
    private val sessionController get() = service.phraseSessionController

    /** 面板标题。 */
    override val title: String by lazy {
        context.getString(R.string.phrases)
    }

    /** 创建面板根视图。 */
    override fun onCreateView(): View = ui.root

    /**
     * 标题栏扩展：管理、搜索、新增三个真实按钮（`+` 在最右侧）。
     *
     * 按钮点击由 [PhraseUi.setOnExtensionClickListeners] 注入：管理/搜索分别拉起
     * `PhraseManageActivity`/`PhraseSearchActivity`（启动前登记待恢复分组）；新增直接打开 IME 内
     * 浮层，不启动 Activity。
     */
    override fun onCreateBarExtension(): View = ui.extension

    /**
     * 窗口挂载后开始加载分组。
     *
     * 每次挂载使用新的窗口实例；旧窗口的 [onDetached] 已取消其协程，不会与本窗口并发渲染。
     */
    override fun onAttached() {
        // 新窗口挂载前无条件清理可能遗留的物理键盘桥、旧窗口解锁状态与 IME 窗口 FLAG_SECURE，
        // 不依赖旧窗口 onDetached（InputView 卸载/替换/配置/主题变化不会调用它）。
        service.cleanupPhraseInlineUnlockForViewLifecycle()
        adapter.submitEntries(emptyList())
        // 会话控制器锁定事件：同步清空适配器/条目/对话框明文，不在这里调用 lockAll。
        sessionController.addLockListener(this) { reason, vaultWasLocked ->
            onSessionLocked(reason, vaultWasLocked)
        }
        // 物理键盘路由：内联解锁激活时由 IME 服务拦截并消费所有硬件按键，绝不转发给宿主应用；
        // 注册生命周期释放回调，供 InputView/Service 清理不经过 onDetached 的路径。
        PhraseInlineUnlockHardwareInput.register(
            owner = this,
            handler = { event -> handleInlineHardwareKey(event) },
            onRelease = { releaseFromInputViewLifecycle() },
        )
        // Activity 返回后的恢复请求：只含分组 id/来源，选中对应分组并刷新；无请求时沿用进程内选中组。
        val restore = PhraseUiController.consumeRestore()
        val restoredGroupId = restore?.groupId
        if (restoredGroupId != null) {
            selectedGroupId = restoredGroupId
            PhraseUiController.selectGroup(restoredGroupId)
        } else {
            PhraseUiController.selectedGroupId()?.let { selectedGroupId = it }
        }
        // 解锁失败提示：只在本次确有待恢复请求（Activity 返回路径）且分组匹配时展示，过期错误直接丢弃。
        val unlockError = PhraseUiController.consumeUnlockError()
        if (unlockError != null && restore != null) {
            val targetGroupId = restoredGroupId ?: selectedGroupId
            if (targetGroupId == null || unlockError.groupId == targetGroupId) {
                val message = unlockError.message
                    ?: PhraseUnlockMessages.fromVaultError(unlockError.error)
                showSnackbar(PhraseUnlockMessages.stringRes(message), Snackbar.LENGTH_LONG)
            }
        }
        // 搜索/管理 Activity 返回的选中条目：只在确有恢复请求时消费；否则清掉旧选择。
        // Task 9：Monica 密码交接也可能只留下进程内 pending secret（restore 非空、无本地选中）。
        val monicaPending = MonicaBridgeSession.hasPendingSecret()
        val selectionPending = PhraseUiController.peekSelection() != null || monicaPending
        if (restore == null || !selectionPending) {
            if (restore == null && selectionPending) {
                PhraseUiController.clearSelection()
                sessionController.clearPendingFill()
                // 无恢复请求但存在旧选择/旧 Monica 交接：全部丢弃，避免旧密码被误填。
                MonicaBridgeSession.clearAll()
            }
            sessionController.onRestoreCompleted()
            restoredSelectionHandled = true
        } else {
            restoredSelectionHandled = false
        }
        startLoading()
    }

    /**
     * 窗口卸载时取消所有协程、清空明文引用，并按设置决定是否立即锁定全部加密分组。
     *
     * 先取消协程（含面板内解锁的读取/提交/冷却/超时协程）并清零密码缓冲，再清空适配器/状态，
     * 避免锁定后仍有在途解密结果渲染；随后调用 [PhraseVaultManager.cancelUnlock] 丢弃进行中的
     * 解锁 Cipher 与 pending handle。设置页“关闭常用语面板后立即锁定”开启且自动锁定模式不是
     * “直到熄屏”时调用 [PhraseVaultManager.lockAll] 丢弃全部 DEK 会话；关闭开关或选择“直到熄屏”
     * 时只清理 UI/待填充状态，会话交给自动锁定 TTL/事件策略、锁屏/熄屏/服务销毁强制锁定。
     * 键盘隐藏、锁屏、屏幕关闭、切换应用等全局生命周期事件以及进程内 `PendingPhraseFill` 等待
     * 填充状态仍由 Task 5 的会话控制器补充；控制器按 [PhraseAutoLockTimeout] 统一决定是否丢弃
     * vault 会话（“直到熄屏”模式下仅熄屏/设备锁屏/服务销毁/显式锁定会丢弃）。
     *
     * Activity 流程保护：Task 4 从面板启动 Activity 时，旧窗口会在 IME 隐藏时 detach；若此时
     * 直接 `cancelUnlock()/lockAll()`，会取消 `PhraseUnlockActivity` 刚准备的 pending handle，或
     * 在解锁成功后立刻清掉会话。因此当 `PhraseUiController` 报告有 Activity 流程运行中或仍有
     * 待恢复请求（启动前登记、返回面板消费）时跳过这两步；面板正常关闭（无流程/无待恢复）仍立即
     * 锁定。Activity 自身 `onStop` 清空展示内容，后台/锁屏锁定由 Task 5 会话控制器负责。
     */
    override fun onDetached() {
        service.phraseSessionController.removeLockListener(this)
        PhraseInlineUnlockHardwareInput.unregister(this)
        // 面板内解锁：无论面板以何种原因卸载，先取消所有在途协程并清零密码缓冲。
        abandonInlineUnlock(lockGroup = false)
        groupsJob?.cancel()
        groupsJob = null
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        val selectionInFlight = selectionJob != null
        selectionJob?.cancel()
        selectionJob = null
        groups = emptyList()
        selectedGroupId = null
        loadedGroupId = null
        entries = emptyList()
        expandedEntryId = null
        pendingAddUnlockPromptGroupId = null
        vaultLocked = false
        panelError = null
        dismissActiveDialog()
        adapter.submitEntries(emptyList())
        updatePhraseWindowSecurity(inlineUnlockActive = false)
        // Activity 流程、IME 内新增浮层流程进行中，或存在未过期/未返回的恢复目标时才跳过面板
        // 关闭锁定；过期 restore 不再无限期保护，按正常关闭处理。
        val internalFlowActive = PhraseUiController.isActivityFlowActive() ||
            PhraseUiController.isPhraseAddOverlayFlowActive() ||
            (PhraseUiController.peekRestore() != null &&
                service.phraseSessionController.isRestoreProtectionActive())
        // 关闭面板立即锁定遵循设置页开关（默认开启），但“直到熄屏”模式禁用/忽略该开关；
        // 内部 Activity 流程始终保护。
        val lockOnPanelCloseSetting = AppPrefs.getInstance().phrase.lockOnPanelClose.getValue()
        val autoLockTimeout = AppPrefs.getInstance().phrase.autoLockTimeout.getValue()
        val lockVaultOnClose = PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(
            lockOnPanelClose = lockOnPanelCloseSetting,
            internalFlowActive = internalFlowActive,
            autoLockTimeout = autoLockTimeout,
        )
        if (!internalFlowActive) {
            val manager = vaultManager
            if (manager != null) {
                manager.cancelUnlock()
                if (lockVaultOnClose) {
                    manager.lockAll()
                }
            }
            // 单一收敛路径：lockVault=true 且调用方已锁 vault（manager != null）时不再重复
            // vault.lockAll；lockVault=false 时仅清理 UI 状态，vault 会话交给 TTL/锁屏/后台/服务
            // 销毁。两种模式都清理 pending/选择/恢复并通知监听器（onPanelClosed 会重查内部流程守卫）。
            service.phraseSessionController.onPanelClosed(
                vaultLocked = manager != null,
                lockVault = lockVaultOnClose,
            )
        } else if (selectionInFlight) {
            // 旧窗口在内部流程中卸载且仍在消费搜索结果：旧恢复请求已被本窗口消费，新窗口不会
            // 再恢复，清掉选择/pending，避免迟到请求残留。
            PhraseUiController.clearSelection()
            service.phraseSessionController.clearPendingFill()
            MonicaBridgeSession.clearAll()
            service.phraseSessionController.onRestoreCompleted()
        }
        snackbarInstance?.dismiss()
        snackbarInstance = null
    }

    /**
     * 由 IME/InputView 生命周期清理调用（[onDetached] 不会在 InputView 卸载/替换、配置/主题变化、
     * Service 销毁时被调用）：注销锁监听、取消全部协程、清空解锁状态与密码缓冲（锁定正在解锁的
     * 分组以丢弃在途尝试）、关闭对话框并清空内存明文引用。不执行面板关闭的 vault 锁定策略，
     * 该策略仍由正常窗口切换的 [onDetached] 与 SessionController 生命周期负责。
     */
    private fun releaseFromInputViewLifecycle() {
        service.phraseSessionController.removeLockListener(this)
        abandonInlineUnlock(lockGroup = true)
        groupsJob?.cancel()
        groupsJob = null
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        selectionJob?.cancel()
        selectionJob = null
        groups = emptyList()
        selectedGroupId = null
        loadedGroupId = null
        entries = emptyList()
        expandedEntryId = null
        vaultLocked = false
        panelError = null
        dismissActiveDialog()
        snackbarInstance?.dismiss()
        snackbarInstance = null
        adapter.submitEntries(emptyList())
        updatePhraseWindowSecurity(inlineUnlockActive = false)
    }

    /**
     * 重新加载当前选中分组的条目与加密锁定状态（供 Task 4 解锁/编辑 Activity 返回后调用）。
     *
     * 数据层尚未初始化完成时为空操作；不会新建窗口或修改选中分组。必须在主线程调用。
     */
    fun refresh() {
        if (repository == null || vaultManager == null) return
        loadSelectedGroup()
    }

    /**
     * 选中指定分组并立即重新加载条目（供分组 tab 点击与 Task 4 恢复选中组调用）。
     *
     * 选中未解锁的加密分组时进入锁定态并清空适配器；选中普通组或已解锁加密组时重新收集条目。
     * 传入不存在的 id 时由 reducer 回退到第一组。必须在主线程调用。
     *
     * @param groupId 目标分组 id。
     */
    fun selectGroup(groupId: Long) {
        selectedGroupId = groupId
        PhraseUiController.selectGroup(groupId)
        refresh()
    }

    /** 启动分组观察；首次加载仓库/密钥管理器在 IO 线程完成。 */
    private fun startLoading() {
        groupsJob?.cancel()
        groupsJob = service.lifecycleScope.launch {
            try {
                val repo = withContext(Dispatchers.IO) {
                    val instance = PhraseRepositories.getInstance(context)
                    instance.ensureSeedGroups()
                    instance
                }
                val manager = withContext(Dispatchers.IO) {
                    PhraseVaultManager.getInstance(context)
                }
                repository = repo
                vaultManager = manager
                repo.groups().collect { list ->
                    onGroupsChanged(list)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onGroupsLoadError(e)
            }
        }
    }

    /**
     * 分组列表变化时解析选中项并决定是否重新加载条目。
     *
     * @param newGroups 最新的分组展示模型列表。
     */
    private fun onGroupsChanged(newGroups: List<PhraseGroup>) {
        groups = newGroups
        val snapshot = currentSnapshot()
        val targetId = snapshot.selectedGroup?.id
        selectedGroupId = targetId
        if (targetId != loadedGroupId) {
            loadSelectedGroup()
        } else {
            render()
        }
        maybeConsumeRestoredSelection()
        maybeConsumePendingAddUnlock()
    }

    /**
     * 消费新增浮层“去解锁”请求：加载分组后自动进入该锁定加密组的既有面板内联解锁；
     * 已解锁时仅提示用户可重新点击 +，不打开解锁页。普通组/分组不存在时忽略。
     */
    private fun maybeConsumePendingAddUnlock() {
        val groupId = PhraseUiController.consumePhraseAddUnlock() ?: return
        val manager = vaultManager ?: return
        val group = groups.firstOrNull { it.id == groupId } ?: return
        if (!group.encrypted) return
        if (manager.isUnlocked(groupId)) {
            showSnackbar(R.string.phrase_add_unlock_done, Snackbar.LENGTH_SHORT)
            return
        }
        if (selectedGroupId != groupId) {
            selectedGroupId = groupId
            PhraseUiController.selectGroup(groupId)
            loadSelectedGroup()
        }
        pendingAddUnlockPromptGroupId = groupId
        openInlineUnlock(groupId)
    }

    /** 分组加载失败：清空条目并显示错误态，不记录异常消息以外泄敏感数据。 */
    private fun onGroupsLoadError(e: Throwable) {
        Timber.w("Phrase panel failed to load groups: ${e.javaClass.simpleName}")
        groups = emptyList()
        entries = emptyList()
        vaultLocked = false
        panelError = if (e is PhraseCryptoException) {
            PhrasePanelError.DecryptFailed
        } else {
            PhrasePanelError.LoadFailed
        }
        PhraseUiController.clearSelection()
        sessionController.clearPendingFill()
        MonicaBridgeSession.clearAll()
        sessionController.onRestoreCompleted()
        adapter.submitEntries(emptyList())
        render()
    }

    /**
     * 处理 Monica 搜索页交接的待填充密码（Task 9）。
     *
     * 只消费已验签并由 [MonicaBridgeSession] 一次性保存的 pending secret；绑定启动前记录的宿主
     * 目标并做同样的强目标/显式确认判定。成功后立即清除所有 Monica token/待填充状态，只把
     * 本地参数传给 [FcitxInputMethodService.commitPhrase]/[confirmFill]；失败/取消绝不提交。
     * 不读取剪贴板、不写日志/Intent。
     */
    private fun handleMonicaPendingFill() {
        restoredSelectionHandled = true
        val pending = MonicaBridgeSession.consumePendingSecret()
        if (pending == null) {
            MonicaBridgeSession.clearAll()
            PhraseUiController.clearRestore()
            sessionController.onRestoreCompleted()
            return
        }
        // 密码已进入本地调用栈；立即清除进程内所有 token/pending，缩短敏感窗口。
        MonicaBridgeSession.clearAll()
        selectionJob?.cancel()
        selectionJob = service.lifecycleScope.launch {
            // 只按授权前记录的原始宿主目标匹配；不匹配/过期/无目标一律丢弃，不回退到当前目标。
            val request = sessionController.offerRestoredSelection(PhraseFillKind.SECRET)
            if (request == null) {
                PhraseUiController.clearRestore()
                sessionController.onRestoreCompleted()
                showFocusInputHint()
                return@launch
            }
            if (sessionController.evaluate(request) == PhraseTargetVerdict.REJECTED) {
                sessionController.clearPendingFill()
                PhraseUiController.clearRestore()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_fill_failed, Snackbar.LENGTH_SHORT)
                return@launch
            }
            sessionController.onRestoreCompleted()
            if (service.commitPhrase(pending.secret, request)) return@launch
            if (sessionController.evaluate(request) == PhraseTargetVerdict.CONFIRMATION_REQUIRED) {
                confirmFill(pending.title, pending.secret, request)
            } else {
                sessionController.clearPendingFill()
                PhraseUiController.clearRestore()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_fill_failed, Snackbar.LENGTH_SHORT)
            }
        }
    }

    /**
     * 处理搜索/管理 Activity 返回时选中的条目（Task 5）。
     *
     * 只在确有选中条目时执行一次：根据分组类型创建一次性请求并绑定启动前记录的宿主目标；读取
     * 条目时加密组必须仍解锁，读取/目标校验失败会清空选择与 pending 并提示；普通明文按目标匹配
     * 直接提交，secret 仅在强目标时自动提交，否则弹出显式确认对话框（显示目标应用与条目标题）。
     * 任何路径都不把明文放入 Intent/SharedPreferences/日志/剪贴板。
     */
    private fun maybeConsumeRestoredSelection() {
        if (restoredSelectionHandled) return
        val selection = PhraseUiController.peekSelection()
        val monicaPending = MonicaBridgeSession.hasPendingSecret()
        if (monicaPending && selection != null) {
            // 本地常用语选中优先；丢弃 Monica 交接，避免两个来源同时被填充。
            MonicaBridgeSession.clearAll()
        }
        if (selection == null) {
            if (monicaPending) {
                handleMonicaPendingFill()
            } else {
                restoredSelectionHandled = true
            }
            return
        }
        val manager = vaultManager ?: return
        val group = groups.firstOrNull { it.id == selection.groupId }
        restoredSelectionHandled = true
        if (group == null) {
            PhraseUiController.clearSelection()
            sessionController.onRestoreCompleted()
            return
        }
        selectionJob?.cancel()
        selectionJob = service.lifecycleScope.launch {
            val kind = if (group.encrypted) PhraseFillKind.SECRET else PhraseFillKind.PLAIN
            val request = sessionController.offerRestoredSelection(kind)
            if (request == null) {
                PhraseUiController.clearSelection()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_fill_failed, Snackbar.LENGTH_SHORT)
                return@launch
            }
            // 目标不匹配/无连接/过期时先拒绝，避免把明文字段读入内存。
            if (sessionController.evaluate(request) == PhraseTargetVerdict.REJECTED) {
                sessionController.clearPendingFill()
                PhraseUiController.clearSelection()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_fill_failed, Snackbar.LENGTH_SHORT)
                return@launch
            }
            if (group.encrypted && !manager.isUnlocked(group.id)) {
                sessionController.clearPendingFill()
                PhraseUiController.clearSelection()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_error_unlock_required, Snackbar.LENGTH_SHORT)
                return@launch
            }
            val entry = try {
                withContext(Dispatchers.IO) {
                    manager.entries(group.id).first().firstOrNull { it.id == selection.entryId }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                sessionController.clearPendingFill()
                PhraseUiController.clearSelection()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_error_load, Snackbar.LENGTH_SHORT)
                return@launch
            }
            if (entry == null) {
                sessionController.clearPendingFill()
                PhraseUiController.clearSelection()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_error_entry_not_found, Snackbar.LENGTH_SHORT)
                return@launch
            }
            // 读取期间会话可能刚好过期/被锁定：绝不提交残留明文。
            if (group.encrypted && !manager.isUnlocked(group.id)) {
                sessionController.clearPendingFill()
                PhraseUiController.clearSelection()
                sessionController.onRestoreCompleted()
                showSnackbar(R.string.phrase_error_unlock_required, Snackbar.LENGTH_SHORT)
                return@launch
            }
            PhraseUiController.consumeSelection()
            sessionController.onRestoreCompleted()
            if (service.commitPhrase(entry.content, request)) return@launch
            if (sessionController.evaluate(request) == PhraseTargetVerdict.CONFIRMATION_REQUIRED) {
                confirmFill(entry, request)
            } else {
                sessionController.clearPendingFill()
                showSnackbar(R.string.phrase_fill_failed, Snackbar.LENGTH_SHORT)
            }
        }
    }

    /**
     * 加载当前选中分组：重置状态、判断加密锁定态并启动条目收集与过期监视。
     *
     * 先同步清空条目与适配器再发起异步加载，确保切换分组或重新锁定期间不会残留上一组明文。
     */
    private fun loadSelectedGroup() {
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null

        val selected = currentSnapshot().selectedGroup
        selectedGroupId = selected?.id
        loadedGroupId = selected?.id
        entries = emptyList()
        expandedEntryId = null
        vaultLocked = false
        panelError = null
        adapter.submitEntries(emptyList())
        render()

        if (selected == null) return
        val manager = vaultManager ?: return

        if (selected.encrypted) {
            if (!manager.isUnlocked(selected.id)) {
                vaultLocked = true
                render()
                return
            }
            vaultLocked = false
            sessionController.onEncryptedGroupVisible(selected.id)
            startLockWatcher(selected.id)
        }

        entriesJob = service.lifecycleScope.launch {
            try {
                manager.entries(selected.id)
                    .flowOn(Dispatchers.IO)
                    .collect { list ->
                        // 收集期间会话可能刚好过期：先复核锁定态，过期则立即清空而不是展示旧结果。
                        if (selected.encrypted && !manager.isUnlocked(selected.id)) {
                            onVaultLocked(selected.id)
                            return@collect
                        }
                        if (loadedGroupId != selected.id) return@collect
                        entries = list
                        panelError = null
                        render()
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhraseCryptoException) {
                onEntriesError(selected.id, PhrasePanelError.DecryptFailed)
            } catch (e: Throwable) {
                onEntriesError(selected.id, PhrasePanelError.LoadFailed)
            }
        }
    }

    /**
     * 启动加密会话过期监视：解锁会话过期（或主动锁定）后清空明文并切换为锁定态。
     *
     * `PhraseVaultManager.entries` 的 Flow 不会在锁定/过期时自动重新发射，因此面板可见期间
     * 需要轮询 `isUnlocked`（只读、不续期）以尽快清除界面明文；Task 5 接入会话控制器后可
     * 由控制器事件替代此轮询。
     *
     * @param groupId 正在显示其条目的加密分组 id。
     */
    private fun startLockWatcher(groupId: Long) {
        lockWatchJob?.cancel()
        val manager = vaultManager ?: return
        lockWatchJob = service.lifecycleScope.launch {
            while (isActive) {
                delay(VAULT_LOCK_POLL_INTERVAL_MS)
                if (!manager.isUnlocked(groupId)) {
                    onVaultLocked(groupId)
                    return@launch
                }
            }
        }
    }

    /**
     * 条目加载/解密失败：清空适配器、取消过期监视并显示错误态。
     *
     * @param groupId 发生错误的分组 id；切换分组后的旧回调会被忽略。
     * @param error 错误类别。
     */
    private fun onEntriesError(groupId: Long, error: PhrasePanelError) {
        if (loadedGroupId != groupId) return
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        entries = emptyList()
        vaultLocked = false
        panelError = error
        dismissActiveDialog()
        adapter.submitEntries(emptyList())
        render()
    }

    /**
     * 加密会话变为锁定（过期/主动锁定）：同步清空适配器与条目引用并显示锁定态。
     *
     * @param groupId 被锁定的分组 id；不是当前加载分组时忽略。
     */
    private fun onVaultLocked(groupId: Long) {
        if (loadedGroupId != groupId) return
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        entries = emptyList()
        vaultLocked = true
        panelError = null
        dismissActiveDialog()
        adapter.submitEntries(emptyList())
        render()
    }

    /**
     * 会话控制器锁定/清理监听：同步清空面板内全部明文引用、适配器、对话框与在途加载。
     *
     * 控制器同时处理两类通知：`vaultWasLocked = true` 表示 vault 会话已被丢弃；`false` 表示
     * 仅清理界面明文/pending（“直到熄屏”模式的键盘隐藏/切应用/后台，或关闭面板锁定开关关闭），
     * 已解锁会话仍保留。本方法不假设 vault 已锁：始终清空界面明文，但仅当
     * [PhraseVaultManager.isUnlocked] 为 false 或控制器确认已锁时才把加密分组显示为锁定态，并在
     * 会话仍解锁时重新加载条目，避免再次显示面板被错误锁页。
     *
     * 外部 Monica 桥会话只在真正需要强制清理的原因（熄屏/设备锁屏/服务销毁）调用 `clearAll()`；
     * 其他原因保留控制器已设置的外部授权握手与一次性 token，避免后台/切应用误清外部授权流程。
     * 监听器在主线程回调，窗口已 detach 时会先移除监听器，不会触碰已销毁视图。
     *
     * @param reason 触发清理的原因。
     * @param vaultWasLocked 控制器是否真正丢弃了 vault 会话。
     */
    private fun onSessionLocked(reason: PhraseLockReason, vaultWasLocked: Boolean) {
        // 全局/外部锁定或 UI 清理事件：清空面板内未提交的密码字符并退出解锁态。
        abandonInlineUnlock(lockGroup = false)
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        selectionJob?.cancel()
        selectionJob = null
        if (PhraseSessionLockPolicy.shouldForceClearSecrets(reason)) {
            MonicaBridgeSession.clearAll()
        }
        entries = emptyList()
        expandedEntryId = null
        panelError = null
        dismissActiveDialog()
        adapter.submitEntries(emptyList())
        updatePhraseWindowSecurity(inlineUnlockActive = false)
        val selected = currentSnapshot().selectedGroup
        val sessionUnlocked = selected?.encrypted == true &&
            vaultManager?.isUnlocked(selected.id) == true
        vaultLocked = PhraseSessionLockPolicy.shouldMarkEncryptedGroupLocked(
            encrypted = selected?.encrypted == true,
            sessionUnlocked = sessionUnlocked,
            vaultWasLocked = vaultWasLocked,
        )
        render()
        if (selected != null && (!selected.encrypted || !vaultLocked)) {
            // 普通分组或仍解锁的加密分组：重新收集条目，避免重新显示时停留在旧/空/锁定页。
            refresh()
        }
    }

    /** 关闭当前长按/删除确认对话框；锁定或错误时同步调用，避免继续显示已解密标题。 */
    private fun dismissActiveDialog() {
        activeDialog?.dismiss()
        activeDialog = null
    }

    /**
     * 条目点击处理：校验分组与（如需）解锁会话后，通过会话控制器登记目标并消费一次性请求提交。
     *
     * 普通组与加密组共用同一条目标绑定提交路径：
     * 1. 加密组先确认会话仍解锁并 `touch` 续期，过期则回到锁定态并中止提交；
     * 2. [PhraseSessionController.offerFill] 绑定当前输入目标并生成一次性 handle；
     * 3. [FcitxInputMethodService.commitPhrase] 校验 handle/目标/TTL 后原子提交，失败时按
     *    `CONFIRMATION_REQUIRED` 弹出显式确认或提示“请先聚焦输入框”；
     * 不写剪贴板，不把明文放入 Intent/SharedPreferences/日志。
     *
     * @param entry 被点击的已解密条目（明文只在内存与当前调用栈中使用）。
     */
    private fun onFill(entry: PhraseEntry) {
        if (entry.groupId != loadedGroupId) return
        val group = groups.firstOrNull { it.id == entry.groupId }
        if (group == null) {
            refresh()
            return
        }
        val kind = if (group.encrypted) PhraseFillKind.SECRET else PhraseFillKind.PLAIN
        if (group.encrypted) {
            val manager = vaultManager
            if (manager == null || !manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            sessionController.onGroupAccessed(group.id)
        }
        val request = sessionController.offerFill(kind)
        if (request == null) {
            showFocusInputHint()
            return
        }
        if (service.commitPhrase(entry.content, request)) {
            return
        }
        if (sessionController.evaluate(request) == PhraseTargetVerdict.CONFIRMATION_REQUIRED) {
            confirmFill(entry, request)
        } else {
            sessionController.clearPendingFill()
            showFocusInputHint()
        }
    }

    /**
     * 对弱目标 secret 弹出显式确认对话框（显示条目标题与目标应用）。
     *
     * 仅在包名+字段指纹仍匹配、请求未过期时由 [onFill] 或搜索结果恢复路径调用；用户确认后以
     * `confirmed = true` 消费一次性请求并提交，取消或对话框被锁定/卸载关闭时清理 pending。
     * 对话框只展示标题与目标应用（包名/应用名），不展示内容；`activeDialog` 在锁定时统一关闭，
     * 避免明文标题残留。
     *
     * @param entry 待填充条目（仅内存模型；标题用于用户确认）。
     * @param request 当前待确认的一次性请求。
     */
    private fun confirmFill(entry: PhraseEntry, request: PhraseFillRequest) {
        confirmFill(entry.title, entry.content, request)
    }

    /**
     * 对弱目标 secret 弹出显式确认对话框（显示条目标题与目标应用）。
     *
     * 仅展示标题与目标应用（包名/应用名），不展示内容；确认后以 confirmed=true 消费一次性请求并
     * 提交，取消或对话框被锁定/卸载关闭时清理 pending。
     *
     * @param title 条目标题（用于用户确认）。
     * @param content 待填充明文（只在本地调用栈/一次性请求中使用）。
     * @param request 当前待确认的一次性请求。
     */
    private fun confirmFill(title: String, content: String, request: PhraseFillRequest) {
        val targetApp = targetAppLabel(request.target.packageName)
        val dialog = AlertDialog.Builder(snackbarCtx)
            .setTitle(R.string.phrase_fill_confirm_title)
            .setMessage(
                snackbarCtx.getString(
                    R.string.phrase_fill_confirm_message,
                    title,
                    targetApp,
                )
            )
            .setPositiveButton(R.string.phrase_fill_confirm_action) { _, _ ->
                activeDialog = null
                if (!service.commitPhrase(content, request, confirmed = true)) {
                    sessionController.clearPendingFill()
                    showSnackbar(R.string.phrase_fill_failed, Snackbar.LENGTH_SHORT)
                }
            }
            .setNegativeButton(R.string.phrase_cancel) { _, _ ->
                activeDialog = null
                sessionController.clearPendingFill()
            }
            .setOnCancelListener {
                activeDialog = null
                sessionController.clearPendingFill()
            }
            .create()
        activeDialog?.dismiss()
        activeDialog = dialog
        service.showDialog(dialog)
    }

    /**
     * 解析目标应用名用于确认对话框展示；无法解析时退回包名。
     *
     * 受 Android 11+ 包可见性限制可能抛异常，此时安全降级为包名，不记录日志、不泄露内容。
     *
     * @param packageName 目标宿主包名。
     * @return 应用名或包名；空包名返回空串。
     */
    @Suppress("DEPRECATION")
    private fun targetAppLabel(packageName: String): String {
        if (packageName.isEmpty()) return packageName
        return try {
            val pm = service.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
                .ifEmpty { packageName }
        } catch (e: Exception) {
            packageName
        }
    }

    /**
     * 分组 tab 点击处理：先选中并刷新；未解锁的固定加密组同时进入面板内解锁（不启动 Activity）。
     *
     * 已解锁加密组与普通组只切换分组；锁定组进入面板内解锁页（不启动 Activity、不收起输入法）；
     * 指纹按钮在 `CONFIGURED_FINGERPRINT`/`FINGERPRINT_ONLY` 显示，非 Idle 均提供“完整解锁页”
     * 出口，二者复用既有透明解锁 Activity。
     *
     * @param group 被点击的分组。
     */
    private fun onGroupTabClicked(group: PhraseGroup) {
        // 切换到其他分组前放弃当前面板内解锁并清零密码缓冲（同组重复点击不清空输入）。
        if (selectedGroupId != group.id) {
            abandonInlineUnlock(lockGroup = true)
        }
        selectGroup(group.id)
        val manager = vaultManager ?: return
        if (group.encrypted && !manager.isUnlocked(group.id)) {
            // 密码路径完全留在 IME 面板内：不启动 Activity/AlertDialog、不收起输入法。
            openInlineUnlock(group.id)
        }
    }

    /**
     * 锁定态“解锁”按钮：对当前选中的加密分组进入面板内解锁；不匹配时仅刷新。
     *
     * 已有密码包装→面板内输入密码解锁；空组无包装→面板内两轮输入设置备用密码并解锁；仅指纹包装
     * 且已有条目→面板内提示指纹/完整解锁页（经既有透明 Activity 走系统认证）。
     */
    private fun onUnlockRequested() {
        val group = currentSnapshot().selectedGroup ?: return
        if (!group.encrypted) return
        if (vaultManager?.isUnlocked(group.id) == true) {
            refresh()
            return
        }
        openInlineUnlock(group.id)
    }

    // ---- 面板内解锁（密码路径不离开 IME） ----

    /**
     * 进入面板内解锁：查询密码包装/节流状态与密码长度元数据后渲染解锁页。
     *
     * 同一分组的 Opening/Ready 状态重复触发不重置输入；切换分组或先前失败时重新读取。
     * 查询结果带 token 校验，取消/切换/卸载后的迟到结果不会覆盖当前状态。密码长度元数据（非敏感
     * UX 字段）与包装状态一起在 IO 线程读取，缺失/读取异常时降级为 null（不自动提交），不阻塞
     * 解锁页。
     *
     * @param groupId 目标加密分组 id（必须为已选中的锁定加密分组）。
     */
    private fun openInlineUnlock(groupId: Long) {
        val manager = vaultManager ?: return
        val group = groups.firstOrNull { it.id == groupId } ?: return
        if (!group.encrypted || manager.isUnlocked(groupId)) return
        val current = inlineUnlock.state()
        if (current.groupId == groupId &&
            (current is PhraseInlineUnlockState.Opening || current is PhraseInlineUnlockState.Ready)
        ) {
            render()
            return
        }
        val token = inlineUnlock.open(groupId)
        inlineUnlockJob?.cancel()
        inlineCooldownJob?.cancel()
        inlineCooldownJob = null
        inlineIdleTimeoutJob?.cancel()
        inlineIdleTimeoutJob = null
        render()
        inlineUnlockJob = service.lifecycleScope.launch {
            try {
                // Opening 读取加超时兜底：挂起/异常不会让解锁页永久停在“正在检查解锁方式”。
                val lookup = withTimeoutOrNull(PhraseInlineUnlockPolicy.INLINE_LOOKUP_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        manager.passwordFallbackState(groupId) to manager.passwordLengthHint(groupId)
                    }
                }
                if (!isActive) return@launch
                if (lookup == null) {
                    if (inlineUnlock.failOpen(token, groupId, PhraseInlineUnlockFailure.Timeout)) {
                        restartInlineIdleTimer()
                        render()
                    }
                    return@launch
                }
                if (selectedGroupId != groupId || loadedGroupId != groupId) {
                    // 分组切换/窗口卸载后早退：只取消本次 Opening token，不覆盖新一轮状态/不锁 vault。
                    if (inlineUnlock.cancelOpening(token, groupId)) {
                        render()
                    }
                    return@launch
                }
                if (manager.isUnlocked(groupId)) {
                    // 已被外部流程（完整解锁页/指纹 Activity 等）解锁：退出 Opening 并加载明文条目。
                    if (inlineUnlock.cancelOpening(token, groupId)) {
                        render()
                        refresh()
                    }
                    return@launch
                }
                val fallback = lookup.first
                val passwordLengthHint = lookup.second
                val mode = PhraseInlineUnlockPolicy.modeFor(fallback)
                val throttle = manager.passwordThrottleState(groupId)
                val cooldown = if (mode == PhraseInlineUnlockMode.PASSWORD && throttle.isCoolingDown) {
                    throttle.remainingCooldownMs.coerceAtLeast(1L)
                } else {
                    0L
                }
                val failure = if (cooldown > 0L) {
                    PhraseInlineUnlockFailure.Cooldown(cooldown)
                } else {
                    null
                }
                if (!inlineUnlock.ready(
                        token = token,
                        groupId = groupId,
                        mode = mode,
                        failure = failure,
                        cooldownRemainingMs = cooldown,
                        fingerprintAvailable = PhraseInlineUnlockPolicy.showsFingerprint(fallback),
                        expectedPasswordLength = passwordLengthHint,
                    )
                ) {
                    return@launch
                }
                if (cooldown > 0L) startInlineCooldownWatcher(groupId)
                restartInlineIdleTimer()
                render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val failed = inlineUnlock.failOpen(
                    token = token,
                    groupId = groupId,
                    failure = PhraseInlineUnlockFailure.Vault(PhraseVaultPolicy.mapUnlockFailure(e)),
                )
                if (!failed) return@launch
                restartInlineIdleTimer()
                render()
            }
        }
    }

    /**
     * 安全键盘/物理键盘字符键：写入面板内密码缓冲（不经过输入连接），并在输入达到已知密码长度
     * （或 SETUP 第二轮达到首轮长度）时自动提交一次。
     *
     * 两条输入路径（屏幕安全键盘 `onCharacter` 与物理键盘 `PhraseInlineHardwareAction.Input`）都
     * 收敛到本方法，因此自动提交行为一致；前缀输入只更新掩码并重置无操作超时，不渲染错误/不触发
     * vault 校验。自动提交进入 `submitting` 后由状态机拒绝继续输入与重复提交。自动提交前确认
     * `vaultManager` 已就绪，避免状态机消费缓冲后没有可调用的 vault 管理器。
     *
     * @param char 待追加字符；空白/控制字符/提交中/冷却中会被状态机拒绝。
     */
    private fun onInlineCharacter(char: Char) {
        if (!inlineUnlock.input(char)) return
        val autoSubmit = if (vaultManager != null) {
            inlineUnlock.autoSubmitIfLengthReached()
        } else {
            null
        }
        if (autoSubmit != null) {
            submitInlineUnlock(autoSubmit)
            return
        }
        restartInlineIdleTimer()
        render()
    }

    /** 安全键盘退格键：删除缓冲最后一个字符并重置无操作超时。 */
    private fun onInlineBackspace() {
        if (!inlineUnlock.backspace()) return
        restartInlineIdleTimer()
        render()
    }

    /**
     * 手动提交入口（“解锁”按钮/物理 Enter）：由状态机对当前缓冲执行 `submit()`。
     *
     * 保留手动按钮作为无障碍与旧密码（无长度元数据）兜底；正确密码已知长度时通常已由
     * [onInlineCharacter] 自动提交，此时状态机处于 submitting，`submit()` 返回 null，不会重复提交。
     * 若 vault 尚未就绪则不消费缓冲，保持原有早退语义。
     */
    private fun submitInlineUnlock() {
        if (vaultManager == null) return
        submitInlineUnlock(inlineUnlock.submit())
    }

    /**
     * 执行一次面板内提交：自动提交传入状态机已生成的提交，手动路径传入 `submit()` 结果。
     *
     * 密码只保存在局部数组与 vault 调用内，finally 清零；结果按 attemptId/分组校验，取消或
     * 切换分组后的迟到成功会被丢弃并立即锁定该分组，绝不建立会话或刷新界面。
     *
     * @param submit 状态机生成的待提交密码；null 表示首轮确认/本地校验失败或无需提交。
     */
    private fun submitInlineUnlock(submit: PhraseInlineUnlockSubmit?) {
        val manager = vaultManager ?: return
        if (submit == null) {
            // 首轮确认/本地校验失败仍停留在解锁页：重置空闲超时并渲染错误/确认提示。
            if (inlineUnlock.isActive()) restartInlineIdleTimer()
            render()
            return
        }
        inlineIdleTimeoutJob?.cancel()
        inlineIdleTimeoutJob = null
        render()
        inlineSubmitJob?.cancel()
        inlineSubmitJob = service.lifecycleScope.launch {
            val password = submit.password
            try {
                when (submit.mode) {
                    PhraseInlineUnlockMode.PASSWORD -> withContext(Dispatchers.IO) {
                        manager.unlockWithPassword(submit.groupId, password)
                    }

                    PhraseInlineUnlockMode.SETUP_PASSWORD -> withContext(Dispatchers.IO) {
                        manager.initializeWithPassword(submit.groupId, password)
                    }

                    // 仅指纹模式不允许密码提交（状态机 submit() 已拒绝）；此处兜底不做任何事。
                    PhraseInlineUnlockMode.FINGERPRINT_ONLY -> return@launch
                }
                if (!isActive) return@launch
                val stillSelected = selectedGroupId == submit.groupId && loadedGroupId == submit.groupId
                if (!stillSelected || !manager.isUnlocked(submit.groupId)) {
                    // 迟到结果：状态机不接受则直接丢弃会话，绝不刷新界面。
                    inlineUnlock.completeSuccess(submit.groupId, submit.attemptId)
                    manager.lock(submit.groupId)
                    if (isActive) render()
                    return@launch
                }
                if (!inlineUnlock.completeSuccess(submit.groupId, submit.attemptId)) {
                    // 取消/切换后状态机已代次失效：立即丢弃刚建立的会话。
                    manager.lock(submit.groupId)
                    return@launch
                }
                vaultLocked = false
                refresh()
                if (pendingAddUnlockPromptGroupId == submit.groupId) {
                    pendingAddUnlockPromptGroupId = null
                    showSnackbar(R.string.phrase_add_unlock_done, Snackbar.LENGTH_LONG)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isActive) return@launch
                val vaultError = PhraseVaultPolicy.mapUnlockFailure(e)
                var cooldownMs = 0L
                val failure: PhraseInlineUnlockFailure = when (vaultError) {
                    PhraseVaultError.WRONG_PASSWORD -> {
                        val throttle = manager.passwordThrottleState(submit.groupId)
                        if (throttle.isCoolingDown) {
                            cooldownMs = throttle.remainingCooldownMs.coerceAtLeast(1L)
                            PhraseInlineUnlockFailure.Cooldown(cooldownMs)
                        } else if (throttle.remainingAttempts > 0) {
                            PhraseInlineUnlockFailure.WrongPasswordRemaining(throttle.remainingAttempts)
                        } else {
                            PhraseInlineUnlockFailure.WrongPassword
                        }
                    }

                    PhraseVaultError.PASSWORD_COOLDOWN -> {
                        cooldownMs = manager.passwordThrottleState(submit.groupId)
                            .remainingCooldownMs.coerceAtLeast(1L)
                        PhraseInlineUnlockFailure.Cooldown(cooldownMs)
                    }

                    else -> PhraseInlineUnlockFailure.Vault(vaultError)
                }
                if (!inlineUnlock.completeFailure(
                        groupId = submit.groupId,
                        attemptId = submit.attemptId,
                        failure = failure,
                        cooldownRemainingMs = cooldownMs,
                    )
                ) {
                    return@launch
                }
                if (cooldownMs > 0L) startInlineCooldownWatcher(submit.groupId)
                restartInlineIdleTimer()
                render()
            } finally {
                password.fill('\u0000')
            }
        }
    }

    /**
     * 取消面板内解锁：清零密码缓冲、取消所有在途协程，并立即锁定该分组（递增 lockEpoch，
     * 使在途 unlockWithPassword/initializeWithPassword 失败或丢弃结果）。
     */
    private fun cancelInlineUnlock() {
        abandonInlineUnlock(lockGroup = true)
        render()
    }

    /**
     * 面板内指纹次要按钮：`fingerprintAvailable` 为 true 时可用（`CONFIGURED_FINGERPRINT` 与
     * `FINGERPRINT_ONLY`，由 `passwordFallbackState` 推导）。
     *
     * 先清零缓冲并退出面板内状态机，再复用既有透明 `PhraseUnlockActivity`（系统 BiometricPrompt
     * 只能经 Activity 弹出）；仅作为次要入口，密码提交路径不调用本方法。
     */
    private fun onInlineFingerprintRequested() {
        val ready = inlineUnlock.state() as? PhraseInlineUnlockState.Ready ?: return
        if (!ready.fingerprintAvailable) return
        val groupId = ready.groupId
        abandonInlineUnlock(lockGroup = true)
        render()
        launchUnlock(groupId)
    }

    /**
     * “完整解锁页”次要出口：为已有非 ASCII 密码/需要系统完整解锁的用户提供明确路径。
     *
     * 点击后清零缓冲、退出面板内状态机并启动既有透明 `PhraseUnlockActivity`（完整页支持系统
     * 键盘输入非 ASCII 等密码策略允许字符与生物识别）；键盘/密码提交流程本身仍不启动 Activity。
     */
    private fun onInlineFullUnlockRequested() {
        val groupId = inlineUnlock.state().groupId ?: return
        abandonInlineUnlock(lockGroup = true)
        render()
        launchUnlock(groupId)
    }

    /**
     * 物理键盘按键处理（由 `FcitxInputMethodService` 在 `onKeyDown/onKeyUp` 最前面派发）。
     *
     * 内联解锁激活时消费所有按键并返回 true，绝不转发给宿主应用/InputConnection；仅在首次
     * ACTION_DOWN（`repeatCount == 0`）且密码输入可用时把可打印非空白 ASCII、退格、Enter 路由到
     * 状态机，其余按键（修饰键/空白/非 ASCII/仅指纹或 Opening/Failed 状态）只消费不产生动作。
     * 长按 repeat 与迟到 key-up 由 [PhraseInlineUnlockHardwareInput] 的已消费 keyCode 跟踪直接
     * 消费，不会再次进入本方法，也不会重复输入/重复提交或转发给宿主应用。
     *
     * @param event 物理按键事件。
     * @return true 表示事件已由解锁页消费；false 表示未激活，交回原引擎路径。
     */
    private fun handleInlineHardwareKey(event: KeyEvent): Boolean {
        val state = inlineUnlock.state()
        if (state == PhraseInlineUnlockState.Idle) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val ready = state as? PhraseInlineUnlockState.Ready
            val action = PhraseInlineUnlockHardwareInputPolicy.resolve(
                isActionDown = true,
                isBackspaceKey = event.keyCode == KeyEvent.KEYCODE_DEL ||
                    event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL,
                isSubmitKey = event.keyCode == KeyEvent.KEYCODE_ENTER ||
                    event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER,
                unicodeChar = event.unicodeChar,
                passwordEntryEnabled = ready?.passwordEntryEnabled == true,
            )
            when (action) {
                is PhraseInlineHardwareAction.Input -> onInlineCharacter(action.char)
                PhraseInlineHardwareAction.Backspace -> onInlineBackspace()
                PhraseInlineHardwareAction.Submit -> submitInlineUnlock()
                PhraseInlineHardwareAction.Consume -> Unit
            }
        }
        return true
    }

    /**
     * 轮询密码节流状态并更新冷却倒计时/错误提示。
     *
     * @param groupId 正在节流的分组 id。
     */
    private fun startInlineCooldownWatcher(groupId: Long) {
        inlineCooldownJob?.cancel()
        inlineCooldownJob = service.lifecycleScope.launch {
            val manager = vaultManager ?: return@launch
            while (isActive) {
                val ready = inlineUnlock.state() as? PhraseInlineUnlockState.Ready ?: return@launch
                if (ready.groupId != groupId) return@launch
                val remaining = manager.passwordThrottleState(groupId).remainingCooldownMs
                if (!inlineUnlock.setCooldown(groupId, remaining)) return@launch
                render()
                if (remaining <= 0L) return@launch
                delay(minOf(remaining, VAULT_LOCK_POLL_INTERVAL_MS))
            }
        }
    }

    /** 重启面板内解锁无操作超时：超时后清零密码缓冲、退出解锁态并锁定该分组。 */
    private fun restartInlineIdleTimer() {
        inlineIdleTimeoutJob?.cancel()
        inlineIdleTimeoutJob = null
        if (!inlineUnlock.isActive()) return
        val groupId = inlineUnlock.state().groupId ?: return
        inlineIdleTimeoutJob = service.lifecycleScope.launch {
            delay(PhraseInlineUnlockPolicy.INLINE_IDLE_TIMEOUT_MS)
            val state = inlineUnlock.state()
            if (!inlineUnlock.isActive() || state.groupId != groupId) return@launch
            abandonInlineUnlock(lockGroup = true)
            render()
        }
    }

    /**
     * 放弃面板内解锁：取消全部相关协程、清零密码缓冲并退出解锁态。
     *
     * @param lockGroup true 时调用 [PhraseVaultManager.lock] 锁定被放弃的分组（取消/超时/切换
     *   分组/指纹入口）；卸载时由调用方统一决定是否 `lockAll()`，传 false 避免重复锁定。
     */
    private fun abandonInlineUnlock(lockGroup: Boolean) {
        pendingAddUnlockPromptGroupId = null
        inlineUnlockJob?.cancel()
        inlineUnlockJob = null
        inlineSubmitJob?.cancel()
        inlineSubmitJob = null
        inlineCooldownJob?.cancel()
        inlineCooldownJob = null
        inlineIdleTimeoutJob?.cancel()
        inlineIdleTimeoutJob = null
        val groupId = inlineUnlock.cancel()
        if (lockGroup && groupId != null) {
            vaultManager?.lock(groupId)
        }
        updatePhraseWindowSecurity()
    }

    /**
     * 统一维护 IME 窗口 `FLAG_SECURE`：以下任一状态开启保护，降低系统截屏/录屏捕获敏感内容：
     * - 内联解锁处于 Opening/Ready/Failed（掩码/错误提示/安全键盘）；
     * - 面板中明确长按展开了加密条目全文（[isEncryptedEntryExpanded]）。
     *
     * 收起展开条目、切换分组、锁定、清空或 detach 时按“非内联解锁”的当前状态重新计算并清除；
     * Service 级清理与 InputView 卸载/替换也会无条件清除遗留 flag。仅影响 Fcitx IME 窗口自身，
     * 不改变其他窗口策略；进程内内存残余/系统级截屏属平台限制。
     *
     * @param inlineUnlockActive 内联解锁是否活跃；默认按当前状态机重新读取。
     */
    private fun updatePhraseWindowSecurity(
        inlineUnlockActive: Boolean = inlineUnlock.state() != PhraseInlineUnlockState.Idle,
    ) {
        val window = service.window?.window ?: return
        val secure = inlineUnlockActive || isEncryptedEntryExpanded() ||
            PhraseAddOverlayInput.isActive()
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** 当前是否正在面板中展开加密分组条目的全文；仅此状态扩展 IME 窗口截屏保护。 */
    private fun isEncryptedEntryExpanded(): Boolean {
        val expanded = expandedEntryId ?: return false
        val group = groups.firstOrNull { it.id == selectedGroupId } ?: return false
        return group.encrypted && loadedGroupId == group.id && entries.any { it.id == expanded }
    }

    /**
     * 启动常用语内部 Activity：先登记原宿主输入目标，再使用 Service 上下文启动。
     *
     * 必须在 [PhraseUiController.requestRestore] 之后调用；[PhraseSessionController.onInternalActivityLaunched]
     * 会记录原宿主输入身份并清除旧 pending，使返回后的面板恢复/搜索选中条目绑定到正确目标。Intent
     * 已由调用方携带 `FLAG_ACTIVITY_NEW_TASK`，不包含任何明文/密钥。
     *
     * @param intent 指向常用语 Activity 的显式 Intent。
     */
    private fun launchPhraseActivity(intent: Intent) {
        sessionController.onInternalActivityLaunched()
        service.startActivity(intent)
    }

    /**
     * 拉起既有透明解锁 Activity 并登记待恢复分组（仅指纹/完整解锁页次要出口使用）。
     *
     * 面板内密码提交路径不走此方法：它只由 [onInlineFingerprintRequested]（系统 BiometricPrompt
     * 只能经 Activity 弹出）与 [onInlineFullUnlockRequested]（非 ASCII 密码/完整解锁页出口）调用；
     * 该入口不携带任何明文/密钥。从 Service 上下文启动 Activity，必须携带
     * `FLAG_ACTIVITY_NEW_TASK`。
     *
     * @param groupId 目标加密分组 id。
     */
    private fun launchUnlock(groupId: Long) {
        PhraseUiController.requestRestore(groupId, PhraseActivitySource.PANEL)
        val intent = PhraseActivityContract.unlockIntent(service, groupId, PhraseActivitySource.PANEL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchPhraseActivity(intent)
    }

    /** 打开管理页（普通分组增改删、固定加密组解锁/锁定、条目管理与全组搜索）。 */
    private fun launchManage() {
        PhraseUiController.requestRestore(selectedGroupId, PhraseActivitySource.PANEL)
        val intent = PhraseActivityContract.manageIntent(service, PhraseActivitySource.PANEL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchPhraseActivity(intent)
    }

    /** 打开搜索页（默认仅当前选中分组；锁定加密组不参与搜索）。 */
    private fun launchSearch() {
        PhraseUiController.requestRestore(selectedGroupId, PhraseActivitySource.PANEL)
        val intent = PhraseActivityContract.searchIntent(
            context = service,
            groupId = selectedGroupId,
            source = PhraseActivitySource.PANEL,
            allGroups = false,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchPhraseActivity(intent)
    }

    /**
     * 在 IME 窗口内打开新增常用语浮层（预选当前分组；不启动任何 Activity/Dialog）。
     *
     * 浮层由 `InputView` 挂在 Fcitx 键盘上方并切回键盘窗口，`FcitxInputMethodService` 在
     * `handleFcitxEvent` 最前面拦截提交文本/退格/Return 写入草稿，拼音候选与宿主输入连接隔离。
     * 目标分组为未解锁的加密组时先走既有面板内联解锁并提示；保存/取消由浮层关闭后立即重新挂载
     * 面板刷新条目。编辑已有条目仍走 [launchEditEntry] 的既有编辑页。
     */
    private fun openAddOverlay() {
        val group = currentSnapshot().selectedGroup
        if (group == null) {
            showSnackbar(R.string.phrase_error_group_not_found, Snackbar.LENGTH_SHORT)
            return
        }
        val manager = vaultManager
        if (group.encrypted) {
            if (manager == null || !manager.isUnlocked(group.id)) {
                showSnackbar(R.string.phrase_add_unlock_required, Snackbar.LENGTH_SHORT)
                openInlineUnlock(group.id)
                return
            }
            manager.touch(group.id)
        }
        val opened = service.openPhraseAddOverlay(groupId = group.id, groups = groups)
        if (!opened) {
            showSnackbar(R.string.phrase_error_internal, Snackbar.LENGTH_SHORT)
        }
    }

    /**
     * 打开既有条目的编辑页；加密组要求会话仍解锁并 `touch` 续期，否则回到锁定态。
     *
     * @param entry 被长按的条目（仅内存中的已解密模型）。
     */
    private fun launchEditEntry(entry: PhraseEntry) {
        val group = groups.firstOrNull { it.id == entry.groupId } ?: return
        if (group.encrypted) {
            val manager = vaultManager
            if (manager == null || !manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            manager.touch(group.id)
        }
        PhraseUiController.requestRestore(group.id, PhraseActivitySource.PANEL)
        val intent = PhraseActivityContract.editIntent(
            context = service,
            groupId = group.id,
            entryId = entry.id,
            source = PhraseActivitySource.PANEL,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchPhraseActivity(intent)
    }

    /**
     * 条目长按：校验所属分组与（加密组）解锁会话后，切换该条目的展开/收起状态；一次仅展开一个。
     *
     * 折叠条目长按后展示完整标题/内容与编辑/删除/收起操作，编辑/删除继续走既有入口/确认流程；
     * 不提供复制/分享。加密组展开前必须仍处于解锁会话并 `touch` 续期，锁定/过期时清空明文并忽略。
     *
     * @param entry 被长按的条目。
     */
    private fun onEntryLongPress(entry: PhraseEntry) {
        val group = groups.firstOrNull { it.id == entry.groupId } ?: return
        if (group.encrypted) {
            val manager = vaultManager
            if (manager == null || !manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            manager.touch(group.id)
        }
        if (entry.groupId != loadedGroupId) return
        expandedEntryId = if (expandedEntryId == entry.id) null else entry.id
        render()
    }

    /**
     * 收起指定展开条目并重绘列表；若当前未展开该条目则忽略。
     *
     * @param entry 被点击收起/展开态主体的条目。
     */
    private fun collapseEntry(entry: PhraseEntry) {
        if (expandedEntryId != entry.id) return
        expandedEntryId = null
        render()
    }

    /**
     * 展开态“编辑”操作：先收起并重绘以释放全文，再复用既有编辑页启动逻辑（含加密组解锁校验）。
     *
     * @param entry 被操作条目。
     */
    private fun onEntryEditRequested(entry: PhraseEntry) {
        val group = groups.firstOrNull { it.id == entry.groupId } ?: return
        if (group.encrypted) {
            val manager = vaultManager
            if (manager == null || !manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            manager.touch(group.id)
        }
        collapseEntry(entry)
        launchEditEntry(entry)
    }

    /**
     * 展开态“删除”操作：先收起并重绘以释放全文，再走既有删除二次确认（含解锁会话复检）。
     *
     * @param entry 被操作条目。
     */
    private fun onEntryDeleteRequested(entry: PhraseEntry) {
        val group = groups.firstOrNull { it.id == entry.groupId } ?: return
        if (group.encrypted) {
            val manager = vaultManager
            if (manager == null || !manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            manager.touch(group.id)
        }
        collapseEntry(entry)
        confirmDeleteEntry(entry, group)
    }

    /**
     * 删除前二次确认；确认后按分组类型调用普通/加密删除接口，并刷新列表。
     *
     * @param entry 待删除条目（仅在确认对话框期间使用标题做提示，不写日志/Intent）。
     * @param group 条目所属分组。
     */
    private fun confirmDeleteEntry(entry: PhraseEntry, group: PhraseGroup) {
        // 长按菜单与选择“删除”之间/对话框构建前再次校验解锁会话并续期，避免锁定后弹出已解密标题。
        if (group.encrypted) {
            val manager = vaultManager
            if (manager == null || !manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            manager.touch(group.id)
        }
        val dialog = AlertDialog.Builder(snackbarCtx)
            .setTitle(R.string.phrase_delete_entry_confirm_title)
            .setMessage(snackbarCtx.getString(R.string.phrase_delete_entry_confirm_message, entry.title))
            .setPositiveButton(R.string.phrase_delete) { _, _ -> deleteEntry(entry, group) }
            .setNegativeButton(R.string.phrase_cancel, null)
            .create()
        activeDialog?.dismiss()
        activeDialog = dialog
        service.showDialog(dialog)
    }

    /**
     * 执行条目删除：加密组再次校验会话并 `touch`；失败只提示通用错误，不记录/展示敏感内容。
     *
     * @param entry 待删除条目。
     * @param group 条目所属分组。
     */
    private fun deleteEntry(entry: PhraseEntry, group: PhraseGroup) {
        val repo = repository
        val manager = vaultManager
        if (repo == null || manager == null) return
        if (group.encrypted) {
            if (!manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            manager.touch(group.id)
        }
        service.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (group.encrypted) {
                        manager.deleteEncryptedEntry(entry.id)
                    } else {
                        repo.deleteEntry(entry.id)
                    }
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 加密会话可能在确认期间过期：回到锁定态而不是展示错误内容。
                if (group.encrypted && !manager.isUnlocked(group.id)) {
                    onVaultLocked(group.id)
                } else {
                    showSnackbar(R.string.phrase_error_delete, Snackbar.LENGTH_SHORT)
                }
            }
        }
    }

    /** 无输入连接时提示用户先聚焦输入框。 */
    private fun showFocusInputHint() {
        showSnackbar(R.string.phrase_focus_input, Snackbar.LENGTH_SHORT)
    }

    /**
     * 在常用语面板上显示 Snackbar。
     *
     * @param messageRes 字符串资源 id；所有文案来自 `strings.xml`。
     * @param length Snackbar 时长。
     */
    private fun showSnackbar(messageRes: Int, length: Int) {
        snackbarInstance?.dismiss()
        snackbarInstance = Snackbar.make(
            snackbarCtx,
            ui.root,
            snackbarCtx.getString(messageRes),
            length,
        )
            .setBackgroundTint(theme.popupBackgroundColor)
            .setTextColor(theme.popupTextColor)
            .also { it.show() }
    }

    /** 按当前字段归约并渲染分组 tabs、主体状态与适配器内容；切换分组/非内容态时重置展开态。 */
    private fun render() {
        val snapshot = currentSnapshot()
        if (snapshot.selectedGroup?.id != selectedGroupId) {
            selectedGroupId = snapshot.selectedGroup?.id
            expandedEntryId = null
        }
        ui.groupTabs.setGroups(snapshot.groups, snapshot.selectedGroup?.id)
        // 面板内解锁优先于列表/锁定页：仅当分组仍选中、仍为加密组且仍锁定时显示解锁页；
        // 分组被删除、切换、外部解锁或管理器不可用时立即放弃并清零密码缓冲。
        val inlineState = inlineUnlock.state()
        // 初始只按内联解锁状态“加保护”，不在重绑列表前清除 FLAG_SECURE：
        // 收起/切换分组时先完成折叠文本重绑，再由渲染末尾按实际展开态重算清除，避免短暂无保护帧。
        if (inlineState != PhraseInlineUnlockState.Idle) {
            updatePhraseWindowSecurity(inlineUnlockActive = true)
        }
        if (inlineState != PhraseInlineUnlockState.Idle) {
            val groupId = inlineState.groupId
            val group = groupId?.let { id -> groups.firstOrNull { it.id == id } }
            val manager = vaultManager
            val inlineValid = group != null &&
                group.encrypted &&
                manager != null &&
                !manager.isUnlocked(group.id) &&
                selectedGroupId == group.id &&
                loadedGroupId == group.id
            if (inlineValid) {
                ui.showInlineUnlock(inlineState, group.name)
                expandedEntryId = null
                adapter.submitEntries(emptyList())
                updatePhraseWindowSecurity(inlineUnlockActive = true)
                return
            }
            abandonInlineUnlock(lockGroup = false)
        }
        ui.showState(snapshot.state)
        val state = snapshot.state
        if (state is PhrasePanelState.Content) {
            val encrypted = snapshot.selectedGroup?.encrypted == true
            if (expandedEntryId != null && state.entries.none { it.id == expandedEntryId }) {
                expandedEntryId = null
            }
            adapter.submitEntries(
                state.entries,
                secretContent = encrypted,
                expandedEntryId = expandedEntryId,
            )
        } else {
            expandedEntryId = null
            adapter.submitEntries(emptyList())
        }
        // 展开态可能在本次渲染中被重置（切换分组/锁定/条目消失），最终按实际状态刷新截屏保护。
        updatePhraseWindowSecurity()
    }

    /** 用当前字段构造 reducer 输入并归约。 */
    private fun currentSnapshot(): PhrasePanelSnapshot =
        PhrasePanelReducer.reduce(
            PhrasePanelInput(
                groups = groups,
                selectedGroupId = selectedGroupId,
                entries = entries,
                vaultLocked = vaultLocked,
                error = panelError,
            )
        )
}
