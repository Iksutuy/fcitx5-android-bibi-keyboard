/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseException
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordFallbackState
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordPolicy
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordValidation
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultException
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseRepositories
import org.fcitx.fcitx5.android.databinding.ActivityPhraseManageBinding
import org.fcitx.fcitx5.android.databinding.DialogPhrasePasswordBinding
import org.fcitx.fcitx5.android.input.phrase.PhraseContentPreview

/**
 * 常用语管理页：普通分组增改删、固定加密组只读保护、加密组解锁/锁定、条目编辑/删除与全组搜索。
 *
 * 行为：
 * - 分组列表：普通组可重命名/删除（删除含条目时二次确认，由仓库级联删除）；固定加密组隐藏
 *   重命名/删除按钮，只提供“解锁/锁定”操作；
 * - 选中分组后加载条目：普通组直接显示；加密组仅在已解锁会话中显示，锁定/过期时立即清空
 *   条目列表并显示锁定提示（同时提供解锁按钮由分组行触发）；
 * - 条目列表：点击或“编辑”打开 `PhraseEditActivity`（条目仍受解锁会话约束）；“删除”二次确认
 *   后调用普通/加密删除接口；
 * - 搜索按钮打开 `PhraseSearchActivity`，范围为“所有未锁定分组”；
 * - 新建分组只创建普通组；新建条目打开编辑页并预选当前分组（加密组未解锁时由编辑页在保存前解锁）。
 *
 * 安全：`FLAG_SECURE`、`excludeFromRecents=true`；不显示已锁定加密条目；`onStop` 关闭对话框、
 * 取消轮询并清空已解密条目；不记录标题/内容/密文/密钥。后台/锁屏全局锁定由 Task 5 会话控制器补齐。
 */
class PhraseManageActivity : AppCompatActivity() {

    companion object {
        /** 加密会话锁定轮询间隔（毫秒）：会话过期或外部锁定时尽快清空条目列表。 */
        private const val LOCK_POLL_INTERVAL_MS = 1_000L
    }

    /** 视图绑定。 */
    private lateinit var binding: ActivityPhraseManageBinding

    /** 常用语仓库（分组增改删、普通条目删除）。 */
    private lateinit var repository: PhraseRepository

    /** 进程级加密管理器（加密条目读取/删除/锁定）。 */
    private lateinit var vaultManager: PhraseVaultManager

    /** 当前分组列表快照。 */
    private var groups: List<PhraseGroup> = emptyList()

    /** 当前选中的分组 id。 */
    private var selectedGroupId: Long? = null

    /** 当前展示条目的已解密列表；onStop 清空。 */
    private var entries: List<PhraseEntry> = emptyList()

    /** 条目加载协程。 */
    private var entriesJob: Job? = null

    /** 加密会话锁定轮询协程。 */
    private var lockWatchJob: Job? = null

    /** 是否仍在初始化。 */
    private var loading: Boolean = true

    /** 是否已登记 Activity 流程计数。 */
    private var flowRegistered: Boolean = false

    /** 当前对话框（新建/重命名/删除确认）；停止/销毁时关闭。 */
    private var activeDialog: AlertDialog? = null

    /** 是否正在等待子 Activity 返回（期间 onResume 不重复刷新，由结果回调统一刷新）。 */
    private var pendingChildResult: Boolean = false

    /** 页面是否处于 started 状态；停止后不得写回已解密条目。 */
    private var screenActive: Boolean = false

    /** 分组加载/刷新协程；onStop 取消，避免停止态写回 UI。 */
    private var groupsJob: Job? = null

    /** 读取备用密码状态/打开对话框的协程；onStop 取消。 */
    private var passwordEntryJob: Job? = null

    /** 当前是否正在保存备用密码（对话框处于保存中）。 */
    private var passwordSaving: Boolean = false

    /** 备用密码保存协程；onPause/onStop 取消，保存中禁止取消/移除/IME 提交。 */
    private var passwordSaveJob: Job? = null

    /** 备用密码移除协程；onPause/onStop 取消，避免与保存/重复移除竞态。 */
    private var passwordRemoveJob: Job? = null

    /** 当前备份密码对话框引用；onPause 关闭以清理输入。 */
    private var activePasswordDialog: AlertDialog? = null

    /** 分组列表适配器。 */
    private val groupAdapter = GroupAdapter()

    /** 条目列表适配器。 */
    private val entryAdapter = EntryAdapter()

    /** 编辑页返回：刷新分组与条目。 */
    private val editLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            onChildResult(result.resultCode)
        }

    /** 搜索页返回：刷新分组与条目（搜索结果本身只写控制器，不在管理页展示明文）。 */
    private val searchLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            onChildResult(result.resultCode)
        }

    /** 解锁页返回：成功后刷新分组与条目。 */
    private val unlockLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            onChildResult(result.resultCode)
        }

    /**
     * 创建页面：设置 `FLAG_SECURE`、绑定按钮/列表并初始化数据。
     *
     * @param savedInstanceState 不用于恢复条目明文；`onCreate` 始终从数据层重新读取。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityPhraseManageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhraseUiController.beginActivityFlow()
        flowRegistered = true

        binding.groupsList.adapter = groupAdapter
        binding.entriesList.adapter = entryAdapter
        binding.groupsList.setOnItemClickListener { _, _, position, _ ->
            groups.getOrNull(position)?.let { selectGroup(it.id) }
        }
        binding.entriesList.setOnItemClickListener { _, _, position, _ ->
            entries.getOrNull(position)?.let { launchEditEntry(it) }
        }
        binding.searchButton.setOnClickListener { launchSearch() }
        binding.newGroupButton.setOnClickListener { showNewGroupDialog() }
        binding.newEntryButton.setOnClickListener { launchNewEntry() }
        binding.passwordFallbackButton.setOnClickListener { openPasswordFallbackDialog() }
        binding.passwordFallbackButton.visibility = View.GONE
        binding.entriesStatus.visibility = View.GONE
        binding.keyWarningText.visibility = View.GONE
    }

    /** 进入前台：标记可见；若初始加载被 onStop 取消则重新启动。 */
    override fun onStart() {
        screenActive = true
        super.onStart()
        if (loading && groupsJob?.isActive != true) {
            groupsJob = lifecycleScope.launch { initialize() }
        }
    }

    /** 回到前台：若从后台/其他应用返回（非子 Activity 结果路径）则重新读取分组与锁定状态。 */
    override fun onResume() {
        super.onResume()
        if (loading || pendingChildResult || !::repository.isInitialized) return
        groupsJob?.cancel()
        groupsJob = lifecycleScope.launch {
            try {
                reloadGroups(preferredGroupId = selectedGroupId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (screenActive) showStatus(R.string.phrase_error_load)
            }
        }
    }

    /**
     * 暂停：取消在途密码保存/移除/状态读取并关闭备份密码对话框，清空其输入，避免后台写库或残留。
     */
    override fun onPause() {
        cancelPasswordOperations()
        passwordEntryJob?.cancel()
        passwordEntryJob = null
        activePasswordDialog?.let { dialog ->
            if (dialog.isShowing) dialog.dismiss()
        }
        super.onPause()
    }

    /** 取消在途备用密码保存/移除并重置保存状态；可在任意生命周期清理路径调用。 */
    private fun cancelPasswordOperations() {
        passwordSaveJob?.cancel()
        passwordSaveJob = null
        passwordSaving = false
        passwordRemoveJob?.cancel()
        passwordRemoveJob = null
    }

    /** 离开页面：关闭对话框、取消加载/监视协程、同步清空条目子视图文本与状态提示。 */
    override fun onStop() {
        screenActive = false
        super.onStop()
        cancelPasswordOperations()
        activeDialog?.dismiss()
        activeDialog = null
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        groupsJob?.cancel()
        groupsJob = null
        passwordEntryJob?.cancel()
        passwordEntryJob = null
        clearEntries()
        if (::binding.isInitialized) {
            binding.entriesStatus.visibility = View.GONE
            binding.entriesStatus.text = ""
        }
    }

    /** 销毁时清理协程、条目子视图与流程计数。 */
    override fun onDestroy() {
        cancelPasswordOperations()
        activeDialog?.dismiss()
        activeDialog = null
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        groupsJob?.cancel()
        groupsJob = null
        passwordEntryJob?.cancel()
        passwordEntryJob = null
        clearEntries()
        if (flowRegistered) {
            PhraseUiController.endActivityFlow()
            flowRegistered = false
        }
        super.onDestroy()
    }

    /** 初始化仓库/管理器、读取分组并选中默认分组。 */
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
            loading = false
            reloadGroups(preferredGroupId = selectedGroupId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (screenActive) {
                loading = false
                binding.entriesStatus.visibility = View.VISIBLE
                binding.entriesStatus.setText(R.string.phrase_error_load)
            }
        }
    }

    /**
     * 存在已初始化（已有 wrappedDek）的加密分组且设备 Keystore 非硬件级时展示警告。
     *
     * 首次安装加密组尚无 wrappedDek 时不提示（用户尚未使用加密功能）；Keystore 查询与
     * `getGroupSecret` 在 IO 线程执行，避免主线程访问 Keystore/数据库。
     */
    private suspend fun updateKeyWarning() {
        val shouldWarn = withContext(Dispatchers.IO) {
            val hardwareBacked = runCatching { vaultManager.isKeyHardwareBacked() }.getOrDefault(true)
            if (hardwareBacked) {
                false
            } else {
                groups.filter { it.encrypted }.any { group ->
                    val secret = try {
                        repository.getGroupSecret(group.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        null
                    }
                    secret?.wrappedDek != null
                }
            }
        }
        if (screenActive) {
            binding.keyWarningText.visibility = if (shouldWarn) View.VISIBLE else View.GONE
        }
    }

    /**
     * 重新读取分组列表并选中分组，随后加载该组条目。
     *
     * @param preferredGroupId 优先选中的分组 id；无效/不存在时回退到进程内选中组、首个普通组或首组。
     */
    private suspend fun reloadGroups(preferredGroupId: Long?) {
        if (!screenActive) return
        val loaded = withContext(Dispatchers.IO) { repository.groups().first() }
        if (!screenActive) return
        groups = loaded
        val preferred = preferredGroupId ?: selectedGroupId
        selectedGroupId = preferred?.takeIf { id -> loaded.any { it.id == id } }
            ?: PhraseUiController.selectedGroupId()?.takeIf { id -> loaded.any { it.id == id } }
            ?: loaded.firstOrNull { !it.encrypted }?.id
            ?: loaded.firstOrNull()?.id
        selectedGroupId?.let { PhraseUiController.selectGroup(it) }
        groupAdapter.replace(loaded)
        updateKeyWarning()
        updateGroupHeader()
        loadEntries()
    }

    /** 刷新分组/条目的统一入口（子 Activity 返回后调用）。 */
    private fun onChildResult(resultCode: Int) {
        if (!::repository.isInitialized) {
            pendingChildResult = false
            return
        }
        groupsJob?.cancel()
        groupsJob = lifecycleScope.launch {
            try {
                reloadGroups(preferredGroupId = selectedGroupId)
            } catch (e: CancellationException) {
                pendingChildResult = false
                throw e
            } catch (e: Throwable) {
                if (screenActive) showStatus(R.string.phrase_error_load)
            } finally {
                pendingChildResult = false
            }
        }
    }

    /**
     * 选中分组并刷新条目；加密组锁定态只显示锁定提示，不展示任何条目。
     *
     * @param groupId 目标分组 id。
     */
    private fun selectGroup(groupId: Long) {
        if (selectedGroupId == groupId) return
        selectedGroupId = groupId
        PhraseUiController.selectGroup(groupId)
        updateGroupHeader()
        groupAdapter.notifyDataSetChanged()
        loadEntries()
    }

    /** 更新条目区标题为当前分组名（或“选择分组”提示）。 */
    private fun updateGroupHeader() {
        val group = groups.firstOrNull { it.id == selectedGroupId }
        binding.entriesLabel.text = if (group == null) {
            getString(R.string.phrase_manage_select_group)
        } else {
            getString(R.string.phrase_manage_entries_label, group.name)
        }
        updatePasswordEntryVisibility()
    }

    /**
     * 仅当选中固定加密组且当前会话已解锁时显示“设置/修改备用密码”入口。
     *
     * 入口本身不读取密码；点击后按密码包装状态弹出设置/修改（以及在指纹包装仍在时的移除）对话框。
     */
    private fun updatePasswordEntryVisibility() {
        if (!::binding.isInitialized) return
        val group = groups.firstOrNull { it.id == selectedGroupId }
        val visible = group?.encrypted == true &&
            ::vaultManager.isInitialized &&
            vaultManager.isUnlocked(group.id)
        binding.passwordFallbackButton.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** 加载当前选中分组的条目；加密组要求会话解锁，超时/锁定立即清空；停止态不加载/不写回。 */
    private fun loadEntries() {
        entriesJob?.cancel()
        entriesJob = null
        lockWatchJob?.cancel()
        lockWatchJob = null
        if (!screenActive) {
            clearEntries()
            return
        }
        val group = groups.firstOrNull { it.id == selectedGroupId }
        if (group == null) {
            clearEntries()
            if (groups.isEmpty()) {
                binding.entriesStatus.visibility = View.VISIBLE
                binding.entriesStatus.setText(R.string.phrase_manage_no_group)
            } else {
                binding.entriesStatus.visibility = View.GONE
                binding.entriesStatus.text = ""
            }
            return
        }
        if (group.encrypted && !vaultManager.isUnlocked(group.id)) {
            clearEntries()
            binding.entriesStatus.visibility = View.VISIBLE
            binding.entriesStatus.setText(R.string.phrase_locked)
            groupAdapter.notifyDataSetChanged()
            updatePasswordEntryVisibility()
            return
        }
        entriesJob = lifecycleScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { vaultManager.entries(group.id).first() }
                if (!screenActive || selectedGroupId != group.id) return@launch
                entries = loaded
                entryAdapter.replace(loaded, secretContent = group.encrypted)
                if (loaded.isEmpty()) {
                    binding.entriesStatus.visibility = View.VISIBLE
                    binding.entriesStatus.setText(R.string.phrase_empty)
                } else {
                    binding.entriesStatus.visibility = View.GONE
                    binding.entriesStatus.text = ""
                }
                if (group.encrypted) {
                    startLockWatch(group.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!screenActive || selectedGroupId != group.id) return@launch
                clearEntries()
                binding.entriesStatus.visibility = View.VISIBLE
                binding.entriesStatus.setText(
                    if (e is PhraseException) PhraseErrorMessages.stringRes(e.error) else R.string.phrase_error_load
                )
            }
        }
    }

    /**
     * 同步清空已解密条目、ListView 子视图文本/按钮回调与适配器引用。
     *
     * 锁定、错误、切换分组、onStop/onDestroy 时调用，避免已解密标题/摘要残留在隐藏子视图中。
     */
    private fun clearEntries() {
        entries = emptyList()
        if (::binding.isInitialized) {
            val list = binding.entriesList
            for (index in 0 until list.childCount) {
                val child = list.getChildAt(index)
                child.findViewById<TextView>(R.id.entry_title).text = ""
                child.findViewById<TextView>(R.id.entry_summary).apply {
                    text = ""
                    contentDescription = null
                }
                child.findViewById<Button>(R.id.entry_edit_button).setOnClickListener(null)
                child.findViewById<Button>(R.id.entry_delete_button).setOnClickListener(null)
            }
        }
        entryAdapter.replace(emptyList())
    }

    /**
     * 轮询加密会话有效期：过期/外部锁定后立即清空条目、显示锁定并刷新分组行。
     *
     * @param groupId 当前选中的加密分组 id。
     */
    private fun startLockWatch(groupId: Long) {
        lockWatchJob?.cancel()
        lockWatchJob = lifecycleScope.launch {
            while (isActive) {
                delay(LOCK_POLL_INTERVAL_MS)
                if (selectedGroupId != groupId) return@launch
                if (!vaultManager.isUnlocked(groupId)) {
                    activeDialog?.dismiss()
                    activeDialog = null
                    clearEntries()
                    binding.entriesStatus.visibility = View.VISIBLE
                    binding.entriesStatus.setText(R.string.phrase_locked)
                    groupAdapter.notifyDataSetChanged()
                    updatePasswordEntryVisibility()
                    lockWatchJob = null
                    return@launch
                }
            }
        }
    }

    /** 打开搜索页：范围为所有未锁定分组。 */
    private fun launchSearch() {
        val intent = PhraseActivityContract.searchIntent(
            context = this,
            groupId = selectedGroupId,
            source = PhraseActivitySource.MANAGE,
            allGroups = true,
        )
        pendingChildResult = true
        searchLauncher.launch(intent)
    }

    /** 打开新增条目页并预选当前分组；无选中分组时提示先选择分组。 */
    private fun launchNewEntry() {
        val groupId = selectedGroupId
        if (groupId == null) {
            Toast.makeText(this, R.string.phrase_manage_select_group, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = PhraseActivityContract.editIntent(
            context = this,
            groupId = groupId,
            entryId = null,
            source = PhraseActivitySource.MANAGE,
            dialogMode = false,
        )
        pendingChildResult = true
        editLauncher.launch(intent)
    }

    /**
     * 打开既有条目编辑页；加密组要求会话仍解锁并 `touch` 续期。
     *
     * @param entry 被点击的条目（仅内存中的已解密模型）。
     */
    private fun launchEditEntry(entry: PhraseEntry) {
        val group = groups.firstOrNull { it.id == entry.groupId } ?: return
        if (group.encrypted) {
            if (!vaultManager.isUnlocked(group.id)) {
                loadEntries()
                return
            }
            vaultManager.touch(group.id)
        }
        val intent = PhraseActivityContract.editIntent(
            context = this,
            groupId = group.id,
            entryId = entry.id,
            source = PhraseActivitySource.MANAGE,
            dialogMode = false,
        )
        pendingChildResult = true
        editLauncher.launch(intent)
    }

    /**
     * 加密分组行主按钮：已解锁则锁定；未解锁则拉起解锁页。
     *
     * @param group 固定加密分组。
     */
    private fun onEncryptedGroupAction(group: PhraseGroup) {
        if (!group.encrypted) return
        if (vaultManager.isUnlocked(group.id)) {
            activeDialog?.dismiss()
            activeDialog = null
            vaultManager.lock(group.id)
            groupAdapter.notifyDataSetChanged()
            updatePasswordEntryVisibility()
            loadEntries()
        } else {
            pendingChildResult = true
            unlockLauncher.launch(
                PhraseActivityContract.unlockIntent(this, group.id, PhraseActivitySource.MANAGE)
            )
        }
    }

    /**
     * 读取当前选中加密组的备用密码状态并弹出设置/修改密码对话框。
     *
     * 仅在分组为加密组且会话已解锁时可用；状态读取失败只显示资源化提示，不展示异常 message。
     */
    private fun openPasswordFallbackDialog() {
        if (passwordSaving || passwordRemoveJob?.isActive == true) return
        val group = groups.firstOrNull { it.id == selectedGroupId } ?: return
        if (!group.encrypted || !vaultManager.isUnlocked(group.id)) {
            updatePasswordEntryVisibility()
            return
        }
        passwordEntryJob?.cancel()
        passwordEntryJob = lifecycleScope.launch {
            val state = try {
                withContext(Dispatchers.IO) { vaultManager.passwordFallbackState(group.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (screenActive) showStatus(passwordOperationErrorRes(e))
                return@launch
            }
            if (!screenActive || selectedGroupId != group.id || !vaultManager.isUnlocked(group.id)) {
                return@launch
            }
            showPasswordFallbackDialog(group, state)
        }
    }

    /**
     * 弹出备用密码设置/修改对话框；已配置且指纹包装仍在时提供“移除备用密码”按钮。
     *
     * 密码输入框使用掩码、禁用保存状态/自动填充；密码仅在提交时以字符数组传给管理器，
     * 由管理器清零，对话框关闭时清空输入框，不写入 Intent/SharedPreferences/日志。
     *
     * @param group 当前选中的固定加密组。
     * @param state 已读取的密码包装状态。
     */
    private fun showPasswordFallbackDialog(group: PhraseGroup, state: PhrasePasswordFallbackState) {
        if (passwordSaving) return
        val configured = state == PhrasePasswordFallbackState.CONFIGURED_FINGERPRINT ||
            state == PhrasePasswordFallbackState.CONFIGURED_PASSWORD_ONLY
        val dialogBinding = DialogPhrasePasswordBinding.inflate(layoutInflater)
        configureDialogPasswordField(dialogBinding.passwordInput)
        configureDialogPasswordField(dialogBinding.passwordConfirmInput)
        val builder = AlertDialog.Builder(this)
            .setTitle(
                if (configured) R.string.phrase_password_change else R.string.phrase_password_set
            )
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.phrase_save, null)
            .setNegativeButton(R.string.phrase_cancel, null)
        val removable = configured && state == PhrasePasswordFallbackState.CONFIGURED_FINGERPRINT
        if (removable) {
            builder.setNeutralButton(R.string.phrase_password_remove, null)
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            // 对话框是独立 Window，必须单独加 FLAG_SECURE，防止备份密码输入出现在截屏/最近任务。
            dialog.window?.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE,
            )
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            val neutral = if (removable) dialog.getButton(AlertDialog.BUTTON_NEUTRAL) else null
            val applySavingUi: (Boolean) -> Unit = { saving ->
                positive.isEnabled = !saving
                negative.isEnabled = !saving
                neutral?.isEnabled = !saving
                dialogBinding.passwordInput.isEnabled = !saving
                dialogBinding.passwordConfirmInput.isEnabled = !saving
                // 保存中禁止返回键/点击外部关闭，避免取消后写库/状态竞态。
                dialog.setCancelable(!saving)
            }
            applySavingUi(false)
            negative.setOnClickListener {
                if (passwordSaving) return@setOnClickListener
                dialog.dismiss()
            }
            if (neutral != null) {
                neutral.setOnClickListener {
                    if (passwordSaving) return@setOnClickListener
                    dialog.dismiss()
                    confirmRemovePasswordFallback(group)
                }
            }
            positive.setOnClickListener {
                if (passwordSaving) return@setOnClickListener
                val password = readPasswordField(dialogBinding.passwordInput)
                val confirm = readPasswordField(dialogBinding.passwordConfirmInput)
                dialogBinding.passwordInput.error = null
                dialogBinding.passwordConfirmInput.error = null
                if (password.isEmpty()) {
                    dialogBinding.passwordErrorText.text = getString(R.string.phrase_password_empty)
                    password.fill('\u0000')
                    confirm.fill('\u0000')
                    return@setOnClickListener
                }
                val validation = PhrasePasswordPolicy.validate(password)
                if (validation is PhrasePasswordValidation.Invalid) {
                    dialogBinding.passwordErrorText.text =
                        getString(passwordValidationMessageRes(validation.error))
                    password.fill('\u0000')
                    confirm.fill('\u0000')
                    return@setOnClickListener
                }
                if (!confirm.contentEquals(password)) {
                    dialogBinding.passwordConfirmInput.error = getString(R.string.phrase_password_mismatch)
                    dialogBinding.passwordErrorText.text = getString(R.string.phrase_password_mismatch)
                    password.fill('\u0000')
                    confirm.fill('\u0000')
                    return@setOnClickListener
                }
                passwordSaving = true
                applySavingUi(true)
                dialogBinding.passwordErrorText.text = ""
                passwordSaveJob = lifecycleScope.launch {
                    val thisJob = currentCoroutineContext()[Job]
                    try {
                        withContext(Dispatchers.IO) {
                            vaultManager.setPasswordFallback(group.id, password)
                        }
                        dialogBinding.passwordInput.setText("")
                        dialogBinding.passwordConfirmInput.setText("")
                        dialog.dismiss()
                        if (screenActive) {
                            Toast.makeText(
                                this@PhraseManageActivity,
                                if (configured) {
                                    R.string.phrase_password_change_success
                                } else {
                                    R.string.phrase_password_set_success
                                },
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (e is PhraseVaultException && e.error == PhraseVaultError.NOT_UNLOCKED) {
                            dialog.dismiss()
                            if (screenActive) loadEntries()
                        } else if (dialog.isShowing) {
                            dialogBinding.passwordErrorText.text =
                                getString(passwordOperationErrorRes(e))
                        }
                    } finally {
                        password.fill('\u0000')
                        confirm.fill('\u0000')
                        if (passwordSaveJob === thisJob) {
                            passwordSaveJob = null
                            passwordSaving = false
                            if (dialog.isShowing) {
                                applySavingUi(false)
                            }
                        }
                    }
                }
            }
        }
        activePasswordDialog = dialog
        showDialog(dialog) {
            if (activePasswordDialog === dialog) {
                activePasswordDialog = null
            }
            dialogBinding.passwordInput.setText("")
            dialogBinding.passwordConfirmInput.setText("")
            dialogBinding.passwordErrorText.text = ""
        }
    }

    /**
     * 二次确认后移除备用密码；只在指纹包装仍在时可用（管理器/仓库 fail-closed）。
     *
     * @param group 当前选中的固定加密组。
     */
    private fun confirmRemovePasswordFallback(group: PhraseGroup) {
        // 正常 UI 在保存中禁用移除按钮；若仍有在途保存（例如回调/测试路径），先取消再确认移除。
        cancelPasswordSave()
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.phrase_password_remove_confirm_title)
            .setMessage(R.string.phrase_password_remove_confirm_message)
            .setPositiveButton(R.string.phrase_password_remove_confirm_action) { _, _ ->
                performRemovePasswordFallback(group)
            }
            .setNegativeButton(R.string.phrase_cancel, null)
            .create()
        showDialog(dialog)
    }

    /** 仅取消在途保存并重置保存状态（不取消移除任务，供移除前取消保存）。 */
    private fun cancelPasswordSave() {
        passwordSaveJob?.cancel()
        passwordSaveJob = null
        passwordSaving = false
    }

    /**
     * 在 IO 线程清除备用密码包装并显示资源化结果；会话过期时刷新条目状态。
     *
     * @param group 当前选中的固定加密组。
     */
    private fun performRemovePasswordFallback(group: PhraseGroup) {
        if (passwordRemoveJob?.isActive == true) return
        passwordRemoveJob = lifecycleScope.launch {
            val thisJob = currentCoroutineContext()[Job]
            try {
                withContext(Dispatchers.IO) { vaultManager.clearPasswordFallback(group.id) }
                if (screenActive) {
                    Toast.makeText(
                        this@PhraseManageActivity,
                        R.string.phrase_password_removed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!screenActive) return@launch
                if (e is PhraseVaultException && e.error == PhraseVaultError.NOT_UNLOCKED) {
                    loadEntries()
                } else {
                    showStatus(passwordOperationErrorRes(e))
                }
            } finally {
                if (passwordRemoveJob === thisJob) {
                    passwordRemoveJob = null
                }
            }
        }
    }

    /**
     * 从密码输入框读取字符数组（不创建 String 中间副本）。
     *
     * @param field 密码输入框。
     * @return 新建的密码字符数组；调用方必须在用完后清零。
     */
    private fun readPasswordField(field: EditText): CharArray {
        val text = field.text ?: return CharArray(0)
        val password = CharArray(text.length)
        TextUtils.getChars(text, 0, text.length, password, 0)
        return password
    }

    /**
     * 配置对话框密码输入框：掩码、单行、禁用状态保存/自动填充、IME 完成键提交。
     *
     * @param field 密码输入框。
     */
    private fun configureDialogPasswordField(field: EditText) {
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        field.isSaveEnabled = false
        field.freezesText = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            field.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        field.imeOptions = EditorInfo.IME_ACTION_DONE
        field.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                if (passwordSaving) return@setOnEditorActionListener true
                activeDialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
                true
            } else {
                false
            }
        }
    }

    /**
     * 把密码格式错误映射为字符串资源。
     *
     * @param error 密码格式错误。
     * @return 字符串资源 id。
     */
    private fun passwordValidationMessageRes(error: PhrasePasswordError): Int = when (error) {
        PhrasePasswordError.TOO_SHORT -> R.string.phrase_unlock_error_password_too_short
        PhrasePasswordError.TOO_LONG -> R.string.phrase_unlock_error_password_too_long
        PhrasePasswordError.CONTAINS_WHITESPACE -> R.string.phrase_unlock_error_password_contains_whitespace
        PhrasePasswordError.INVALID_CHARACTER -> R.string.phrase_unlock_error_password_invalid_character
    }

    /**
     * 把密码操作异常映射为资源化错误提示，不读取/展示异常 message。
     *
     * @param error 底层异常。
     * @return 字符串资源 id。
     */
    private fun passwordOperationErrorRes(error: Throwable): Int = when (error) {
        is PhraseVaultException -> PhraseUnlockMessages.stringRes(
            PhraseUnlockMessages.fromVaultError(error.error)
        )
        is PhraseException -> PhraseErrorMessages.stringRes(error.error)
        else -> R.string.phrase_error_save
    }

    /** 弹出新建普通分组对话框；只创建普通组，成功后选中新组。 */
    private fun showNewGroupDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.phrase_new_group_hint)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            isSaveEnabled = false
            freezesText = false
            setSingleLine()
        }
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
                                dialog.dismiss()
                                reloadGroups(preferredGroupId = newId)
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
        showDialog(dialog)
    }

    /**
     * 弹出重命名对话框（固定加密组不可重命名，入口不显示）。
     *
     * @param group 待重命名的普通分组。
     */
    private fun showRenameGroupDialog(group: PhraseGroup) {
        if (group.encrypted) {
            showStatus(R.string.phrase_error_encrypted_group_protected)
            return
        }
        val input = EditText(this).apply {
            setText(group.name)
            hint = getString(R.string.phrase_rename_group_hint)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            isSaveEnabled = false
            freezesText = false
            setSingleLine()
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.phrase_rename_group_title)
            .setView(input)
            .setPositiveButton(R.string.phrase_save, null)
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
                                withContext(Dispatchers.IO) { repository.renameGroup(group.id, result.name) }
                                dialog.dismiss()
                                reloadGroups(preferredGroupId = group.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: PhraseException) {
                                input.error = getString(PhraseErrorMessages.stringRes(e.error))
                            } catch (e: Throwable) {
                                input.error = getString(R.string.phrase_error_group_rename)
                            }
                        }
                    }
                }
            }
        }
        showDialog(dialog)
    }

    /**
     * 删除普通分组前二次确认；确认后级联删除条目并刷新。
     *
     * @param group 待删除的普通分组。
     */
    private fun confirmDeleteGroup(group: PhraseGroup) {
        if (group.encrypted) {
            showStatus(R.string.phrase_error_encrypted_group_protected)
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.phrase_delete_group_confirm_title)
            .setMessage(getString(R.string.phrase_delete_group_confirm_message, group.name))
            .setPositiveButton(R.string.phrase_delete) { _, _ -> deleteGroup(group) }
            .setNegativeButton(R.string.phrase_cancel, null)
            .create()
        showDialog(dialog)
    }

    /**
     * 执行普通分组删除；成功后若删除的是当前选中组则切换到其他分组。
     *
     * @param group 待删除普通分组。
     */
    private fun deleteGroup(group: PhraseGroup) {
        if (selectedGroupId == group.id) {
            clearEntries()
            selectedGroupId = null
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { repository.deleteGroup(group.id) }
                reloadGroups(preferredGroupId = selectedGroupId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhraseException) {
                showStatus(PhraseErrorMessages.stringRes(e.error))
            } catch (e: Throwable) {
                showStatus(R.string.phrase_error_group_delete)
            }
        }
    }

    /**
     * 删除条目前二次确认；确认后按分组类型调用普通/加密删除接口。
     *
     * @param entry 待删除条目（仅对话框内使用标题做提示）。
     */
    private fun confirmDeleteEntry(entry: PhraseEntry) {
        val group = groups.firstOrNull { it.id == entry.groupId } ?: return
        if (group.encrypted) {
            if (!vaultManager.isUnlocked(group.id)) {
                loadEntries()
                return
            }
            vaultManager.touch(group.id)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.phrase_delete_entry_confirm_title)
            .setMessage(getString(R.string.phrase_delete_entry_confirm_message, entry.title))
            .setPositiveButton(R.string.phrase_delete) { _, _ -> deleteEntry(entry, group) }
            .setNegativeButton(R.string.phrase_cancel, null)
            .create()
        showDialog(dialog)
    }

    /**
     * 执行条目删除；加密组再次校验会话并 `touch`，失败只展示通用/资源化错误。
     *
     * @param entry 待删除条目。
     * @param group 条目所属分组。
     */
    private fun deleteEntry(entry: PhraseEntry, group: PhraseGroup) {
        if (group.encrypted) {
            if (!vaultManager.isUnlocked(group.id)) {
                loadEntries()
                return
            }
            vaultManager.touch(group.id)
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (group.encrypted) {
                        vaultManager.deleteEncryptedEntry(entry.id)
                    } else {
                        repository.deleteEntry(entry.id)
                    }
                }
                loadEntries()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhraseVaultException) {
                if (e.error == PhraseVaultError.NOT_UNLOCKED) {
                    loadEntries()
                } else {
                    showStatus(R.string.phrase_error_delete)
                }
            } catch (e: Throwable) {
                showStatus(R.string.phrase_error_delete)
            }
        }
    }

    /**
     * 展示对话框并记录为当前对话框；停止/销毁时统一关闭。
     *
     * @param dialog 待展示对话框。
     * @param onDismiss 对话框关闭时的额外清理回调（例如清空密码输入）。
     */
    private fun showDialog(dialog: AlertDialog, onDismiss: () -> Unit = {}) {
        dialog.setOnDismissListener {
            onDismiss()
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog?.dismiss()
        activeDialog = dialog
        dialog.show()
        dialog.window?.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
    }

    /**
     * 在条目区上方展示状态/错误文案（资源化）。
     *
     * @param messageRes 字符串资源 id。
     */
    private fun showStatus(@StringRes messageRes: Int) {
        binding.entriesStatus.visibility = View.VISIBLE
        binding.entriesStatus.text = getString(messageRes)
    }

    /**
     * 分组列表适配器：普通组显示重命名/删除；固定加密组只显示解锁/锁定。
     */
    private inner class GroupAdapter : BaseAdapter() {

        /** 当前分组引用。 */
        private var items: List<PhraseGroup> = emptyList()

        /**
         * 同步替换分组列表并刷新。
         *
         * @param newItems 新分组列表。
         */
        fun replace(newItems: List<PhraseGroup>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): PhraseGroup = items[position]

        override fun getItemId(position: Int): Long = items[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView
                ?: layoutInflater.inflate(R.layout.item_phrase_manage_group, parent, false)
            val group = items[position]
            val unlocked = group.encrypted && vaultManager.isUnlocked(group.id)
            view.findViewById<TextView>(R.id.group_name).text = group.name
            view.findViewById<TextView>(R.id.group_status).text = when {
                !group.encrypted -> getString(R.string.phrase_group_plain)
                unlocked -> getString(R.string.phrase_group_unlocked)
                else -> getString(R.string.phrase_group_locked)
            }
            val primary = view.findViewById<Button>(R.id.group_primary_button)
            val delete = view.findViewById<Button>(R.id.group_delete_button)
            if (group.encrypted) {
                primary.setText(if (unlocked) R.string.phrase_lock else R.string.phrase_unlock)
                primary.setOnClickListener { onEncryptedGroupAction(group) }
                delete.visibility = View.GONE
            } else {
                primary.setText(R.string.phrase_rename_group)
                primary.setOnClickListener { showRenameGroupDialog(group) }
                delete.visibility = View.VISIBLE
                delete.setOnClickListener { confirmDeleteGroup(group) }
            }
            view.setOnClickListener { selectGroup(group.id) }
            return view
        }
    }

    /**
     * 条目列表适配器：标题 + 内容预览 + 编辑/删除按钮；点击行也打开编辑。
     *
     * 普通组显示单行省略预览；加密组折叠态只显示前 2 个码点 + 省略号（≤2 码点全遮罩），
     * 管理页不提供长按展开，完整内容仍通过既有编辑页查看。
     */
    private inner class EntryAdapter : BaseAdapter() {

        /** 当前已解密条目引用。 */
        private var items: List<PhraseEntry> = emptyList()

        /** 当前列表是否属于加密分组（启用前缀遮罩）。 */
        private var secretContent: Boolean = false

        /**
         * 同步替换条目列表并刷新。
         *
         * @param newItems 新的已解密条目；空列表立即释放旧明文引用。
         * @param secretContent true 表示当前组为加密分组，折叠预览启用前缀遮罩。
         */
        fun replace(newItems: List<PhraseEntry>, secretContent: Boolean = false) {
            items = newItems
            this.secretContent = secretContent
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): PhraseEntry = items[position]

        override fun getItemId(position: Int): Long = items[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView
                ?: layoutInflater.inflate(R.layout.item_phrase_manage_entry, parent, false)
            val entry = items[position]
            view.findViewById<TextView>(R.id.entry_title).text = entry.title
            val summaryView = view.findViewById<TextView>(R.id.entry_summary)
            summaryView.text = PhraseContentPreview.collapsed(entry.content, secretContent)
            summaryView.contentDescription = if (secretContent) {
                getString(R.string.phrase_encrypted_content_hidden)
            } else {
                null
            }
            view.findViewById<Button>(R.id.entry_edit_button).setOnClickListener {
                launchEditEntry(entry)
            }
            view.findViewById<Button>(R.id.entry_delete_button).setOnClickListener {
                confirmDeleteEntry(entry)
            }
            view.setOnClickListener { launchEditEntry(entry) }
            return view
        }
    }
}
