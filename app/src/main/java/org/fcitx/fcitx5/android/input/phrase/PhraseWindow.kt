/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Intent
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseCryptoException
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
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
 * - 点击条目经 [onFill] 调用 [FcitxInputMethodService.commitPhrase]；返回 false 时提示
 *   “请先聚焦输入框”；不写剪贴板；
 * - 加密组条目点击前重新校验解锁会话并 `touch` 续期，过期则回到锁定态，绝不提交残留明文；
 * - 面板关闭（[onDetached]）时调用 `cancelUnlock()`/`lockAll()` 立即锁定加密分组并清空明文引用；
 * - Task 4 接线：标题栏扩展提供管理/搜索/新增入口（`PhraseManageActivity`/`PhraseSearchActivity`/
 *   `PhraseEditActivity`），锁定分组 tab 与锁定态解锁按钮拉起 `PhraseUnlockActivity`，条目长按
 *   提供编辑/删除（删除需确认）；所有 Activity 启动前登记 `PhraseUiController` 待恢复分组；
 * - 旧窗口 detach 与 Activity 流程协调：Activity 运行中或仍有待恢复请求时跳过面板 detach 的
 *   `cancelUnlock()/lockAll()`，避免取消进行中的 pending handle 或清掉刚解锁的会话；返回后面板
 *   消费待恢复分组，正常关闭面板仍会锁定。后台/锁屏/超时的全局锁定由 Task 5 会话控制器补齐。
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
        )
    }

    private val ui by lazy {
        PhraseUi(context, theme).apply {
            entryList.adapter = this@PhraseWindow.adapter
            groupTabs.setOnGroupClickListener { group -> onGroupTabClicked(group) }
            setOnExtensionClickListeners(
                onManage = { launchManage() },
                onSearch = { launchSearch() },
                onAdd = { launchEdit() },
            )
            setOnUnlockClickListener { onUnlockRequested() }
        }
    }

    /** 当前显示在 IME 窗口上的对话框（条目长按菜单/删除确认）；卸载时关闭，避免泄漏明文标题。 */
    private var activeDialog: AlertDialog? = null

    private var repository: PhraseRepository? = null
    private var vaultManager: PhraseVaultManager? = null

    private var groups: List<PhraseGroup> = emptyList()
    private var selectedGroupId: Long? = null
    private var loadedGroupId: Long? = null
    private var entries: List<PhraseEntry> = emptyList()
    private var vaultLocked: Boolean = false
    private var panelError: PhrasePanelError? = null

    private var groupsJob: Job? = null
    private var entriesJob: Job? = null
    private var lockWatchJob: Job? = null

    /** 面板标题。 */
    override val title: String by lazy {
        context.getString(R.string.phrases)
    }

    /** 创建面板根视图。 */
    override fun onCreateView(): View = ui.root

    /**
     * 标题栏扩展：管理、搜索、新增三个真实按钮（`+` 在最右侧）。
     *
     * 按钮点击由 [PhraseUi.setOnExtensionClickListeners] 注入：分别拉起 `PhraseManageActivity`、
     * `PhraseSearchActivity`、`PhraseEditActivity`，启动前登记待恢复分组。
     */
    override fun onCreateBarExtension(): View = ui.extension

    /**
     * 窗口挂载后开始加载分组。
     *
     * 每次挂载使用新的窗口实例；旧窗口的 [onDetached] 已取消其协程，不会与本窗口并发渲染。
     */
    override fun onAttached() {
        adapter.submitEntries(emptyList())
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
        startLoading()
    }

    /**
     * 窗口卸载时取消所有协程、清空明文引用，并立即锁定全部加密分组。
     *
     * 先取消协程再清空适配器/状态，避免锁定后仍有在途解密结果渲染；随后调用
     * [PhraseVaultManager.cancelUnlock] 丢弃进行中的解锁 Cipher 与 pending handle，并调用
     * [PhraseVaultManager.lockAll] 丢弃全部 DEK 会话。键盘隐藏、锁屏、屏幕关闭、切换应用等
     * 全局生命周期事件以及进程内 `PendingPhraseFill` 等待填充状态仍由 Task 5 的会话控制器补充。
     *
     * Activity 流程保护：Task 4 从面板启动 Activity 时，旧窗口会在 IME 隐藏时 detach；若此时
     * 直接 `cancelUnlock()/lockAll()`，会取消 `PhraseUnlockActivity` 刚准备的 pending handle，或
     * 在解锁成功后立刻清掉会话。因此当 `PhraseUiController` 报告有 Activity 流程运行中或仍有
     * 待恢复请求（启动前登记、返回面板消费）时跳过这两步；面板正常关闭（无流程/无待恢复）仍立即
     * 锁定。Activity 自身 `onStop` 清空展示内容，后台/锁屏锁定由 Task 5 会话控制器负责。
     */
    override fun onDetached() {
        groupsJob?.cancel()
        groupsJob = null
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        groups = emptyList()
        selectedGroupId = null
        loadedGroupId = null
        entries = emptyList()
        vaultLocked = false
        panelError = null
        dismissActiveDialog()
        adapter.submitEntries(emptyList())
        val internalFlowActive = PhraseUiController.isActivityFlowActive() ||
            PhraseUiController.peekRestore() != null
        if (!internalFlowActive) {
            vaultManager?.let { manager ->
                manager.cancelUnlock()
                manager.lockAll()
            }
        }
        snackbarInstance?.dismiss()
        snackbarInstance = null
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
        adapter.submitEntries(emptyList())
        render()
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

    /** 关闭当前长按/删除确认对话框；锁定或错误时同步调用，避免继续显示已解密标题。 */
    private fun dismissActiveDialog() {
        activeDialog?.dismiss()
        activeDialog = null
    }

    /**
     * 条目点击处理：校验分组与（如需）解锁会话后提交明文，不写剪贴板。
     *
     * 普通组直接调用 [FcitxInputMethodService.commitPhrase]；加密组先确认会话仍解锁并 `touch`
     * 续期，过期则回到锁定态并中止提交。提交返回 false（无输入连接）时显示“请先聚焦输入框”。
     *
     * @param entry 被点击的已解密条目。
     */
    private fun onFill(entry: PhraseEntry) {
        if (entry.groupId != loadedGroupId) return
        val group = groups.firstOrNull { it.id == entry.groupId }
        if (group == null) {
            refresh()
            return
        }
        if (group.encrypted) {
            val manager = vaultManager
            if (manager == null || !manager.isUnlocked(group.id)) {
                onVaultLocked(group.id)
                return
            }
            manager.touch(group.id)
        }
        if (service.commitPhrase(entry.content)) {
            return
        }
        showFocusInputHint()
    }

    /**
     * 分组 tab 点击处理：先选中并刷新；未解锁的固定加密组同时拉起解锁页。
     *
     * 已解锁加密组与普通组只切换分组；锁定组先展示锁定态再拉起 `PhraseUnlockActivity`，
     * 启动前登记待恢复分组，返回后面板重新选中该组并刷新。
     *
     * @param group 被点击的分组。
     */
    private fun onGroupTabClicked(group: PhraseGroup) {
        selectGroup(group.id)
        val manager = vaultManager ?: return
        if (group.encrypted && !manager.isUnlocked(group.id)) {
            launchUnlock(group.id)
        }
    }

    /** 锁定态“解锁”按钮：对当前选中的加密分组发起解锁；分组不匹配时仅刷新。 */
    private fun onUnlockRequested() {
        val group = currentSnapshot().selectedGroup ?: return
        if (!group.encrypted) return
        if (vaultManager?.isUnlocked(group.id) == true) {
            refresh()
            return
        }
        launchUnlock(group.id)
    }

    /**
     * 拉起解锁页并登记待恢复分组。
     *
     * 从 Service 上下文启动 Activity，必须携带 `FLAG_ACTIVITY_NEW_TASK`；不传任何明文/密钥。
     *
     * @param groupId 目标加密分组 id。
     */
    private fun launchUnlock(groupId: Long) {
        PhraseUiController.requestRestore(groupId, PhraseActivitySource.PANEL)
        val intent = PhraseActivityContract.unlockIntent(service, groupId, PhraseActivitySource.PANEL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        service.startActivity(intent)
    }

    /** 打开管理页（普通分组增改删、固定加密组解锁/锁定、条目管理与全组搜索）。 */
    private fun launchManage() {
        PhraseUiController.requestRestore(selectedGroupId, PhraseActivitySource.PANEL)
        val intent = PhraseActivityContract.manageIntent(service, PhraseActivitySource.PANEL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        service.startActivity(intent)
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
        service.startActivity(intent)
    }

    /** 打开新增页（预选当前分组；加密组未解锁时在保存前由编辑页拉起解锁）。 */
    private fun launchEdit() {
        PhraseUiController.requestRestore(selectedGroupId, PhraseActivitySource.PANEL)
        val intent = PhraseActivityContract.editIntent(
            context = service,
            groupId = selectedGroupId,
            entryId = null,
            source = PhraseActivitySource.PANEL,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        service.startActivity(intent)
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
        service.startActivity(intent)
    }

    /**
     * 条目长按：弹出编辑/删除菜单（不提供复制/分享）。
     *
     * 加密条目要求会话仍解锁并 `touch` 续期；锁定/过期时立即清空明文并忽略操作。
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
        val actions = arrayOf(
            snackbarCtx.getString(R.string.phrase_edit),
            snackbarCtx.getString(R.string.phrase_delete),
        )
        val dialog = AlertDialog.Builder(snackbarCtx)
            .setTitle(R.string.phrase_entry_actions)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> launchEditEntry(entry)
                    1 -> confirmDeleteEntry(entry, group)
                }
            }
            .setNegativeButton(R.string.phrase_cancel, null)
            .create()
        activeDialog?.dismiss()
        activeDialog = dialog
        service.showDialog(dialog)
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

    /** 按当前字段归约并渲染分组 tabs、主体状态与适配器内容。 */
    private fun render() {
        val snapshot = currentSnapshot()
        if (snapshot.selectedGroup?.id != selectedGroupId) {
            selectedGroupId = snapshot.selectedGroup?.id
        }
        ui.groupTabs.setGroups(snapshot.groups, snapshot.selectedGroup?.id)
        ui.showState(snapshot.state)
        val state = snapshot.state
        if (state is PhrasePanelState.Content) {
            adapter.submitEntries(state.entries)
        } else {
            adapter.submitEntries(emptyList())
        }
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
