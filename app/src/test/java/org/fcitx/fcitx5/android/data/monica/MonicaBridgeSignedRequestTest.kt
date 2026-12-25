/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.BridgeCanonicalizer
import dev.monicabridge.api.BridgeRequestParams
import dev.monicabridge.api.BridgeResponseEcho
import dev.monicabridge.api.BridgeResponsePayload
import dev.monicabridge.api.ClientHandshake
import dev.monicabridge.api.HandshakeRequest
import dev.monicabridge.api.HandshakeResponse
import dev.monicabridge.api.MonicaBridgeContract
import dev.monicabridge.api.SignedEnvelope
import dev.monicabridge.api.SignedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.security.Signature

/**
 * 函数级签名、canonical 与响应验签的纯 JVM 测试。
 *
 * 覆盖：与 MIT `monica-bridge-api` 固定测试向量一致的 handshake/request canonical、方法与参数
 * 绑定、scope 约束、响应上下文/回显/签名校验、错误响应两种冻结 canonical、时间窗；并覆盖查询
 * 长度、空查询、limit 与 entryId 输入策略。测试不访问 Android/Binder；真实服务端实现由 Task 8
 * 与设备验收覆盖。
 */
class MonicaBridgeSignedRequestTest {

    /** 测试时钟。 */
    private lateinit var clock: FakeClock

    /** 测试服务端（仅用于软件签名密钥与 key pair）。 */
    private lateinit var server: FakeMonicaServer

    /** 客户端软件身份。 */
    private lateinit var identity: MonicaBridgeIdentity

    /** 客户端签名器。 */
    private lateinit var signer: MonicaBridgeSigner

    /** 固定 sessionId（32 位小写十六进制）。 */
    private val sessionId = "00112233445566778899aabbccddeeff"

    /** 形状合法的测试 sessionToken（13 字符前缀 + 43 字符 base64url）。 */
    private val sessionToken = "mib1.session." + "B".repeat(MonicaBridgeContract.TOKEN_BODY_LENGTH)

    /** 形状合法的测试 authToken。 */
    private val authToken = "mib1.auth." + "A".repeat(MonicaBridgeContract.TOKEN_BODY_LENGTH)

    /** 每个测试重建时钟、身份、签名器与服务端密钥。 */
    @Before
    fun setUp() {
        clock = FakeClock()
        server = FakeMonicaServer(clock)
        identity = MonicaBridgeIdentity(keyStore = SoftwareIdentityKeyStore())
        signer = MonicaBridgeSigner(
            identity = identity,
            caller = testCallerIdentity(),
            server = testServerIdentity(),
            nowMs = clock::now,
        )
    }

    /** 用测试服务端私钥对 canonical 字节签名（模拟真实服务端响应）。 */
    private fun signWithServer(canonical: ByteArray): ByteArray =
        Signature.getInstance(MonicaBridgeContract.SIGNATURE_ALGORITHM).run {
            initSign(server.serverKeyPair.private)
            update(canonical)
            sign()
        }

    /** 构造并签名一个响应信封；`emptyContext` 时使用空上下文 + None 回显。 */
    private fun signedEnvelope(
        request: SignedRequest?,
        method: String,
        status: Int,
        payload: BridgeResponsePayload,
        echo: BridgeResponseEcho,
        issuedAt: Long = clock.now(),
        requestIdOverride: String? = null,
        emptyContext: Boolean = false,
    ): SignedEnvelope {
        val envelope = SignedEnvelope().apply {
            this.status = status
            requestId = if (emptyContext) "" else (requestIdOverride ?: request?.requestId ?: "")
            this.method = method
            sessionId = if (emptyContext) "" else (request?.sessionId ?: "")
            scopeMask = if (emptyContext) 0 else (request?.scopeMask ?: 0)
            clientNonce = if (emptyContext) ByteArray(0) else (request?.clientNonce ?: ByteArray(0))
            responseNonce = ByteArray(MonicaBridgeContract.NONCE_BYTES) { 0x77 }
            this.issuedAt = issuedAt
            serverSignature = ByteArray(0)
        }
        val canonical = BridgeCanonicalizer.canonicalResponse(
            envelope,
            payload,
            echo,
            testCallerIdentity(),
            testServerIdentity(),
        )
        envelope.serverSignature = signWithServer(canonical)
        return envelope
    }

    /** 构造固定 16 字节递增 nonce（与协议固定向量测试夹具一致）。 */
    private fun nonce(start: Int): ByteArray =
        ByteArray(MonicaBridgeContract.NONCE_BYTES) { ((start + it) and 0xFF).toByte() }

    @Test
    fun `handshake server canonical matches api fixed vector`() {
        val caller = testCallerIdentity()
        val serverIdentity = testServerIdentity()
        val request = HandshakeRequest().apply {
            protocolVersion = MonicaBridgeContract.PROTOCOL_VERSION
            clientNonce = nonce(0x00)
            clientIdentityPublicKey = "CLIENT_SPKI_DEMO".toByteArray(Charsets.US_ASCII)
            issuedAt = TEST_BASE_TIME
            clientId = "fcitx-install-demo-0001"
        }
        val response = HandshakeResponse().apply {
            handshakeId = "fedcba9876543210fedcba9876543210"
            serverNonce = nonce(0x10)
            serverIdentityPublicKey = "SERVER_SPKI_DEMO".toByteArray(Charsets.US_ASCII)
            serverSignature = ByteArray(MonicaBridgeContract.MAX_SIGNATURE_BYTES) { 0x6B }
            issuedAt = TEST_BASE_TIME
            expiresAt = TEST_BASE_TIME + MonicaBridgeContract.HANDSHAKE_TTL_MS
        }
        val canonical = BridgeCanonicalizer.canonicalHandshakeServer(request, response, caller, serverIdentity)
        assertEquals(395, canonical.size)
        assertEquals(
            "5e28ffa66f61668d72243f06b42645112ef774420ad9c8f99f131eef7f8c2159",
            MonicaBridgeHex.toLowerHex(BridgeCanonicalizer.sha256(canonical)),
        )
        val confirmation = ClientHandshake().apply {
            handshakeId = response.handshakeId
            clientSignature = ByteArray(MonicaBridgeContract.MAX_SIGNATURE_BYTES) { 0x5A }
            issuedAt = TEST_BASE_TIME + 100L
        }
        val clientCanonical = BridgeCanonicalizer.canonicalHandshakeClient(
            request,
            response,
            confirmation,
            caller,
            serverIdentity,
        )
        assertEquals(408, clientCanonical.size)
        assertEquals(
            "848b38e5163945bb3b7943d5ed88ea543ba4e7efa5a6c5d0fb172ca3e4e5b307",
            MonicaBridgeHex.toLowerHex(BridgeCanonicalizer.sha256(clientCanonical)),
        )
    }

    @Test
    fun `search request canonical matches api fixed vector`() {
        val request = SignedRequest().apply {
            method = MonicaBridgeContract.METHOD_SEARCH
            sessionId = this@MonicaBridgeSignedRequestTest.sessionId
            scopeMask = MonicaBridgeContract.SCOPE_ALL
            requestId = "22222222222222222222222222222222"
            clientNonce = nonce(0x20)
            issuedAt = TEST_BASE_TIME + 2_000L
            signature = ByteArray(MonicaBridgeContract.MAX_SIGNATURE_BYTES) { 0x5A }
        }
        val params = BridgeRequestParams.Search(
            "mib1.session.ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8",
            "邮箱",
            20,
        )
        val canonical = BridgeCanonicalizer.canonicalRequest(
            request,
            params,
            testCallerIdentity(),
            testServerIdentity(),
        )
        assertEquals(412, canonical.size)
        assertEquals(
            "5adbe84b9c870110762333102627db176306f5ac551223bdcb001495280f70ef",
            MonicaBridgeHex.toLowerHex(BridgeCanonicalizer.sha256(canonical)),
        )
    }

    @Test
    fun `search response canonical matches api fixed vector`() {
        val envelope = SignedEnvelope().apply {
            status = MonicaBridgeContract.STATUS_OK
            requestId = "22222222222222222222222222222222"
            method = MonicaBridgeContract.METHOD_SEARCH
            sessionId = this@MonicaBridgeSignedRequestTest.sessionId
            scopeMask = MonicaBridgeContract.SCOPE_ALL
            clientNonce = nonce(0x20)
            responseNonce = nonce(0x60)
            issuedAt = TEST_BASE_TIME + 3_000L
            serverSignature = ByteArray(MonicaBridgeContract.MAX_SIGNATURE_BYTES) { 0x6B }
        }
        val payload = BridgeResponsePayload.Search(
            listOf(
                testEntry(
                    id = "entry-0001",
                    title = "GitHub",
                    username = "alice",
                    website = "https://github.com",
                    appName = "GitHub",
                    sourceLabel = "Monica",
                ),
                testEntry(id = "entry-0002", title = "内网邮箱"),
            )
        )
        val canonical = BridgeCanonicalizer.canonicalResponse(
            envelope,
            payload,
            BridgeResponseEcho.Search("邮箱", 20),
            testCallerIdentity(),
            testServerIdentity(),
        )
        assertEquals(539, canonical.size)
        assertEquals(
            "529be0eded989c0686c21864f1a44668e43bfcbbcbfe455c360bed880e376171",
            MonicaBridgeHex.toLowerHex(BridgeCanonicalizer.sha256(canonical)),
        )
    }

    @Test
    fun `signed request binds method session scope and arguments`() {
        val params = BridgeRequestParams.GetEntrySecret(sessionToken, "entry-0001")
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_GET_ENTRY_SECRET,
            sessionId,
            MonicaBridgeContract.SCOPE_REVEAL_SECRET,
            params,
        )
        assertEquals(MonicaBridgeContract.METHOD_GET_ENTRY_SECRET, request.method)
        assertEquals(sessionId, request.sessionId)
        assertEquals(MonicaBridgeContract.SCOPE_REVEAL_SECRET, request.scopeMask)
        assertTrue(MonicaBridgeContract.isLowercaseHexId(request.requestId))
        assertEquals(MonicaBridgeContract.NONCE_BYTES, request.clientNonce.size)
        assertEquals(clock.now(), request.issuedAt)
        val canonical = BridgeCanonicalizer.canonicalRequest(
            request,
            params,
            testCallerIdentity(),
            testServerIdentity(),
        )
        assertTrue(MonicaBridgeIdentity.verify(canonical, request.signature, identity.publicKeyDer))
    }

    @Test
    fun `request signature does not verify for different method params`() {
        val params = BridgeRequestParams.GetEntrySecret(sessionToken, "entry-0001")
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_GET_ENTRY_SECRET,
            sessionId,
            MonicaBridgeContract.SCOPE_REVEAL_SECRET,
            params,
        )
        assertThrows(IllegalArgumentException::class.java) {
            BridgeCanonicalizer.canonicalRequest(
                request,
                BridgeRequestParams.Search(sessionToken, "q", 20),
                testCallerIdentity(),
                testServerIdentity(),
            )
        }
        // 同方法但参数不同：canonical 字节不同，原签名不再验证通过（不抛异常）。
        val originalCanonical = BridgeCanonicalizer.canonicalRequest(
            request,
            params,
            testCallerIdentity(),
            testServerIdentity(),
        )
        val alteredCanonical = BridgeCanonicalizer.canonicalRequest(
            request,
            BridgeRequestParams.GetEntrySecret(sessionToken, "entry-0002"),
            testCallerIdentity(),
            testServerIdentity(),
        )
        assertFalse(originalCanonical.contentEquals(alteredCanonical))
        assertFalse(MonicaBridgeIdentity.verify(alteredCanonical, request.signature, identity.publicKeyDer))
    }

    @Test
    fun `search request without search scope is rejected before signing`() {
        val error = assertThrows(MonicaBridgeException::class.java) {
            signer.createSignedRequest(
                MonicaBridgeContract.METHOD_SEARCH,
                sessionId,
                MonicaBridgeContract.SCOPE_REVEAL_SECRET,
                BridgeRequestParams.Search(sessionToken, "q", 20),
            )
        }
        assertEquals(MonicaBridgeError.INVALID_REQUEST, error.error)
    }

    @Test
    fun `input policy rejects empty or oversized query and invalid limits`() {
        assertEquals(MonicaBridgeError.QUERY_EMPTY, assertThrows(MonicaBridgeException::class.java) {
            MonicaBridgeInputPolicy.requireSearchQuery("   ")
        }.error)
        assertEquals(MonicaBridgeError.QUERY_TOO_LONG, assertThrows(MonicaBridgeException::class.java) {
            MonicaBridgeInputPolicy.requireSearchQuery("a".repeat(MonicaBridgeContract.MAX_QUERY_BYTES + 1))
        }.error)
        assertEquals(
            "a".repeat(MonicaBridgeContract.MAX_QUERY_BYTES),
            MonicaBridgeInputPolicy.requireSearchQuery("  " + "a".repeat(MonicaBridgeContract.MAX_QUERY_BYTES) + "  "),
        )
        assertEquals(MonicaBridgeError.INVALID_LIMIT, assertThrows(MonicaBridgeException::class.java) {
            MonicaBridgeInputPolicy.requireSearchLimit(0)
        }.error)
        assertEquals(MonicaBridgeError.INVALID_LIMIT, assertThrows(MonicaBridgeException::class.java) {
            MonicaBridgeInputPolicy.requireSearchLimit(MonicaBridgeContract.MAX_SEARCH_LIMIT + 1)
        }.error)
        assertEquals(1, MonicaBridgeInputPolicy.requireSearchLimit(1))
        assertEquals(MonicaBridgeContract.MAX_SEARCH_LIMIT, MonicaBridgeInputPolicy.requireSearchLimit(MonicaBridgeContract.MAX_SEARCH_LIMIT))
        assertEquals(MonicaBridgeError.INVALID_ENTRY_ID, assertThrows(MonicaBridgeException::class.java) {
            MonicaBridgeInputPolicy.requireEntryId("")
        }.error)
        assertEquals(MonicaBridgeError.INVALID_ENTRY_ID, assertThrows(MonicaBridgeException::class.java) {
            MonicaBridgeInputPolicy.requireEntryId("x".repeat(MonicaBridgeContract.MAX_ENTRY_ID_BYTES + 1))
        }.error)
    }

    @Test
    fun `valid success response verifies and context mismatch is rejected`() {
        val params = BridgeRequestParams.Search(sessionToken, "邮箱", 20)
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_SEARCH,
            sessionId,
            MonicaBridgeContract.SCOPE_ALL,
            params,
        )
        val entries = listOf(testEntry("entry-0001", "GitHub", "alice"))
        val payload = BridgeResponsePayload.Search(entries)
        val echo = BridgeResponseEcho.Search("邮箱", 20)
        val envelope = signedEnvelope(request, MonicaBridgeContract.METHOD_SEARCH, MonicaBridgeContract.STATUS_OK, payload, echo)
        signer.verifySuccessResponse(request, params, envelope, payload, server.serverKeyPair.public.encoded)

        val wrongContext = signedEnvelope(
            request,
            MonicaBridgeContract.METHOD_SEARCH,
            MonicaBridgeContract.STATUS_OK,
            payload,
            echo,
            requestIdOverride = "ffffffffffffffffffffffffffffffff",
        )
        assertEquals(MonicaBridgeError.INVALID_RESPONSE, assertThrows(MonicaBridgeException::class.java) {
            signer.verifySuccessResponse(request, params, wrongContext, payload, server.serverKeyPair.public.encoded)
        }.error)
    }

    @Test
    fun `tampered response payload or signature is rejected`() {
        val params = BridgeRequestParams.Search(sessionToken, "邮箱", 20)
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_SEARCH,
            sessionId,
            MonicaBridgeContract.SCOPE_ALL,
            params,
        )
        val payload = BridgeResponsePayload.Search(listOf(testEntry("entry-0001", "GitHub", "alice")))
        val echo = BridgeResponseEcho.Search("邮箱", 20)
        val envelope = signedEnvelope(request, MonicaBridgeContract.METHOD_SEARCH, MonicaBridgeContract.STATUS_OK, payload, echo)

        val tamperedPayload = BridgeResponsePayload.Search(listOf(testEntry("entry-0002", "Other", "bob")))
        assertEquals(MonicaBridgeError.INVALID_SIGNATURE, assertThrows(MonicaBridgeException::class.java) {
            signer.verifySuccessResponse(request, params, envelope, tamperedPayload, server.serverKeyPair.public.encoded)
        }.error)

        val tamperedEnvelope = SignedEnvelope().apply {
            status = envelope.status
            requestId = envelope.requestId
            method = envelope.method
            sessionId = envelope.sessionId
            scopeMask = envelope.scopeMask
            clientNonce = envelope.clientNonce
            responseNonce = envelope.responseNonce
            issuedAt = envelope.issuedAt
            serverSignature = envelope.serverSignature.copyOf().also {
                it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte()
            }
        }
        assertEquals(MonicaBridgeError.INVALID_SIGNATURE, assertThrows(MonicaBridgeException::class.java) {
            signer.verifySuccessResponse(request, params, tamperedEnvelope, payload, server.serverKeyPair.public.encoded)
        }.error)
    }

    @Test
    fun `stale response timestamp is rejected`() {
        val params = BridgeRequestParams.Search(sessionToken, "邮箱", 20)
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_SEARCH,
            sessionId,
            MonicaBridgeContract.SCOPE_ALL,
            params,
        )
        val payload = BridgeResponsePayload.Search(emptyList())
        val echo = BridgeResponseEcho.Search("邮箱", 20)
        val stale = signedEnvelope(
            request,
            MonicaBridgeContract.METHOD_SEARCH,
            MonicaBridgeContract.STATUS_OK,
            payload,
            echo,
            issuedAt = clock.now() - MonicaBridgeContract.CLOCK_SKEW_TOLERANCE_MS - 1L,
        )
        assertEquals(MonicaBridgeError.EXPIRED, assertThrows(MonicaBridgeException::class.java) {
            signer.verifySuccessResponse(request, params, stale, payload, server.serverKeyPair.public.encoded)
        }.error)
    }

    @Test
    fun `full-context error verifies and empty-context form2 error is rejected as unbound invalid response`() {
        val params = BridgeRequestParams.Search(sessionToken, "邮箱", 20)
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_SEARCH,
            sessionId,
            MonicaBridgeContract.SCOPE_ALL,
            params,
        )
        val echo = BridgeResponseEcho.Search("邮箱", 20)
        val parseable = signedEnvelope(
            request,
            MonicaBridgeContract.METHOD_SEARCH,
            MonicaBridgeContract.STATUS_RATE_LIMITED,
            BridgeResponsePayload.Error(MonicaBridgeContract.STATUS_RATE_LIMITED),
            echo,
        )
        signer.verifyErrorResponse(request, params, parseable, server.serverKeyPair.public.encoded)

        val unparseable = signedEnvelope(
            request = null,
            method = MonicaBridgeContract.METHOD_SEARCH,
            status = MonicaBridgeContract.STATUS_RATE_LIMITED,
            payload = BridgeResponsePayload.Error(MonicaBridgeContract.STATUS_RATE_LIMITED),
            echo = BridgeResponseEcho.None,
            emptyContext = true,
        )
        val unbound = try {
            signer.verifyErrorResponse(request, params, unparseable, server.serverKeyPair.public.encoded)
            null
        } catch (e: MonicaBridgeException) {
            e
        }
        assertTrue(unbound != null)
        assertEquals(MonicaBridgeError.INVALID_RESPONSE, unbound!!.error)
        assertTrue(unbound!!.unboundResponse)

        val invalidShape = assertThrows(IllegalArgumentException::class.java) {
            signedEnvelope(
                request = null,
                method = MonicaBridgeContract.METHOD_SEARCH,
                status = MonicaBridgeContract.STATUS_RATE_LIMITED,
                payload = BridgeResponsePayload.Error(MonicaBridgeContract.STATUS_RATE_LIMITED),
                echo = echo,
                emptyContext = true,
            )
        }
        assertTrue(invalidShape.message?.isNotEmpty() == true)
    }

    @Test
    fun `error response with tampered status is rejected`() {
        val params = BridgeRequestParams.Search(sessionToken, "邮箱", 20)
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_SEARCH,
            sessionId,
            MonicaBridgeContract.SCOPE_ALL,
            params,
        )
        val echo = BridgeResponseEcho.Search("邮箱", 20)
        val envelope = signedEnvelope(
            request,
            MonicaBridgeContract.METHOD_SEARCH,
            MonicaBridgeContract.STATUS_RATE_LIMITED,
            BridgeResponsePayload.Error(MonicaBridgeContract.STATUS_RATE_LIMITED),
            echo,
        )
        envelope.status = MonicaBridgeContract.STATUS_DENIED
        try {
            signer.verifyErrorResponse(request, params, envelope, server.serverKeyPair.public.encoded)
            fail("expected signature verification failure")
        } catch (e: MonicaBridgeException) {
            assertTrue(
                e.error == MonicaBridgeError.INVALID_SIGNATURE ||
                    e.error == MonicaBridgeError.INVALID_RESPONSE
            )
        }
    }

    @Test
    fun `auth token input can be shaped but method binding still enforced`() {
        val params = BridgeRequestParams.GetAuthorizationState(authToken)
        val request = signer.createSignedRequest(
            MonicaBridgeContract.METHOD_GET_AUTHORIZATION_STATE,
            "fedcba9876543210fedcba9876543210",
            MonicaBridgeContract.SCOPE_ALL,
            params,
        )
        assertEquals(MonicaBridgeContract.METHOD_GET_AUTHORIZATION_STATE, request.method)
        val canonical = BridgeCanonicalizer.canonicalRequest(
            request,
            params,
            testCallerIdentity(),
            testServerIdentity(),
        )
        assertFalse(canonical.isEmpty())
        assertTrue(MonicaBridgeIdentity.verify(canonical, request.signature, identity.publicKeyDer))
    }
}
