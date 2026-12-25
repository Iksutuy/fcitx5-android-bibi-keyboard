/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKey

/**
 * 测试用 [PhraseCrypto]：委托真实 [AesGcmPhraseCrypto] 完成加解密，并记录调用次数与 AAD，
 * 供 PhraseVaultManager 测试断言 AAD 绑定与“锁定不触发加解密”。
 *
 * 仅存在于 test 源集；不进入生产 APK。
 */
class FakePhraseCrypto : PhraseCrypto {
    /** 真实 AES-GCM 实现，保证测试中的密文与生产格式一致。 */
    private val delegate = AesGcmPhraseCrypto()

    /** 保护 AAD 记录列表的锁。 */
    private val lock = Any()

    /** encrypt 调用次数。 */
    val encryptCalls = AtomicInteger()

    /** decrypt 调用次数。 */
    val decryptCalls = AtomicInteger()

    /** encrypt 收到的 AAD 副本列表。 */
    private val encryptAadList = mutableListOf<ByteArray>()

    /** decrypt 收到的 AAD 副本列表。 */
    private val decryptAadList = mutableListOf<ByteArray>()

    /** encrypt 收到的 AAD 副本快照。 */
    val encryptAads: List<ByteArray>
        get() = synchronized(lock) { encryptAadList.map { it.copyOf() } }

    /** decrypt 收到的 AAD 副本快照。 */
    val decryptAads: List<ByteArray>
        get() = synchronized(lock) { decryptAadList.map { it.copyOf() } }

    /**
     * 记录 AAD 并委托真实 AES-256-GCM 加密。
     *
     * @param key AES-256 DEK。
     * @param plaintext 待加密明文。
     * @param aad 附加认证数据。
     * @return 密文结果。
     */
    override fun encrypt(key: SecretKey, plaintext: ByteArray, aad: ByteArray): PhraseCiphertext {
        encryptCalls.incrementAndGet()
        synchronized(lock) { encryptAadList.add(aad.copyOf()) }
        return delegate.encrypt(key, plaintext, aad)
    }

    /**
     * 记录 AAD 并委托真实 AES-256-GCM 解密。
     *
     * @param key AES-256 DEK。
     * @param ciphertext 待解密密文。
     * @param aad 附加认证数据。
     * @return 明文字节。
     */
    override fun decrypt(key: SecretKey, ciphertext: PhraseCiphertext, aad: ByteArray): ByteArray {
        decryptCalls.incrementAndGet()
        synchronized(lock) { decryptAadList.add(aad.copyOf()) }
        return delegate.decrypt(key, ciphertext, aad)
    }
}
