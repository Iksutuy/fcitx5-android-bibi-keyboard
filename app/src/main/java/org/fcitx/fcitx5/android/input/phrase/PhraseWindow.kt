/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.view.View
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
 * - 面板关闭（[onDetached]）时调用 `cancelUnlock()`/`lockAll()` 立即锁定加密分组并清空明文引用。
 *
 * Task 3 不提供搜索/新增按钮与解锁入口：这些 Activity 入口在 Task 4 接入。届时可通过
 * [selectGroup] / [refresh] 恢复分组并刷新，通过 `PhraseUi` 扩展栏增加已接线的按钮，
 * 不放置无响应占位。
 *
 * 线程：UI 与状态字段只在主线程读写；仓库/解密在 IO 调度器执行，结果回到主线程渲染。
 * 安全：不记录条目内容/标题/密文/密钥；窗口销毁时取消协程并清空条目引用。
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
        PhraseAdapter(theme) { entry -> onFill(entry) }
    }

    private val ui by lazy {
        PhraseUi(context, theme).apply {
            entryList.adapter = this@PhraseWindow.adapter
            groupTabs.setOnGroupClickListener { group -> selectGroup(group.id) }
        }
    }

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
     * 窗口挂载后开始加载分组。
     *
     * 每次挂载使用新的窗口实例；旧窗口的 [onDetached] 已取消其协程，不会与本窗口并发渲染。
     */
    override fun onAttached() {
        adapter.submitEntries(emptyList())
        startLoading()
    }

    /**
     * 窗口卸载时取消所有协程、清空明文引用，并立即锁定全部加密分组。
     *
     * 先取消协程再清空适配器/状态，避免锁定后仍有在途解密结果渲染；随后调用
     * [PhraseVaultManager.cancelUnlock] 丢弃进行中的解锁 Cipher 与 pending handle，并调用
     * [PhraseVaultManager.lockAll] 丢弃全部 DEK 会话。键盘隐藏、锁屏、屏幕关闭、切换应用等
     * 全局生命周期事件以及进程内 `PendingPhraseFill` 等待填充状态仍由 Task 5 的会话控制器补充。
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
        adapter.submitEntries(emptyList())
        vaultManager?.let { manager ->
            manager.cancelUnlock()
            manager.lockAll()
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
        adapter.submitEntries(emptyList())
        render()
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

    /** 无输入连接时提示用户先聚焦输入框。 */
    private fun showFocusInputHint() {
        snackbarInstance?.dismiss()
        snackbarInstance = Snackbar.make(
            snackbarCtx,
            ui.root,
            snackbarCtx.getString(R.string.phrase_focus_input),
            Snackbar.LENGTH_SHORT,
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
