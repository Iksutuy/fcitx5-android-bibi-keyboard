/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 基于 JCA `AES/GCM/NoPadding` 的条目加解密实现。
 *
 * 每次加密生成新的 96-bit 随机 nonce（禁止复用），每次操作创建独立的 [Cipher] 实例，因此本类
 * 除线程安全的 [SecureRandom] 外无可变状态，可被多线程并发调用。密钥仅来自进程内存中的条目
 * DEK；本类不接触 Android Keystore、数据库、网络或日志，也不持久化任何密钥/明文。
 *
 * @param secureRandom nonce 随机源；测试可注入确定性实现，生产默认使用系统安全随机源。
 */
class AesGcmPhraseCrypto(
    private val secureRandom: SecureRandom = SecureRandom(),
) : PhraseCrypto {

    /**
     * 使用 AES-256-GCM 加密 [plaintext]，并生成全新的 96-bit 随机 nonce。
     *
     * @param key AES-256 条目 DEK。
     * @param plaintext 待加密明文字节（可为空）。
     * @param aad 附加认证数据，必须与解密时一致。
     * @return 包含随机 nonce、带 128-bit 认证标签的密文与当前版本号的对象。
     * @throws PhraseCryptoException [PhraseCryptoError.INVALID_KEY] 表示密钥不是 AES-256；
     * [PhraseCryptoError.ENCRYPTION_FAILED] 表示底层加密失败。异常不包含明文或密钥。
     *
     * 线程安全：每次调用独立创建 [Cipher]，不共享中间状态。
     */
    override fun encrypt(key: SecretKey, plaintext: ByteArray, aad: ByteArray): PhraseCiphertext {
        requireAes256Key(key)
        val nonce = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES).also { secureRandom.nextBytes(it) }
        try {
            val cipher = Cipher.getInstance(PhraseCryptoConstants.TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                key,
                GCMParameterSpec(PhraseCryptoConstants.TAG_SIZE_BITS, nonce),
            )
            cipher.updateAAD(aad)
            val payload = cipher.doFinal(plaintext)
            return PhraseCiphertext(
                nonce = nonce.copyOf(),
                payload = payload,
                version = PhraseCryptoConstants.CURRENT_VERSION,
            )
        } catch (e: GeneralSecurityException) {
            throw PhraseCryptoException(PhraseCryptoError.ENCRYPTION_FAILED, e)
        } catch (e: IllegalArgumentException) {
            throw PhraseCryptoException(PhraseCryptoError.ENCRYPTION_FAILED, e)
        } catch (e: IllegalStateException) {
            throw PhraseCryptoException(PhraseCryptoError.ENCRYPTION_FAILED, e)
        }
    }

    /**
     * 使用 AES-256-GCM 解密 [ciphertext]，并校验 AAD 与认证标签。
     *
     * 校验顺序：密钥 → 版本 → nonce 长度 → 密文最短长度 → GCM 认证。任何不一致都 fail-closed，
     * 不会返回部分明文。
     *
     * @param key AES-256 条目 DEK。
     * @param ciphertext 待解密密文（含版本、nonce 与认证标签）。
     * @param aad 附加认证数据；必须与加密时完全一致。
     * @return 解密后的明文字节（可能为空）。
     * @throws PhraseCryptoException [PhraseCryptoError.INVALID_KEY] 密钥非法；
     * [PhraseCryptoError.UNSUPPORTED_VERSION] 版本不支持；[PhraseCryptoError.INVALID_NONCE] nonce
     * 长度非法；[PhraseCryptoError.INVALID_CIPHERTEXT] 密文过短/为空；
     * [PhraseCryptoError.AUTHENTICATION_FAILED] 认证失败（篡改、错 key、错 AAD）；
     * [PhraseCryptoError.DECRYPTION_FAILED] 其它底层解密错误。
     *
     * 线程安全：每次调用独立创建 [Cipher]，不共享中间状态。
     */
    override fun decrypt(key: SecretKey, ciphertext: PhraseCiphertext, aad: ByteArray): ByteArray {
        requireAes256Key(key)
        if (ciphertext.version != PhraseCryptoConstants.CURRENT_VERSION) {
            throw PhraseCryptoException(PhraseCryptoError.UNSUPPORTED_VERSION)
        }
        if (ciphertext.nonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES) {
            throw PhraseCryptoException(PhraseCryptoError.INVALID_NONCE)
        }
        if (ciphertext.payload.size < PhraseCryptoConstants.TAG_SIZE_BITS / 8) {
            throw PhraseCryptoException(PhraseCryptoError.INVALID_CIPHERTEXT)
        }
        try {
            val cipher = Cipher.getInstance(PhraseCryptoConstants.TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(PhraseCryptoConstants.TAG_SIZE_BITS, ciphertext.nonce),
            )
            cipher.updateAAD(aad)
            return cipher.doFinal(ciphertext.payload)
        } catch (e: AEADBadTagException) {
            throw PhraseCryptoException(PhraseCryptoError.AUTHENTICATION_FAILED, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseCryptoException(PhraseCryptoError.DECRYPTION_FAILED, e)
        } catch (e: IllegalArgumentException) {
            throw PhraseCryptoException(PhraseCryptoError.DECRYPTION_FAILED, e)
        } catch (e: IllegalStateException) {
            throw PhraseCryptoException(PhraseCryptoError.DECRYPTION_FAILED, e)
        }
    }

    /**
     * 校验密钥必须为可用的 AES-256 密钥。
     *
     * @param key 待校验密钥。
     * @throws PhraseCryptoException [PhraseCryptoError.INVALID_KEY] 密钥不合法时抛出。
     */
    private fun requireAes256Key(key: SecretKey) {
        if (!PhraseCryptoConstants.isAes256Key(key)) {
            throw PhraseCryptoException(PhraseCryptoError.INVALID_KEY)
        }
    }
}
