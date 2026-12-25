/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.ClientHandshake
import dev.monicabridge.api.HandshakeRequest
import dev.monicabridge.api.HandshakeResult
import dev.monicabridge.api.MonicaBridgeContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * `MonicaBridgeHandshake`/`MonicaBridgeSigner` 的纯 JVM 握手测试。
 *
 * fake transport 使用相同 canonicalizer 与软件 ECDSA 密钥签名/验签，覆盖双向握手成功、服务端
 * 签名错误、TLS 不可用场景之外的协议失败（确认失败、过期/时钟偏差、服务端身份公钥变化）、
 * 配对只在验证通过后记录、nonce 一次性。真实 Keystore/Binder/时钟同步由设备验收覆盖。
 */
class MonicaBridgeHandshakeTest {

    /** 测试时钟。 */
    private lateinit var clock: FakeClock

    /** fake Monica 服务端传输。 */
    private lateinit var server: FakeMonicaServer

    /** 内存配对存储。 */
    private lateinit var pairingStorage: InMemoryPairingStorage

    /** 客户端配对存储。 */
    private lateinit var pairing: MonicaBridgePairingStore

    /** 客户端软件身份。 */
    private lateinit var identity: MonicaBridgeIdentity

    /** 客户端签名器。 */
    private lateinit var signer: MonicaBridgeSigner

    /** 被测握手流程。 */
    private lateinit var handshake: MonicaBridgeHandshake

    /** 每个测试重建时钟、服务端、身份与配对存储，避免状态泄漏。 */
    @Before
    fun setUp() {
        clock = FakeClock()
        server = FakeMonicaServer(clock)
        pairingStorage = InMemoryPairingStorage()
        pairing = MonicaBridgePairingStore(pairingStorage)
        identity = MonicaBridgeIdentity(keyStore = SoftwareIdentityKeyStore())
        signer = MonicaBridgeSigner(
            identity = identity,
            caller = testCallerIdentity(),
            server = testServerIdentity(),
            nowMs = clock::now,
        )
        handshake = MonicaBridgeHandshake(
            signer = signer,
            pairingStore = pairing,
            nowMs = clock::now,
        )
    }

    /** 构造固定签名的断言辅助：期望错误码。 */
    private fun assertError(expected: MonicaBridgeError, block: () -> Unit) {
        try {
            block()
            fail("expected MonicaBridgeException($expected)")
        } catch (e: MonicaBridgeException) {
            assertEquals(expected, e.error)
        }
    }

    @Test
    fun `handshake succeeds and records pairing after confirmation`() {
        val outcome = handshake.perform(server)
        assertEquals(MonicaBridgeContract.PROTOCOL_VERSION, outcome.request.protocolVersion)
        assertEquals(MonicaBridgeContract.NONCE_BYTES, outcome.request.clientNonce.size)
        assertEquals(MonicaBridgeContract.NONCE_BYTES, outcome.response.serverNonce.size)
        assertTrue(identity.publicKeyDer.contentEquals(outcome.request.clientIdentityPublicKey))
        assertEquals(1, server.beginHandshakeCalls)
        assertEquals(1, server.confirmHandshakeCalls)
        assertTrue(pairing.hasPairing())
        assertEquals(outcome.serverPublicKeyFingerprintHex, pairing.serverFingerprintHex())
        assertEquals(identity.publicKeyFingerprintHex(), pairing.clientFingerprintHex())
        assertEquals(MonicaBridgePairingDecision.UNCHANGED, pairing.evaluateServerKey(outcome.serverPublicKeyFingerprintHex))
        assertEquals(clock.now(), pairing.pairedAtMs() ?: -1L)
    }

    @Test
    fun `second handshake keeps pairing unchanged`() {
        val first = handshake.perform(server)
        clock.advance(1_000L)
        val second = handshake.perform(server)
        assertEquals(2, server.beginHandshakeCalls)
        assertEquals(2, server.confirmHandshakeCalls)
        assertEquals(first.serverPublicKeyFingerprintHex, second.serverPublicKeyFingerprintHex)
        assertEquals(first.serverPublicKeyFingerprintHex, pairing.serverFingerprintHex())
        assertNotEquals(first.response.handshakeId, second.response.handshakeId)
    }

    @Test
    fun `tampered server handshake signature is rejected before client confirmation`() {
        server.tamperHandshakeSignature = true
        assertError(MonicaBridgeError.INVALID_SIGNATURE) { handshake.perform(server) }
        assertEquals(1, server.beginHandshakeCalls)
        assertEquals(0, server.confirmHandshakeCalls)
        assertFalse(pairing.hasPairing())
        assertNull(pairing.serverFingerprintHex())
    }

    @Test
    fun `failed confirmation does not record pairing`() {
        server.forceConfirmStatus = MonicaBridgeContract.STATUS_DENIED
        assertError(MonicaBridgeError.DENIED) { handshake.perform(server) }
        assertEquals(1, server.confirmHandshakeCalls)
        assertFalse(pairing.hasPairing())
        assertNull(pairing.serverFingerprintHex())
    }

    @Test
    fun `invalid client confirmation signature is rejected by server`() {
        // 同一身份公钥完成 begin，但 confirm 的签名被破坏：服务端验签失败并返回已签名错误。
        val software = SoftwareIdentityKeyStore()
        val corruptingStore = object : MonicaBridgeIdentityKeyStore {
            override fun getOrCreate(alias: String): MonicaBridgeIdentityKey {
                val delegate = software.getOrCreate(alias)
                return object : MonicaBridgeIdentityKey {
                    override val publicKeyDer: ByteArray
                        get() = delegate.publicKeyDer

                    override fun sign(data: ByteArray): ByteArray {
                        val signature = delegate.sign(data).copyOf()
                        signature[signature.lastIndex] =
                            (signature[signature.lastIndex].toInt() xor 0x01).toByte()
                        return signature
                    }
                }
            }
        }
        val badSigner = MonicaBridgeSigner(
            identity = MonicaBridgeIdentity(keyStore = corruptingStore),
            caller = testCallerIdentity(),
            server = testServerIdentity(),
            nowMs = clock::now,
        )
        val corruptedHandshake = MonicaBridgeHandshake(
            signer = badSigner,
            pairingStore = pairing,
            nowMs = clock::now,
        )
        assertError(MonicaBridgeError.INVALID_SIGNATURE) { corruptedHandshake.perform(server) }
        assertEquals(1, server.confirmHandshakeCalls)
        assertFalse(pairing.hasPairing())
    }

    @Test
    fun `expired handshake response is rejected`() {
        val advancingTransport = object : MonicaBridgeHandshakeTransport {
            override fun beginHandshake(request: HandshakeRequest): HandshakeResult {
                val result = server.beginHandshake(request)
                clock.advance(MonicaBridgeContract.HANDSHAKE_TTL_MS + 1L)
                return result
            }

            override fun confirmHandshake(request: ClientHandshake) = server.confirmHandshake(request)
        }
        assertError(MonicaBridgeError.EXPIRED) { handshake.perform(advancingTransport) }
        assertEquals(0, server.confirmHandshakeCalls)
        assertFalse(pairing.hasPairing())
    }

    @Test
    fun `handshake response outside clock skew is rejected`() {
        val advancingTransport = object : MonicaBridgeHandshakeTransport {
            override fun beginHandshake(request: HandshakeRequest): HandshakeResult {
                val result = server.beginHandshake(request)
                clock.advance(MonicaBridgeContract.CLOCK_SKEW_TOLERANCE_MS + 1L)
                return result
            }

            override fun confirmHandshake(request: ClientHandshake) = server.confirmHandshake(request)
        }
        assertError(MonicaBridgeError.EXPIRED) { handshake.perform(advancingTransport) }
        assertEquals(0, server.confirmHandshakeCalls)
        assertFalse(pairing.hasPairing())
    }

    @Test
    fun `changed server identity key requires explicit re pairing`() {
        val first = handshake.perform(server)
        val changedServer = FakeMonicaServer(clock)
        val changedHandshake = MonicaBridgeHandshake(
            signer = signer,
            pairingStore = pairing,
            nowMs = clock::now,
        )
        assertError(MonicaBridgeError.SERVER_KEY_CHANGED) { changedHandshake.perform(changedServer) }
        assertEquals(1, changedServer.beginHandshakeCalls)
        assertEquals(0, changedServer.confirmHandshakeCalls)
        assertEquals(first.serverPublicKeyFingerprintHex, pairing.serverFingerprintHex())
    }

    @Test
    fun `pairing can be explicitly reset after key change`() {
        handshake.perform(server)
        pairing.clearAll()
        assertFalse(pairing.hasPairing())
        val changedServer = FakeMonicaServer(clock)
        val outcome = handshake.perform(changedServer)
        assertTrue(pairing.hasPairing())
        assertEquals(outcome.serverPublicKeyFingerprintHex, pairing.serverFingerprintHex())
    }

    @Test
    fun `begin handshake denial maps to error without confirmation`() {
        server.forceBeginHandshakeStatus = MonicaBridgeContract.STATUS_DENIED
        assertError(MonicaBridgeError.DENIED) { handshake.perform(server) }
        assertEquals(0, server.confirmHandshakeCalls)
        assertFalse(pairing.hasPairing())
    }

    @Test
    fun `handshake request uses fresh nonce and client id`() {
        val first = signer.newHandshakeRequest()
        val second = signer.newHandshakeRequest()
        assertEquals(MonicaBridgeContract.NONCE_BYTES, first.clientNonce.size)
        assertEquals(MonicaBridgeContract.NONCE_BYTES, second.clientNonce.size)
        assertFalse(first.clientNonce.contentEquals(second.clientNonce))
        assertNotEquals(first.clientId, second.clientId)
        assertTrue(first.clientId.toByteArray(Charsets.UTF_8).size <= MonicaBridgeContract.MAX_CLIENT_ID_BYTES)
        assertTrue(identity.publicKeyDer.contentEquals(first.clientIdentityPublicKey))
    }

    @Test
    fun `confirm request carries handshake id and client signature`() {
        val request = signer.newHandshakeRequest()
        val begin = server.beginHandshake(request)
        val response = requireNotNull(begin.response)
        val confirmation = signer.signHandshakeClient(request, response)
        assertEquals(response.handshakeId, confirmation.handshakeId)
        assertTrue(confirmation.clientSignature.isNotEmpty())
        assertTrue(signer.clientIdentityFingerprintHex() == identity.publicKeyFingerprintHex())
    }
}
