/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.MonicaBridgeContract
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint

/**
 * `MonicaBridgeIdentity` 的纯 JVM 签名/验签测试。
 *
 * 使用软件 ECDSA P-256 密钥替代 Android Keystore（设备密钥不可在 JVM 创建），覆盖签名/验签、
 * 篡改拒绝、错误公钥拒绝、曲线校验、指纹格式、协议 alias 使用及 Keystore 失败映射。真实
 * AndroidKeyStore 生成/不可导出/硬件支撑仍需真机验收。
 */
class MonicaBridgeIdentityTest {

    /** 构造使用软件密钥的客户端身份。 */
    private fun identity(store: MonicaBridgeIdentityKeyStore = SoftwareIdentityKeyStore()): MonicaBridgeIdentity =
        MonicaBridgeIdentity(keyStore = store)

    @Test
    fun `identity signs and verifies canonical bytes`() {
        val store = SoftwareIdentityKeyStore()
        val identity = MonicaBridgeIdentity(keyStore = store)
        val data = "monica-ime-bridge/v1|request|demo".toByteArray(Charsets.UTF_8)
        val signature = identity.sign(data)
        assertTrue(signature.isNotEmpty())
        assertTrue(signature.size <= MonicaBridgeContract.MAX_SIGNATURE_BYTES)
        assertTrue(MonicaBridgeIdentity.verify(data, signature, identity.publicKeyDer))
        assertEquals(MonicaBridgeContract.CLIENT_IDENTITY_KEY_ALIAS, store.requestedAlias)
    }

    @Test
    fun `tampered data or signature fails verification`() {
        val identity = identity()
        val data = "original".toByteArray(Charsets.UTF_8)
        val signature = identity.sign(data)
        assertFalse(MonicaBridgeIdentity.verify("tampered".toByteArray(Charsets.UTF_8), signature, identity.publicKeyDer))
        val tampered = signature.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        assertFalse(MonicaBridgeIdentity.verify(data, tampered, identity.publicKeyDer))
    }

    @Test
    fun `verification with a different public key fails`() {
        val first = identity()
        val second = identity()
        val data = "payload".toByteArray(Charsets.UTF_8)
        val signature = first.sign(data)
        assertFalse(MonicaBridgeIdentity.verify(data, signature, second.publicKeyDer))
        assertFalse(first.publicKeyDer.contentEquals(second.publicKeyDer))
    }

    @Test
    fun `fingerprint is stable lowercase sha256 of spki`() {
        val identity = identity()
        val fingerprint = identity.publicKeyFingerprintHex()
        assertEquals(64, fingerprint.length)
        assertTrue(fingerprint.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(fingerprint, MonicaBridgeIdentity.fingerprintHex(identity.publicKeyDer))
        assertEquals(fingerprint, identity.publicKeyFingerprintHex())
        assertTrue(identity.publicKeyDer.isNotEmpty())
        assertTrue(identity.publicKeyDer.size <= MonicaBridgeContract.MAX_PUBLIC_KEY_BYTES)
    }

    @Test
    fun `different identities have different fingerprints`() {
        val first = identity()
        val second = identity()
        assertNotEquals(first.publicKeyFingerprintHex(), second.publicKeyFingerprintHex())
    }

    @Test
    fun `non p256 public key is rejected`() {
        val p384 = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp384r1"))
        }.generateKeyPair()
        val data = "payload".toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance(MonicaBridgeContract.SIGNATURE_ALGORITHM).run {
            initSign(p384.private)
            update(data)
            sign()
        }
        assertFalse(MonicaBridgeIdentity.verify(data, signature, p384.public.encoded))
    }

    @Test
    fun `p256 validation requires exact secp256r1 parameters`() {
        val p256 = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair().public as ECPublicKey
        val p256Params = p256.params
        assertTrue(MonicaBridgeIdentity.isP256PublicKey(p256))

        // 同一 256 位域/阶长/cofactor，但生成元不同：旧实现会误接受，精确参数校验必须拒绝。
        val wrongGenerator = object : ECPublicKey {
            override fun getParams(): ECParameterSpec = ECParameterSpec(
                p256Params.curve,
                ECPoint(
                    p256Params.generator.affineX.add(java.math.BigInteger.ONE),
                    p256Params.generator.affineY,
                ),
                p256Params.order,
                p256Params.cofactor,
            )
            override fun getW(): ECPoint = p256.w
            override fun getAlgorithm(): String = p256.algorithm
            override fun getFormat(): String = p256.format
            override fun getEncoded(): ByteArray = p256.encoded
        }
        assertFalse(MonicaBridgeIdentity.isP256PublicKey(wrongGenerator))
    }

    @Test
    fun `oversized or empty signature is rejected`() {
        val identity = identity()
        val data = "payload".toByteArray(Charsets.UTF_8)
        assertFalse(MonicaBridgeIdentity.verify(data, ByteArray(0), identity.publicKeyDer))
        assertFalse(
            MonicaBridgeIdentity.verify(
                data,
                ByteArray(MonicaBridgeContract.MAX_SIGNATURE_BYTES + 1),
                identity.publicKeyDer,
            )
        )
    }

    @Test
    fun `keystore failure maps to identity unavailable`() {
        val failing = object : MonicaBridgeIdentityKeyStore {
            override fun getOrCreate(alias: String): MonicaBridgeIdentityKey {
                throw IllegalStateException("keystore unavailable")
            }
        }
        val identity = MonicaBridgeIdentity(keyStore = failing)
        try {
            identity.sign("data".toByteArray(Charsets.UTF_8))
            fail("expected MonicaBridgeException")
        } catch (e: MonicaBridgeException) {
            assertEquals(MonicaBridgeError.IDENTITY_UNAVAILABLE, e.error)
        }
    }

    @Test
    fun `public key copy is defensive`() {
        val identity = identity()
        val expected = identity.publicKeyDer
        val copy = identity.publicKeyDer
        copy[0] = (copy[0].toInt() xor 0xFF).toByte()
        assertArrayEquals(expected, identity.publicKeyDer)
        assertFalse(copy.contentEquals(identity.publicKeyDer))
    }
}
