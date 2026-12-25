/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeClient
import dev.monicabridge.api.MonicaBridgeContract
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeEntrySummary
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeError
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeException
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeInputPolicy
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeSession
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeTrust
import org.fcitx.fcitx5.android.databinding.ActivityMonicaSearchBinding

/**
 * Monica 密码搜索页：真实调用 Task 7 协议客户端，只展示条目元数据；选择条目并验签成功后才把
 * 单条密码交给进程内 pending 状态，由键盘强目标校验/显式确认完成填充。
 *
 * 状态机：
 * - 首次搜索才 `connect()`（不自动绑定/探测）；无会话或会话过期时自动进入授权流程；
 * - 授权通过 `MonicaBridgeAuthHostActivity`（透明中转）拉起 Monica 导出授权页；取消/失败/锁屏
 *   立即清除一次性 authToken；
 * - 搜索结果仅来自已验签响应；点击结果时若缺 REVEAL_SECRET scope 则先授权，再取密码；
 * - 取密码成功后：`offerPendingSecret` → `PhraseUiController.clearSelection()` →
 *   `requestRestore(null, SEARCH)` → 清理本地 token/会话并 finish；密码只存在于内存 pending
 *   （30 秒 TTL），不写 Intent/剪贴板/日志/SavedState；
 * - `onStop`/切后台/失焦/锁屏/熄屏：按状态清除查询词、结果、Token 与 pending secret；只有
 *   `handedOff=true`（已交接给 IME）时保留 pending secret 供键盘消费；
 * - 界面使用 `FLAG_SECURE`、`excludeFromRecents=true`；搜索框禁用保存状态/autofill。
 *
 * 不显示密码、不提供复制按钮、不自动填充、不修改系统 Autofill。
 */
class MonicaSearchActivity : AppCompatActivity() {

    companion object {
        /** 授权页等待上限：authToken 120 秒 + 30 秒缓冲，超时按取消处理。 */
        private const val AUTH_WAIT_TIMEOUT_MS: Long =
            MonicaBridgeContract.AUTH_TOKEN_TTL_MS + 30_000L
    }

    /** 授权成功后要继续执行的用户意图（不含密码）。 */
    private sealed class PendingAfterAuth {
        /** 授权后恢复并执行搜索。 */
        data class Search(val query: String, val limit: Int) : PendingAfterAuth()

        /** 授权后继续读取指定条目密码。 */
        data class RevealSecret(val entry: MonicaBridgeEntrySummary) : PendingAfterAuth()
    }

    /** 视图绑定。 */
    private lateinit var binding: ActivityMonicaSearchBinding

    /** 协议客户端；onCreate 创建，onDestroy 关闭。 */
    private var client: MonicaBridgeClient? = null

    /** 结果适配器；清空时立即释放条目元数据引用。 */
    private val resultAdapter = ResultAdapter()

    /** 当前结果（仅元数据）。 */
    private var results: List<MonicaBridgeEntrySummary> = emptyList()

    /** 当前连接是否已建立（真实连接成功；后续传输关闭由客户端自行重连）。 */
    private var connected: Boolean = false

    /** 当前正在连接/协商。 */
    private var connecting: Boolean = false

    /** 当前正在搜索。 */
    private var searching: Boolean = false

    /** 当前正在取密码。 */
    private var fetchingSecret: Boolean = false

    /** 正在用一次性 authToken 兑换会话。 */
    private var exchanging: Boolean = false

    /** 正在等待 Monica 授权页返回（SearchActivity 因拉起授权页而停止时应保留 authToken）。 */
    private var authInProgress: Boolean = false

    /** 是否已真正调用 `authLauncher.launch` 拉起授权页；普通离页/尚未拉起时不得保留 authToken。 */
    private var authHostLaunched: Boolean = false

    /** 是否已把密码交接给 IME（之后 Activity 销毁不得清除 pending secret）。 */
    private var handedOff: Boolean = false

    /** 页面是否处于 STARTED。 */
    private var screenActive: Boolean = false

    /** 是否已注册熄屏接收器。 */
    private var screenReceiverRegistered: Boolean = false

    /** 是否已登记 PhraseUiController 活动流。 */
    private var flowRegistered: Boolean = false

    /** 当前搜索协程（连接/搜索/取密码）。 */
    private var workJob: Job? = null

    /** 当前授权请求/兑换协程。 */
    private var authJob: Job? = null

    /** 授权等待超时协程。 */
    private var authTimeoutJob: Job? = null

    /** 最近一次搜索词（失败重试/重新授权后恢复；onStop 清空）。 */
    private var lastQuery: String? = null

    /** 最近一次错误对应的主操作（用于按钮点击）。 */
    private var lastAction: MonicaBridgeAction? = null

    /** 授权尝试代次；用于取消后在途 beginAuthorization 完成时只清理对应代次的 authToken。 */
    @Volatile
    private var authEpoch: Long = 0L

    /** 当前待授权后继续的用户意图；取消/失败时清除。 */
    private var pendingAfterAuth: PendingAfterAuth? = null

    /** 授权页返回回调：成功→兑换并继续；取消/无效→清理并提示。 */
    private val authLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        onAuthResult(result.resultCode)
    }

    /** 熄屏/锁屏监听：立即清除全部 token/会话/pending secret 与界面敏感内容。 */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                clearLockedState()
            }
        }
    }

    /** 搜索结果适配器：只渲染标题/用户名/来源等元数据，不渲染密码。 */
    private inner class ResultAdapter : BaseAdapter() {
        /** 当前条目元数据。 */
        private var items: List<MonicaBridgeEntrySummary> = emptyList()

        /** 替换数据并刷新；传空列表立即释放旧条目引用。 */
        fun replace(newItems: List<MonicaBridgeEntrySummary>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): MonicaBridgeEntrySummary = items[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView
                ?: layoutInflater.inflate(R.layout.item_phrase_search_result, parent, false)
            val item = items[position]
            val title = item.title?.takeIf { it.isNotBlank() }
                ?: getString(R.string.monica_entry_untitled)
            view.findViewById<TextView>(R.id.result_title).text = title
            val summaryParts = mutableListOf<String>()
            item.username?.takeIf { it.isNotBlank() }?.let {
                summaryParts.add(getString(R.string.monica_entry_username_format, it))
            }
            item.website?.takeIf { it.isNotBlank() }?.let {
                summaryParts.add(getString(R.string.monica_entry_website_format, it))
            }
            item.appName?.takeIf { it.isNotBlank() }?.let {
                summaryParts.add(getString(R.string.monica_entry_app_format, it))
            }
            val summaryView = view.findViewById<TextView>(R.id.result_summary)
            if (summaryParts.isEmpty()) {
                summaryView.text = ""
                summaryView.visibility = View.GONE
            } else {
                summaryView.text = summaryParts.joinToString(
                    separator = getString(R.string.monica_entry_summary_separator)
                )
                summaryView.visibility = View.VISIBLE
            }
            val sourceView = view.findViewById<TextView>(R.id.result_group)
            val source = item.sourceLabel?.takeIf { it.isNotBlank() }
            if (source == null) {
                sourceView.text = ""
                sourceView.visibility = View.GONE
            } else {
                sourceView.text = getString(R.string.monica_entry_source_format, source)
                sourceView.visibility = View.VISIBLE
            }
            return view
        }
    }

    /**
     * 创建页面：设置 `FLAG_SECURE`、初始化输入/结果列表与客户端，放弃上一次未消费的待填密码。
     *
     * @param savedInstanceState 不使用它恢复查询词/结果（避免敏感数据进入状态 Bundle）。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityMonicaSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhraseUiController.beginActivityFlow()
        flowRegistered = true
        binding.searchInput.isSaveEnabled = false
        binding.searchInput.freezesText = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.searchInput.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch()
                true
            } else {
                false
            }
        }
        binding.searchButton.setOnClickListener { performSearch() }
        binding.actionButton.setOnClickListener { onActionClicked() }
        binding.resultsList.adapter = resultAdapter
        binding.resultsList.setOnItemClickListener { _, _, position, _ -> onResultClicked(position) }
        binding.actionButton.visibility = View.GONE
        client = MonicaBridgeClient.create(applicationContext)
        // 新一轮搜索开始：丢弃上一轮尚未被键盘消费的待填密码，避免旧选择误填。
        MonicaBridgeSession.clearPendingSecret()
        showStatus(R.string.monica_search_idle)
        updateBusy()
    }

    /** 进入前台：启用查询输入，注册熄屏监听；若授权状态已被清理则复位。 */
    override fun onStart() {
        // 先标记前台再 super.onStart()：ActivityResult 回调在 super.onStart() 内分发，
        // 授权返回后的兑换/搜索需要 screenActive 已为 true 才能继续。
        screenActive = true
        super.onStart()
        registerScreenReceiverIfNeeded()
        if (authInProgress && MonicaBridgeSession.authorization() == null) {
            authTimeoutJob?.cancel()
            authTimeoutJob = null
            authInProgress = false
            authHostLaunched = false
            pendingAfterAuth = null
            updateBusy()
            showStatus(R.string.monica_search_auth_cancelled)
        }
    }

    /** 恢复前台：锁屏状态下立即 fail-closed 清理所有敏感状态。 */
    override fun onResume() {
        super.onResume()
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isKeyguardLocked == true) {
            clearLockedState()
        }
    }

    /**
     * 离开页面：取消连接/搜索/取密码协程并清空查询词/结果；
     *
     * 若正在等待 Monica 授权页（`authInProgress`）则保留 authToken 与待继续意图，等待结果回调；
     * 若密码已交接给 IME（`handedOff`）则保留 pending secret、立即清本地 token 并尽力关闭会话；
     * 其他离页场景清除全部 token/pending 并尽力关闭服务端会话。
     */
    override fun onStop() {
        screenActive = false
        super.onStop()
        workJob?.cancel()
        workJob = null
        connecting = false
        searching = false
        fetchingSecret = false
        clearSensitiveUi()
        if (handedOff) {
            client?.closeAuthorizationBestEffort()
            hideStatus()
            updateBusy()
            return
        }
        if (authInProgress && authHostLaunched) {
            updateBusy()
            return
        }
        val cancelledEpoch = ++authEpoch
        val cancelledAuthJob = authJob
        authJob = null
        cancelledAuthJob?.cancel()
        cancelledAuthJob?.invokeOnCompletion {
            if (authEpoch == cancelledEpoch) {
                MonicaBridgeSession.clearAuthorization()
            }
        }
        authTimeoutJob?.cancel()
        authTimeoutJob = null
        authInProgress = false
        exchanging = false
        authHostLaunched = false
        MonicaBridgeSession.endExternalAuthorization()
        pendingAfterAuth = null
        lastQuery = null
        client?.cancelAuthorization()
        client?.closeAuthorizationBestEffort()
        MonicaBridgeSession.clearPendingSecret()
        hideAction()
        showStatus(R.string.monica_search_idle)
        updateBusy()
    }

    /**
     * 失焦（通知栏/系统弹窗/切走）：非授权/交接阶段立即清除查询词与结果，防止被截图/切换预览。
     *
     * @param hasFocus 当前窗口是否获得焦点。
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && !authInProgress && !handedOff && !exchanging) {
            workJob?.cancel()
            workJob = null
            connecting = false
            searching = false
            fetchingSecret = false
            clearSensitiveUi()
            hideAction()
            showStatus(R.string.monica_search_idle)
            updateBusy()
        }
    }

    /** 销毁：取消协程、注销监听、清理未交接的 pending secret，并关闭客户端与活动流。 */
    override fun onDestroy() {
        workJob?.cancel()
        workJob = null
        authJob?.cancel()
        authJob = null
        authTimeoutJob?.cancel()
        authTimeoutJob = null
        unregisterScreenReceiver()
        MonicaBridgeSession.endExternalAuthorization()
        if (!handedOff) {
            client?.cancelAuthorization()
            MonicaBridgeSession.clearPendingSecret()
        }
        client?.close()
        client = null
        if (flowRegistered) {
            PhraseUiController.endActivityFlow()
            flowRegistered = false
        }
        super.onDestroy()
    }

    /** 读取输入并校验后启动搜索；空查询等本地错误直接展示且不绑定服务。 */
    private fun performSearch() {
        if (!screenActive || handedOff || authInProgress || exchanging || fetchingSecret ||
            isFinishing || isDestroyed
        ) {
            return
        }
        val raw = binding.searchInput.text?.toString().orEmpty()
        val query = try {
            MonicaBridgeInputPolicy.requireSearchQuery(raw)
        } catch (e: MonicaBridgeException) {
            showError(e)
            return
        }
        startSearch(query)
    }

    /**
     * 启动一次搜索：必要时连接、检查会话/scope，不足则进入授权流程。
     *
     * @param query 已校验/规范化查询词。
     */
    private fun startSearch(query: String) {
        if (!screenActive || handedOff || authInProgress || exchanging || fetchingSecret ||
            isFinishing || isDestroyed
        ) {
            return
        }
        workJob?.cancel()
        hideAction()
        clearResultsOnly()
        lastQuery = query
        searching = true
        updateBusy()
        workJob = lifecycleScope.launch {
            try {
                if (!connected) {
                    connecting = true
                    updateBusy()
                    showStatus(R.string.monica_search_connecting)
                    client?.connect() ?: throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
                    connected = true
                    connecting = false
                    updateBusy()
                }
                if (!screenActive || handedOff || isFinishing || isDestroyed) return@launch
                val session = MonicaBridgeSession.session()
                if (session == null ||
                    !MonicaBridgeContract.scopeAllows(session.scopeMask, MonicaBridgeContract.SCOPE_SEARCH)
                ) {
                    searching = false
                    updateBusy()
                    pendingAfterAuth = PendingAfterAuth.Search(
                        query,
                        MonicaBridgeInputPolicy.DEFAULT_SEARCH_LIMIT,
                    )
                    startAuthorization()
                    return@launch
                }
                showStatus(R.string.monica_search_searching)
                val entries = client?.search(query, MonicaBridgeInputPolicy.DEFAULT_SEARCH_LIMIT)
                    ?: throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
                if (!screenActive || handedOff || isFinishing || isDestroyed) return@launch
                results = entries
                resultAdapter.replace(entries)
                if (entries.isEmpty()) {
                    showStatus(R.string.monica_search_no_results)
                } else {
                    hideStatus()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MonicaBridgeException) {
                connecting = false
                searching = false
                updateBusy()
                if (e.error == MonicaBridgeError.SESSION_EXPIRED ||
                    e.error == MonicaBridgeError.AUTH_REQUIRED ||
                    e.error == MonicaBridgeError.AUTH_EXPIRED
                ) {
                    if (screenActive && !handedOff && !isFinishing && !isDestroyed) {
                        pendingAfterAuth = PendingAfterAuth.Search(
                            query,
                            MonicaBridgeInputPolicy.DEFAULT_SEARCH_LIMIT,
                        )
                        startAuthorization()
                    }
                } else if (screenActive && !handedOff) {
                    showError(e)
                }
            } catch (_: Throwable) {
                connecting = false
                searching = false
                updateBusy()
                if (screenActive && !handedOff) {
                    showError(MonicaBridgeException(MonicaBridgeError.UNKNOWN))
                }
            } finally {
                connecting = false
                searching = false
                updateBusy()
            }
        }
    }

    /**
     * 启动授权流程：申请一次性授权入口、校验授权页可启动，然后拉起透明中转 Activity。
     *
     * 授权期间保留 `pendingAfterAuth` 与 authToken；`onStop` 不会清除，直到结果回调或锁屏/销毁。
     */
    private fun startAuthorization() {
        if (!screenActive || authInProgress || handedOff || exchanging || isFinishing || isDestroyed) {
            return
        }
        if (pendingAfterAuth == null) return
        authInProgress = true
        authEpoch += 1L
        updateBusy()
        hideAction()
        showStatus(R.string.monica_search_authorizing)
        authJob?.cancel()
        authJob = lifecycleScope.launch {
            try {
                val authorization = client?.beginAuthorization()
                    ?: throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
                val valid = withContext(Dispatchers.IO) {
                    MonicaBridgeTrust.validateAuthIntent(
                        applicationContext,
                        authorization,
                        System.currentTimeMillis(),
                    )
                }
                if (!valid) {
                    onAuthInvalid()
                    return@launch
                }
                if (!authInProgress || handedOff || !screenActive || isFinishing || isDestroyed) {
                    client?.cancelAuthorization()
                    return@launch
                }
                authTimeoutJob?.cancel()
                authTimeoutJob = lifecycleScope.launch {
                    delay(AUTH_WAIT_TIMEOUT_MS)
                    if (authInProgress) {
                        authTimeoutJob = null
                        onAuthInvalid()
                    }
                }
                authHostLaunched = true
                MonicaBridgeSession.beginExternalAuthorization()
                try {
                    authLauncher.launch(Intent(this@MonicaSearchActivity, MonicaBridgeAuthHostActivity::class.java))
                } catch (_: Exception) {
                    authHostLaunched = false
                    MonicaBridgeSession.endExternalAuthorization()
                    onAuthInvalid()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MonicaBridgeException) {
                authInProgress = false
                pendingAfterAuth = null
                exchanging = false
                updateBusy()
                if (screenActive && !handedOff) showError(e)
            } catch (_: Throwable) {
                authInProgress = false
                pendingAfterAuth = null
                exchangeErrorUnknown()
            }
        }
    }

    /** 授权入口校验失败/启动失败：清除 authToken 与意图并提示无效授权。 */
    private fun onAuthInvalid() {
        authTimeoutJob?.cancel()
        authTimeoutJob = null
        authInProgress = false
        authHostLaunched = false
        MonicaBridgeSession.endExternalAuthorization()
        exchanging = false
        pendingAfterAuth = null
        client?.cancelAuthorization()
        updateBusy()
        if (screenActive && !handedOff) {
            showStatus(R.string.monica_search_auth_invalid)
        }
    }

    /** 授权页回调：取消/无效清理；成功则用一次性 token 兑换会话并继续原操作。 */
    private fun onAuthResult(resultCode: Int) {
        authTimeoutJob?.cancel()
        authTimeoutJob = null
        MonicaBridgeSession.endExternalAuthorization()
        if (!screenActive || handedOff || isFinishing || isDestroyed) {
            if (!handedOff) {
                authInProgress = false
                authHostLaunched = false
                pendingAfterAuth = null
                client?.cancelAuthorization()
                MonicaBridgeSession.clearTokens()
            }
            return
        }
        authInProgress = false
        authHostLaunched = false
        if (resultCode != Activity.RESULT_OK) {
            pendingAfterAuth = null
            exchanging = false
            client?.cancelAuthorization()
            updateBusy()
            if (screenActive) {
                showStatus(
                    if (resultCode == Activity.RESULT_CANCELED) {
                        R.string.monica_search_auth_cancelled
                    } else {
                        R.string.monica_search_auth_invalid
                    }
                )
            }
            return
        }
        val pending = pendingAfterAuth
        if (pending == null) {
            exchanging = false
            client?.cancelAuthorization()
            updateBusy()
            if (screenActive) showStatus(R.string.monica_search_auth_invalid)
            return
        }
        exchanging = true
        updateBusy()
        showStatus(R.string.monica_search_authorizing)
        authJob?.cancel()
        authJob = lifecycleScope.launch {
            try {
                client?.exchangeAuthorization()
                    ?: throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
                exchanging = false
                pendingAfterAuth = null
                updateBusy()
                if (!screenActive || handedOff || isFinishing || isDestroyed) {
                    MonicaBridgeSession.clearTokens()
                    return@launch
                }
                when (pending) {
                    is PendingAfterAuth.Search -> {
                        binding.searchInput.setText(pending.query)
                        startSearch(pending.query)
                    }
                    is PendingAfterAuth.RevealSecret -> fetchSecret(pending.entry)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MonicaBridgeException) {
                exchanging = false
                updateBusy()
                if (e.error != MonicaBridgeError.AUTH_EXPIRED &&
                    e.error != MonicaBridgeError.SESSION_EXPIRED &&
                    e.error != MonicaBridgeError.AUTH_REQUIRED
                ) {
                    pendingAfterAuth = null
                }
                if (screenActive && !handedOff) showError(e)
            } catch (_: Throwable) {
                exchanging = false
                updateBusy()
                if (screenActive && !handedOff) {
                    showError(MonicaBridgeException(MonicaBridgeError.UNKNOWN))
                }
            }
        }
    }

    /** 点击结果：会话缺少 REVEAL_SECRET scope 时先授权；否则直接取密码。 */
    private fun onResultClicked(position: Int) {
        if (handedOff || authInProgress || exchanging || fetchingSecret || searching || connecting) return
        val entry = results.getOrNull(position) ?: return
        val session = MonicaBridgeSession.session()
        if (session == null ||
            !MonicaBridgeContract.scopeAllows(session.scopeMask, MonicaBridgeContract.SCOPE_REVEAL_SECRET)
        ) {
            pendingAfterAuth = PendingAfterAuth.RevealSecret(entry)
            startAuthorization()
            return
        }
        fetchSecret(entry)
    }

    /** 读取所选条目密码；成功验签后写入进程内 pending 并交接给 IME。 */
    private fun fetchSecret(entry: MonicaBridgeEntrySummary) {
        if (!screenActive || handedOff || authInProgress || exchanging || fetchingSecret ||
            isFinishing || isDestroyed
        ) {
            return
        }
        workJob?.cancel()
        fetchingSecret = true
        updateBusy()
        hideAction()
        showStatus(R.string.monica_search_fetching)
        workJob = lifecycleScope.launch {
            try {
                val session = MonicaBridgeSession.session()
                if (session == null ||
                    !MonicaBridgeContract.scopeAllows(session.scopeMask, MonicaBridgeContract.SCOPE_REVEAL_SECRET)
                ) {
                    fetchingSecret = false
                    updateBusy()
                    if (screenActive && !handedOff && !isFinishing && !isDestroyed) {
                        pendingAfterAuth = PendingAfterAuth.RevealSecret(entry)
                        startAuthorization()
                    }
                    return@launch
                }
                val secret = client?.getEntrySecret(entry.id)
                    ?: throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
                if (!screenActive || handedOff || isFinishing || isDestroyed) return@launch
                val title = entry.title?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.monica_entry_untitled)
                MonicaBridgeSession.offerPendingSecret(secret, title, entry.id)
                PhraseUiController.clearSelection()
                PhraseUiController.requestRestore(null, PhraseActivitySource.SEARCH)
                handedOff = true
                clearSensitiveUi()
                hideAction()
                client?.cancelAuthorization()
                client?.closeAuthorizationBestEffort()
                setResult(Activity.RESULT_OK)
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: MonicaBridgeException) {
                fetchingSecret = false
                updateBusy()
                if (e.error == MonicaBridgeError.SESSION_EXPIRED ||
                    e.error == MonicaBridgeError.AUTH_REQUIRED ||
                    e.error == MonicaBridgeError.AUTH_EXPIRED
                ) {
                    if (screenActive && !handedOff && !isFinishing && !isDestroyed) {
                        pendingAfterAuth = PendingAfterAuth.RevealSecret(entry)
                        startAuthorization()
                    }
                } else if (screenActive && !handedOff) {
                    showError(e)
                }
            } catch (_: Throwable) {
                fetchingSecret = false
                updateBusy()
                if (screenActive && !handedOff) {
                    showError(MonicaBridgeException(MonicaBridgeError.UNKNOWN))
                }
            } finally {
                if (!handedOff) {
                    fetchingSecret = false
                    updateBusy()
                }
            }
        }
    }

    /** 主操作按钮：按错误类型打开 Monica、重新授权、重连或重试当前查询。 */
    private fun onActionClicked() {
        val action = lastAction ?: return
        when (action) {
            MonicaBridgeAction.OPEN_MONICA -> openMonica()
            MonicaBridgeAction.RETRY_CONNECT -> retryConnect()
            MonicaBridgeAction.REAUTHORIZE -> {
                val pending = pendingAfterAuth
                    ?: lastQuery?.let {
                        PendingAfterAuth.Search(it, MonicaBridgeInputPolicy.DEFAULT_SEARCH_LIMIT)
                    }
                if (pending != null) {
                    pendingAfterAuth = pending
                    startAuthorization()
                }
            }
            MonicaBridgeAction.RETRY -> {
                val query = lastQuery
                if (query != null) startSearch(query)
            }
        }
    }

    /** 打开 Monica 主页/设置（仅启动器 Intent，无 extras、无隐式包猜测）。 */
    private fun openMonica() {
        val launchIntent = packageManager.getLaunchIntentForPackage(MonicaBridgeTrust.MONICA_PACKAGE)
        if (launchIntent == null) {
            showStatus(R.string.monica_error_not_installed)
            return
        }
        try {
            startActivity(launchIntent)
        } catch (_: Exception) {
            showStatus(R.string.monica_error_not_installed)
        }
    }

    /** 重置连接与本地 token 后重试当前查询；没有查询时只回到空闲状态。 */
    private fun retryConnect() {
        connected = false
        client?.cancelAuthorization()
        client?.closeAuthorizationBestEffort()
        MonicaBridgeSession.clearTokens()
        val query = lastQuery
        if (query != null) {
            startSearch(query)
        } else {
            hideAction()
            showStatus(R.string.monica_search_idle)
            updateBusy()
        }
    }

    /** 授权流程中的未知异常：清理并显示通用错误。 */
    private fun exchangeErrorUnknown() {
        authInProgress = false
        exchanging = false
        pendingAfterAuth = null
        updateBusy()
        if (screenActive && !handedOff) {
            showError(MonicaBridgeException(MonicaBridgeError.UNKNOWN))
        }
    }

    /** 展示稳定错误文案与主操作按钮；清空当前结果防止旧数据残留。 */
    private fun showError(error: MonicaBridgeException) {
        if (handedOff) return
        connecting = false
        searching = false
        fetchingSecret = false
        exchanging = false
        updateBusy()
        clearResultsOnly()
        lastAction = MonicaBridgeMessages.primaryAction(error.error)
        binding.actionButton.visibility = View.GONE
        lastAction?.let { action ->
            binding.actionButton.setText(MonicaBridgeMessages.actionLabelRes(action))
            binding.actionButton.visibility = View.VISIBLE
        }
        binding.statusText.text = MonicaBridgeMessages.errorText(this, error.error)
        binding.statusText.visibility = View.VISIBLE
    }

    /** 显示非错误状态文案（会隐藏主操作按钮，避免旧按钮残留）。 */
    private fun showStatus(@StringRes textRes: Int) {
        binding.actionButton.visibility = View.GONE
        lastAction = null
        binding.statusText.setText(textRes)
        binding.statusText.visibility = View.VISIBLE
    }

    /** 隐藏状态文案（保留结果列表）。 */
    private fun hideStatus() {
        binding.statusText.visibility = View.GONE
    }

    /** 隐藏主操作按钮并清除其动作（不影响状态文案）。 */
    private fun hideAction() {
        binding.actionButton.visibility = View.GONE
        lastAction = null
    }

    /** 根据当前进行中的操更新输入/按钮/列表可用性，避免并发操作与重复提交。 */
    private fun updateBusy() {
        val busy = !::binding.isInitialized ||
            connecting || searching || fetchingSecret || exchanging || authInProgress || handedOff
        if (!::binding.isInitialized) return
        binding.searchButton.isEnabled = !busy
        binding.searchInput.isEnabled = !busy
        binding.resultsList.isEnabled = !busy
        binding.actionButton.isEnabled = !busy
    }

    /** 清空结果列表与适配器引用（不触碰查询词）。 */
    private fun clearResultsOnly() {
        results = emptyList()
        resultAdapter.replace(emptyList())
    }

    /** 清空查询词、结果与主操作按钮（保留状态文案）。 */
    private fun clearSensitiveUi() {
        clearResultsOnly()
        if (::binding.isInitialized) {
            binding.searchInput.setText("")
        }
        hideAction()
    }

    /** 锁屏/熄屏/销毁前清理：取消协程、尽力关闭会话、清除全部 token/pending 与界面内容。 */
    private fun clearLockedState() {
        workJob?.cancel()
        workJob = null
        val cancelledEpoch = ++authEpoch
        val cancelledAuthJob = authJob
        authJob = null
        cancelledAuthJob?.cancel()
        cancelledAuthJob?.invokeOnCompletion {
            if (authEpoch == cancelledEpoch) {
                MonicaBridgeSession.clearAuthorization()
            }
        }
        authTimeoutJob?.cancel()
        authTimeoutJob = null
        connecting = false
        searching = false
        fetchingSecret = false
        exchanging = false
        authInProgress = false
        authHostLaunched = false
        handedOff = false
        pendingAfterAuth = null
        lastQuery = null
        client?.closeAuthorizationBestEffort()
        client?.cancelAuthorization()
        MonicaBridgeSession.clearAll()
        clearSensitiveUi()
        hideStatus()
        updateBusy()
    }

    /**
     * 注册熄屏广播；重复调用幂等。
     *
     * 使用平台 `registerReceiver`：Manifest 移除了动态接收器权限，ContextCompat 的不导出分支在
     * API 23–32 会因缺少权限失败；ACTION_SCREEN_OFF 为系统保护广播。
     */
    private fun registerScreenReceiverIfNeeded() {
        if (screenReceiverRegistered) return
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        screenReceiverRegistered = true
    }

    /** 注销熄屏广播；未注册时无操作。 */
    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { unregisterReceiver(screenOffReceiver) }
        screenReceiverRegistered = false
    }
}
