/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 Kotlin PBKDF2-HMAC-SHA256 实现的固定向量测试。
 *
 * 期望值由独立实现（Python `hashlib.pbkdf2_hmac`）按同一 UTF-8 密码/盐/迭代次数/32 字节输出
 * 生成，用于固化跨 API 行为，避免依赖 `SecretKeyFactory` 的版本差异。不依赖 Android 运行时。
 */
class PhrasePasswordKdfTest {

    /** 将字节数组转为小写十六进制。 */
    private fun ByteArray.toHex(): String = joinToString("") { byte ->
        val value = byte.toInt() and 0xFF
        "%02x".format(value)
    }

    /** 断言派生结果匹配固定向量。 */
    private fun assertVector(password: String, salt: String, iterations: Int, expectedHex: String) {
        val key = PhrasePasswordKdf.deriveKek(password.toCharArray(), salt.toByteArray(Charsets.UTF_8), iterations)
        assertEquals(PhraseCryptoConstants.KEY_ALGORITHM, key.algorithm)
        assertEquals(32, key.encoded!!.size)
        assertEquals(expectedHex, key.encoded!!.toHex())
    }

    /** RFC 7914/NIST 常用 PBKDF2-HMAC-SHA256 向量（32 字节输出）。 */
    @Test
    fun matchesKnownPbkdf2HmacSha256Vectors() {
        assertVector(
            password = "password",
            salt = "salt",
            iterations = 1,
            expectedHex = "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
        )
        assertVector(
            password = "password",
            salt = "salt",
            iterations = 2,
            expectedHex = "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
        )
        assertVector(
            password = "password",
            salt = "salt",
            iterations = 4096,
            expectedHex = "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
        )
        assertVector(
            password = "Password",
            salt = "NaCl",
            iterations = 80_000,
            expectedHex = "4ddcd8f60b98be21830cee5ef22701f9641a4418d04c0414aeff08876b34ab56",
        )
    }

    /** 非 ASCII 密码按 UTF-8 编码参与 PBKDF2，与独立实现一致。 */
    @Test
    fun encodesNonAsciiPasswordAsUtf8() {
        assertVector(
            password = "密码1234",
            salt = "fcitx-phrase-salt",
            iterations = 10_000,
            expectedHex = "6220e8222e1e8f20a9a3926a93d4fc7a5f9c249effd36b3fc80aa2ab86b9c757",
        )
    }

    /** 密码、盐或迭代次数任一不同，派生密钥都不同；输出长度固定 32 字节。 */
    @Test
    fun differentInputsProduceDifferentKeys() {
        val salt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { it.toByte() }
        val base = PhrasePasswordKdf.deriveKek("1234".toCharArray(), salt, 10_000).encoded!!
        val otherPassword = PhrasePasswordKdf.deriveKek("1235".toCharArray(), salt, 10_000).encoded!!
        val otherSalt = salt.copyOf().also { it[0] = 99 }.let {
            PhrasePasswordKdf.deriveKek("1234".toCharArray(), it, 10_000).encoded!!
        }
        val otherIterations = PhrasePasswordKdf.deriveKek("1234".toCharArray(), salt, 10_001).encoded!!
        assertEquals(32, base.size)
        assertNotEquals(base.toHex(), otherPassword.toHex())
        assertNotEquals(base.toHex(), otherSalt.toHex())
        assertNotEquals(base.toHex(), otherIterations.toHex())
        assertFalse(base.toHex().isEmpty())
    }

    /** 相同输入两次派生结果一致，且输出为 32 字节 AES 密钥。 */
    @Test
    fun derivationIsDeterministic() {
        val salt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 7).toByte() }
        val first = PhrasePasswordKdf.deriveKek("pass word".toCharArray(), salt, 10_000)
        val second = PhrasePasswordKdf.deriveKek("pass word".toCharArray(), salt, 10_000)
        assertArrayEquals(first.encoded, second.encoded)
        assertTrue(PhraseCryptoConstants.isAes256Key(first))
    }

    /** 非法参数（迭代次数 < 1、空盐）拒绝，不返回半成品密钥。 */
    @Test
    fun rejectsInvalidArguments() {
        val salt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES)
        assertTrue(
            runCatching { PhrasePasswordKdf.deriveKek("1234".toCharArray(), salt, 0) }.isFailure,
        )
        assertTrue(
            runCatching { PhrasePasswordKdf.deriveKek("1234".toCharArray(), ByteArray(0), 10_000) }.isFailure,
        )
    }
}
