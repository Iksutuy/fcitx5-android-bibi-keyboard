/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.MonicaBridgeContract
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 进程内 `MonicaBridgeSession` 状态与 TTL 测试。
 *
 * 覆盖：握手/authToken/sessionToken 生命周期与过期、authToken 兑换后清除、pending secret 一次性/
 * TTL/空密码、clearTokens 与 clearAll 的边界（handoff 期间保留 pending）、时钟回拨 fail-closed、
 * token/secret 不出现在 toString。纯 JVM；不持久化、不访问 Android。
 */
class MonicaBridgeSessionTest {

    /** 测试时钟。 */
    private lateinit var clock: FakeClock

    /** 合法 32 位小写十六进制 handshakeId。 */
    private val handshakeId = "fedcba9876543210fedcba9876543210"

    /** 合法 64 位小写十六进制服务端身份公钥指纹。 */
    private val serverFingerprint = "a".repeat(64)

    /** 形状合法的测试 authToken。 */
    private val authToken = "mib1.auth." + "A".repeat(MonicaBridgeContract.TOKEN_BODY_LENGTH)

    /** 形状合法的测试 sessionToken。 */
    private val sessionToken = "mib1.session." + "B".repeat(MonicaBridgeContract.TOKEN_BODY_LENGTH)

    /** 每个测试重置共享 session 与时钟。 */
    @Before
    fun setUp() {
        clock = FakeClock()
        MonicaBridgeSession.resetForTest(clock::now)
    }

    /** 结束后清空共享状态，避免影响其他测试类。 */
    @After
    fun tearDown() {
        MonicaBridgeSession.resetForTest()
    }

    /** 构造测试用授权快照。 */
    private fun authorization(scope: Int = MonicaBridgeContract.SCOPE_ALL): MonicaBridgeAuthorization =
        MonicaBridgeAuthorization(
            authToken = authToken,
            action = MonicaBridgeContract.ACTION_AUTHORIZE,
            componentPackage = TEST_SERVER_PACKAGE,
            componentClass = MonicaBridgeContract.AUTH_ACTIVITY_CLASS,
            expiresAtMs = clock.now() + MonicaBridgeContract.AUTH_TOKEN_TTL_MS,
            grantedScopeMask = scope,
        )

    /** 构造测试用会话快照。 */
    private fun snapshot(scope: Int = MonicaBridgeContract.SCOPE_ALL): MonicaBridgeSessionSnapshot =
        MonicaBridgeSessionSnapshot(
            sessionId = "00112233445566778899aabbccddeeff",
            sessionToken = sessionToken,
            scopeMask = scope,
            issuedAtMs = clock.now(),
            expiresAtMs = clock.now() + MonicaBridgeContract.SESSION_TTL_MS,
        )

    @Test
    fun `handshake state expires at ttl`() {
        MonicaBridgeSession.setHandshake(
            handshakeId = handshakeId,
            serverPublicKeyFingerprint = serverFingerprint,
            issuedAtMs = clock.now(),
            expiresAtMs = clock.now() + MonicaBridgeContract.HANDSHAKE_TTL_MS,
        )
        assertEquals(handshakeId, MonicaBridgeSession.handshakeId())
        assertEquals(serverFingerprint, MonicaBridgeSession.handshakeServerFingerprint())
        clock.advance(MonicaBridgeContract.HANDSHAKE_TTL_MS - 1L)
        assertEquals(handshakeId, MonicaBridgeSession.handshakeId())
        clock.advance(1L)
        assertNull(MonicaBridgeSession.handshakeId())
        assertNull(MonicaBridgeSession.handshakeServerFingerprint())
    }

    @Test
    fun `authorization token expires and clears`() {
        MonicaBridgeSession.beginAuthorization(authorization())
        val pendingAuth = MonicaBridgeSession.authorization()
        assertTrue(pendingAuth != null)
        assertEquals(authToken, pendingAuth?.authToken)
        clock.advance(MonicaBridgeContract.AUTH_TOKEN_TTL_MS - 1L)
        assertTrue(MonicaBridgeSession.authorization() != null)
        clock.advance(1L)
        assertNull(MonicaBridgeSession.authorization())
        assertNull(MonicaBridgeSession.authorization())
    }

    @Test
    fun `installing session clears consumed auth token`() {
        MonicaBridgeSession.beginAuthorization(authorization())
        MonicaBridgeSession.installSession(snapshot())
        assertNull(MonicaBridgeSession.authorization())
        val session = MonicaBridgeSession.session()
        assertTrue(session != null)
        assertEquals("00112233445566778899aabbccddeeff", session?.sessionId)
        assertEquals(sessionToken, session?.sessionToken)
        assertEquals(MonicaBridgeContract.SCOPE_ALL, session?.scopeMask)
    }

    @Test
    fun `session expires at ttl`() {
        MonicaBridgeSession.installSession(snapshot())
        clock.advance(MonicaBridgeContract.SESSION_TTL_MS - 1L)
        assertTrue(MonicaBridgeSession.session() != null)
        clock.advance(1L)
        assertNull(MonicaBridgeSession.session())
    }

    @Test
    fun `expired auth token does not get installed into session`() {
        val expired = authorization().copy(expiresAtMs = clock.now() - 1L)
        MonicaBridgeSession.beginAuthorization(expired)
        assertNull(MonicaBridgeSession.authorization())
    }

    @Test
    fun `pending secret is one shot and allows empty password`() {
        MonicaBridgeSession.offerPendingSecret("", "Empty password", "entry-1")
        val first = MonicaBridgeSession.peekPendingSecret()
        assertTrue(first != null)
        assertEquals("", first?.secret)
        assertTrue(MonicaBridgeSession.hasPendingSecret())
        assertEquals("", MonicaBridgeSession.consumePendingSecret()?.secret)
        assertNull(MonicaBridgeSession.peekPendingSecret())
        assertNull(MonicaBridgeSession.consumePendingSecret())
        assertFalse(MonicaBridgeSession.hasPendingSecret())
    }

    @Test
    fun `pending secret expires and replaces previous`() {
        MonicaBridgeSession.offerPendingSecret("first", "First", "entry-1")
        MonicaBridgeSession.offerPendingSecret("second", "Second", "entry-2")
        assertEquals("second", MonicaBridgeSession.consumePendingSecret()?.secret)
        MonicaBridgeSession.offerPendingSecret("third", "Third", "entry-3")
        clock.advance(MonicaBridgeSession.DEFAULT_PENDING_TTL_MS - 1L)
        assertTrue(MonicaBridgeSession.hasPendingSecret())
        clock.advance(1L)
        assertNull(MonicaBridgeSession.peekPendingSecret())
        assertNull(MonicaBridgeSession.consumePendingSecret())
    }

    @Test
    fun `clock rollback is fail closed for pending secret and session`() {
        MonicaBridgeSession.offerPendingSecret("secret", "Title", "entry-1")
        MonicaBridgeSession.installSession(snapshot())
        clock.nowMs -= 1L
        assertNull(MonicaBridgeSession.peekPendingSecret())
        assertNull(MonicaBridgeSession.session())
    }

    @Test
    fun `clear tokens keeps pending secret for handoff but clear all removes it`() {
        MonicaBridgeSession.installSession(snapshot())
        MonicaBridgeSession.offerPendingSecret("secret", "Title", "entry-1")
        MonicaBridgeSession.clearTokens()
        assertNull(MonicaBridgeSession.session())
        assertTrue(MonicaBridgeSession.hasPendingSecret())
        assertEquals("secret", MonicaBridgeSession.peekPendingSecret()?.secret)
        MonicaBridgeSession.clearAll()
        assertNull(MonicaBridgeSession.peekPendingSecret())
        assertNull(MonicaBridgeSession.session())
        assertNull(MonicaBridgeSession.authorization())
        assertNull(MonicaBridgeSession.handshakeId())
    }

    @Test
    fun `external authorization lock preserves handshake and auth token only while active`() {
        MonicaBridgeSession.setHandshake(
            handshakeId = handshakeId,
            serverPublicKeyFingerprint = serverFingerprint,
            issuedAtMs = clock.now(),
            expiresAtMs = clock.now() + MonicaBridgeContract.HANDSHAKE_TTL_MS,
        )
        MonicaBridgeSession.beginAuthorization(authorization())
        MonicaBridgeSession.offerPendingSecret("secret", "Title", "entry-1")
        assertFalse(MonicaBridgeSession.isExternalAuthorizationActive())
        MonicaBridgeSession.beginExternalAuthorization()
        assertTrue(MonicaBridgeSession.isExternalAuthorizationActive())
        MonicaBridgeSession.clearForExternalActivityLock()
        assertEquals(handshakeId, MonicaBridgeSession.handshakeId())
        assertTrue(MonicaBridgeSession.authorization() != null)
        assertNull(MonicaBridgeSession.peekPendingSecret())

        MonicaBridgeSession.endExternalAuthorization()
        assertFalse(MonicaBridgeSession.isExternalAuthorizationActive())
        MonicaBridgeSession.clearForExternalActivityLock()
        assertNull(MonicaBridgeSession.handshakeId())
        assertNull(MonicaBridgeSession.authorization())
    }

    @Test
    fun `clearAll resets external authorization flag`() {
        MonicaBridgeSession.beginExternalAuthorization()
        MonicaBridgeSession.clearAll()
        assertFalse(MonicaBridgeSession.isExternalAuthorizationActive())
        MonicaBridgeSession.setHandshake(
            handshakeId = handshakeId,
            serverPublicKeyFingerprint = serverFingerprint,
            issuedAtMs = clock.now(),
            expiresAtMs = clock.now() + MonicaBridgeContract.HANDSHAKE_TTL_MS,
        )
        MonicaBridgeSession.beginAuthorization(authorization())
        // clearAll 必须已经结束外部授权期：随后的普通锁事件必须清空新 token。
        MonicaBridgeSession.clearForExternalActivityLock()
        assertNull(MonicaBridgeSession.handshakeId())
        assertNull(MonicaBridgeSession.authorization())
    }

    @Test
    fun `sensitive values are redacted from toString`() {
        val authorization = authorization()
        val snapshot = snapshot()
        val pending = MonicaBridgePendingSecret(
            secret = "super-secret-password",
            title = "Private title",
            entryId = "entry-secret-id",
            issuedAtMs = clock.now(),
            expiresAtMs = clock.now() + 30_000L,
        )
        assertFalse(authorization.toString().contains(authToken))
        assertFalse(snapshot.toString().contains(sessionToken))
        assertFalse(pending.toString().contains("super-secret-password"))
        assertFalse(pending.toString().contains("Private title"))
        assertFalse(pending.toString().contains("entry-secret-id"))
        val entry = MonicaBridgeEntrySummary(
            id = "entry-secret-id",
            title = "Private title",
            username = "alice",
            website = null,
            appName = null,
            sourceLabel = null,
        )
        assertFalse(entry.toString().contains("entry-secret-id"))
        assertFalse(entry.toString().contains("Private title"))
    }
}
