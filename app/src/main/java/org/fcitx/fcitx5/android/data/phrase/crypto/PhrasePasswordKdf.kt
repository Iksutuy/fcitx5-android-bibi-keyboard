/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * 纯 Kotlin/JCA 的 PBKDF2-HMAC-SHA256 实现（不依赖 `SecretKeyFactory` 的 API 级别）。
 *
 * 背景：`PBKDF2WithHmacSHA256` 的 `SecretKeyFactory` 在 Android API 26 才可用，而本项目 minSdk
 * 为 23；为保证 API 23+ 与 JVM 测试行为一致，直接基于 `HmacSHA256`（`Mac`）按 RFC 8018 实现
 * PBKDF2，输出固定 32 字节 AES-256 密钥。本方法会尽力清零自己创建的临时字节数组（密码 UTF-8
 * 字节、salt|counter、每轮 u/t），但 JVM/GC 与 `SecretKeySpec` 内部仍可能保留不可控副本，无法
 * 保证进程内存彻底擦除；密码字符数组由调用方（PhraseVaultManager）负责清零，本对象不保存密码
 * 或派生密钥引用。
 *
 * 参数边界：盐必须非空（生产为 16 字节随机盐），迭代次数必须 >= 1（生产范围由
 * [PhraseLimits.MIN_PASSWORD_ITERATIONS]..[PhraseLimits.MAX_PASSWORD_ITERATIONS] 限制）。
 * 本实现不读取 Android 运行时，可在 JVM 单元测试中用固定向量验证。
 */
object PhrasePasswordKdf {
    /** PBKDF2 使用的 HMAC 算法名。 */
    const val HMAC_ALGORITHM: String = "HmacSHA256"

    /** HMAC-SHA256 输出长度（字节）。 */
    private const val HMAC_OUTPUT_SIZE_BYTES: Int = 32

    /** 派生密钥长度（字节）；固定 AES-256。 */
    private const val DERIVED_KEY_SIZE_BYTES: Int = PhraseCryptoConstants.KEY_SIZE_BYTES

    /**
     * 派生密码 KEK。
     *
     * 密码按 UTF-8 编码后参与 PBKDF2-HMAC-SHA256；返回的 [SecretKey] 为 AES-256 `SecretKeySpec`，
     * 仅应在内存中短暂用于包装/解包 DEK，随后丢弃引用。本方法会尽力清零自己创建的临时字节数组，
     * 但无法保证 `SecretKeySpec` 内部副本或 JVM 临时内存被擦除。
     *
     * @param password 密码字符数组；本方法不修改该数组（调用方负责清空）。
     * @param salt 随机盐（生产为 16 字节）。
     * @param iterations 迭代次数（>= 1；生产为 10000..1000000）。
     * @return 32 字节 AES-256 密钥。
     * @throws IllegalArgumentException [iterations] < 1 或 [salt] 为空时抛出；异常信息不包含密码。
     * @throws IllegalStateException 当前 JVM 不支持 `HmacSHA256` 时抛出。
     */
    fun deriveKek(password: CharArray, salt: ByteArray, iterations: Int): SecretKey {
        val keyBytes = deriveKeyBytes(password, salt, iterations)
        try {
            return SecretKeySpec(keyBytes, PhraseCryptoConstants.KEY_ALGORITHM)
        } finally {
            keyBytes.fill(0)
        }
    }

    /**
     * 派生 32 字节原始密钥字节（供内部/固定向量测试使用）。
     *
     * @param password 密码字符数组；不会修改该数组。
     * @param salt 随机盐（非空）。
     * @param iterations 迭代次数（>= 1）。
     * @return 32 字节派生密钥；调用方必须在用完后清零。
     * @throws IllegalArgumentException 参数非法时抛出。
     * @throws IllegalStateException 当前 JVM 不支持 `HmacSHA256` 时抛出。
     */
    internal fun deriveKeyBytes(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        require(iterations >= 1) { "iterations must be >= 1" }
        require(salt.isNotEmpty()) { "salt must not be empty" }
        val passwordBytes = encodePasswordUtf8(password)
        val mac = try {
            newHmacMac(passwordBytes)
        } finally {
            passwordBytes.fill(0)
        }
        val output = ByteArray(DERIVED_KEY_SIZE_BYTES)
        val saltAndCounter = ByteArray(salt.size + 4)
        System.arraycopy(salt, 0, saltAndCounter, 0, salt.size)
        try {
            var outputOffset = 0
            var blockIndex = 1
            while (outputOffset < DERIVED_KEY_SIZE_BYTES) {
                saltAndCounter[salt.size] = (blockIndex ushr 24).toByte()
                saltAndCounter[salt.size + 1] = (blockIndex ushr 16).toByte()
                saltAndCounter[salt.size + 2] = (blockIndex ushr 8).toByte()
                saltAndCounter[salt.size + 3] = blockIndex.toByte()
                var u = mac.doFinal(saltAndCounter)
                val t = u.copyOf()
                try {
                    for (iteration in 1 until iterations) {
                        val previous = u
                        u = mac.doFinal(previous)
                        previous.fill(0)
                        for (index in t.indices) {
                            t[index] = (t[index].toInt() xor u[index].toInt()).toByte()
                        }
                    }
                    val take = minOf(HMAC_OUTPUT_SIZE_BYTES, DERIVED_KEY_SIZE_BYTES - outputOffset)
                    System.arraycopy(t, 0, output, outputOffset, take)
                    outputOffset += take
                } finally {
                    u.fill(0)
                    t.fill(0)
                }
                blockIndex++
            }
            return output
        } finally {
            saltAndCounter.fill(0)
        }
    }

    /**
     * 把密码字符数组按 UTF-8 编码为字节数组（不创建 String 副本）。
     *
     * @param password 密码字符数组。
     * @return UTF-8 字节；调用方负责清零。
     */
    private fun encodePasswordUtf8(password: CharArray): ByteArray {
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val buffer = encoder.encode(CharBuffer.wrap(password))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return bytes
    }

    /**
     * 创建并初始化以密码字节为 key 的 HMAC 实例。
     *
     * @param passwordBytes 已编码的密码字节。
     * @return 已初始化的 [Mac]。
     * @throws IllegalStateException 算法不可用时抛出；不泄露密码。
     */
    private fun newHmacMac(passwordBytes: ByteArray): Mac = try {
        Mac.getInstance(HMAC_ALGORITHM).apply {
            init(SecretKeySpec(passwordBytes, HMAC_ALGORITHM))
        }
    } catch (e: GeneralSecurityException) {
        throw IllegalStateException("PBKDF2-HMAC-SHA256 unavailable", e)
    }
}
