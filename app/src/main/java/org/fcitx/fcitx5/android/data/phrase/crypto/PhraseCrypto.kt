/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import javax.crypto.SecretKey

/**
 * 常用语本地加密的算法参数与版本常量。
 *
 * 协议固定使用 AES-256-GCM、128-bit 认证标签与 96-bit 随机 nonce；[CURRENT_VERSION] 是条目
 * 密文格式版本，写入数据库的 `cryptoVersion` 与 AAD 必须一致。本对象无状态、线程安全。
 */
object PhraseCryptoConstants {
    /** 对称密钥算法名。 */
    const val KEY_ALGORITHM: String = "AES"

    /** JCA 变换名：AES-GCM、无填充（GCM 自带认证标签）。 */
    const val TRANSFORMATION: String = "AES/GCM/NoPadding"

    /** AES-256 密钥字节数（32 字节）。 */
    const val KEY_SIZE_BYTES: Int = 32

    /** GCM block mode 名称；与 `KeyProperties.BLOCK_MODE_GCM` 及 `KeyInfo.blockModes` 的取值一致。 */
    const val BLOCK_MODE_GCM: String = "GCM"

    /** 无填充加密填充名；与 `KeyProperties.ENCRYPTION_PADDING_NONE` 及 `KeyInfo.encryptionPaddings` 一致。 */
    const val ENCRYPTION_PADDING_NONE: String = "NoPadding"

    /** GCM nonce 字节数（96-bit）。 */
    const val NONCE_SIZE_BYTES: Int = 12

    /** GCM 认证标签位数（128-bit）。 */
    const val TAG_SIZE_BITS: Int = 128

    /** 当前条目密文格式版本；与 [org.fcitx.fcitx5.android.data.phrase.PhraseLimits.MIN_CRYPTO_VERSION] 一致。 */
    const val CURRENT_VERSION: Int = 1

    /**
     * 判断给定密钥是否为可用于条目加解密的 AES-256 密钥。
     *
     * 只接受算法名为 `AES` 且可导出编码为 32 字节的密钥（即软件 DEK 或测试 key）；
     * Android Keystore 中不可导出的 KEK 不用于本判断，也绝不能作为条目 DEK 传入
     * [PhraseCrypto]（条目加解密在进程内用 DEK 完成）。
     *
     * @param key 待判断的密钥。
     * @return 是 AES-256 密钥返回 true，否则 false；不抛出异常。
     */
    fun isAes256Key(key: SecretKey): Boolean =
        key.algorithm == KEY_ALGORITHM && key.encoded?.size == KEY_SIZE_BYTES
}

/**
 * 常用语密文 AAD（附加认证数据）构造函数。
 *
 * AAD 把密文绑定到具体记录与版本，防止密文被跨分组/跨条目/跨版本搬运：
 * - 条目 AAD：`phrasedb:v1:<groupId>:<uid>:<cryptoVersion>`；
 * - 包装 DEK AAD：`phrasedb:v1:group:<groupId>:<keyVersion>`。
 *
 * 本对象无状态、线程安全；返回的字节数组每次都是新分配，调用方可安全修改。
 */
object PhraseAad {
    /** AAD 协议前缀与版本；修改该值等同于破坏已有数据兼容性。 */
    private const val PREFIX = "phrasedb:v1"

    /** 备用密码包装的独立 AAD domain，与指纹/系统认证包装的 `group` domain 区分。 */
    private const val PASSWORD_WRAP_DOMAIN = "group-password"

    /**
     * 构造条目密文的 AAD。
     *
     * @param groupId 条目所属加密分组 id。
     * @param uid 条目 UUID（创建后不可变；用于 AAD 绑定，避免密文跨条目重放）。
     * @param cryptoVersion 条目密文格式版本，必须 `>= PhraseLimits.MIN_CRYPTO_VERSION`。
     * @return 形如 `phrasedb:v1:<groupId>:<uid>:<cryptoVersion>` 的 UTF-8 字节数组。
     * @throws IllegalArgumentException [uid] 为空白或 [cryptoVersion] 小于最小版本时抛出；
     * 异常信息不含用户输入内容。
     */
    fun entry(groupId: Long, uid: String, cryptoVersion: Int): ByteArray {
        require(uid.isNotBlank()) { "uid must not be blank" }
        require(cryptoVersion >= PhraseLimits.MIN_CRYPTO_VERSION) {
            "cryptoVersion must be >= ${PhraseLimits.MIN_CRYPTO_VERSION}"
        }
        return "$PREFIX:$groupId:$uid:$cryptoVersion".toByteArray(Charsets.UTF_8)
    }

    /**
     * 构造包装 DEK 的 AAD。
     *
     * @param groupId 加密分组 id。
     * @param keyVersion 包装密钥版本（首次包装为 1，重包装严格递增）。
     * @return 形如 `phrasedb:v1:group:<groupId>:<keyVersion>` 的 UTF-8 字节数组。
     * @throws IllegalArgumentException [keyVersion] 小于 `PhraseLimits.MIN_KEY_VERSION` 时抛出。
     */
    fun wrap(groupId: Long, keyVersion: Int): ByteArray {
        require(keyVersion >= PhraseLimits.MIN_KEY_VERSION) {
            "keyVersion must be >= ${PhraseLimits.MIN_KEY_VERSION}"
        }
        return "$PREFIX:group:$groupId:$keyVersion".toByteArray(Charsets.UTF_8)
    }

    /**
     * 构造备用密码包装 DEK 的 AAD。
     *
     * 使用独立 domain（`group-password`），与指纹/系统认证包装的 `group` 区分，防止两种包装
     * 之间互换密文/重放；同样绑定 [groupId] 与共享的 [keyVersion]。密码本身不进入 AAD/日志。
     *
     * @param groupId 加密分组 id。
     * @param keyVersion 共享包装密钥版本（与指纹包装一致，首次为 1）。
     * @return 形如 `phrasedb:v1:group-password:<groupId>:<keyVersion>` 的 UTF-8 字节数组。
     * @throws IllegalArgumentException [keyVersion] 小于 `PhraseLimits.MIN_KEY_VERSION` 时抛出。
     */
    fun passwordWrap(groupId: Long, keyVersion: Int): ByteArray {
        require(keyVersion >= PhraseLimits.MIN_KEY_VERSION) {
            "keyVersion must be >= ${PhraseLimits.MIN_KEY_VERSION}"
        }
        return "$PREFIX:$PASSWORD_WRAP_DOMAIN:$groupId:$keyVersion".toByteArray(Charsets.UTF_8)
    }
}

/**
 * 条目加解密失败原因。
 *
 * 错误码用于界面映射与测试断言；任何实现都不得在异常消息中放入明文、密钥、nonce 或密文。
 */
enum class PhraseCryptoError {
    /** 传入的密钥不是可用的 AES-256 密钥（例如长度不足、算法不符或不可导出）。 */
    INVALID_KEY,

    /** nonce 长度不是 96-bit（12 字节）。 */
    INVALID_NONCE,

    /** 密文为空、短于 GCM 认证标签或格式非法。 */
    INVALID_CIPHERTEXT,

    /** 密文版本不是当前支持版本。 */
    UNSUPPORTED_VERSION,

    /** GCM 认证失败：密文/tag/nonce/AAD 被篡改，或 key/记录绑定不匹配。 */
    AUTHENTICATION_FAILED,

    /** 加密阶段出现密码学或参数错误。 */
    ENCRYPTION_FAILED,

    /** 解密阶段出现非认证类密码学错误。 */
    DECRYPTION_FAILED,

    /** 解密后的明文字节无法解析为合法的标题/内容结构。 */
    INVALID_PAYLOAD,
}

/**
 * 常用语加解密异常。
 *
 * 消息只包含 [error] 的错误码名，不携带明文、密钥、nonce、密文或用户输入，可安全用于日志
 * 分类（仍不应记录到崩溃上报的附加字段）。
 *
 * @property error 机器可判定的失败原因。
 * @param error 失败原因。
 * @param cause 底层异常（仅用于调试；不得把其 message 直接展示给用户）。
 */
class PhraseCryptoException(
    val error: PhraseCryptoError,
    cause: Throwable? = null,
) : Exception("Phrase crypto operation failed: ${error.name}", cause)

/**
 * AES-GCM 条目密文模型。
 *
 * [nonce] 为 96-bit 随机 nonce，[payload] 为包含 128-bit 认证标签的密文，[version] 为密文格式
 * 版本（当前为 [PhraseCryptoConstants.CURRENT_VERSION]）。数组按内容参与相等性比较；[toString]
 * 已脱敏，不得把本对象原始字节写入日志/崩溃/Intent。
 *
 * @property nonce 随机 nonce（12 字节）。
 * @property payload 密文（含认证标签）。
 * @property version 密文格式版本。
 */
data class PhraseCiphertext(
    val nonce: ByteArray,
    val payload: ByteArray,
    val version: Int,
) {
    /**
     * 按字节内容比较两个密文对象。
     *
     * @param other 待比较对象。
     * @return nonce、payload 与 version 都相同时返回 true。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhraseCiphertext) return false
        return nonce.contentEquals(other.nonce) &&
            payload.contentEquals(other.payload) &&
            version == other.version
    }

    /**
     * 与 [equals] 一致的哈希值。
     *
     * @return 组合哈希。
     */
    override fun hashCode(): Int {
        var result = nonce.contentHashCode()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + version
        return result
    }

    /**
     * 返回不包含 nonce/密文字节的调试字符串。
     *
     * @return 已脱敏描述。
     */
    override fun toString(): String =
        "PhraseCiphertext(nonce=<redacted>, payload=<redacted>, version=$version)"
}

/**
 * 条目内容加解密抽象。
 *
 * 实现必须使用 AEAD（当前为 AES-256-GCM），把 [aad] 与密文绑定；解密失败时不得返回部分明文。
 * 接口本身不规定线程模型，默认实现 [AesGcmPhraseCrypto] 无共享可变状态、可并发调用。
 * 传入的 `key` 必须只在进程内存中持有，不得写入数据库、日志或备份。
 */
interface PhraseCrypto {
    /**
     * 使用 [key] 与 [aad] 加密 [plaintext]。
     *
     * @param key AES-256 条目 DEK。
     * @param plaintext 待加密明文字节（可为空）。
     * @param aad 附加认证数据；应使用 [PhraseAad.entry] 构造。
     * @return 含随机 nonce、密文与当前版本号的 [PhraseCiphertext]。
     * @throws PhraseCryptoException 密钥非法、参数非法或底层加密失败时抛出；异常不含敏感数据。
     */
    fun encrypt(key: SecretKey, plaintext: ByteArray, aad: ByteArray): PhraseCiphertext

    /**
     * 使用 [key] 与 [aad] 解密 [ciphertext]。
     *
     * @param key AES-256 条目 DEK。
     * @param ciphertext 待解密密文（含版本、nonce 与认证标签）。
     * @param aad 附加认证数据；必须与加密时完全一致。
     * @return 解密后的明文字节。
     * @throws PhraseCryptoException 密钥非法、版本不支持、nonce/密文格式非法或认证失败时抛出；
     * 认证失败时不返回任何明文。
     */
    fun decrypt(key: SecretKey, ciphertext: PhraseCiphertext, aad: ByteArray): ByteArray
}
