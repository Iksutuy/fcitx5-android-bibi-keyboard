/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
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
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeIntegration
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseRepositories
import org.fcitx.fcitx5.android.databinding.ActivityPhraseSearchBinding
import org.fcitx.fcitx5.android.input.phrase.PhraseContentPreview

/**
 * 常用语搜索页：默认只搜索当前选中分组，锁定组不参与，结果只写 id 不传明文。
 *
 * 搜索策略集中在 [PhraseSearchPolicy]：
 * - 普通组：`PhraseRepository.searchPlainEntries(groupId, query)`（SQL LIKE，`%`/`_`/`\` 已转义）；
 * - 已解锁加密组：`PhraseVaultManager.entries` 在内存解密后调用
 *   [PhraseSearchPolicy.filterEntries]，绝不把密文交给 LIKE；
 * - 锁定加密组：不产生搜索目标，展示锁定提示并提供真实解锁按钮（`PhraseUnlockActivity`）；
 * - 从管理页进入时可搜索所有未锁定分组（锁定加密组被排除并在范围提示中注明）；从面板进入只搜当前分组；
 * - 已解密结果受会话 TTL 保护（由设置动态决定，默认“直到熄屏”即无限 TTL）：页面可见期间轮询
 *   `sweepExpired`/`isUnlocked`，会话过期或
 *   锁定时立即清空结果与子视图文本并显示锁定提示；`onStop` 清空查询词/结果。
 *
 * 结果点击：只把 `entryId`/`groupId` 写入 [PhraseUiController]（并登记待恢复分组），不把标题、
 * 内容、密文或密钥放入 Intent/结果 extra；正文由 Task 5 的目标绑定填充消费。
 *
 * 安全：`FLAG_SECURE`、`excludeFromRecents=true`；搜索框禁用保存状态/autofill；`onStop` 清空
 * 查询词、结果列表与解锁按钮状态；不记录查询词、标题或内容。
 */
class PhraseSearchActivity : AppCompatActivity() {

    companion object {
        /** 输入防抖间隔（毫秒）；按钮/键盘搜索立即执行，不受此延迟影响。 */
        private const val SEARCH_DEBOUNCE_MS = 250L

        /** 加密会话锁定/过期轮询间隔（毫秒）：过期后尽快清空已解密搜索结果。 */
        private const val LOCK_POLL_INTERVAL_MS = 1_000L

        /** 无结果/提示类状态在结果区上方展示，不占据列表项。 */
        private const val NO_POSITION = -1
    }

    /** 单条搜索结果的展示模型（标题/内容摘要只在内存中，onStop 清空）。 */
    private data class SearchResult(
        val entryId: Long,
        val groupId: Long,
        val title: String,
        val contentSummary: String,
        val groupName: String,
        /** 加密分组结果折叠态：摘要为遮罩预览，需设置“加密内容已隐藏”无障碍说明。 */
        val encryptedContentHidden: Boolean,
    )

    /** 视图绑定。 */
    private lateinit var binding: ActivityPhraseSearchBinding

    /** 常用语仓库（普通组 LIKE 搜索）。 */
    private lateinit var repository: PhraseRepository

    /** 进程级加密管理器（加密组已解锁内存过滤）。 */
    private lateinit var vaultManager: PhraseVaultManager

    /** 启动来源，用于结果写入待恢复请求。 */
    private var source: PhraseActivitySource = PhraseActivitySource.PANEL

    /** 当前分组 id（默认搜索范围）；来自 Intent 或进程内选中组。 */
    private var currentGroupId: Long? = null

    /** 是否搜索所有未锁定分组（管理页入口）。 */
    private var searchAllGroups: Boolean = false

    /** 分组快照。 */
    private var groups: List<PhraseGroup> = emptyList()

    /** 当前结果列表（仅内存）；onStop 清空。 */
    private var results: List<SearchResult> = emptyList()

    /** 防抖/搜索协程；新输入或离开页面时取消。 */
    private var searchJob: Job? = null

    /** 搜索代次：取消后迟到的结果不渲染。 */
    private var searchGeneration: Long = 0L

    /** 加密会话锁定轮询协程。 */
    private var lockWatchJob: Job? = null

    /** 是否仍在初始化（禁用搜索）。 */
    private var loading: Boolean = true

    /** 页面是否处于 started 状态（onStop 后忽略 TextWatcher 触发）。 */
    private var screenActive: Boolean = false

    /** 是否已登记 Activity 流程计数。 */
    private var flowRegistered: Boolean = false

    /** 锁定的加密组 id（用于解锁按钮）；无则为 null。 */
    private var unlockGroupId: Long? = null

    /** 解锁页结果回调：成功后刷新分组并重新搜索。 */
    private val unlockLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            onUnlockResult(result.resultCode)
        }

    /**
     * Monica 搜索页结果回调：仅当 Monica 已验签并完成待填充交接（RESULT_OK）时结束本页，
     * 让 IME 直接消费进程内 pending secret；取消/失败则停留本页继续原有搜索。
     */
    private val monicaLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                searchJob?.cancel()
                searchJob = null
                searchGeneration += 1
                stopLockWatch()
                clearResults()
                binding.searchInput.setText("")
                hideStatus()
                setResult(Activity.RESULT_OK)
                finish()
            } else {
                refreshMonicaButton()
            }
        }

    /** 搜索结果适配器；只读当前内存结果，清空时立即释放明文摘要。 */
    private val resultAdapter = ResultAdapter()

    /**
     * 创建页面：设置 `FLAG_SECURE`、解析仅含 id/范围的 Intent、绑定输入与结果列表。
     *
     * @param savedInstanceState 本页不恢复查询词/结果（避免明文/查询词进入状态 Bundle）。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityPhraseSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        source = PhraseActivityContract.parseSource(intent)
        currentGroupId = PhraseActivityContract.parseGroupId(intent)
        searchAllGroups = PhraseActivityContract.parseSearchAllGroups(intent)
        PhraseUiController.beginActivityFlow()
        flowRegistered = true

        binding.searchInput.isSaveEnabled = false
        binding.searchInput.freezesText = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.searchInput.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (screenActive) {
                    triggerSearch(debounce = true)
                }
            }
        })
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                triggerSearch(debounce = false)
                true
            } else {
                false
            }
        }
        binding.searchButton.setOnClickListener { triggerSearch(debounce = false) }
        binding.resultsList.adapter = resultAdapter
        binding.resultsList.setOnItemClickListener { _, _, position, _ ->
            if (position != NO_POSITION) onResultClicked(results.getOrNull(position))
        }
        binding.unlockButton.setOnClickListener { launchUnlock() }
        binding.unlockButton.visibility = View.GONE
        binding.monicaButton.setOnClickListener { launchMonicaSearch() }
        binding.monicaButton.visibility = View.GONE

        lifecycleScope.launch { initialize() }
    }

    /** 进入前台：启用输入触发的搜索，并异步刷新 Monica 来源入口可见性。 */
    override fun onStart() {
        super.onStart()
        screenActive = true
        refreshMonicaButton()
    }

    /**
     * 离开页面：取消搜索、清空查询词与结果摘要、隐藏解锁按钮。
     *
     * 覆盖切后台/锁屏/拉起解锁页等场景，返回后需要重新输入查询词。
     */
    override fun onStop() {
        screenActive = false
        super.onStop()
        searchJob?.cancel()
        searchJob = null
        searchGeneration += 1
        stopLockWatch()
        clearResults()
        binding.searchInput.setText("")
        hideStatus()
        binding.unlockButton.visibility = View.GONE
        unlockGroupId = null
    }

    /** 销毁时取消搜索、清空结果与流程计数。 */
    override fun onDestroy() {
        searchJob?.cancel()
        searchJob = null
        stopLockWatch()
        clearResults()
        if (flowRegistered) {
            PhraseUiController.endActivityFlow()
            flowRegistered = false
        }
        super.onDestroy()
    }

    /** 初始化仓库/管理器与分组；确定默认当前分组后立即执行一次搜索。 */
    private suspend fun initialize() {
        try {
            val (repo, manager) = withContext(Dispatchers.IO) {
                val instance = PhraseRepositories.getInstance(applicationContext)
                instance.ensureSeedGroups()
                instance to PhraseVaultManager.getInstance(applicationContext)
            }
            repository = repo
            vaultManager = manager
            groups = withContext(Dispatchers.IO) { repo.groups().first() }
            currentGroupId = currentGroupId?.takeIf { id -> groups.any { it.id == id } }
                ?: PhraseUiController.selectedGroupId()?.takeIf { id -> groups.any { it.id == id } }
                ?: groups.firstOrNull()?.id
            loading = false
            updateScopeText()
            triggerSearch(debounce = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loading = false
            showStatus(R.string.phrase_error_load)
        }
    }

    /**
     * 触发搜索：输入事件走防抖，按钮/键盘搜索立即执行。
     *
     * @param debounce true 表示等待 [SEARCH_DEBOUNCE_MS] 再执行。
     */
    private fun triggerSearch(debounce: Boolean) {
        if (loading || !::repository.isInitialized || isFinishing || isDestroyed) return
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            if (debounce) delay(SEARCH_DEBOUNCE_MS)
            runSearch()
        }
    }

    /** 执行一次搜索：按策略生成目标、IO 查询/过滤、回到主线程渲染或展示状态。 */
    private suspend fun runSearch() {
        val query = PhraseSearchPolicy.normalizeQuery(binding.searchInput.text?.toString().orEmpty())
        updateScopeText()
        if (query.isEmpty()) {
            stopLockWatch()
            clearResults()
            unlockGroupId = null
            binding.unlockButton.visibility = View.GONE
            showStatus(R.string.phrase_search_hint)
            return
        }
        val manager = vaultManager
        val targets = PhraseSearchPolicy.searchTargets(
            groups = groups,
            currentGroupId = currentGroupId,
            searchAllGroups = searchAllGroups,
            isUnlocked = { id -> manager.isUnlocked(id) },
            rawQuery = query,
        )
        if (targets.isEmpty()) {
            stopLockWatch()
            clearResults()
            showLockedOrEmptyStatus()
            return
        }
        val generation = ++searchGeneration
        unlockGroupId = null
        binding.unlockButton.visibility = View.GONE
        showStatus(R.string.phrase_search_loading)
        try {
            val outcome = withContext(Dispatchers.IO) {
                val collected = mutableListOf<SearchResult>()
                val protected = mutableSetOf<Long>()
                for (target in targets) {
                    when (target) {
                        is PhraseSearchPolicy.SearchTarget.Plain -> {
                            repository.searchPlainEntries(target.groupId, target.query).forEach { entry ->
                                collected += SearchResult(
                                    entryId = entry.id,
                                    groupId = entry.groupId,
                                    title = entry.title,
                                    contentSummary = PhraseContentPreview.collapsed(entry.content, encrypted = false),
                                    groupName = target.groupName,
                                    encryptedContentHidden = false,
                                )
                            }
                        }
                        is PhraseSearchPolicy.SearchTarget.EncryptedInMemory -> {
                            val entries = manager.entries(target.groupId).first()
                            PhraseSearchPolicy.filterEntries(entries, target.query).forEach { entry ->
                                protected += target.groupId
                                collected += SearchResult(
                                    entryId = entry.id,
                                    groupId = entry.groupId,
                                    title = entry.title,
                                    contentSummary = PhraseContentPreview.collapsed(entry.content, encrypted = true),
                                    groupName = target.groupName,
                                    encryptedContentHidden = true,
                                )
                            }
                        }
                    }
                }
                collected to protected
            }
            if (generation != searchGeneration) return
            val loaded = outcome.first
            if (loaded.isEmpty()) {
                stopLockWatch()
                clearResults()
                showStatus(R.string.phrase_search_no_results)
            } else {
                results = loaded
                resultAdapter.replace(loaded)
                hideStatus()
                startLockWatch(outcome.second)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (generation != searchGeneration) return
            stopLockWatch()
            clearResults()
            showStatus(R.string.phrase_search_error)
        }
    }

    /**
     * 启动已解密结果的会话 TTL 监视：任一结果所属加密组过期/锁定时立即清空结果与子视图文本。
     *
     * @param groupIds 当前结果涉及的加密分组 id；为空时只停止旧监视。
     */
    private fun startLockWatch(groupIds: Set<Long>) {
        lockWatchJob?.cancel()
        lockWatchJob = null
        if (groupIds.isEmpty()) return
        lockWatchJob = lifecycleScope.launch {
            while (isActive) {
                delay(LOCK_POLL_INTERVAL_MS)
                vaultManager.sweepExpired()
                val lockedId = groupIds.firstOrNull { !vaultManager.isUnlocked(it) }
                if (lockedId != null) {
                    clearResults()
                    val group = groups.firstOrNull { it.id == lockedId }
                    if (group != null) {
                        unlockGroupId = group.id
                        binding.unlockButton.visibility = View.VISIBLE
                    }
                    showStatus(R.string.phrase_search_locked)
                    lockWatchJob = null
                    return@launch
                }
            }
        }
    }

    /** 停止会话锁定轮询。 */
    private fun stopLockWatch() {
        lockWatchJob?.cancel()
        lockWatchJob = null
    }

    /** 目标为空时展示锁定/空分组/无结果状态，并仅在存在锁定加密组时显示解锁按钮。 */
    private fun showLockedOrEmptyStatus() {
        val locked = if (searchAllGroups) {
            groups.firstOrNull { it.encrypted && !vaultManager.isUnlocked(it.id) }
        } else {
            groups.firstOrNull {
                it.id == currentGroupId && it.encrypted && !vaultManager.isUnlocked(it.id)
            }
        }
        if (locked != null) {
            unlockGroupId = locked.id
            binding.unlockButton.visibility = View.VISIBLE
            showStatus(
                if (searchAllGroups) R.string.phrase_search_all_locked else R.string.phrase_search_locked
            )
        } else if (groups.isEmpty()) {
            unlockGroupId = null
            binding.unlockButton.visibility = View.GONE
            showStatus(R.string.phrase_empty)
        } else if (!searchAllGroups && groups.none { it.id == currentGroupId }) {
            unlockGroupId = null
            binding.unlockButton.visibility = View.GONE
            showStatus(R.string.phrase_error_group_not_found)
        } else {
            unlockGroupId = null
            binding.unlockButton.visibility = View.GONE
            showStatus(R.string.phrase_search_no_results)
        }
    }

    /** 拉起解锁页；目标为当前锁定分组（或所有未锁定范围下的锁定加密组）。 */
    private fun launchUnlock() {
        val target = unlockGroupId ?: return
        unlockLauncher.launch(PhraseActivityContract.unlockIntent(this, target, source))
    }

    /** 异步刷新 Monica 来源入口：仅在本地开关开启且信任预检通过时显示。 */
    private fun refreshMonicaButton() {
        val appContext = applicationContext
        lifecycleScope.launch {
            val available = withContext(Dispatchers.IO) {
                MonicaBridgeIntegration.isSourceAvailable(appContext)
            }
            if (isFinishing || isDestroyed) return@launch
            binding.monicaButton.visibility = if (available) View.VISIBLE else View.GONE
        }
    }

    /** 打开 Monica 密码搜索页（不传任何 extras）；结果由 [monicaLauncher] 处理。 */
    private fun launchMonicaSearch() {
        if (loading || isFinishing || isDestroyed) return
        monicaLauncher.launch(Intent(this, MonicaSearchActivity::class.java))
    }

    /**
     * 解锁页返回：成功后刷新分组状态并重新搜索；失败保持锁定提示。
     *
     * @param resultCode 解锁页 `RESULT_OK` 表示已解锁。
     */
    private fun onUnlockResult(resultCode: Int) {
        if (resultCode == Activity.RESULT_OK) {
            lifecycleScope.launch {
                try {
                    groups = withContext(Dispatchers.IO) { repository.groups().first() }
                    currentGroupId = currentGroupId?.takeIf { id -> groups.any { it.id == id } }
                        ?: PhraseUiController.selectedGroupId()?.takeIf { id -> groups.any { it.id == id } }
                        ?: groups.firstOrNull()?.id
                    updateScopeText()
                    triggerSearch(debounce = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    showStatus(R.string.phrase_error_load)
                }
            }
        } else {
            val locked = groups.firstOrNull { it.encrypted && !vaultManager.isUnlocked(it.id) }
            if (locked != null) {
                unlockGroupId = locked.id
                binding.unlockButton.visibility = View.VISIBLE
            }
            showStatus(
                if (searchAllGroups) R.string.phrase_search_all_locked else R.string.phrase_search_locked
            )
        }
    }

    /**
     * 点击搜索结果：只写入条目/分组 id 与待恢复请求，不把明文写入 Intent/结果。
     *
     * @param result 被点击的结果；为 null 时忽略。
     */
    private fun onResultClicked(result: SearchResult?) {
        if (result == null) return
        PhraseUiController.selectGroup(result.groupId)
        PhraseUiController.offerSelection(result.entryId, result.groupId)
        PhraseUiController.requestRestore(result.groupId, source)
        screenActive = false
        stopLockWatch()
        clearResults()
        binding.searchInput.setText("")
        setResult(Activity.RESULT_OK)
        finish()
    }

    /**
     * 更新搜索范围提示（当前分组名或“所有未锁定分组”）。
     *
     * 所有未锁定分组范围下，若加密组处于锁定态则在范围提示中明确注明其未参与搜索。
     */
    private fun updateScopeText() {
        if (searchAllGroups) {
            val hasLockedEncrypted = groups.any { it.encrypted && !vaultManager.isUnlocked(it.id) }
            binding.scopeText.text = getString(
                if (hasLockedEncrypted) {
                    R.string.phrase_search_scope_all_locked
                } else {
                    R.string.phrase_search_scope_all
                }
            )
            return
        }
        val group = groups.firstOrNull { it.id == currentGroupId }
        binding.scopeText.text = if (group == null) {
            getString(R.string.phrase_manage_select_group)
        } else {
            getString(R.string.phrase_search_scope_group, group.name)
        }
    }

    /**
     * 同步清空结果列表、ListView 子视图文本与适配器引用，立即释放已解密的标题/摘要。
     *
     * 不负责取消 [lockWatchJob]（调用方按需 [stopLockWatch]），避免监视协程清理自身。
     */
    private fun clearResults() {
        results = emptyList()
        if (::binding.isInitialized) {
            val list = binding.resultsList
            for (index in 0 until list.childCount) {
                val child = list.getChildAt(index)
                child.findViewById<TextView>(R.id.result_title).text = ""
                child.findViewById<TextView>(R.id.result_summary).apply {
                    text = ""
                    contentDescription = null
                }
                child.findViewById<TextView>(R.id.result_group).text = ""
            }
        }
        resultAdapter.replace(emptyList())
    }

    /**
     * 展示状态文案。
     *
     * @param messageRes 字符串资源 id。
     */
    private fun showStatus(@StringRes messageRes: Int) {
        binding.statusText.visibility = View.VISIBLE
        binding.statusText.text = getString(messageRes)
    }

    /** 隐藏状态文案并清空文本。 */
    private fun hideStatus() {
        if (!::binding.isInitialized) return
        binding.statusText.visibility = View.GONE
        binding.statusText.text = ""
    }

    /**
     * 搜索结果适配器：展示标题、内容摘要与分组名；清空时覆盖旧列表引用。
     */
    private inner class ResultAdapter : BaseAdapter() {

        /** 当前结果列表引用。 */
        private var items: List<SearchResult> = emptyList()

        /**
         * 同步替换结果列表并刷新。
         *
         * @param newItems 新结果；传空列表立即释放旧明文摘要引用。
         */
        fun replace(newItems: List<SearchResult>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): SearchResult = items[position]

        override fun getItemId(position: Int): Long = items[position].entryId

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView
                ?: layoutInflater.inflate(R.layout.item_phrase_search_result, parent, false)
            val item = items[position]
            view.findViewById<TextView>(R.id.result_title).text = item.title
            val summaryView = view.findViewById<TextView>(R.id.result_summary)
            summaryView.text = item.contentSummary
            summaryView.contentDescription = if (item.encryptedContentHidden) {
                getString(R.string.phrase_encrypted_content_hidden)
            } else {
                null
            }
            view.findViewById<TextView>(R.id.result_group).text =
                getString(R.string.phrase_search_result_group, item.groupName)
            return view
        }
    }
}
