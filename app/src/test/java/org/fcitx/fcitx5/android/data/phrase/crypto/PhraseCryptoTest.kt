/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * [AesGcmPhraseCrypto] 与 AAD 构造函数的纯 JVM 测试。
 *
 * 覆盖 AES-256-GCM 往返、随机 96-bit nonce 唯一性、AAD/密文/tag/nonce 篡改、错 key、
 * 版本字段、空/中文/长内容与非法输入拒绝；不依赖 Android 运行时或 Keystore。
 */
class PhraseCryptoTest {

    /** 被测加密实现；每次操作独立创建 Cipher，测试中复用同一实例验证线程/状态安全。 */
    private val crypto = AesGcmPhraseCrypto()

    /** 构造 32 字节 AES-256 测试 key；[seed] 用于生成不同 key。 */
    private fun aesKey(seed: Int = 1): SecretKey =
        SecretKeySpec(
            ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES) { index -> (index + seed).toByte() },
            PhraseCryptoConstants.KEY_ALGORITHM,
        )

    /** 断言 [block] 抛出带指定错误码的 [PhraseCryptoException]。 */
    private fun expectCryptoError(expected: PhraseCryptoError, block: () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: PhraseCryptoException) {
            e
        }
        assertTrue("expected PhraseCryptoException($expected) but no exception was thrown", thrown != null)
        assertEquals(expected, thrown!!.error)
    }

    /** 断言 [block] 抛出 [IllegalArgumentException]（非法 AAD 参数）。 */
    private fun expectIllegalArgument(block: () -> Unit) {
        val thrown = try {
            block()
            false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertTrue("expected IllegalArgumentException", thrown)
    }

    /** 常规 AAD 构造：条目 AAD 绑定 group/uuid/cryptoVersion。 */
    private fun entryAad(groupId: Long = 7L, uid: String = "uid-1", version: Int = 1): ByteArray =
        PhraseAad.entry(groupId, uid, version)

    /** 使用随机 key 的加密应可原样解密，且 nonce 为 12 字节、版本为当前版本。 */
    @Test
    fun encryptDecryptRoundTripsWithAadAndUnicode() {
        val key = aesKey()
        val plaintext = "你好，世界！\n密码：p@ssw0rd😀".toByteArray(Charsets.UTF_8)
        val aad = entryAad()
        val ciphertext = crypto.encrypt(key, plaintext, aad)
        assertEquals(PhraseCryptoConstants.CURRENT_VERSION, ciphertext.version)
        assertEquals(PhraseCryptoConstants.NONCE_SIZE_BYTES, ciphertext.nonce.size)
        assertTrue(ciphertext.payload.isNotEmpty())
        assertArrayEquals(plaintext, crypto.decrypt(key, ciphertext, aad))
    }

    /** 空明文与长内容均应正确往返；空明文的 GCM 输出只含 128-bit tag。 */
    @Test
    fun encryptDecryptHandlesEmptyAndLongPlaintext() {
        val key = aesKey()
        val aad = entryAad()
        val empty = ByteArray(0)
        val emptyCipher = crypto.encrypt(key, empty, aad)
        assertEquals(PhraseCryptoConstants.TAG_SIZE_BITS / 8, emptyCipher.payload.size)
        assertArrayEquals(empty, crypto.decrypt(key, emptyCipher, aad))

        val longPlaintext = "长内容abc123😀".repeat(8_000).toByteArray(Charsets.UTF_8)
        val longCipher = crypto.encrypt(key, longPlaintext, aad)
        assertArrayEquals(longPlaintext, crypto.decrypt(key, longCipher, aad))
    }

    /** 同一明文多次加密必须产生互不相同的 96-bit nonce 与密文（随机 nonce，不复用）。 */
    @Test
    fun noncesAreUniqueAcrossEncryptions() {
        val key = aesKey()
        val plaintext = "same plaintext".toByteArray(Charsets.UTF_8)
        val aad = entryAad()
        val nonces = mutableSetOf<String>()
        val payloads = mutableSetOf<String>()
        repeat(128) {
            val ciphertext = crypto.encrypt(key, plaintext, aad)
            assertEquals(PhraseCryptoConstants.NONCE_SIZE_BYTES, ciphertext.nonce.size)
            assertTrue("nonce repeated", nonces.add(ciphertext.nonce.joinToString("")))
            assertTrue("payload repeated", payloads.add(ciphertext.payload.joinToString("")))
        }
    }

    /** 任一 AAD 字段（group/uid/cryptoVersion）或 AAD 字节被改动，解密都必须失败。 */
    @Test
    fun tamperedOrWrongAadFailsDecryption() {
        val key = aesKey()
        val plaintext = "secret".toByteArray(Charsets.UTF_8)
        val aad = entryAad(groupId = 1L, uid = "entry-uid", version = 1)
        val ciphertext = crypto.encrypt(key, plaintext, aad)

        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, ciphertext, entryAad(groupId = 2L, uid = "entry-uid", version = 1))
        }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, ciphertext, entryAad(groupId = 1L, uid = "other-uid", version = 1))
        }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, ciphertext, entryAad(groupId = 1L, uid = "entry-uid", version = 2))
        }
        val tamperedAad = aad.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, ciphertext, tamperedAad)
        }
    }

    /** 篡改密文首尾字节、截断 tag、篡改 nonce 或换错 key 都必须认证失败且不返回明文。 */
    @Test
    fun tamperedCiphertextTagNonceOrWrongKeyFailsDecryption() {
        val key = aesKey(seed = 1)
        val plaintext = "another secret".toByteArray(Charsets.UTF_8)
        val aad = entryAad()
        val ciphertext = crypto.encrypt(key, plaintext, aad)

        val flippedFirst = ciphertext.copyOf().also {
            it.payload[0] = (it.payload[0].toInt() xor 0x40).toByte()
        }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, flippedFirst, aad)
        }

        val flippedLast = ciphertext.copyOf().also {
            val last = it.payload.lastIndex
            it.payload[last] = (it.payload[last].toInt() xor 0x01).toByte()
        }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, flippedLast, aad)
        }

        val truncated = PhraseCiphertext(
            nonce = ciphertext.nonce.copyOf(),
            payload = ciphertext.payload.copyOf(ciphertext.payload.size - 1),
            version = ciphertext.version,
        )
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, truncated, aad)
        }

        val flippedNonce = ciphertext.copyOf().also {
            it.nonce[0] = (it.nonce[0].toInt() xor 0x01).toByte()
        }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(key, flippedNonce, aad)
        }

        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            crypto.decrypt(aesKey(seed = 2), ciphertext, aad)
        }
    }

    /** 密文版本不是当前支持版本时必须在解密前拒绝（不忽略版本字段）。 */
    @Test
    fun unsupportedCiphertextVersionIsRejected() {
        val key = aesKey()
        val ciphertext = crypto.encrypt(key, "v".toByteArray(), entryAad())
        val versionZero = PhraseCiphertext(ciphertext.nonce.copyOf(), ciphertext.payload.copyOf(), 0)
        val versionTwo = PhraseCiphertext(ciphertext.nonce.copyOf(), ciphertext.payload.copyOf(), 2)
        expectCryptoError(PhraseCryptoError.UNSUPPORTED_VERSION) {
            crypto.decrypt(key, versionZero, entryAad())
        }
        expectCryptoError(PhraseCryptoError.UNSUPPORTED_VERSION) {
            crypto.decrypt(key, versionTwo, entryAad())
        }
    }

    /** 非 AES-256 key、错误长度的 nonce、空密文都必须被明确拒绝。 */
    @Test
    fun invalidKeyNonceAndCiphertextAreRejected() {
        val key = aesKey()
        val aad = entryAad()
        val validCiphertext = crypto.encrypt(key, "x".toByteArray(), aad)

        val aes128 = SecretKeySpec(ByteArray(16) { 1 }, PhraseCryptoConstants.KEY_ALGORITHM)
        expectCryptoError(PhraseCryptoError.INVALID_KEY) {
            crypto.encrypt(aes128, "x".toByteArray(), aad)
        }
        expectCryptoError(PhraseCryptoError.INVALID_KEY) {
            crypto.decrypt(aes128, validCiphertext, aad)
        }

        val hmacKey = SecretKeySpec(ByteArray(32) { 1 }, "HmacSHA256")
        expectCryptoError(PhraseCryptoError.INVALID_KEY) {
            crypto.encrypt(hmacKey, "x".toByteArray(), aad)
        }

        val shortNonce = PhraseCiphertext(
            nonce = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES - 1),
            payload = validCiphertext.payload.copyOf(),
            version = validCiphertext.version,
        )
        expectCryptoError(PhraseCryptoError.INVALID_NONCE) {
            crypto.decrypt(key, shortNonce, aad)
        }
        val longNonce = PhraseCiphertext(
            nonce = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES + 1),
            payload = validCiphertext.payload.copyOf(),
            version = validCiphertext.version,
        )
        expectCryptoError(PhraseCryptoError.INVALID_NONCE) {
            crypto.decrypt(key, longNonce, aad)
        }

        val emptyPayload = PhraseCiphertext(
            nonce = validCiphertext.nonce.copyOf(),
            payload = ByteArray(0),
            version = validCiphertext.version,
        )
        expectCryptoError(PhraseCryptoError.INVALID_CIPHERTEXT) {
            crypto.decrypt(key, emptyPayload, aad)
        }
    }

    /** AAD 构造必须严格符合协议规定的字节串格式。 */
    @Test
    fun aadBuildersMatchProtocolFormat() {
        assertArrayEquals(
            "phrasedb:v1:42:entry-uuid:1".toByteArray(Charsets.UTF_8),
            PhraseAad.entry(42L, "entry-uuid", 1),
        )
        assertArrayEquals(
            "phrasedb:v1:group:42:3".toByteArray(Charsets.UTF_8),
            PhraseAad.wrap(42L, 3),
        )
        assertArrayEquals(
            "phrasedb:v1:group-password:42:3".toByteArray(Charsets.UTF_8),
            PhraseAad.passwordWrap(42L, 3),
        )
    }

    /** 密码包装 AAD 使用独立 domain，不能与指纹包装 AAD 互换（防止跨包装类型重放）。 */
    @Test
    fun passwordWrapAadUsesIndependentDomain() {
        assertNotEquals(
            PhraseAad.wrap(42L, 1).decodeToString(),
            PhraseAad.passwordWrap(42L, 1).decodeToString(),
        )
        assertNotEquals(
            PhraseAad.passwordWrap(42L, 1).decodeToString(),
            PhraseAad.passwordWrap(42L, 2).decodeToString(),
        )
        assertNotEquals(
            PhraseAad.passwordWrap(42L, 1).decodeToString(),
            PhraseAad.passwordWrap(43L, 1).decodeToString(),
        )
        expectIllegalArgument { PhraseAad.passwordWrap(1L, 0) }
        expectIllegalArgument { PhraseAad.passwordWrap(1L, -1) }
    }

    /** AAD 构造函数拒绝空白 uid 与非法版本，避免生成歧义 AAD。 */
    @Test
    fun aadBuildersRejectInvalidArguments() {
        expectIllegalArgument { PhraseAad.entry(1L, "   ", 1) }
        expectIllegalArgument { PhraseAad.entry(1L, "uid", 0) }
        expectIllegalArgument { PhraseAad.entry(1L, "uid", -1) }
        expectIllegalArgument { PhraseAad.wrap(1L, 0) }
        expectIllegalArgument { PhraseAad.wrap(1L, -1) }
    }

    /** 密文模型的相等性按字节内容比较，调试字符串不得泄露 nonce/payload。 */
    @Test
    fun ciphertextEqualityIsContentBasedAndToStringIsRedacted() {
        val first = PhraseCiphertext(ByteArray(12) { 1 }, ByteArray(20) { 2 }, 1)
        val second = PhraseCiphertext(ByteArray(12) { 1 }, ByteArray(20) { 2 }, 1)
        val different = PhraseCiphertext(ByteArray(12) { 1 }, ByteArray(20) { 3 }, 1)
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertNotEquals(first, different)
        val text = first.toString()
        assertTrue(text.contains("<redacted>"))
        assertFalse(text.contains("020202"))
    }
}

/**
 * 测试辅助：构造 [PhraseCiphertext] 的防御性副本，避免篡改测试修改原始密文。
 *
 * @return nonce、payload 均为拷贝、version 相同的新密文对象。
 */
private fun PhraseCiphertext.copyOf(): PhraseCiphertext = PhraseCiphertext(
    nonce = nonce.copyOf(),
    payload = payload.copyOf(),
    version = version,
)
