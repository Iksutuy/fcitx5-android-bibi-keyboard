/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.CapabilitiesResult
import dev.monicabridge.api.MonicaBridgeContract
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * `MonicaBridgeClient` 的策略测试（纯 JVM + fake transport）。
 *
 * 覆盖：协议版本、超时、权限拒绝、错误映射、查询/limit/entryId 校验、响应验签/上下文校验、
 * 一次性 authToken、会话 TTL/清理、closeAuthorization、probe、配对公钥变化与 bind 失败映射。
 * 测试不访问 Android Binder；真实 bindService/Keystore/PackageManager 路径由云端编译与设备验收覆盖。
 */
class MonicaBridgeClientPolicyTest {

    /** 测试时钟。 */
    private lateinit var clock: FakeClock

    /** fake Monica 服务端。 */
    private lateinit var server: FakeMonicaServer

    /** 客户端配对存储。 */
    private lateinit var pairingStore: MonicaBridgePairingStore

    /** 客户端软件身份。 */
    private lateinit var identity: MonicaBridgeIdentity

    /** 传输工厂（统计 open/close）。 */
    private lateinit var factory: FakeTransportFactory

    /** 测试执行器。 */
    private lateinit var executor: ExecutorService

    /** 被测客户端。 */
    private lateinit var client: MonicaBridgeClient

    /** 每个测试重建时钟、服务端、身份、工厂与客户端；调用超时缩短以测试超时路径。 */
    @Before
    fun setUp() {
        clock = FakeClock()
        server = FakeMonicaServer(clock)
        pairingStore = MonicaBridgePairingStore(InMemoryPairingStorage())
        identity = MonicaBridgeIdentity(keyStore = SoftwareIdentityKeyStore())
        val endpoints = MonicaBridgeEndpoints(testCallerIdentity(), testServerIdentity())
        factory = FakeTransportFactory(MonicaBridgeOpenedTransport(server, endpoints))
        executor = Executors.newCachedThreadPool()
        client = MonicaBridgeClient(
            transportFactory = factory,
            identity = identity,
            pairingStore = pairingStore,
            callTimeoutMs = 250L,
            connectTimeoutMs = 500L,
            executor = executor,
            nowMs = clock::now,
        )
        MonicaBridgeSession.resetForTest(clock::now)
    }

    /** 关闭客户端与执行器并重置共享 session，防止跨测试泄漏。 */
    @After
    fun tearDown() {
        client.close()
        executor.shutdownNow()
        MonicaBridgeSession.resetForTest()
    }

    /** 断言协程块抛出指定错误。 */
    private fun assertError(expected: MonicaBridgeError, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("expected MonicaBridgeException($expected)")
        } catch (e: MonicaBridgeException) {
            assertEquals(expected, e.error)
        }
    }

    /** 完成连接 + 申请授权 + 兑换会话；返回授权快照。 */
    private suspend fun connectAndAuthorize(): MonicaBridgeAuthorization {
        client.connect()
        val authorization = client.beginAuthorization()
        client.exchangeAuthorization()
        return authorization
    }

    /** 在可能已清会话的连接上重新完成授权；用于错误后恢复会话。 */
    private suspend fun authorizeAgain() {
        client.beginAuthorization()
        client.exchangeAuthorization()
    }

    @Test
    fun `connect negotiates version capabilities and handshake`() {
        runBlocking {
            val info = client.connect()
            assertEquals(MonicaBridgeContract.PROTOCOL_VERSION, info.protocolVersion)
            assertTrue(info.bridgeEnabled)
            assertTrue(info.entryTypes.contains(MonicaBridgeContract.ENTRY_TYPE_PASSWORD))
            assertEquals(1, server.beginHandshakeCalls)
            assertEquals(1, server.confirmHandshakeCalls)
            assertEquals(1, factory.openCalls)
            assertTrue(pairingStore.hasPairing())
            assertEquals(server.currentHandshakeIdForTest(), MonicaBridgeSession.handshakeId())
            assertEquals(64, requireNotNull(pairingStore.serverFingerprintHex()).length)
        }
    }

    @Test
    fun `protocol version mismatch fails closed`() {
        server.fakeProtocolVersion = MonicaBridgeContract.PROTOCOL_VERSION + 1
        assertError(MonicaBridgeError.PROTOCOL_UNSUPPORTED) { client.connect() }
        assertTrue(factory.closeCalls >= 1)
        assertFalse(pairingStore.hasPairing())
        assertNull(MonicaBridgeSession.handshakeId())
    }

    @Test
    fun `allowlist security exception maps to denied`() {
        server.throwOnProtocolVersion = SecurityException("caller not allowed")
        assertError(MonicaBridgeError.DENIED) { client.connect() }
        assertTrue(factory.closeCalls >= 1)
        assertNull(MonicaBridgeSession.handshakeId())
    }

    @Test
    fun `capability errors and malformed fields are rejected`() {
        server.fakeCapabilities = CapabilitiesResult().apply {
            status = MonicaBridgeContract.STATUS_BRIDGE_DISABLED
            bridgeEnabled = false
            protocolVersion = 0
            entryTypes = IntArray(0)
        }
        assertError(MonicaBridgeError.BRIDGE_DISABLED) { client.connect() }

        server.fakeCapabilities = CapabilitiesResult().apply {
            status = MonicaBridgeContract.STATUS_DENIED
            bridgeEnabled = true
            protocolVersion = MonicaBridgeContract.PROTOCOL_VERSION
            entryTypes = intArrayOf(MonicaBridgeContract.ENTRY_TYPE_PASSWORD)
        }
        assertError(MonicaBridgeError.DENIED) { client.connect() }

        server.fakeCapabilities = CapabilitiesResult().apply {
            status = MonicaBridgeContract.STATUS_OK
            bridgeEnabled = true
            protocolVersion = MonicaBridgeContract.PROTOCOL_VERSION
            entryTypes = intArrayOf(MonicaBridgeContract.ENTRY_TYPE_PASSWORD, MonicaBridgeContract.ENTRY_TYPE_PASSWORD)
        }
        assertError(MonicaBridgeError.INVALID_RESPONSE) { client.connect() }

        server.fakeCapabilities = CapabilitiesResult().apply {
            status = MonicaBridgeContract.STATUS_OK
            bridgeEnabled = true
            protocolVersion = MonicaBridgeContract.PROTOCOL_VERSION
            entryTypes = intArrayOf()
        }
        assertError(MonicaBridgeError.UNSUPPORTED_ENTRY_TYPE) { client.connect() }
    }

    @Test
    fun `call timeout aborts and closes transport`() {
        runBlocking { client.connect() }
        server.delayMs = 1_000L
        val closeBefore = factory.closeCalls
        assertError(MonicaBridgeError.TIMEOUT) {
            client.beginAuthorization()
        }
        assertTrue(factory.closeCalls > closeBefore)
        assertNull(MonicaBridgeSession.authorization())
    }

    @Test
    fun `bind timeout aborts and closes factory`() {
        val slowFactory = object : MonicaBridgeTransportFactory {
            var closeCalls = 0
            override fun open(): MonicaBridgeOpenedTransport {
                Thread.sleep(1_000L)
                return MonicaBridgeOpenedTransport(
                    server,
                    MonicaBridgeEndpoints(testCallerIdentity(), testServerIdentity()),
                )
            }

            override fun close() {
                closeCalls += 1
            }
        }
        val slowExecutor = Executors.newCachedThreadPool()
        val slowClient = MonicaBridgeClient(
            transportFactory = slowFactory,
            identity = identity,
            pairingStore = pairingStore,
            callTimeoutMs = 250L,
            connectTimeoutMs = 80L,
            executor = slowExecutor,
            nowMs = clock::now,
        )
        try {
            runBlocking {
                try {
                    slowClient.connect()
                    fail("expected timeout")
                } catch (e: MonicaBridgeException) {
                    assertEquals(MonicaBridgeError.TIMEOUT, e.error)
                }
            }
            assertTrue(slowFactory.closeCalls >= 1)
        } finally {
            slowClient.close()
            slowExecutor.shutdownNow()
        }
    }

    @Test
    fun `bind failure propagates trust error`() {
        val failingFactory = object : MonicaBridgeTransportFactory {
            override fun open(): MonicaBridgeOpenedTransport {
                throw MonicaBridgeException(MonicaBridgeError.SIGNER_MISMATCH)
            }

            override fun close() = Unit
        }
        val failingExecutor = Executors.newCachedThreadPool()
        val failingClient = MonicaBridgeClient(
            transportFactory = failingFactory,
            identity = identity,
            pairingStore = pairingStore,
            callTimeoutMs = 250L,
            connectTimeoutMs = 250L,
            executor = failingExecutor,
            nowMs = clock::now,
        )
        try {
            runBlocking {
                try {
                    failingClient.connect()
                    fail("expected signer mismatch")
                } catch (e: MonicaBridgeException) {
                    assertEquals(MonicaBridgeError.SIGNER_MISMATCH, e.error)
                }
            }
        } finally {
            failingClient.close()
            failingExecutor.shutdownNow()
        }
    }

    @Test
    fun `authorization denied maps to error and keeps no token`() {
        runBlocking { client.connect() }
        server.forceAuthStatus = MonicaBridgeContract.STATUS_DENIED
        assertError(MonicaBridgeError.DENIED) { client.beginAuthorization() }
        assertNull(MonicaBridgeSession.authorization())
        assertNull(MonicaBridgeSession.session())
    }

    @Test
    fun `authorization search and secret round trip`() {
        runBlocking {
            connectAndAuthorize()
            assertNull(MonicaBridgeSession.authorization())
            assertTrue(MonicaBridgeSession.session() != null)
            assertEquals(1, server.getAuthorizationStateCalls)

            val entries = client.search("git", 20)
            assertEquals(1, entries.size)
            assertEquals("entry-0001", entries.first().id)
            assertEquals("GitHub", entries.first().title)
            assertEquals("git", server.lastSearchQuery)
            assertEquals(20, server.lastSearchLimit)
            assertEquals(1, server.searchCalls)

            val secret = client.getEntrySecret("entry-0001")
            assertEquals(server.secretValue, secret)
            assertEquals("entry-0001", server.lastSecretEntryId)
            assertEquals(1, server.getEntrySecretCalls)
            assertTrue(MonicaBridgeSession.session() != null)
        }
    }

    @Test
    fun `reauthentication performs fresh handshake after exchange invalidates prior one`() {
        runBlocking {
            connectAndAuthorize()
            val handshakeBefore = server.beginHandshakeCalls
            val confirmBefore = server.confirmHandshakeCalls
            authorizeAgain()
            assertEquals(handshakeBefore + 1, server.beginHandshakeCalls)
            assertEquals(confirmBefore + 1, server.confirmHandshakeCalls)
            assertEquals(2, server.getAuthorizationStateCalls)
            assertTrue(MonicaBridgeSession.session() != null)
        }
    }

    @Test
    fun `auth token can only be exchanged once`() {
        runBlocking {
            client.connect()
            client.beginAuthorization()
            client.exchangeAuthorization()
            assertEquals(1, server.getAuthorizationStateCalls)
            assertError(MonicaBridgeError.AUTH_EXPIRED) {
                client.exchangeAuthorization()
            }
            assertEquals(1, server.getAuthorizationStateCalls)
            assertNull(MonicaBridgeSession.authorization())
        }
    }

    @Test
    fun `query limit and entry id validation happen before transport calls`() {
        runBlocking {
            connectAndAuthorize()
            val searchBefore = server.searchCalls
            assertError(MonicaBridgeError.QUERY_EMPTY) { client.search("   ", 20) }
            assertError(MonicaBridgeError.QUERY_TOO_LONG) {
                client.search("a".repeat(MonicaBridgeContract.MAX_QUERY_BYTES + 1), 20)
            }
            assertError(MonicaBridgeError.INVALID_LIMIT) { client.search("git", 0) }
            assertError(MonicaBridgeError.INVALID_LIMIT) {
                client.search("git", MonicaBridgeContract.MAX_SEARCH_LIMIT + 1)
            }
            assertError(MonicaBridgeError.INVALID_ENTRY_ID) { client.getEntrySecret("") }
            assertEquals(searchBefore, server.searchCalls)
            assertEquals(0, server.getEntrySecretCalls)
        }
    }

    @Test
    fun `session expiry is detected locally`() {
        runBlocking {
            connectAndAuthorize()
            clock.advance(MonicaBridgeContract.SESSION_TTL_MS + 1L)
            assertNull(MonicaBridgeSession.session())
            assertError(MonicaBridgeError.SESSION_EXPIRED) { client.search("git", 20) }
            assertEquals(0, server.searchCalls)
        }
    }

    @Test
    fun `terminal search errors clear session while transient errors keep it`() {
        runBlocking {
            connectAndAuthorize()
            server.forceSearchStatus = MonicaBridgeContract.STATUS_RATE_LIMITED
            assertError(MonicaBridgeError.RATE_LIMITED) { client.search("git", 20) }
            assertTrue(MonicaBridgeSession.session() != null)

            server.forceSearchStatus = MonicaBridgeContract.STATUS_UNLOCKED_NEEDED
            assertError(MonicaBridgeError.UNLOCKED_NEEDED) { client.search("git", 20) }
            assertTrue(MonicaBridgeSession.session() != null)

            server.forceSearchStatus = MonicaBridgeContract.STATUS_AUTH_REQUIRED
            assertError(MonicaBridgeError.AUTH_REQUIRED) { client.search("git", 20) }
            assertNull(MonicaBridgeSession.session())
            assertNull(MonicaBridgeSession.handshakeId())
        }
    }

    @Test
    fun `pairing required search error clears session`() {
        runBlocking {
            connectAndAuthorize()
            server.forceSearchStatus = MonicaBridgeContract.STATUS_PAIRING_REQUIRED
            assertError(MonicaBridgeError.PAIRING_REQUIRED) { client.search("git", 20) }
            assertNull(MonicaBridgeSession.session())
        }
    }

    @Test
    fun `tampered secret response is rejected and session cleared`() {
        runBlocking {
            connectAndAuthorize()
            server.tamperResponseSignature = true
            assertError(MonicaBridgeError.INVALID_SIGNATURE) { client.getEntrySecret("entry-0001") }
            assertNull(MonicaBridgeSession.session())
            assertFalse(MonicaBridgeSession.hasPendingSecret())
            val errorText = try {
                client.getEntrySecret("entry-0001")
                ""
            } catch (e: MonicaBridgeException) {
                e.toString()
            }
            assertFalse(errorText.contains(server.secretValue))
            assertFalse(errorText.contains("entry-0001"))
            assertFalse(errorText.contains("mib1."))
        }
    }

    @Test
    fun `tampered search response is rejected session cleared and transport closed`() {
        runBlocking {
            connectAndAuthorize()
            val closeBefore = factory.closeCalls
            server.tamperResponseSignature = true
            assertError(MonicaBridgeError.INVALID_SIGNATURE) { client.search("git", 20) }
            assertNull(MonicaBridgeSession.session())
            assertTrue(factory.closeCalls > closeBefore)
        }
    }

    @Test
    fun `response context mismatch is rejected results discarded and transport closed`() {
        runBlocking {
            connectAndAuthorize()
            val closeBefore = factory.closeCalls
            server.wrongResponseRequestId = true
            assertError(MonicaBridgeError.INVALID_RESPONSE) { client.search("git", 20) }
            assertNull(MonicaBridgeSession.session())
            assertTrue(factory.closeCalls > closeBefore)
        }
    }

    @Test
    fun `empty-context form2 error is unbound invalid response and does not change session or transport`() {
        runBlocking {
            connectAndAuthorize()
            val session = MonicaBridgeSession.session()
            assertTrue(session != null)
            val closeBefore = factory.closeCalls
            server.emptyContextErrors = true
            server.forceSearchStatus = MonicaBridgeContract.STATUS_AUTH_REQUIRED
            val error = try {
                client.search("git", 20)
                fail("expected unbound form-2 error")
                null
            } catch (e: MonicaBridgeException) {
                e
            }
            assertTrue(error != null)
            assertEquals(MonicaBridgeError.INVALID_RESPONSE, error!!.error)
            assertTrue(error!!.unboundResponse)
            assertEquals(session, MonicaBridgeSession.session())
            assertEquals(closeBefore, factory.closeCalls)

            // 未知状态同样不得按 status 清理状态或映射具体错误。
            server.forceSearchStatus = 99
            val unknownStatus = try {
                client.search("git", 20)
                fail("expected unbound unknown-status error")
                null
            } catch (e: MonicaBridgeException) {
                e
            }
            assertTrue(unknownStatus != null)
            assertEquals(MonicaBridgeError.INVALID_RESPONSE, unknownStatus!!.error)
            assertTrue(unknownStatus!!.unboundResponse)
            assertEquals(session, MonicaBridgeSession.session())
            assertEquals(closeBefore, factory.closeCalls)

            server.emptyContextErrors = false
            server.forceSearchStatus = null
            assertEquals(1, client.search("git", 20).size)
        }
    }

    @Test
    fun `service died error clears session and closes transport`() {
        runBlocking {
            connectAndAuthorize()
            val closeBefore = factory.closeCalls
            server.throwOnSearch = MonicaBridgeException(MonicaBridgeError.SERVICE_DIED)
            assertError(MonicaBridgeError.SERVICE_DIED) { client.search("git", 20) }
            assertTrue(factory.closeCalls > closeBefore)
            assertNull(MonicaBridgeSession.session())
        }
    }

    @Test
    fun `search call timeout clears session and closes transport`() {
        runBlocking {
            connectAndAuthorize()
            server.delayMs = 1_000L
            val closeBefore = factory.closeCalls
            assertError(MonicaBridgeError.TIMEOUT) { client.search("git", 20) }
            assertTrue(factory.closeCalls > closeBefore)
            assertNull(MonicaBridgeSession.session())
        }
    }

    @Test
    fun `scope not granted is rejected locally`() {
        runBlocking {
            server.grantedScopeMask = MonicaBridgeContract.SCOPE_SEARCH
            client.connect()
            client.beginAuthorization()
            client.exchangeAuthorization()
            val session = MonicaBridgeSession.session()
            assertEquals(MonicaBridgeContract.SCOPE_SEARCH, session?.scopeMask)
            assertError(MonicaBridgeError.SCOPE_NOT_GRANTED) { client.getEntrySecret("entry-0001") }
            assertEquals(0, server.getEntrySecretCalls)
        }
    }

    @Test
    fun `server key change blocks connect until pairing reset`() {
        runBlocking {
            client.probe()
            assertTrue(pairingStore.hasPairing())
            pairingStore.clearAll()
            assertTrue(pairingStore.recordAfterHandshake("b".repeat(64), "c".repeat(64), clock.now()))
            assertError(MonicaBridgeError.SERVER_KEY_CHANGED) { client.connect() }
            assertNull(MonicaBridgeSession.handshakeId())
            pairingStore.clearAll()
            val info = client.connect()
            assertEquals(MonicaBridgeContract.PROTOCOL_VERSION, info.protocolVersion)
            assertTrue(pairingStore.hasPairing())
        }
    }

    @Test
    fun `close authorization clears session and is best effort on error`() {
        runBlocking {
            connectAndAuthorize()
            client.closeAuthorization()
            assertEquals(1, server.closeAuthorizationCalls)
            assertEquals(MonicaBridgeContract.STATUS_OK, server.closeResultStatus ?: -1)
            assertNull(MonicaBridgeSession.session())
            assertNull(MonicaBridgeSession.handshakeId())

            authorizeAgain()
            server.forceCloseStatus = MonicaBridgeContract.STATUS_DENIED
            client.closeAuthorization()
            assertEquals(2, server.closeAuthorizationCalls)
            assertNull(MonicaBridgeSession.session())
            assertNull(MonicaBridgeSession.handshakeId())
        }
    }

    @Test
    fun `probe connects closes transport and records pairing without authorization`() {
        runBlocking {
            val info = client.probe()
            assertEquals(MonicaBridgeContract.PROTOCOL_VERSION, info.protocolVersion)
            assertEquals(1, server.beginHandshakeCalls)
            assertEquals(0, server.requestAuthorizationCalls)
            assertEquals(0, server.getAuthorizationStateCalls)
            assertTrue(pairingStore.hasPairing())
            assertTrue(factory.closeCalls >= 1)
            assertNull(MonicaBridgeSession.session())
            assertNull(MonicaBridgeSession.authorization())
            assertNull(MonicaBridgeSession.handshakeId())
        }
    }
}
