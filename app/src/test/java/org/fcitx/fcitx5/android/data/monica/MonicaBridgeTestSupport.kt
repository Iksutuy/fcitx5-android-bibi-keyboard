/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.AuthResult
import dev.monicabridge.api.BridgeAuthIntent
import dev.monicabridge.api.BridgeCallerIdentity
import dev.monicabridge.api.BridgeCanonicalizer
import dev.monicabridge.api.BridgeRequestParams
import dev.monicabridge.api.BridgeResponseEcho
import dev.monicabridge.api.BridgeResponsePayload
import dev.monicabridge.api.BridgeServerIdentity
import dev.monicabridge.api.CapabilitiesResult
import dev.monicabridge.api.ClientHandshake
import dev.monicabridge.api.CloseResult
import dev.monicabridge.api.ConfirmResult
import dev.monicabridge.api.HandshakeRequest
import dev.monicabridge.api.HandshakeResponse
import dev.monicabridge.api.HandshakeResult
import dev.monicabridge.api.MonicaBridgeContract
import dev.monicabridge.api.MonicaBridgeEntry
import dev.monicabridge.api.SearchResult
import dev.monicabridge.api.SecretResult
import dev.monicabridge.api.SessionResult
import dev.monicabridge.api.SignedEnvelope
import dev.monicabridge.api.SignedRequest
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** 测试用固定调用方 UID（与协议固定向量无关，仅用于 canonical 绑定）。 */
internal const val TEST_CALLER_UID = 10123

/** 测试用调用方包名；release 形态，便于与真实 Fcitx 包名一致。 */
internal const val TEST_CALLER_PACKAGE = "org.fcitx.fcitx5.android"

/** 测试用 Monica fork 包名；与协议契约中的期望包名一致。 */
internal const val TEST_SERVER_PACKAGE = "takagi.ru.monica"

/** 测试用调用方证书 SHA-256（32 字节 0xA1），只用于 canonical 测试。 */
internal val TEST_CALLER_CERT: ByteArray = ByteArray(32) { 0xA1.toByte() }

/** 测试用服务端证书 SHA-256（32 字节 0xB2），只用于 canonical 测试。 */
internal val TEST_SERVER_CERT: ByteArray = ByteArray(32) { 0xB2.toByte() }

/** 测试基准时间（epoch 毫秒）；与协议固定向量的基准时间一致。 */
internal const val TEST_BASE_TIME = 1_800_000_000_000L

/** 构造测试调用方静态身份；每次返回新对象，避免测试间共享数组。 */
internal fun testCallerIdentity(): BridgeCallerIdentity =
    BridgeCallerIdentity(TEST_CALLER_UID, TEST_CALLER_PACKAGE, TEST_CALLER_CERT.copyOf())

/** 构造测试服务端静态身份（含证书摘要）。 */
internal fun testServerIdentity(): BridgeServerIdentity =
    BridgeServerIdentity(TEST_SERVER_PACKAGE, TEST_SERVER_CERT.copyOf())

/** 构造测试用 `getCapabilities` 成功结果（协议 v1，仅密码条目）。 */
internal fun testCapabilities(): CapabilitiesResult = CapabilitiesResult().apply {
    status = MonicaBridgeContract.STATUS_OK
    bridgeEnabled = true
    protocolVersion = MonicaBridgeContract.PROTOCOL_VERSION
    entryTypes = intArrayOf(MonicaBridgeContract.ENTRY_TYPE_PASSWORD)
}

/** 构造测试用搜索条目；只含元数据，不含任何密码。 */
internal fun testEntry(
    id: String,
    title: String?,
    username: String? = null,
    website: String? = null,
    appName: String? = null,
    sourceLabel: String? = null,
): MonicaBridgeEntry = MonicaBridgeEntry().apply {
    this.id = id
    this.title = title
    this.username = username
    this.website = website
    this.appName = appName
    this.sourceLabel = sourceLabel
}

/** 可手动推进的测试时钟；所有测试使用显式时间，避免依赖系统时钟。 */
internal class FakeClock(var nowMs: Long = TEST_BASE_TIME) {
    /** 读取当前测试时间（epoch 毫秒）。 */
    fun now(): Long = nowMs

    /** 向前推进指定毫秒数；负数会被拒绝，避免测试构造出倒退时间。 */
    fun advance(ms: Long) {
        require(ms >= 0L) { "测试时钟只能前进" }
        nowMs += ms
    }
}

/** 测试用软件 ECDSA P-256 身份密钥存储；替代 Android Keystore，不涉及设备密钥。 */
internal class SoftwareIdentityKeyStore : MonicaBridgeIdentityKeyStore {
    /** 本次测试使用的软件 P-256 密钥对。 */
    val keyPair: KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(MonicaBridgeContract.ECDSA_CURVE))
    }.generateKeyPair()

    /** 最近一次请求的 alias；用于断言客户端使用协议固定 alias。 */
    var requestedAlias: String? = null
        private set

    /** 返回软件密钥适配器；每次调用复用同一密钥对，模拟设备上的稳定身份。 */
    override fun getOrCreate(alias: String): MonicaBridgeIdentityKey {
        requestedAlias = alias
        val pair = keyPair
        return object : MonicaBridgeIdentityKey {
            override val publicKeyDer: ByteArray
                get() = pair.public.encoded.copyOf()

            override fun sign(data: ByteArray): ByteArray =
                Signature.getInstance(MonicaBridgeContract.SIGNATURE_ALGORITHM).run {
                    initSign(pair.private)
                    update(data)
                    sign()
                }
        }
    }
}

/** 测试用内存配对存储；不触碰 SharedPreferences。 */
internal class InMemoryPairingStorage : MonicaBridgePairingStorage {
    private val values = mutableMapOf<String, String>()

    /** 读取指定键；不存在返回 null。 */
    override fun getString(key: String): String? = values[key]

    /** 写入指定键；覆盖旧值。 */
    override fun putString(key: String, value: String) {
        values[key] = value
    }

    /** 删除指定键。 */
    override fun remove(key: String) {
        values.remove(key)
    }
}

/** 测试用传输工厂：返回固定 fake transport，并统计 open/close 次数以验证超时/断连清理。 */
internal class FakeTransportFactory(
    private val opened: MonicaBridgeOpenedTransport,
) : MonicaBridgeTransportFactory {
    /** 累计 open 调用次数。 */
    var openCalls: Int = 0
        private set

    /** 累计 close 调用次数。 */
    var closeCalls: Int = 0
        private set

    /** 返回预置的 transport 与端点身份。 */
    override fun open(): MonicaBridgeOpenedTransport {
        openCalls += 1
        return opened
    }

    /** 记录关闭；不执行任何 I/O。 */
    override fun close() {
        closeCalls += 1
    }
}

/**
 * 纯 JVM 的 fake Monica 服务端传输。
 *
 * 使用与生产相同的 `BridgeCanonicalizer` 与软件 ECDSA 密钥构造并签名握手/响应，因此客户端
 * 的握手、函数级签名与响应验签都能在无 Android/Binder 环境下被真实校验。测试可通过 `force*Status`
 * 注入错误状态、通过 `tamper*` 模拟篡改、通过 `delayMs` 模拟超时；不记录任何密码/查询词日志。
 */
internal class FakeMonicaServer(
    private val clock: FakeClock,
    private val caller: BridgeCallerIdentity = testCallerIdentity(),
    private val server: BridgeServerIdentity = testServerIdentity(),
) : MonicaBridgeTransport {
    /** fake 服务端身份私钥对；与 `server` 的证书摘要无关（证书 pin 由 Trust 测试覆盖）。 */
    val serverKeyPair: KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(MonicaBridgeContract.ECDSA_CURVE))
    }.generateKeyPair()

    /** `getProtocolVersion` 返回值；用于版本不匹配测试（避免与接口 getter JVM 签名冲突）。 */
    var fakeProtocolVersion: Int = MonicaBridgeContract.PROTOCOL_VERSION

    /** `getCapabilities` 返回值；用于权限/桥关闭/字段校验测试（避免与接口 getter JVM 签名冲突）。 */
    var fakeCapabilities: CapabilitiesResult = testCapabilities()

    /** 强制 `beginHandshake` 返回的状态；非 null 时 response 为 null。 */
    var forceBeginHandshakeStatus: Int? = null

    /** 强制 `confirmHandshake` 返回的错误状态（仍会签名错误信封）。 */
    var forceConfirmStatus: Int? = null

    /** 强制 `requestAuthorization` 返回的错误状态。 */
    var forceAuthStatus: Int? = null

    /** 强制 `getAuthorizationState` 返回的错误状态。 */
    var forceExchangeStatus: Int? = null

    /** 强制 `search` 返回的错误状态。 */
    var forceSearchStatus: Int? = null

    /** 强制 `getEntrySecret` 返回的错误状态。 */
    var forceSecretStatus: Int? = null

    /** 强制 `closeAuthorization` 返回的错误状态。 */
    var forceCloseStatus: Int? = null

    /** 为 true 时错误响应使用空上下文 + None 回显（form-2）；用于空上下文不触发状态变更测试。 */
    var emptyContextErrors: Boolean = false

    /** 篡改握手响应的服务端签名，模拟签名校验失败。 */
    var tamperHandshakeSignature: Boolean = false

    /** 篡改所有已签名响应的 `serverSignature`，模拟响应签名校验失败。 */
    var tamperResponseSignature: Boolean = false

    /** 响应信封使用不同的 requestId（仍正确签名），模拟响应上下文不匹配。 */
    var wrongResponseRequestId: Boolean = false

    /** 每次 AIDL 方法调用前阻塞的毫秒数；用于客户端超时测试。 */
    var delayMs: Long = 0L

    /** `getProtocolVersion` 抛出该异常；用于 SecurityException/权限拒绝测试。 */
    var throwOnProtocolVersion: Throwable? = null

    /** `search` 抛出该异常；用于 Binder 死亡/服务不可用映射测试。 */
    var throwOnSearch: Throwable? = null

    /** `getEntrySecret` 抛出该异常；用于 Binder 死亡/服务不可用映射测试。 */
    var throwOnSecret: Throwable? = null

    /** 服务端实际授予的 scope；必须是请求 scope 的非零子集。 */
    var grantedScopeMask: Int = MonicaBridgeContract.SCOPE_ALL

    /** 搜索条目元数据；不含密码。 */
    var searchEntries: List<MonicaBridgeEntry> = listOf(
        testEntry("entry-0001", "GitHub", "alice", "https://github.com", "GitHub", "personal")
    )

    /** `getEntrySecret` 返回的密码；允许空串以覆盖空密码约定。 */
    var secretValue: String = "correct horse battery staple"

    /** 累计方法调用次数，用于验证一次性 token/关闭/重连行为。 */
    var beginHandshakeCalls: Int = 0
        private set

    /** 累计 `confirmHandshake` 调用次数。 */
    var confirmHandshakeCalls: Int = 0
        private set

    /** 累计 `requestAuthorization` 调用次数。 */
    var requestAuthorizationCalls: Int = 0
        private set

    /** 累计 `getAuthorizationState` 调用次数。 */
    var getAuthorizationStateCalls: Int = 0
        private set

    /** 累计 `search` 调用次数。 */
    var searchCalls: Int = 0
        private set

    /** 累计 `getEntrySecret` 调用次数。 */
    var getEntrySecretCalls: Int = 0
        private set

    /** 累计 `closeAuthorization` 调用次数。 */
    var closeAuthorizationCalls: Int = 0
        private set

    /** 最近一次 `search` 收到的查询词（仅内存，不打印）。 */
    var lastSearchQuery: String? = null
        private set

    /** 最近一次 `search` 收到的 limit。 */
    var lastSearchLimit: Int = 0
        private set

    /** 最近一次 `getEntrySecret` 收到的 entryId（仅内存，不打印）。 */
    var lastSecretEntryId: String? = null
        private set

    /** 递增的握手 id/会话 id 计数器。 */
    private var idCounter: Long = 0L

    /** 递增的 nonce 计数器。 */
    private var nonceCounter: Int = 0

    /** 最近一次 beginHandshake 的请求/响应（用于 confirm 校验）。 */
    private var pendingHandshakeRequest: HandshakeRequest? = null

    /** 最近一次 beginHandshake 的响应。 */
    private var pendingHandshakeResponse: HandshakeResponse? = null

    /** 已确认握手的 handshakeId。 */
    private var currentHandshakeId: String? = null

    /** 已确认握手的客户端公钥 SPKI DER。 */
    private var clientPublicKeyDer: ByteArray? = null

    /** 当前握手是否已兑换会话（兑换后不可再请求授权）。 */
    private var handshakeExchanged: Boolean = false

    /** 当前授权 token。 */
    private var pendingAuthToken: String? = null

    /** 当前授权 token 绑定的 scope。 */
    private var pendingAuthScope: Int = 0

    /** 授权 token 是否已消费。 */
    private var authTokenConsumed: Boolean = false

    /** 当前会话 id/token/scope。 */
    private var currentSessionId: String? = null

    /** 当前会话 token。 */
    private var currentSessionToken: String? = null

    /** 当前会话 scope。 */
    private var currentSessionScope: Int = 0

    /** 会话是否有效。 */
    private var sessionActive: Boolean = false

    /** 返回协议版本；可注入异常验证 SecurityException 映射。 */
    override fun getProtocolVersion(): Int {
        pause()
        throwOnProtocolVersion?.let { throw it }
        return fakeProtocolVersion
    }

    /** 返回预置能力结果。 */
    override fun getCapabilities(): CapabilitiesResult {
        pause()
        return fakeCapabilities
    }

    /** 开始握手：生成一次性 handshakeId/serverNonce 并签名服务端 transcript。 */
    override fun beginHandshake(request: HandshakeRequest): HandshakeResult {
        beginHandshakeCalls += 1
        pause()
        forceBeginHandshakeStatus?.let { status ->
            return HandshakeResult().apply {
                this.status = status
                response = null
            }
        }
        if (request.protocolVersion != MonicaBridgeContract.PROTOCOL_VERSION) {
            return HandshakeResult().apply {
                status = MonicaBridgeContract.STATUS_UNSUPPORTED_VERSION
                response = null
            }
        }
        val response = HandshakeResponse().apply {
            handshakeId = nextId()
            serverNonce = nextNonce()
            serverIdentityPublicKey = serverKeyPair.public.encoded.copyOf()
            issuedAt = clock.now()
            expiresAt = clock.now() + MonicaBridgeContract.HANDSHAKE_TTL_MS
            serverSignature = ByteArray(0)
        }
        val canonical = BridgeCanonicalizer.canonicalHandshakeServer(request, response, caller, server)
        response.serverSignature = tamperIfNeeded(sign(canonical), tamperHandshakeSignature)
        pendingHandshakeRequest = request
        pendingHandshakeResponse = response
        clientPublicKeyDer = request.clientIdentityPublicKey?.copyOf()
        return HandshakeResult().apply {
            status = MonicaBridgeContract.STATUS_OK
            this.response = response
        }
    }

    /** 校验客户端握手签名并返回已签名的确认结果；失败时返回已签名错误。 */
    override fun confirmHandshake(request: ClientHandshake): ConfirmResult {
        confirmHandshakeCalls += 1
        pause()
        val begin = pendingHandshakeRequest
        val response = pendingHandshakeResponse
        if (begin == null || response == null || request.handshakeId != response.handshakeId) {
            return ConfirmResult().apply {
                envelope = emptyErrorEnvelope(
                    MonicaBridgeContract.METHOD_CONFIRM_HANDSHAKE,
                    MonicaBridgeContract.STATUS_INVALID_SIGNATURE
                )
            }
        }
        forceConfirmStatus?.let { status ->
            return ConfirmResult().apply { envelope = confirmErrorEnvelope(begin, response, status) }
        }
        val canonical = BridgeCanonicalizer.canonicalHandshakeClient(begin, response, request, caller, server)
        val publicKey = clientPublicKeyDer
        val signatureBytes = request.clientSignature ?: ByteArray(0)
        if (publicKey == null || !MonicaBridgeIdentity.verify(canonical, signatureBytes, publicKey)) {
            return ConfirmResult().apply {
                envelope = confirmErrorEnvelope(
                    begin,
                    response,
                    MonicaBridgeContract.STATUS_INVALID_SIGNATURE
                )
            }
        }
        val envelope = baseEnvelope(
            status = MonicaBridgeContract.STATUS_OK,
            requestId = response.handshakeId,
            method = MonicaBridgeContract.METHOD_CONFIRM_HANDSHAKE,
            sessionId = response.handshakeId,
            scopeMask = 0,
            clientNonce = begin.clientNonce ?: ByteArray(0),
        )
        signEnvelope(envelope, BridgeResponsePayload.Confirm, BridgeResponseEcho.None)
        currentHandshakeId = response.handshakeId
        handshakeExchanged = false
        pendingHandshakeRequest = null
        pendingHandshakeResponse = null
        return ConfirmResult().apply { this.envelope = envelope }
    }

    /** 校验已签名授权请求并签发一次性 authToken 与显式授权入口（不含密码）。 */
    override fun requestAuthorization(request: SignedRequest): AuthResult {
        requestAuthorizationCalls += 1
        pause()
        val params = BridgeRequestParams.RequestAuthorization
        val status = forceAuthStatus ?: when {
            currentHandshakeId == null || handshakeExchanged -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            request.sessionId != currentHandshakeId -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            !verifyClientRequest(request, params) -> MonicaBridgeContract.STATUS_INVALID_SIGNATURE
            !MonicaBridgeContract.isValidScopeMask(request.scopeMask) -> MonicaBridgeContract.STATUS_DENIED
            else -> MonicaBridgeContract.STATUS_OK
        }
        if (status != MonicaBridgeContract.STATUS_OK) {
            return authResultError(signedErrorEnvelope(request, params, MonicaBridgeContract.METHOD_REQUEST_AUTHORIZATION, status))
        }
        val authToken = newAuthToken()
        val intent = BridgeAuthIntent().apply {
            action = MonicaBridgeContract.ACTION_AUTHORIZE
            componentPackage = server.packageName
            componentClass = MonicaBridgeContract.AUTH_ACTIVITY_CLASS
        }
        val expiresAt = clock.now() + MonicaBridgeContract.AUTH_TOKEN_TTL_MS
        val grant = grantedScopeMask
        val envelope = baseEnvelopeFromRequest(request, MonicaBridgeContract.METHOD_REQUEST_AUTHORIZATION)
        signEnvelope(
            envelope,
            BridgeResponsePayload.Auth(authToken, intent, expiresAt, grant),
            BridgeResponseEcho.Authorization(request.scopeMask),
        )
        pendingAuthToken = authToken
        pendingAuthScope = grant
        authTokenConsumed = false
        return AuthResult().apply {
            this.envelope = envelope
            this.authToken = authToken
            this.authIntent = intent
            this.expiresAt = expiresAt
            this.scopeMask = grant
        }
    }

    /** 原子消费一次性 authToken 并签发 60 秒会话；重复兑换返回已签名错误。 */
    override fun getAuthorizationState(request: SignedRequest, authToken: String): SessionResult {
        getAuthorizationStateCalls += 1
        pause()
        val params = BridgeRequestParams.GetAuthorizationState(authToken)
        val status = forceExchangeStatus ?: when {
            currentHandshakeId == null || handshakeExchanged -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            request.sessionId != currentHandshakeId -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            authTokenConsumed -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            authToken != pendingAuthToken -> MonicaBridgeContract.STATUS_DENIED
            request.scopeMask != pendingAuthScope -> MonicaBridgeContract.STATUS_DENIED
            !verifyClientRequest(request, params) -> MonicaBridgeContract.STATUS_INVALID_SIGNATURE
            else -> MonicaBridgeContract.STATUS_OK
        }
        if (status != MonicaBridgeContract.STATUS_OK) {
            return sessionResultError(
                signedErrorEnvelope(request, params, MonicaBridgeContract.METHOD_GET_AUTHORIZATION_STATE, status)
            )
        }
        val newSessionId = nextId()
        val newSessionToken = newSessionToken()
        val expiresAt = clock.now() + MonicaBridgeContract.SESSION_TTL_MS
        val envelope = baseEnvelopeFromRequest(request, MonicaBridgeContract.METHOD_GET_AUTHORIZATION_STATE)
        signEnvelope(
            envelope,
            BridgeResponsePayload.Session(newSessionId, newSessionToken, expiresAt, request.scopeMask),
            BridgeResponseEcho.None,
        )
        authTokenConsumed = true
        handshakeExchanged = true
        currentSessionId = newSessionId
        currentSessionToken = newSessionToken
        currentSessionScope = request.scopeMask
        sessionActive = true
        return SessionResult().apply {
            this.envelope = envelope
            sessionId = newSessionId
            sessionToken = newSessionToken
            this.expiresAt = expiresAt
            scopeMask = request.scopeMask
        }
    }

    /** 校验会话与函数级签名后返回条目元数据（永不返回密码）。 */
    override fun search(
        request: SignedRequest,
        sessionToken: String,
        query: String,
        limit: Int,
    ): SearchResult {
        searchCalls += 1
        lastSearchQuery = query
        lastSearchLimit = limit
        pause()
        throwOnSearch?.let { throw it }
        val params = BridgeRequestParams.Search(sessionToken, query, limit)
        val status = forceSearchStatus ?: when {
            !sessionMatches(request, sessionToken) -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            !MonicaBridgeContract.scopeAllows(currentSessionScope, MonicaBridgeContract.SCOPE_SEARCH) ->
                MonicaBridgeContract.STATUS_DENIED
            !verifyClientRequest(request, params) -> MonicaBridgeContract.STATUS_INVALID_SIGNATURE
            else -> MonicaBridgeContract.STATUS_OK
        }
        if (status != MonicaBridgeContract.STATUS_OK) {
            return searchResultError(
                signedErrorEnvelope(request, params, MonicaBridgeContract.METHOD_SEARCH, status)
            )
        }
        val entries = searchEntries.take(limit.coerceAtLeast(0)).toTypedArray()
        val envelope = baseEnvelopeFromRequest(request, MonicaBridgeContract.METHOD_SEARCH)
        signEnvelope(
            envelope,
            BridgeResponsePayload.Search(entries.toList()),
            BridgeResponseEcho.Search(query, limit),
        )
        return SearchResult().apply {
            this.envelope = envelope
            this.entries = entries
        }
    }

    /** 校验会话、scope 与函数级签名后返回单条密码（唯一返回密码的方法）。 */
    override fun getEntrySecret(request: SignedRequest, sessionToken: String, entryId: String): SecretResult {
        getEntrySecretCalls += 1
        lastSecretEntryId = entryId
        pause()
        throwOnSecret?.let { throw it }
        val params = BridgeRequestParams.GetEntrySecret(sessionToken, entryId)
        val status = forceSecretStatus ?: when {
            !sessionMatches(request, sessionToken) -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            !MonicaBridgeContract.scopeAllows(currentSessionScope, MonicaBridgeContract.SCOPE_REVEAL_SECRET) ->
                MonicaBridgeContract.STATUS_DENIED
            !verifyClientRequest(request, params) -> MonicaBridgeContract.STATUS_INVALID_SIGNATURE
            else -> MonicaBridgeContract.STATUS_OK
        }
        if (status != MonicaBridgeContract.STATUS_OK) {
            return secretResultError(
                signedErrorEnvelope(request, params, MonicaBridgeContract.METHOD_GET_ENTRY_SECRET, status)
            )
        }
        val envelope = baseEnvelopeFromRequest(request, MonicaBridgeContract.METHOD_GET_ENTRY_SECRET)
        signEnvelope(
            envelope,
            BridgeResponsePayload.Secret(entryId, secretValue),
            BridgeResponseEcho.Entry(entryId),
        )
        return SecretResult().apply {
            this.envelope = envelope
            this.entryId = entryId
            secret = secretValue
        }
    }

    /** 关闭会话并返回已签名关闭结果；本地会话标记失效。 */
    override fun closeAuthorization(request: SignedRequest, sessionToken: String): CloseResult {
        closeAuthorizationCalls += 1
        pause()
        val params = BridgeRequestParams.CloseAuthorization(sessionToken)
        val status = forceCloseStatus ?: when {
            !sessionMatches(request, sessionToken) -> MonicaBridgeContract.STATUS_AUTH_REQUIRED
            !verifyClientRequest(request, params) -> MonicaBridgeContract.STATUS_INVALID_SIGNATURE
            else -> MonicaBridgeContract.STATUS_OK
        }
        val envelope = if (status == MonicaBridgeContract.STATUS_OK) {
            baseEnvelopeFromRequest(request, MonicaBridgeContract.METHOD_CLOSE_AUTHORIZATION).also {
                signEnvelope(it, BridgeResponsePayload.Close, BridgeResponseEcho.None)
            }
        } else {
            signedErrorEnvelope(request, params, MonicaBridgeContract.METHOD_CLOSE_AUTHORIZATION, status)
        }
        sessionActive = false
        currentSessionToken = null
        closeResultStatus = status
        return CloseResult().apply { this.envelope = envelope }
    }

    /** 最近一次 `closeAuthorization` 的服务端状态（仅测试诊断）。 */
    var closeResultStatus: Int? = null
        private set

    /** 读取当前握手 id（仅测试诊断）。 */
    fun currentHandshakeIdForTest(): String? = currentHandshakeId

    /** 读取当前会话 id（仅测试诊断）。 */
    fun currentSessionIdForTest(): String? = currentSessionId

    /** 读取当前会话 token（仅测试诊断；不打印）。 */
    fun currentSessionTokenForTest(): String? = currentSessionToken

    /** 读取当前会话 scope（仅测试诊断）。 */
    fun currentSessionScopeForTest(): Int = currentSessionScope

    /** 读取当前会话是否有效（仅测试诊断）。 */
    fun isSessionActiveForTest(): Boolean = sessionActive

    /** 构造已签名错误结果包装（auth）。 */
    private fun authResultError(envelope: SignedEnvelope): AuthResult = AuthResult().apply {
        this.envelope = envelope
        authToken = null
        authIntent = null
        expiresAt = 0L
        scopeMask = 0
    }

    /** 构造已签名错误结果包装（session）。 */
    private fun sessionResultError(envelope: SignedEnvelope): SessionResult = SessionResult().apply {
        this.envelope = envelope
        sessionId = ""
        sessionToken = null
        expiresAt = 0L
        scopeMask = 0
    }

    /** 构造已签名错误结果包装（search）。 */
    private fun searchResultError(envelope: SignedEnvelope): SearchResult = SearchResult().apply {
        this.envelope = envelope
        entries = emptyArray()
    }

    /** 构造已签名错误结果包装（secret；错误时 secret 必须为 null）。 */
    private fun secretResultError(envelope: SignedEnvelope): SecretResult = SecretResult().apply {
        this.envelope = envelope
        entryId = null
        secret = null
    }

    /** 构造完整上下文的已签名错误信封；无法构造回显时退回空上下文 + None。 */
    private fun signError(
        request: SignedRequest,
        params: BridgeRequestParams?,
        method: String,
        status: Int,
    ): SignedEnvelope {
        val envelope = baseEnvelopeFromRequest(request, method)
        // baseEnvelopeFromRequest 默认 status=OK；错误响应必须让 envelope.status 与 Error payload 一致。
        envelope.status = status
        val echo = params?.let {
            runCatching { BridgeCanonicalizer.responseEchoFor(request, it) }.getOrNull()
        }
        if (echo != null) {
            signEnvelope(envelope, BridgeResponsePayload.Error(status), echo)
            return envelope
        }
        val empty = baseEnvelope(
            status = status,
            requestId = "",
            method = method,
            sessionId = "",
            scopeMask = 0,
            clientNonce = ByteArray(0),
        )
        signEnvelope(empty, BridgeResponsePayload.Error(status), BridgeResponseEcho.None)
        return empty
    }

    /** 按切换标志构造错误信封：默认完整上下文，空上下文模式使用 form-2（空上下文 + None）。 */
    private fun signedErrorEnvelope(
        request: SignedRequest,
        params: BridgeRequestParams,
        method: String,
        status: Int,
    ): SignedEnvelope =
        if (emptyContextErrors) {
            emptyErrorEnvelope(method, status)
        } else {
            signError(request, params, method, status)
        }

    /** 构造确认握手错误的已签名信封（请求可解析时的完整上下文 + None 回显）。 */
    private fun confirmErrorEnvelope(
        request: HandshakeRequest,
        response: HandshakeResponse,
        status: Int,
    ): SignedEnvelope {
        val envelope = baseEnvelope(
            status = status,
            requestId = response.handshakeId,
            method = MonicaBridgeContract.METHOD_CONFIRM_HANDSHAKE,
            sessionId = response.handshakeId,
            scopeMask = 0,
            clientNonce = request.clientNonce ?: ByteArray(0),
        )
        signEnvelope(envelope, BridgeResponsePayload.Error(status), BridgeResponseEcho.None)
        return envelope
    }

    /** 构造完全不可解析错误的已签名信封（空上下文 + None 回显）。 */
    private fun emptyErrorEnvelope(method: String, status: Int): SignedEnvelope {
        val envelope = baseEnvelope(
            status = status,
            requestId = "",
            method = method,
            sessionId = "",
            scopeMask = 0,
            clientNonce = ByteArray(0),
        )
        signEnvelope(envelope, BridgeResponsePayload.Error(status), BridgeResponseEcho.None)
        return envelope
    }

    /** 从请求上下文构造响应信封；`wrongResponseRequestId` 时改变 requestId 但正确签名。 */
    private fun baseEnvelopeFromRequest(request: SignedRequest, method: String): SignedEnvelope {
        val requestId = if (wrongResponseRequestId) nextId() else request.requestId ?: ""
        return baseEnvelope(
            status = MonicaBridgeContract.STATUS_OK,
            requestId = requestId,
            method = method,
            sessionId = request.sessionId ?: "",
            scopeMask = request.scopeMask,
            clientNonce = request.clientNonce ?: ByteArray(0),
        )
    }

    /** 构造基础响应信封；签名留空，由 [signEnvelope] 填充。 */
    private fun baseEnvelope(
        status: Int,
        requestId: String,
        method: String,
        sessionId: String,
        scopeMask: Int,
        clientNonce: ByteArray,
    ): SignedEnvelope = SignedEnvelope().apply {
        this.status = status
        this.requestId = requestId
        this.method = method
        this.sessionId = sessionId
        this.scopeMask = scopeMask
        this.clientNonce = clientNonce.copyOf()
        responseNonce = nextNonce()
        issuedAt = clock.now()
        serverSignature = ByteArray(0)
    }

    /** 使用服务端软件身份私钥签名响应；`tamperResponseSignature` 时翻转签名首位。 */
    private fun signEnvelope(
        envelope: SignedEnvelope,
        payload: BridgeResponsePayload,
        echo: BridgeResponseEcho,
    ) {
        val canonical = BridgeCanonicalizer.canonicalResponse(envelope, payload, echo, caller, server)
        envelope.serverSignature = tamperIfNeeded(sign(canonical), tamperResponseSignature)
    }

    /** 校验请求的方法/参数 canonical 与客户端签名；形状非法按校验失败处理。 */
    private fun verifyClientRequest(request: SignedRequest, params: BridgeRequestParams): Boolean {
        return try {
            val canonical = BridgeCanonicalizer.canonicalRequest(request, params, caller, server)
            val publicKey = clientPublicKeyDer ?: return false
            val signature = request.signature ?: return false
            MonicaBridgeIdentity.verify(canonical, signature, publicKey)
        } catch (_: Exception) {
            false
        }
    }

    /** 判断会话 token 与请求 sessionId 是否指向当前有效会话。 */
    private fun sessionMatches(request: SignedRequest, sessionToken: String): Boolean {
        return sessionActive &&
            currentSessionId != null &&
            currentSessionToken == sessionToken &&
            request.sessionId == currentSessionId
    }

    /** 使用服务端私钥对 canonical 字节做 SHA256withECDSA DER 签名。 */
    private fun sign(data: ByteArray): ByteArray =
        Signature.getInstance(MonicaBridgeContract.SIGNATURE_ALGORITHM).run {
            initSign(serverKeyPair.private)
            update(data)
            sign()
        }

    /** 篡改签名首位（仅测试）；空签名原样返回。 */
    private fun tamperIfNeeded(signature: ByteArray, tamper: Boolean): ByteArray {
        if (!tamper || signature.isEmpty()) return signature
        return signature.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
    }

    /** 生成 32 位小写十六进制 id。 */
    private fun nextId(): String {
        idCounter += 1L
        return java.lang.Long.toHexString(idCounter).padStart(MonicaBridgeContract.HEX_ID_LENGTH, '0')
    }

    /** 生成 16 字节递增 nonce（仅测试）。 */
    private fun nextNonce(): ByteArray {
        val start = nonceCounter
        nonceCounter += MonicaBridgeContract.NONCE_BYTES
        return ByteArray(MonicaBridgeContract.NONCE_BYTES) { ((start + it) and 0xFF).toByte() }
    }

    /** 生成形状合法的测试 authToken（前缀 10 + 43 字符 base64url）。 */
    private fun newAuthToken(): String =
        MonicaBridgeContract.AUTH_TOKEN_PREFIX + "A".repeat(MonicaBridgeContract.TOKEN_BODY_LENGTH)

    /** 生成形状合法的测试 sessionToken（前缀 13 + 43 字符 base64url）。 */
    private fun newSessionToken(): String =
        MonicaBridgeContract.SESSION_TOKEN_PREFIX + "B".repeat(MonicaBridgeContract.TOKEN_BODY_LENGTH)

    /** 按测试配置阻塞，用于超时测试。 */
    private fun pause() {
        if (delayMs > 0L) Thread.sleep(delayMs)
    }
}
