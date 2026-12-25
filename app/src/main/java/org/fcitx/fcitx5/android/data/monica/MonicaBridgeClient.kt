/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import dev.monicabridge.api.AuthResult
import dev.monicabridge.api.BridgeCallerIdentity
import dev.monicabridge.api.BridgeRequestParams
import dev.monicabridge.api.BridgeResponsePayload
import dev.monicabridge.api.BridgeServerIdentity
import dev.monicabridge.api.CapabilitiesResult
import dev.monicabridge.api.ClientHandshake
import dev.monicabridge.api.CloseResult
import dev.monicabridge.api.ConfirmResult
import dev.monicabridge.api.HandshakeRequest
import dev.monicabridge.api.HandshakeResult
import dev.monicabridge.api.IMonicaImeBridge
import dev.monicabridge.api.MonicaBridgeContract
import dev.monicabridge.api.SearchResult
import dev.monicabridge.api.SecretResult
import dev.monicabridge.api.SessionResult
import dev.monicabridge.api.SignedRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 客户端 Binder 传输抽象（由生产 Binder 适配器或纯 JVM fake 实现）。
 *
 * 返回类型声明为可空以防御畸形 AIDL 返回：客户端会把 null 视为无效响应并 fail-closed。
 */
interface MonicaBridgeTransport : MonicaBridgeHandshakeTransport {
    /** 读取服务端协议版本（非白名单调用可能抛 SecurityException）。 */
    fun getProtocolVersion(): Int

    /** 读取能力声明（无秘密，须白名单预检）；可能返回 null（按无效响应处理）。 */
    fun getCapabilities(): CapabilitiesResult?

    /** 请求授权（返回一次性 authToken/授权入口）。 */
    fun requestAuthorization(request: SignedRequest): AuthResult?

    /** 用一次性 authToken 换会话。 */
    fun getAuthorizationState(request: SignedRequest, authToken: String): SessionResult?

    /** 搜索条目元数据（永不返回密码）。 */
    fun search(request: SignedRequest, sessionToken: String, query: String, limit: Int): SearchResult?

    /** 读取单条密码（唯一返回密码的方法）。 */
    fun getEntrySecret(request: SignedRequest, sessionToken: String, entryId: String): SecretResult?

    /** 关闭会话。 */
    fun closeAuthorization(request: SignedRequest, sessionToken: String): CloseResult?
}

/**
 * 已解析的协议双方静态身份（调用方 UID/包名/证书摘要 + 已 pin 的 Monica 包名/证书摘要）。
 *
 * @property caller 本应用调用方身份。
 * @property server 已 pin 的 Monica 服务端身份。
 */
data class MonicaBridgeEndpoints(
    val caller: BridgeCallerIdentity,
    val server: BridgeServerIdentity,
)

/**
 * 已打开传输与端点身份。
 *
 * @property transport 可调用的传输。
 * @property endpoints 静态身份。
 */
data class MonicaBridgeOpenedTransport(
    val transport: MonicaBridgeTransport,
    val endpoints: MonicaBridgeEndpoints,
)

/**
 * 传输工厂：生产实现负责信任校验、显式绑定 `IMonicaImeBridge`、超时与 Binder 死亡清理；
 * 单测使用 fake 实现。
 */
interface MonicaBridgeTransportFactory {
    /**
     * 打开展输；信任/绑定失败时抛出 [MonicaBridgeException]。
     *
     * @return 已打开的传输与端点。
     */
    fun open(): MonicaBridgeOpenedTransport

    /** 关闭并释放底层绑定（幂等；失败不得抛出）。 */
    fun close()
}

/**
 * Fcitx 端 Monica 密码桥客户端。
 *
 * 职责：
 * - 通过 [MonicaBridgeTransportFactory] 绑定显式服务组件并校验信任；协商协议版本/能力；
 * - 执行双向握手（首次记录配对、公钥变化 fail-closed）；
 * - 构造并签名 `requestAuthorization`/`getAuthorizationState`/`search`/`getEntrySecret`/
 *   `closeAuthorization`，校验服务端响应签名/上下文/TTL 后再消费结果；
 * - 通过进程内 [MonicaBridgeSession] 保存一次性 authToken/短期 session/pending secret；
 *   调用超时、Binder 死亡/服务异常、响应验签失败时清理会话并关闭传输；
 * - 不记录密码、查询词、标题、用户名、entryId、token、签名或 nonce；不做任何网络请求。
 *
 * 并发/线程：suspend 方法在 `Dispatchers.IO` 上执行并由 [operationMutex] 串行化；每次 AIDL 调用
 * 在 [executor] 上以 [callTimeoutMs] 超时，连接在 [connectTimeoutMs] 内未完成即失败。主线程不得
 * 阻塞等待；`close()` 可任意线程调用。
 *
 * @param transportFactory 传输工厂（生产 Binder/单测 fake）。
 * @param identity 客户端身份密钥（签名）。
 * @param pairingStore 本地配对存储（服务端公钥指纹）。
 * @param callTimeoutMs 单次 AIDL 调用超时。
 * @param connectTimeoutMs 绑定 + 首次连接超时。
 * @param executor 执行阻塞 Binder 调用的线程池；`close()` 时关闭。
 * @param nowMs 当前 epoch 毫秒提供者。
 * @param randomBytes 密码学随机源（requestId/nonce/clientId）。
 */
class MonicaBridgeClient(
    private val transportFactory: MonicaBridgeTransportFactory,
    private val identity: MonicaBridgeIdentity,
    private val pairingStore: MonicaBridgePairingStore,
    private val callTimeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS,
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val executor: ExecutorService = Executors.newCachedThreadPool(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val randomBytes: (Int) -> ByteArray = DEFAULT_RANDOM,
) {
    companion object {
        /** 单次 AIDL 调用默认超时（毫秒）。 */
        const val DEFAULT_CALL_TIMEOUT_MS: Long = 5_000L

        /** 绑定/首次连接默认超时（毫秒）。 */
        const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 8_000L

        /** 默认随机源；每次调用使用线程安全 `SecureRandom`。 */
        private val DEFAULT_RANDOM: (Int) -> ByteArray = { size ->
            ByteArray(size).also { SecureRandom().nextBytes(it) }
        }

        /**
         * 使用生产 Binder 工厂构造客户端。
         *
         * 不自动绑定；只有显式调用 [connect]/[probe] 才会 bindService。
         *
         * @param context 任意 Context（内部使用 applicationContext）。
         * @return 客户端实例；使用完毕后调用 [close]。
         */
        fun create(context: Context): MonicaBridgeClient {
            val appContext = context.applicationContext ?: context
            return MonicaBridgeClient(
                transportFactory = MonicaBridgeBinderTransportFactory(appContext),
                identity = MonicaBridgeIdentity(),
                pairingStore = MonicaBridgePairingStore.from(appContext),
            )
        }
    }

    init {
        require(callTimeoutMs > 0L) { "callTimeoutMs 必须为正" }
        require(connectTimeoutMs > 0L) { "connectTimeoutMs 必须为正" }
    }

    /** 串行化所有异步操作，避免并发 close/search 破坏会话状态。 */
    private val operationMutex = Mutex()

    /** 当前已打开的传输；仅在 [operationMutex] 内读写（best-effort 关闭/close 读取故 volatile）。 */
    @Volatile
    private var transport: MonicaBridgeTransport? = null

    /** 当前签名器；握手/客户端身份在连接期间保持不变。 */
    @Volatile
    private var signer: MonicaBridgeSigner? = null

    /** 已通过证书 pin + 握手签名校验的服务端身份公钥 SPKI DER。 */
    @Volatile
    private var serverPublicKeyDer: ByteArray? = null

    /** 是否已显式关闭；关闭后拒绝新操作。 */
    @Volatile
    private var closed: Boolean = false

    /**
     * 绑定、校验信任/版本/能力并完成双向握手。
     *
     * @return 连接信息（协议版本/桥开关/条目类型/服务端公钥指纹）。
     * @throws MonicaBridgeException 信任/绑定/协议/握手失败时抛出；传输会被关闭。
     */
    suspend fun connect(): MonicaBridgeConnectionInfo = withContext(Dispatchers.IO) {
        operationMutex.withLock { connectLocked() }
    }

    /**
     * 连接检测：执行 [connect] 后立即关闭传输并清理 token（保留配对记录）。
     *
     * 仅用于设置页用户显式点击“检测连接”；不申请授权、不搜索。
     *
     * @return 连接信息。
     * @throws MonicaBridgeException 连接失败时抛出。
     */
    suspend fun probe(): MonicaBridgeConnectionInfo = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                connectLocked()
            } finally {
                closeTransportLocked()
            }
        }
    }

    /**
     * 请求授权：确保握手有效并返回一次性 authToken/授权入口。
     *
     * 若已有会话，先尽力关闭旧会话；随后构造并签名 `requestAuthorization`，验证响应签名/上下文
     * 后将授权入口写入 [MonicaBridgeSession] 并返回。调用方随后启动 `MonicaBridgeAuthHostActivity`，
     * `RESULT_OK` 后调用 [exchangeAuthorization]。
     *
     * @return 已校验的授权入口（含一次性 authToken）。
     * @throws MonicaBridgeException 握手/授权被拒绝、超时或响应验签失败时抛出。
     */
    suspend fun beginAuthorization(): MonicaBridgeAuthorization = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                beginAuthorizationLocked()
            } catch (e: MonicaBridgeException) {
                handleTerminalError(e)
                throw e
            }
        }
    }

    /**
     * 用一次性 authToken 兑换短期会话；成功后 authToken 立即失效（本地清除）。
     *
     * @return 已安装的短期会话快照。
     * @throws MonicaBridgeException authToken 过期/已消费、被拒绝、响应验签失败或超时时抛出。
     */
    suspend fun exchangeAuthorization(): MonicaBridgeSessionSnapshot = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                exchangeAuthorizationLocked()
            } catch (e: MonicaBridgeException) {
                handleTerminalError(e)
                throw e
            }
        }
    }

    /**
     * 搜索 Monica 密码条目元数据（不返回密码）。
     *
     * 每次调用都会构造并签名新的 `SignedRequest(method="search", ...)`，验证响应签名/上下文后
     * 才返回条目；空查询、超长查询或非法 limit 在本地拒绝。
     *
     * @param query 搜索词（允许首尾空白，内部 trim）。
     * @param limit 返回条数上限（1..50）。
     * @return 条目元数据列表；无结果为空列表。
     * @throws MonicaBridgeException 会话过期、scope 不足、被拒绝、验签失败或超时时抛出。
     */
    suspend fun search(
        query: String,
        limit: Int = MonicaBridgeInputPolicy.DEFAULT_SEARCH_LIMIT,
    ): List<MonicaBridgeEntrySummary> = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                searchLocked(query, limit)
            } catch (e: MonicaBridgeException) {
                handleTerminalError(e)
                throw e
            }
        }
    }

    /**
     * 读取指定条目的单条密码。
     *
     * 每次调用构造并签名 `SignedRequest(method="getEntrySecret", ...)`；只有响应签名、上下文、
     * entryId 回显全部验证通过后才返回密码；任何失败立即丢弃结果（不写入 pending、不打印）。
     *
     * @param entryId 来自搜索结果的条目 id。
     * @return 密码明文（允许空字符串表示空密码）。
     * @throws MonicaBridgeException 会话过期、scope 不足、条目不存在、验签失败或超时时抛出。
     */
    suspend fun getEntrySecret(entryId: String): String = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            try {
                getEntrySecretLocked(entryId)
            } catch (e: MonicaBridgeException) {
                handleTerminalError(e)
                throw e
            }
        }
    }

    /**
     * 关闭服务端会话并清除本地会话/握手状态。
     *
     * 无论服务端响应/校验是否成功，本地会话都会被清除；网络/超时失败被吞掉（服务端 60 秒 TTL
     * 兜底）。不抛异常，适合离开页面前调用。
     */
    suspend fun closeAuthorization() {
        withContext(Dispatchers.IO) {
            operationMutex.withLock { closeAuthorizationLocked() }
        }
    }

    /**
     * 非阻塞地尽力关闭服务端会话（用于 `onStop` 等不能挂起等待的场景）。
     *
     * 立即清除本地会话/握手，并提交一个后台任务发送已签名 close；任务失败/被拒绝均忽略。不涉及
     * pending secret（由调用方按交接状态决定是否清除）。
     */
    fun closeAuthorizationBestEffort() {
        val snapshot = MonicaBridgeSession.session()
        val currentTransport = transport
        val currentSigner = signer
        val serverKey = serverPublicKeyDer
        MonicaBridgeSession.clearSession()
        MonicaBridgeSession.clearHandshake()
        if (snapshot == null || currentTransport == null || currentSigner == null || serverKey == null) {
            return
        }
        if (closed) return
        try {
            executor.execute {
                try {
                    val params = BridgeRequestParams.CloseAuthorization(snapshot.sessionToken)
                    val request = currentSigner.createSignedRequest(
                        MonicaBridgeContract.METHOD_CLOSE_AUTHORIZATION,
                        snapshot.sessionId,
                        snapshot.scopeMask,
                        params,
                    )
                    val result = currentTransport.closeAuthorization(request, snapshot.sessionToken)
                    val envelope = result?.envelope ?: return@execute
                    val status = MonicaBridgeStatus.fromCode(envelope.status) ?: return@execute
                    if (status == MonicaBridgeStatus.OK) {
                        currentSigner.verifySuccessResponse(
                            request,
                            params,
                            envelope,
                            BridgeResponsePayload.Close,
                            serverKey,
                        )
                    } else {
                        currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
                    }
                } catch (_: Throwable) {
                    // 本地状态已清除；服务端 TTL 兜底。
                }
            }
        } catch (_: RejectedExecutionException) {
            // 客户端已关闭。
        }
    }

    /** 取消未兑换的一次性授权 token（不发送网络请求；AuthHost 取消/本地失败时调用）。 */
    fun cancelAuthorization() {
        MonicaBridgeSession.clearAuthorization()
    }

    /**
     * 关闭客户端：停止执行器、关闭传输并清理 token（保留 pending secret 供 IME 消费）。
     *
     * 不等待正在执行的 Binder/best-effort 任务完成，避免主线程阻塞；服务端会话由 60 秒 TTL 兜底。
     * 需要清除 pending secret 时由调用方显式调用 `MonicaBridgeSession.clearAll()`。幂等，可在主线程调用。
     */
    fun close() {
        if (closed) return
        closed = true
        executor.shutdownNow()
        closeTransportLocked()
    }

    // ---- 内部协议流程（调用方必须持有 operationMutex） ----

    /** 打开新连接并完成版本/能力/握手；失败时关闭传输。 */
    private fun connectLocked(): MonicaBridgeConnectionInfo {
        if (closed) throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
        closeTransportLocked()
        return try {
            val opened = openTransportLocked()
            transport = opened.transport
            val currentSigner = MonicaBridgeSigner(
                identity = identity,
                caller = opened.endpoints.caller,
                server = opened.endpoints.server,
                nowMs = nowMs,
                randomBytes = randomBytes,
            )
            signer = currentSigner
            val protocolVersion = runCall { opened.transport.getProtocolVersion() }
            if (protocolVersion != MonicaBridgeContract.PROTOCOL_VERSION) {
                throw MonicaBridgeException(MonicaBridgeError.PROTOCOL_UNSUPPORTED)
            }
            val capabilities = runCall { opened.transport.getCapabilities() }
                ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
            val capabilitiesStatus = MonicaBridgeStatus.fromCode(capabilities.status)
                ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
            if (capabilitiesStatus != MonicaBridgeStatus.OK) {
                throw MonicaBridgeException(capabilitiesStatus.toError(), capabilities.status)
            }
            if (!capabilities.bridgeEnabled) {
                throw MonicaBridgeException(MonicaBridgeError.BRIDGE_DISABLED)
            }
            if (capabilities.protocolVersion != MonicaBridgeContract.PROTOCOL_VERSION) {
                throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
            }
            if (!MonicaBridgeContract.isValidEntryTypes(capabilities.entryTypes)) {
                throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
            }
            val entryTypes = capabilities.entryTypes ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
            val typeList = entryTypes.toList()
            if (!typeList.contains(MonicaBridgeContract.ENTRY_TYPE_PASSWORD)) {
                throw MonicaBridgeException(MonicaBridgeError.UNSUPPORTED_ENTRY_TYPE)
            }
            val outcome = performHandshakeLocked()
            MonicaBridgeConnectionInfo(
                protocolVersion = protocolVersion,
                bridgeEnabled = capabilities.bridgeEnabled,
                entryTypes = typeList,
                serverPublicKeyFingerprintHex = outcome.serverPublicKeyFingerprintHex,
            )
        } catch (e: MonicaBridgeException) {
            closeTransportLocked()
            throw e
        } catch (e: Throwable) {
            closeTransportLocked()
            throw mapThrowable(e)
        }
    }

    /** 打开底层传输（限制连接超时；失败时关闭工厂）。 */
    private fun openTransportLocked(): MonicaBridgeOpenedTransport {
        return try {
            runWithTimeout(connectTimeoutMs) { transportFactory.open() }
        } catch (e: MonicaBridgeException) {
            runCatching { transportFactory.close() }
            throw e
        }
    }

    /** 确保传输已建立；已有连接时不做版本/能力重协商。 */
    private fun ensureConnectedLocked() {
        if (closed) throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
        if (transport == null || signer == null || serverPublicKeyDer == null) {
            connectLocked()
        }
    }

    /** 确保存在有效握手；过期/缺失时执行新的双向握手。 */
    private fun ensureHandshakeLocked() {
        ensureConnectedLocked()
        if (MonicaBridgeSession.handshakeId() != null) return
        performHandshakeLocked()
    }

    /** 执行双向握手并把结果写入 session；失败按 fail-closed 抛出。 */
    private fun performHandshakeLocked(): MonicaBridgeHandshakeOutcome {
        val currentTransport = transport ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val currentSigner = signer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        // 握手的 AIDL 调用同样受 callTimeoutMs 约束；超时/服务异常会关闭传输并清理 token。
        val timedTransport = object : MonicaBridgeHandshakeTransport {
            override fun beginHandshake(request: HandshakeRequest): HandshakeResult? =
                runCall { currentTransport.beginHandshake(request) }

            override fun confirmHandshake(request: ClientHandshake): ConfirmResult? =
                runCall { currentTransport.confirmHandshake(request) }
        }
        val outcome = MonicaBridgeHandshake(currentSigner, pairingStore, nowMs).perform(timedTransport)
        val serverKey = outcome.response.serverIdentityPublicKey
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        serverPublicKeyDer = serverKey.copyOf()
        val handshakeId = outcome.response.handshakeId
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        MonicaBridgeSession.setHandshake(
            handshakeId = handshakeId,
            serverPublicKeyFingerprint = outcome.serverPublicKeyFingerprintHex,
            issuedAtMs = outcome.request.issuedAt,
            expiresAtMs = outcome.response.expiresAt,
        )
        return outcome
    }

    /** 申请授权：必要时关闭旧会话/重新握手，签名请求并验证响应。 */
    private fun beginAuthorizationLocked(): MonicaBridgeAuthorization {
        if (MonicaBridgeSession.session() != null) {
            closeAuthorizationLocked()
        } else {
            MonicaBridgeSession.clearAuthorization()
        }
        ensureHandshakeLocked()
        val handshakeId = MonicaBridgeSession.handshakeId()
            ?: throw MonicaBridgeException(MonicaBridgeError.AUTH_REQUIRED)
        val currentSigner = signer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val serverKey = serverPublicKeyDer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val params = BridgeRequestParams.RequestAuthorization
        val request = currentSigner.createSignedRequest(
            MonicaBridgeContract.METHOD_REQUEST_AUTHORIZATION,
            handshakeId,
            MonicaBridgeContract.SCOPE_ALL,
            params,
        )
        val result = runCall { requireTransport().requestAuthorization(request) }
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val envelope = result.envelope ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val status = MonicaBridgeStatus.fromCode(envelope.status)
        if (status == null) {
            // 未知状态也必须先验签/检查空上下文 form-2；form-2 抛 unbound INVALID_RESPONSE，
            // 调用方不会按不可信 status 清理状态。
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, envelope.status)
        }
        if (status != MonicaBridgeStatus.OK) {
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            if (status == MonicaBridgeStatus.EXPIRED || status == MonicaBridgeStatus.AUTH_REQUIRED) {
                MonicaBridgeSession.clearHandshake()
            }
            throw MonicaBridgeException(status.toError(), envelope.status)
        }
        val authToken = result.authToken ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val authIntent = result.authIntent ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val payload = BridgeResponsePayload.Auth(
            authToken = authToken,
            authIntent = authIntent,
            expiresAt = result.expiresAt,
            scopeMask = result.scopeMask,
        )
        currentSigner.verifySuccessResponse(request, params, envelope, payload, serverKey)
        val action = authIntent.action ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val componentPackage = authIntent.componentPackage
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val componentClass = authIntent.componentClass
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        if (!MonicaBridgeAuthIntentPolicy.isValid(
                action,
                componentPackage,
                componentClass,
                currentSigner.server.packageName,
            )
        ) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        if (!MonicaBridgeContract.isAuthToken(authToken)) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        val now = nowMs()
        if (result.expiresAt <= now) throw MonicaBridgeException(MonicaBridgeError.EXPIRED)
        if (!MonicaBridgeContract.isValidScopeMask(result.scopeMask)) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        val authorization = MonicaBridgeAuthorization(
            authToken = authToken,
            action = action,
            componentPackage = componentPackage,
            componentClass = componentClass,
            expiresAtMs = result.expiresAt,
            grantedScopeMask = result.scopeMask,
        )
        MonicaBridgeSession.beginAuthorization(authorization, now)
        return MonicaBridgeSession.authorization(now) ?: throw MonicaBridgeException(MonicaBridgeError.AUTH_EXPIRED)
    }

    /** 用一次性 authToken 兑换会话并安装到 session；成功后清除握手（服务端已失效）。 */
    private fun exchangeAuthorizationLocked(): MonicaBridgeSessionSnapshot {
        val authorization = MonicaBridgeSession.authorization()
            ?: throw MonicaBridgeException(MonicaBridgeError.AUTH_EXPIRED)
        val handshakeId = MonicaBridgeSession.handshakeId()
            ?: throw MonicaBridgeException(MonicaBridgeError.AUTH_EXPIRED)
        val currentSigner = signer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val serverKey = serverPublicKeyDer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val params = BridgeRequestParams.GetAuthorizationState(authorization.authToken)
        val request = currentSigner.createSignedRequest(
            MonicaBridgeContract.METHOD_GET_AUTHORIZATION_STATE,
            handshakeId,
            authorization.grantedScopeMask,
            params,
        )
        val result = runCall { requireTransport().getAuthorizationState(request, authorization.authToken) }
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val envelope = result.envelope ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val status = MonicaBridgeStatus.fromCode(envelope.status)
        if (status == null) {
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, envelope.status)
        }
        if (status != MonicaBridgeStatus.OK) {
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            if (status == MonicaBridgeStatus.EXPIRED ||
                status == MonicaBridgeStatus.AUTH_REQUIRED ||
                status == MonicaBridgeStatus.DENIED
            ) {
                MonicaBridgeSession.clearAuthorization()
            }
            throw MonicaBridgeException(status.toError(), envelope.status)
        }
        val sessionId = result.sessionId ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val sessionToken = result.sessionToken ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val payload = BridgeResponsePayload.Session(
            sessionId = sessionId,
            sessionToken = sessionToken,
            expiresAt = result.expiresAt,
            scopeMask = result.scopeMask,
        )
        currentSigner.verifySuccessResponse(request, params, envelope, payload, serverKey)
        if (!MonicaBridgeHex.isLowercaseHexId(sessionId) ||
            !MonicaBridgeContract.isSessionToken(sessionToken)
        ) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        val now = nowMs()
        if (result.expiresAt <= now) throw MonicaBridgeException(MonicaBridgeError.EXPIRED)
        if (!MonicaBridgeContract.isValidScopeMask(result.scopeMask)) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        // 网络期间若授权 token/握手被锁定/取消清理，绝不安装新会话。
        if (MonicaBridgeSession.authorization()?.authToken != authorization.authToken ||
            MonicaBridgeSession.handshakeId() != handshakeId
        ) {
            throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
        }
        val snapshot = MonicaBridgeSessionSnapshot(
            sessionId = sessionId,
            sessionToken = sessionToken,
            scopeMask = result.scopeMask,
            issuedAtMs = now,
            expiresAtMs = result.expiresAt,
        )
        MonicaBridgeSession.installSession(snapshot, now)
        MonicaBridgeSession.clearHandshake()
        return snapshot
    }

    /** 搜索并验证响应；返回条目元数据（不含密码）。 */
    private fun searchLocked(query: String, limit: Int): List<MonicaBridgeEntrySummary> {
        val normalizedQuery = MonicaBridgeInputPolicy.requireSearchQuery(query)
        val validLimit = MonicaBridgeInputPolicy.requireSearchLimit(limit)
        val session = MonicaBridgeSession.session()
            ?: throw MonicaBridgeException(MonicaBridgeError.SESSION_EXPIRED)
        if (!MonicaBridgeContract.scopeAllows(session.scopeMask, MonicaBridgeContract.SCOPE_SEARCH)) {
            throw MonicaBridgeException(MonicaBridgeError.SCOPE_NOT_GRANTED)
        }
        val currentSigner = signer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val serverKey = serverPublicKeyDer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val params = BridgeRequestParams.Search(session.sessionToken, normalizedQuery, validLimit)
        val request = currentSigner.createSignedRequest(
            MonicaBridgeContract.METHOD_SEARCH,
            session.sessionId,
            session.scopeMask,
            params,
        )
        val result = runCall {
            requireTransport().search(request, session.sessionToken, normalizedQuery, validLimit)
        } ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val envelope = result.envelope ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val status = MonicaBridgeStatus.fromCode(envelope.status)
        if (status == null) {
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, envelope.status)
        }
        if (status != MonicaBridgeStatus.OK) {
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            handleStatusError(status)
            throw MonicaBridgeException(status.toError(), envelope.status)
        }
        val entries = result.entries ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        if (entries.size > validLimit) throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val payload = BridgeResponsePayload.Search(entries.toList())
        currentSigner.verifySuccessResponse(request, params, envelope, payload, serverKey)
        ensureSessionStillActive(session)
        return entries.map { entry ->
            entry?.toSummaryOrNull() ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
    }

    /** 读取单条密码并验证响应；失败时绝不返回/保留密码。 */
    private fun getEntrySecretLocked(entryId: String): String {
        val validEntryId = MonicaBridgeInputPolicy.requireEntryId(entryId)
        val session = MonicaBridgeSession.session()
            ?: throw MonicaBridgeException(MonicaBridgeError.SESSION_EXPIRED)
        if (!MonicaBridgeContract.scopeAllows(session.scopeMask, MonicaBridgeContract.SCOPE_REVEAL_SECRET)) {
            throw MonicaBridgeException(MonicaBridgeError.SCOPE_NOT_GRANTED)
        }
        val currentSigner = signer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val serverKey = serverPublicKeyDer ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        val params = BridgeRequestParams.GetEntrySecret(session.sessionToken, validEntryId)
        val request = currentSigner.createSignedRequest(
            MonicaBridgeContract.METHOD_GET_ENTRY_SECRET,
            session.sessionId,
            session.scopeMask,
            params,
        )
        val result = runCall {
            requireTransport().getEntrySecret(request, session.sessionToken, validEntryId)
        } ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val envelope = result.envelope ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val status = MonicaBridgeStatus.fromCode(envelope.status)
        if (status == null) {
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, envelope.status)
        }
        if (status != MonicaBridgeStatus.OK) {
            currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
            handleStatusError(status)
            throw MonicaBridgeException(status.toError(), envelope.status)
        }
        val returnedEntryId = result.entryId ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val secret = result.secret ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val payload = BridgeResponsePayload.Secret(returnedEntryId, secret)
        currentSigner.verifySuccessResponse(request, params, envelope, payload, serverKey)
        if (returnedEntryId != validEntryId) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        ensureSessionStillActive(session)
        return secret
    }

    /** 关闭服务端会话；本地状态在 finally 中无条件清除，异常被吞掉。 */
    private fun closeAuthorizationLocked() {
        val session = MonicaBridgeSession.session()
        val currentTransport = transport
        val currentSigner = signer
        val serverKey = serverPublicKeyDer
        if (session == null || currentTransport == null || currentSigner == null || serverKey == null) {
            MonicaBridgeSession.clearSession()
            MonicaBridgeSession.clearHandshake()
            return
        }
        try {
            val params = BridgeRequestParams.CloseAuthorization(session.sessionToken)
            val request = currentSigner.createSignedRequest(
                MonicaBridgeContract.METHOD_CLOSE_AUTHORIZATION,
                session.sessionId,
                session.scopeMask,
                params,
            )
            val result = runCall { currentTransport.closeAuthorization(request, session.sessionToken) }
            val envelope = result?.envelope
            if (envelope != null) {
                val status = MonicaBridgeStatus.fromCode(envelope.status)
                if (status == MonicaBridgeStatus.OK) {
                    currentSigner.verifySuccessResponse(
                        request,
                        params,
                        envelope,
                        BridgeResponsePayload.Close,
                        serverKey,
                    )
                } else if (status != null) {
                    currentSigner.verifyErrorResponse(request, params, envelope, serverKey)
                }
            }
        } catch (_: Throwable) {
            // 本地清理优先；服务端 TTL 兜底。
        } finally {
            MonicaBridgeSession.clearSession()
            MonicaBridgeSession.clearHandshake()
        }
    }

    /** 网络返回后复核会话未被锁定/取消清理；不同则丢弃结果。 */
    private fun ensureSessionStillActive(expected: MonicaBridgeSessionSnapshot) {
        val current = MonicaBridgeSession.session()
            ?: throw MonicaBridgeException(MonicaBridgeError.SESSION_EXPIRED)
        if (current.sessionId != expected.sessionId || current.sessionToken != expected.sessionToken) {
            throw MonicaBridgeException(MonicaBridgeError.SESSION_EXPIRED)
        }
    }

    /** 处理服务端错误状态：终端错误清除会话/握手，瞬态错误保留会话。 */
    private fun handleStatusError(status: MonicaBridgeStatus) {
        when (status) {
            MonicaBridgeStatus.AUTH_REQUIRED,
            MonicaBridgeStatus.EXPIRED,
            MonicaBridgeStatus.PAIRING_REQUIRED,
            MonicaBridgeStatus.INVALID_SIGNATURE,
            MonicaBridgeStatus.REPLAY,
            MonicaBridgeStatus.DENIED,
            -> {
                MonicaBridgeSession.clearSession()
                MonicaBridgeSession.clearHandshake()
            }
            else -> Unit
        }
    }

    /** 处理本地/传输终端错误：验签失败/上下文不合法/服务死亡/超时清除会话与握手。 */
    private fun handleTerminalError(error: MonicaBridgeException) {
        // 空上下文 form-2 错误没有可绑定的请求上下文：统一 INVALID_RESPONSE，且不得按其中的
        // 不可信 status 清 token/会话或关闭传输（保持状态不变）。
        if (error.unboundResponse) return
        when (error.error) {
            MonicaBridgeError.INVALID_SIGNATURE,
            MonicaBridgeError.INVALID_RESPONSE,
            MonicaBridgeError.REPLAY,
            -> {
                // 验签/上下文/重放失败：清理会话与握手并关闭传输，强制重新绑定与握手。
                MonicaBridgeSession.clearSession()
                MonicaBridgeSession.clearHandshake()
                closeTransportLocked()
            }
            MonicaBridgeError.SERVICE_DIED,
            MonicaBridgeError.SERVICE_UNAVAILABLE,
            MonicaBridgeError.TIMEOUT,
            MonicaBridgeError.EXPIRED,
            MonicaBridgeError.AUTH_EXPIRED,
            -> {
                MonicaBridgeSession.clearSession()
                MonicaBridgeSession.clearHandshake()
            }
            else -> Unit
        }
    }

    /** 关闭传输并清理 token（保留 pending secret），关闭工厂；不抛异常。 */
    private fun closeTransportLocked() {
        transport = null
        signer = null
        serverPublicKeyDer = null
        MonicaBridgeSession.clearTokens()
        runCatching { transportFactory.close() }
    }

    /** 读取当前传输；缺失按服务不可用处理。 */
    private fun requireTransport(): MonicaBridgeTransport =
        transport ?: throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)

    /** 在 [executor] 上执行阻塞调用并限制超时；将阻塞/超时映射为稳定错误码。 */
    private fun <T> runWithTimeout(timeoutMs: Long, block: () -> T): T {
        if (closed) throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
        val future = try {
            executor.submit(Callable { block() })
        } catch (_: RejectedExecutionException) {
            throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw MonicaBridgeException(MonicaBridgeError.TIMEOUT)
        } catch (e: ExecutionException) {
            throw mapThrowable(e.cause)
        } catch (_: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
        }
    }

    /** 执行单次 AIDL 调用；超时/服务死亡/不可用时关闭传输并清理 token。 */
    private fun <T> runCall(block: () -> T): T {
        return try {
            val result = runWithTimeout(callTimeoutMs, block)
            if (closed) throw MonicaBridgeException(MonicaBridgeError.CANCELLED)
            result
        } catch (e: MonicaBridgeException) {
            when (e.error) {
                MonicaBridgeError.TIMEOUT,
                MonicaBridgeError.SERVICE_DIED,
                MonicaBridgeError.SERVICE_UNAVAILABLE,
                MonicaBridgeError.CANCELLED,
                -> closeTransportLocked()
                else -> Unit
            }
            throw e
        }
    }

    /** 将传输层异常映射为稳定错误码；不保留用户数据到消息。 */
    private fun mapThrowable(cause: Throwable?): MonicaBridgeException = when (cause) {
        is MonicaBridgeException -> cause
        is SecurityException -> MonicaBridgeException(MonicaBridgeError.DENIED, cause = cause)
        is InterruptedException -> MonicaBridgeException(MonicaBridgeError.CANCELLED, cause = cause)
        else -> MonicaBridgeException(MonicaBridgeError.UNKNOWN, cause = cause)
    }
}

/**
 * 生产 Binder 传输工厂：显式绑定 `IMonicaImeBridge`，校验信任/服务归属，处理绑定超时与 Binder 死亡。
 *
 * 绑定前后都通过 [MonicaBridgeTrust.inspect] 校验包名/证书 pin/服务导出；只绑定
 * `ComponentName(MONICA_PACKAGE, SERVICE_CLASS)`，不使用隐式 action 解析。不记录日志。
 *
 * @param context 任意 Context（内部使用 applicationContext）。
 * @param bindTimeoutMs 等待 `onServiceConnected` 的超时（毫秒）。
 */
internal class MonicaBridgeBinderTransportFactory(
    context: Context,
    private val bindTimeoutMs: Long = DEFAULT_BIND_TIMEOUT_MS,
) : MonicaBridgeTransportFactory {

    companion object {
        /** 绑定等待默认超时（毫秒）。 */
        const val DEFAULT_BIND_TIMEOUT_MS: Long = 5_000L
    }

    /** 应用上下文；绑定/解绑使用。 */
    private val appContext: Context = context.applicationContext ?: context

    /** 当前 ServiceConnection；非 null 表示已尝试绑定。 */
    private var connection: ServiceConnection? = null

    /** 当前 AIDL 接口；仅在已连接时非 null。 */
    private var service: IMonicaImeBridge? = null

    /** 当前 Binder 引用（用于死亡监听/解绑）。 */
    private var binder: IBinder? = null

    /** 当前死亡回调；关闭时解注册。 */
    private var deathRecipient: IBinder.DeathRecipient? = null

    /** Binder 是否已死亡/断开。 */
    @Volatile
    private var dead: Boolean = false

    /**
     * 打开显式绑定并返回传输。
     *
     * @return 已打开的传输与端点身份。
     * @throws MonicaBridgeException 信任失败/绑定失败/超时/服务未导出时抛出。
     */
    @Synchronized
    override fun open(): MonicaBridgeOpenedTransport {
        close()
        val state = MonicaBridgeTrust.inspect(appContext)
        if (!state.trusted) {
            throw MonicaBridgeException(state.error ?: MonicaBridgeError.UNKNOWN)
        }
        val expectedPin = state.expectedSignerSha256
            ?: throw MonicaBridgeException(MonicaBridgeError.PIN_NOT_CONFIGURED)
        val caller = MonicaBridgeTrust.readOwnCallerIdentity(appContext)
            ?: throw MonicaBridgeException(MonicaBridgeError.IDENTITY_UNAVAILABLE)
        val endpoints = MonicaBridgeEndpoints(
            caller = caller,
            server = BridgeServerIdentity(MonicaBridgeTrust.MONICA_PACKAGE, expectedPin),
        )
        val latch = CountDownLatch(1)
        val intent = Intent(MonicaBridgeContract.ACTION_BIND)
            .setComponent(MonicaBridgeTrust.serviceComponent())
        var connectedService: IMonicaImeBridge? = null
        val newConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) {
                    latch.countDown()
                    return
                }
                val iface = IMonicaImeBridge.Stub.asInterface(service)
                if (iface == null) {
                    latch.countDown()
                    return
                }
                val recipient = IBinder.DeathRecipient { dead = true }
                val linked = try {
                    service.linkToDeath(recipient, 0)
                    true
                } catch (_: RemoteException) {
                    false
                }
                if (!linked) {
                    dead = true
                    latch.countDown()
                    return
                }
                binder = service
                deathRecipient = recipient
                connectedService = iface
                this@MonicaBridgeBinderTransportFactory.service = iface
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                dead = true
                service = null
            }
        }
        val bound = try {
            appContext.bindService(intent, newConnection, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            false
        }
        if (!bound) {
            throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        }
        connection = newConnection
        val connected = try {
            latch.await(bindTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!connected) {
            val wasDead = dead
            close()
            throw MonicaBridgeException(
                if (wasDead) MonicaBridgeError.SERVICE_UNAVAILABLE else MonicaBridgeError.TIMEOUT
            )
        }
        val iface = connectedService ?: service
        if (dead || iface == null) {
            close()
            throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        }
        val stateAfterBind = MonicaBridgeTrust.inspect(appContext)
        if (!stateAfterBind.trusted) {
            val error = stateAfterBind.error ?: MonicaBridgeError.SIGNER_MISMATCH
            close()
            throw MonicaBridgeException(error)
        }
        return MonicaBridgeOpenedTransport(
            transport = MonicaBridgeBinderTransport(
                service = iface,
                onDead = { close() },
            ),
            endpoints = endpoints,
        )
    }

    /** 解绑并清空回调/引用；幂等，不抛异常。 */
    @Synchronized
    override fun close() {
        val currentBinder = binder
        val recipient = deathRecipient
        binder = null
        deathRecipient = null
        service = null
        dead = false
        if (currentBinder != null && recipient != null) {
            runCatching { currentBinder.unlinkToDeath(recipient, 0) }
        }
        val currentConnection = connection
        connection = null
        if (currentConnection != null) {
            runCatching { appContext.unbindService(currentConnection) }
        }
    }
}

/**
 * 生产 Binder 传输适配器：把 AIDL 调用映射为 [MonicaBridgeTransport]，并转换 Binder 异常。
 *
 * @param service 已连接的 AIDL 接口。
 * @param onDead Binder 死亡/远端异常回调（用于解绑与清理）。
 */
internal class MonicaBridgeBinderTransport(
    private val service: IMonicaImeBridge,
    private val onDead: () -> Unit,
) : MonicaBridgeTransport {

    /** 执行一次 AIDL 调用并把 Binder/Security 异常映射为稳定错误码。 */
    private fun <T> call(block: (IMonicaImeBridge) -> T): T {
        return try {
            block(service)
        } catch (_: DeadObjectException) {
            onDead()
            throw MonicaBridgeException(MonicaBridgeError.SERVICE_DIED)
        } catch (_: RemoteException) {
            onDead()
            throw MonicaBridgeException(MonicaBridgeError.SERVICE_UNAVAILABLE)
        } catch (_: SecurityException) {
            throw MonicaBridgeException(MonicaBridgeError.DENIED)
        }
    }

    /** 读取协议版本。 */
    override fun getProtocolVersion(): Int = call { it.getProtocolVersion() }

    /** 读取能力声明。 */
    override fun getCapabilities(): CapabilitiesResult? = call { it.getCapabilities() }

    /** 开始握手。 */
    override fun beginHandshake(request: HandshakeRequest): HandshakeResult? =
        call { it.beginHandshake(request) }

    /** 确认握手。 */
    override fun confirmHandshake(request: ClientHandshake): ConfirmResult? =
        call { it.confirmHandshake(request) }

    /** 请求授权。 */
    override fun requestAuthorization(request: SignedRequest): AuthResult? =
        call { it.requestAuthorization(request) }

    /** 兑换会话。 */
    override fun getAuthorizationState(request: SignedRequest, authToken: String): SessionResult? =
        call { it.getAuthorizationState(request, authToken) }

    /** 搜索元数据。 */
    override fun search(
        request: SignedRequest,
        sessionToken: String,
        query: String,
        limit: Int,
    ): SearchResult? = call { it.search(request, sessionToken, query, limit) }

    /** 读取单条密码。 */
    override fun getEntrySecret(request: SignedRequest, sessionToken: String, entryId: String): SecretResult? =
        call { it.getEntrySecret(request, sessionToken, entryId) }

    /** 关闭会话。 */
    override fun closeAuthorization(request: SignedRequest, sessionToken: String): CloseResult? =
        call { it.closeAuthorization(request, sessionToken) }
}
