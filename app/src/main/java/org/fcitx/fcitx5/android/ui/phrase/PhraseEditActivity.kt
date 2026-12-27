/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseException
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseCryptoException
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultException
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseRepositories
import org.fcitx.fcitx5.android.databinding.ActivityPhraseEditBinding

/**
 * 常用语新增/编辑页（普通 `EditText`，不接收/回传明文 Intent extra）。
 *
 * 行为：
 * - 只接收 `EXTRA_ENTRY_ID`（编辑）或 `EXTRA_GROUP_ID`（新增预选组）与流程来源；标题/内容从
 *   本地库/解锁会话读取，保存后只写入 [PhraseUiController] 的分组/恢复请求与 `RESULT_OK`；
 * - 字段：标题（单行，校验 1..120 码点）、内容（多行，校验 1..8192 码点）、分组下拉
 *   （普通组 + 固定加密组）+“新建普通分组…”（对话框内建普通组，禁止建加密组）；
 * - 编辑既有条目时分组成员关系固定（数据层无跨组移动接口），分组下拉禁用；
 * - 普通组走 `PhraseRepository.addPlainEntry/updatePlainEntry`；加密组走
 *   `PhraseVaultManager.addEncryptedEntry/updateEncryptedEntry`；目标加密组未解锁时先拉起
 *   `PhraseUnlockActivity`，成功后继续加载/保存，取消则提示并清理临时草稿；
 * - 保存失败展示资源化错误且不静默退出；保存成功前写入待恢复分组/选中组并清理解锁错误；
 * - 加密组保存/加载期间受会话 TTL 监视（由设置动态决定，默认“直到熄屏”即无限 TTL；`sweepExpired`/`isUnlocked`），过期/锁定时立即
 *   清空标题/内容并提示重新解锁。
 *
 * 安全：
 * - 运行时 `FLAG_SECURE`、`excludeFromRecents=true`（Manifest）；
 * - `EditText` 设置 `isSaveEnabled=false`、`freezesText=false`、API 26+ 禁用 autofill，不写入
 *   `onSaveInstanceState`；不记录标题/内容；
 * - `onStop` 无条件清空标题/内容并取消加载/监视协程，停止态不回填明文；
 * - 保存前需要解锁时，草稿暂存到进程内 [PhraseEditDraftHolder] 后立即清空字段；解锁成功才取回，
 *   取消/离开/屏幕关闭/Activity 销毁时清理；不把草稿放入 Intent/日志/剪贴板/结果 extra；
 * - 不把标题/内容/密码放入 Intent、日志、剪贴板或结果 extra。
 */
class PhraseEditActivity : AppCompatActivity() {

    companion object {
        /** 加密会话过期/锁定轮询间隔（毫秒）：超时或外部锁定时尽快清空已输入字段。 */
        private const val LOCK_POLL_INTERVAL_MS = 1_000L
    }

    /** 视图绑定；在 [onCreate] 中初始化。 */
    private lateinit var binding: ActivityPhraseEditBinding

    /** 常用语仓库；仅由数据层负责持久化与校验。 */
    private lateinit var repository: PhraseRepository

    /** 进程级加密管理器；Activity 不直接读写加密 Entity。 */
    private lateinit var vaultManager: PhraseVaultManager

    /** 启动来源，保存成功后写入待恢复请求。 */
    private var source: PhraseActivitySource = PhraseActivitySource.PANEL

    /** Intent 预选分组 id（新增）或条目所属分组提示（编辑）；仅 id。 */
    private var requestedGroupId: Long? = null

    /** Intent 传入的待编辑条目 id；仅 id。 */
    private var requestedEntryId: Long? = null

    /** 是否为编辑既有条目。 */
    private var editingEntry: Boolean = false

    /** 全部分组快照（普通组在前、固定加密组在后）。 */
    private var groups: List<PhraseGroup> = emptyList()

    /** 编辑条目实际所属分组 id（通过原始实体只比对 id 定位，不读取明文）。 */
    private var entryGroupId: Long? = null

    /** 新增模式下下拉当前选中的分组 id。 */
    private var selectedGroupId: Long? = null

    /** 是否仍在初始加载（禁用保存，避免空字段被保存）。 */
    private var loading: Boolean = true

    /** 是否正在保存（防止重复点击）。 */
    private var saving: Boolean = false

    /** 是否正在等待解锁页返回（期间保留草稿并忽略保存按钮）。 */
    private var awaitingUnlock: Boolean = false

    /** 解锁成功后是否需要加载待编辑条目（编辑加密条目）。 */
    private var pendingLoadAfterUnlock: Boolean = false

    /** 解锁成功后是否需要继续保存（新增/编辑加密组保存前解锁）。 */
    private var pendingSaveAfterUnlock: Boolean = false

    /** 是否已登记 Activity 流程计数。 */
    private var flowRegistered: Boolean = false

    /** 屏幕关闭接收器是否已注册。 */
    private var screenReceiverRegistered: Boolean = false

    /** 等待解锁期间是否发生屏幕关闭/锁屏（草稿已清空，返回后不自动保存）。 */
    private var screenOffWhileAwaitingUnlock: Boolean = false

    /** 程序化设置下拉选中项时抑制回调，避免误触发“新建分组”对话框。 */
    private var suppressSpinnerCallback: Boolean = false

    /** 当前展示的新建分组对话框；停止/销毁时关闭。 */
    private var currentDialog: AlertDialog? = null

    /** 页面是否处于 started 状态；停止后不得再写回标题/内容。 */
    private var screenActive: Boolean = false

    /** 初始化/加载条目协程；onStop 取消，避免后台写回明文或启动解锁。 */
    private var loadJob: Job? = null

    /** 加密会话过期/锁定轮询协程。 */
    private var lockWatchJob: Job? = null

    /** 解锁页结果回调；解锁成功后继续加载/保存。 */
    private val unlockLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            onUnlockResult(result.resultCode)
        }

    /**
     * 屏幕关闭接收器：息屏/锁屏立即清空临时草稿与输入字段，避免 Activity 在后台保留明文。
     *
     * 在 onCreate 注册、onDestroy 注销（而非 onStart/onStop），因此解锁页覆盖期间仍能收到。
     */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                if (awaitingUnlock) {
                    screenOffWhileAwaitingUnlock = true
                }
                PhraseEditDraftHolder.clear()
                clearSensitiveFields()
            }
        }
    }

    /**
     * 创建页面：设置 `FLAG_SECURE`、解析仅含 id 的 Intent、绑定按钮并在 IO 线程初始化数据。
     *
     * @param savedInstanceState 本页不依赖它恢复标题/内容（Views 已禁用保存状态）。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        val entryIdExtra = PhraseActivityContract.parseEntryId(intent)
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityPhraseEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        source = PhraseActivityContract.parseSource(intent)
        requestedGroupId = PhraseActivityContract.parseGroupId(intent)
        requestedEntryId = entryIdExtra
        editingEntry = requestedEntryId != null

        disableSensitiveStateSaving()
        PhraseUiController.beginActivityFlow()
        flowRegistered = true

        binding.screenTitle.setText(
            if (editingEntry) R.string.phrase_edit_title else R.string.phrase_edit_new_title
        )
        binding.cancelButton.setOnClickListener {
            PhraseEditDraftHolder.clear()
            finish()
        }
        binding.saveButton.setOnClickListener { onSaveClicked() }
        binding.saveButton.isEnabled = false
        binding.groupSpinner.isEnabled = false
        registerScreenOffReceiver()
    }

    /**
     * 进入前台：标记可见；若初始加载被 onStop 取消则重试；按当前目标组恢复会话监视。
     *
     * 先设置 `screenActive` 再调用 `super.onStart()`，确保 ActivityResult 回调（在 STARTED 分发）
     * 中恢复草稿时被视为前台，不向停止态写回明文。
     */
    override fun onStart() {
        screenActive = true
        super.onStart()
        if (loading && !awaitingUnlock && loadJob?.isActive != true) {
            loadJob = lifecycleScope.launch { initialize() }
        }
        restartLockWatch()
    }

    /**
     * 页面不可见：取消加载/监视协程、关闭对话框并清空标题/内容。
     *
     * 草稿在拉起解锁前已转入 [PhraseEditDraftHolder] 并清空字段；解锁取消/离开时由解锁页清理草稿，
     * 因此这里无条件清空字段，不在后台保留草稿。
     */
    override fun onStop() {
        screenActive = false
        super.onStop()
        currentDialog?.dismiss()
        currentDialog = null
        loadJob?.cancel()
        loadJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        clearSensitiveFields()
    }

    /** 销毁时清空字段/草稿、关闭对话框、取消协程、注销接收器并结束 Activity 流程计数。 */
    override fun onDestroy() {
        currentDialog?.dismiss()
        currentDialog = null
        loadJob?.cancel()
        loadJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        clearSensitiveFields()
        PhraseEditDraftHolder.clear()
        if (screenReceiverRegistered) {
            unregisterReceiver(screenOffReceiver)
            screenReceiverRegistered = false
        }
        if (flowRegistered) {
            PhraseUiController.endActivityFlow()
            flowRegistered = false
        }
        super.onDestroy()
    }

    /** 禁用敏感输入框的状态保存与 autofill，确保标题/内容不进入 `onSaveInstanceState`。 */
    private fun disableSensitiveStateSaving() {
        binding.editTitle.isSaveEnabled = false
        binding.editTitle.freezesText = false
        binding.editContent.isSaveEnabled = false
        binding.editContent.freezesText = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.editTitle.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            binding.editContent.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
    }

    /** 初始加载：初始化仓库/管理器、读取分组并按新增或编辑模式准备字段；停止态不写 UI/不启动解锁。 */
    private suspend fun initialize() {
        try {
            val (repo, manager) = withContext(Dispatchers.IO) {
                val instance = PhraseRepositories.getInstance(applicationContext)
                instance.ensureSeedGroups()
                instance to PhraseVaultManager.getInstance(applicationContext)
            }
            if (!screenActive) return
            repository = repo
            vaultManager = manager
            groups = withContext(Dispatchers.IO) { repo.groups().first() }
            if (!screenActive) return

            val entryId = requestedEntryId
            if (entryId != null) {
                val group = locateEntryGroup(entryId)
                if (!screenActive) return
                if (group == null) {
                    loading = false
                    showError(R.string.phrase_error_entry_not_found)
                    return
                }
                entryGroupId = group.id
                selectedGroupId = group.id
                if (group.encrypted && !manager.isUnlocked(group.id)) {
                    // 编辑加密条目需要先解锁才能读取标题/内容；此处无草稿，清理可能的旧草稿。
                    PhraseEditDraftHolder.clear()
                    pendingLoadAfterUnlock = true
                    awaitingUnlock = true
                    restartLockWatch()
                    launchUnlock(group.id)
                    return
                }
                loadEntry(entryId, group)
            } else {
                val preselected = groups.firstOrNull { it.id == requestedGroupId }
                    ?: groups.firstOrNull { !it.encrypted }
                    ?: groups.firstOrNull()
                selectedGroupId = preselected?.id
                loading = false
                renderGroupSpinner(editing = false)
                binding.saveButton.isEnabled = !groups.isEmpty()
                restartLockWatch()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (screenActive) {
                loading = false
                showError(R.string.phrase_error_load)
            }
        }
    }

    /**
     * 定位条目所属分组：只比对原始实体 id，不读取/展示/记录其中的明文或密文字段。
     *
     * 数据层没有按 entryId 查询分组的接口，这里遍历分组原始实体仅做 id 匹配（加密组在未解锁时
     * 也能定位，避免先要求解锁才能知道该编辑哪个组的条目）。
     *
     * @param entryId 条目主键。
     * @return 所属分组；不存在返回 null。
     */
    private suspend fun locateEntryGroup(entryId: Long): PhraseGroup? = withContext(Dispatchers.IO) {
        groups.firstOrNull { group ->
            repository.entriesRaw(group.id).first().any { it.id == entryId }
        }
    }

    /**
     * 读取并填充待编辑条目（解密在已解锁会话内完成，失败 fail-closed 展示错误）。
     *
     * @param entryId 条目主键。
     * @param group 条目所属分组。
     */
    private suspend fun loadEntry(entryId: Long, group: PhraseGroup) {
        if (!screenActive) return
        try {
            val entry = withContext(Dispatchers.IO) {
                vaultManager.entries(group.id).first().firstOrNull { it.id == entryId }
            }
            if (!screenActive) return
            if (entry == null) {
                loading = false
                showError(R.string.phrase_error_entry_not_found)
                return
            }
            binding.editTitle.setText(entry.title)
            binding.editContent.setText(entry.content)
            loading = false
            selectedGroupId = group.id
            renderGroupSpinner(editing = true)
            binding.saveButton.isEnabled = true
            restartLockWatch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: PhraseCryptoException) {
            if (screenActive) {
                loading = false
                showError(R.string.phrase_error_decrypt)
            }
        } catch (e: PhraseException) {
            if (screenActive) {
                loading = false
                showError(PhraseErrorMessages.stringRes(e.error))
            }
        } catch (e: Throwable) {
            if (screenActive) {
                loading = false
                showError(R.string.phrase_error_load)
            }
        }
    }

    /**
     * 渲染分组下拉。
     *
     * 新增模式：全部既有分组 + 末尾“新建普通分组…”；编辑模式：只显示当前分组并禁用下拉。
     *
     * @param editing 是否为编辑模式。
     */
    private fun renderGroupSpinner(editing: Boolean) {
        val currentId = if (editing) entryGroupId else selectedGroupId
        val options = PhraseEditPolicy.groupOptions(groups, currentId, editing)
        val labels = options.map { option ->
            when (option) {
                is PhraseGroupOption.Existing -> option.group.name
                PhraseGroupOption.NewPlainGroup -> getString(R.string.phrase_edit_new_group_option)
            }
        }
        val adapter: ArrayAdapter<String> =
            ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        val selectedIndex = options.indexOfFirst {
            it is PhraseGroupOption.Existing && it.group.id == currentId
        }.coerceAtLeast(0)
        suppressSpinnerCallback = true
        binding.groupSpinner.adapter = adapter
        if (options.isNotEmpty()) {
            binding.groupSpinner.setSelection(selectedIndex, false)
        }
        binding.groupSpinner.isEnabled = !editing && options.isNotEmpty()
        suppressSpinnerCallback = false
        binding.groupSpinner.setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallback || editing) return
                val option = options.getOrNull(position) ?: return
                when (option) {
                    is PhraseGroupOption.Existing -> {
                        selectedGroupId = option.group.id
                        restartLockWatch()
                    }
                    PhraseGroupOption.NewPlainGroup -> showNewPlainGroupDialog(selectedGroupId)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                // 下拉未选择时保持当前选择。
            }
        })
    }

    /**
     * 弹出新建普通分组对话框；只允许创建普通组（数据层同时拒绝加密组名/重名）。
     *
     * 取消/关闭时恢复下拉到之前的分组；创建成功后刷新分组并选中新组。
     *
     * @param previousGroupId 打开对话框前的选中分组 id。
     */
    private fun showNewPlainGroupDialog(previousGroupId: Long?) {
        val input = EditText(this).apply {
            hint = getString(R.string.phrase_new_group_hint)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            isSaveEnabled = false
            freezesText = false
            setSingleLine()
        }
        var created = false
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.phrase_new_group_title)
            .setView(input)
            .setPositiveButton(R.string.phrase_create, null)
            .setNegativeButton(R.string.phrase_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (val result = PhraseEditPolicy.validateNewGroupName(input.text.toString())) {
                    is PhraseGroupNameResult.Invalid -> {
                        input.error = getString(PhraseErrorMessages.stringRes(result.error))
                    }
                    is PhraseGroupNameResult.Valid -> {
                        input.error = null
                        lifecycleScope.launch {
                            try {
                                val newId = withContext(Dispatchers.IO) {
                                    repository.createGroup(result.name)
                                }
                                created = true
                                dialog.dismiss()
                                refreshGroupsAndSelect(newId)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: PhraseException) {
                                input.error = getString(PhraseErrorMessages.stringRes(e.error))
                            } catch (e: Throwable) {
                                input.error = getString(R.string.phrase_error_group_create)
                            }
                        }
                    }
                }
            }
        }
        dialog.setOnDismissListener {
            if (currentDialog === dialog) currentDialog = null
            if (!created && screenActive && !isFinishing && !isDestroyed) {
                selectedGroupId = previousGroupId
                renderGroupSpinner(editing = false)
            }
        }
        currentDialog?.dismiss()
        currentDialog = dialog
        dialog.show()
    }

    /**
     * 重新读取分组并选中指定普通组（新建分组成功后调用）。
     *
     * @param groupId 新建分组 id；找不到时回退到第一个普通组。
     */
    private suspend fun refreshGroupsAndSelect(groupId: Long?) {
        val loaded = withContext(Dispatchers.IO) { repository.groups().first() }
        if (!screenActive) return
        groups = loaded
        selectedGroupId = groupId?.takeIf { id -> loaded.any { it.id == id } }
            ?: loaded.firstOrNull { !it.encrypted }?.id
            ?: loaded.firstOrNull()?.id
        renderGroupSpinner(editing = false)
        binding.saveButton.isEnabled = !loading && groups.isNotEmpty()
        restartLockWatch()
    }

    /**
     * 保存按钮处理：本地校验草稿 → 判定目标分组与解锁状态 → 未解锁先拉起解锁 → 保存。
     *
     * 校验失败在对应输入框显示错误；目标加密组未解锁时保留草稿并在解锁成功后自动重试一次。
     */
    private fun onSaveClicked() {
        if (loading || saving || awaitingUnlock) return
        val draft = when (
            val result = PhraseEditPolicy.validateDraft(
                binding.editTitle.text.toString(),
                binding.editContent.text.toString(),
            )
        ) {
            is PhraseDraftResult.Invalid -> {
                showFieldError(result.error)
                return
            }
            is PhraseDraftResult.Valid -> result
        }
        val targetGroup = resolveTargetGroup()
        if (targetGroup == null) {
            showError(R.string.phrase_error_group_not_found)
            return
        }
        clearError()
        when (PhraseEditPolicy.saveTarget(targetGroup, vaultManager.isUnlocked(targetGroup.id))) {
            is PhraseSaveTarget.RequiresUnlock -> {
                requestUnlockForSave(targetGroup.id, draft.title, draft.content)
            }
            is PhraseSaveTarget.Plain, is PhraseSaveTarget.Encrypted -> {
                performSave(draft.title, draft.content, targetGroup)
            }
        }
    }

    /**
     * 保存前需要解锁：把草稿转入 [PhraseEditDraftHolder] 并立即清空输入框，再拉起解锁页。
     *
     * 这样 Activity 停止/进入后台时字段中不保留明文；解锁成功由 [onUnlockResult] 取回草稿继续保存，
     * 取消/离开/锁屏时草稿由解锁页与编辑页统一清理。
     *
     * @param groupId 目标加密分组 id。
     * @param title 已校验标题。
     * @param content 已校验内容。
     */
    private fun requestUnlockForSave(groupId: Long, title: String, content: String) {
        PhraseEditDraftHolder.stash(title, content)
        clearSensitiveFields()
        pendingSaveAfterUnlock = true
        awaitingUnlock = true
        restartLockWatch()
        launchUnlock(groupId)
    }

    /** 解析当前保存目标分组：编辑模式使用条目所属组，新增模式使用下拉选择。 */
    private fun resolveTargetGroup(): PhraseGroup? {
        val targetId = if (editingEntry) entryGroupId else selectedGroupId
        return groups.firstOrNull { it.id == targetId }
    }

    /**
     * 执行保存：普通组走仓库明文接口，加密组走管理器加密接口（Activity 不直接写 Entity）。
     *
     * 保存失败展示错误且不退出；会话在保存过程中过期（NOT_UNLOCKED）则保留草稿并重新拉起解锁。
     *
     * @param title 已校验/trim 的标题。
     * @param content 已校验的原始内容。
     * @param group 目标分组。
     */
    private fun performSave(title: String, content: String, group: PhraseGroup) {
        if (saving) return
        saving = true
        binding.saveButton.isEnabled = false
        clearError()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val entryId = if (editingEntry) requestedEntryId else null
                    if (group.encrypted) {
                        if (entryId != null) {
                            vaultManager.updateEncryptedEntry(entryId, title, content)
                        } else {
                            vaultManager.addEncryptedEntry(group.id, title, content)
                        }
                    } else {
                        if (entryId != null) {
                            repository.updatePlainEntry(entryId, title, content)
                        } else {
                            repository.addPlainEntry(group.id, title, content)
                        }
                    }
                }
                onSaveSucceeded(group.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhraseVaultException) {
                if (e.error == PhraseVaultError.NOT_UNLOCKED) {
                    // 校验后会话恰好过期：草稿转入临时持有器、清空字段并重新解锁后重试保存。
                    // 停止态不得再次拉起解锁或写回明文，直接清理草稿，待用户返回后重新输入。
                    if (screenActive) {
                        requestUnlockForSave(group.id, title, content)
                    } else {
                        PhraseEditDraftHolder.clear()
                        clearSensitiveFields()
                    }
                } else if (screenActive) {
                    showError(PhraseUnlockMessages.stringRes(PhraseUnlockMessages.fromVaultError(e.error)))
                }
            } catch (e: PhraseException) {
                if (screenActive) showError(PhraseErrorMessages.stringRes(e.error))
            } catch (e: PhraseCryptoException) {
                if (screenActive) showError(R.string.phrase_error_encrypt)
            } catch (e: Throwable) {
                if (screenActive) showError(R.string.phrase_error_save)
            } finally {
                saving = false
                if (screenActive && !isFinishing && !isDestroyed) {
                    binding.saveButton.isEnabled = !loading && !awaitingUnlock
                }
            }
        }
    }

    /**
     * 保存成功：清理解锁错误/草稿、写入选中/待恢复分组（仅 id）、清空字段并结束；不回传标题/内容。
     *
     * 本页保存后仅结束自身；因 `PHRASE_INPUT_VIEW_RESTORE_ENABLED=false` 不会自动重新挂载
     * 常用语面板，待恢复分组会在下一次手动打开面板时由 `PhraseWindow.onAttached` 消费并刷新。
     */
    private fun onSaveSucceeded(groupId: Long) {
        PhraseUiController.clearUnlockError()
        PhraseUiController.selectGroup(groupId)
        PhraseUiController.requestRestore(groupId, source)
        PhraseEditDraftHolder.clear()
        clearSensitiveFields()
        setResult(Activity.RESULT_OK)
        finish()
    }

    /**
     * 拉起解锁页并等待结果；使用本页来源（PANEL/MANAGE），保留面板待恢复语义。
     *
     * @param groupId 目标加密分组 id。
     */
    private fun launchUnlock(groupId: Long) {
        val unlockIntent = PhraseActivityContract.unlockIntent(this, groupId, source)
        unlockLauncher.launch(unlockIntent)
    }

    /**
     * 解锁页返回：成功则加载待编辑条目或取回临时草稿重试保存；取消则清空草稿并提示/返回面板。
     *
     * 草稿只在解锁成功时从 [PhraseEditDraftHolder] 取回；取回后立即清空持有器。停止态不回填字段。
     *
     * @param resultCode 解锁页 `RESULT_OK` 表示会话已解锁。
     */
    private fun onUnlockResult(resultCode: Int) {
        val draftCleared = screenOffWhileAwaitingUnlock
        screenOffWhileAwaitingUnlock = false
        awaitingUnlock = false
        if (resultCode == Activity.RESULT_OK) {
            if (pendingLoadAfterUnlock) {
                pendingLoadAfterUnlock = false
                val entryId = requestedEntryId
                val group = groups.firstOrNull { it.id == entryGroupId }
                if (entryId != null && group != null && screenActive) {
                    loadJob?.cancel()
                    loadJob = lifecycleScope.launch {
                        loadEntry(entryId, group)
                        restartLockWatch()
                    }
                    return
                }
            }
            if (pendingSaveAfterUnlock) {
                pendingSaveAfterUnlock = false
                val draft = PhraseEditDraftHolder.take()
                if (draftCleared || draft == null) {
                    // 等待解锁期间息屏/锁屏/离开已清理草稿，不自动保存空字段。
                    showError(R.string.phrase_error_unlock_required)
                    binding.saveButton.isEnabled = !loading
                    restartLockWatch()
                    return
                }
                if (!screenActive) {
                    // 停止态不向输入框回填明文；草稿已取出并在此丢弃。
                    showError(R.string.phrase_error_unlock_required)
                    return
                }
                binding.editTitle.setText(draft.title)
                binding.editContent.setText(draft.content)
                restartLockWatch()
                onSaveClicked()
                return
            }
        } else {
            pendingLoadAfterUnlock = false
            pendingSaveAfterUnlock = false
            PhraseEditDraftHolder.clear()
            clearSensitiveFields()
            if (loading && editingEntry && requestedEntryId != null) {
                // 编辑加密条目但用户取消解锁：无法读取内容，提示后返回面板。
                loading = false
                Toast.makeText(this, R.string.phrase_edit_unlock_required, Toast.LENGTH_SHORT).show()
                PhraseUiController.requestRestore(entryGroupId ?: requestedGroupId, source)
                finish()
            } else {
                showError(R.string.phrase_error_unlock_required)
                binding.saveButton.isEnabled = !loading
                restartLockWatch()
            }
        }
    }

    /**
     * 启动/重启加密目标组的会话 TTL 监视：会话过期或外部锁定时立即清空输入字段并提示。
     *
     * 仅在页面 started、非等待解锁、初始加载完成且目标为已解锁加密组时运行；否则只取消旧监视。
     */
    private fun restartLockWatch() {
        lockWatchJob?.cancel()
        lockWatchJob = null
        if (!screenActive || awaitingUnlock || loading || !::vaultManager.isInitialized) return
        val group = resolveTargetGroup() ?: return
        if (!group.encrypted || !vaultManager.isUnlocked(group.id)) return
        val groupId = group.id
        lockWatchJob = lifecycleScope.launch {
            while (isActive) {
                delay(LOCK_POLL_INTERVAL_MS)
                if (!screenActive || awaitingUnlock) return@launch
                vaultManager.sweepExpired()
                if (!vaultManager.isUnlocked(groupId)) {
                    onSessionLocked()
                    return@launch
                }
            }
        }
    }

    /** 加密会话在编辑期间过期/被锁定：清空字段与草稿、显示需重新解锁提示。 */
    private fun onSessionLocked() {
        // 由锁定监视协程调用，协程随后返回；不在此处 cancel 自身。
        lockWatchJob = null
        PhraseEditDraftHolder.clear()
        clearSensitiveFields()
        clearError()
        showError(R.string.phrase_error_unlock_required)
        if (!isFinishing && !isDestroyed) {
            binding.saveButton.isEnabled = !loading
        }
    }

    /**
     * 显示对应输入框的校验错误并聚焦；其他错误走通用错误文案。
     *
     * @param error 校验错误码。
     */
    private fun showFieldError(error: PhraseError) {
        val message = getString(PhraseErrorMessages.stringRes(error))
        when (error) {
            PhraseError.EmptyTitle,
            PhraseError.TitleTooLong -> {
                binding.editTitle.error = message
                binding.editTitle.requestFocus()
            }
            PhraseError.EmptyContent,
            PhraseError.ContentTooLong -> {
                binding.editContent.error = message
                binding.editContent.requestFocus()
            }
            else -> showError(PhraseErrorMessages.stringRes(error))
        }
    }

    /**
     * 显示通用错误文案（资源化），不包含异常 message/用户输入。
     *
     * @param messageRes 字符串资源 id。
     */
    private fun showError(@StringRes messageRes: Int) {
        if (!::binding.isInitialized) return
        binding.errorText.visibility = View.VISIBLE
        binding.errorText.text = getString(messageRes)
    }

    /** 清空错误文案与输入框错误标记。 */
    private fun clearError() {
        binding.errorText.visibility = View.GONE
        binding.errorText.text = ""
        binding.editTitle.error = null
        binding.editContent.error = null
    }

    /** 清空标题/内容字段（onStop/onDestroy/锁屏/保存成功调用）。 */
    private fun clearSensitiveFields() {
        if (!::binding.isInitialized) return
        binding.editTitle.setText("")
        binding.editContent.setText("")
    }

    /**
     * 注册屏幕关闭接收器；在 onDestroy 注销。
     *
     * 使用平台 registerReceiver（与 FcitxApplication 一致）：Manifest 移除了
     * 动态接收器权限，ContextCompat 的不导出接收器分支在 API 23–32 会因缺少权限失败；
     * ACTION_SCREEN_OFF 为系统保护广播。
     */
    private fun registerScreenOffReceiver() {
        if (screenReceiverRegistered) return
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        screenReceiverRegistered = true
    }
}
