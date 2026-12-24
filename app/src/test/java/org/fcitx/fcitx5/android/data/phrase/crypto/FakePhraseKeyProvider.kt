/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 测试用 [PhraseKeyProvider]：使用进程内软件 KEK 与真实 AES-GCM 完成包装/解包，模拟 Android
 * Keystore auth-per-use 行为，并记录调用次数与 AAD 供断言。
 *
 * 仅存在于 test 源集，不进入生产 APK；不模拟真实 Keystore 的用户认证强制（由
 * `AndroidPhraseKeyProvider` 与真机验收覆盖）。可通过 [invalidated] 模拟密钥永久失效。
 *
 * @param initialKek 预置 KEK；用于模拟进程重启后从 Keystore 读回同一个 KEK。null 表示首次生成。
 */
class FakePhraseKeyProvider(initialKek: SecretKey? = null) : PhraseKeyProvider {
    /** 保护 KEK 与 AAD 记录的锁。 */
    private val lock = Any()

    /** 当前软件 KEK；null 表示尚未创建。 */
    private var kek: SecretKey? = initialKek

    /** 是否模拟 KEK 已被永久失效（例如生物识别重新录入）；只影响 beginWrap/beginUnwrap。 */
    @Volatile
    var invalidated: Boolean = false

    /** `isStrongBiometricAvailable` 的返回值，默认 true。 */
    @Volatile
    var strongBiometricAvailable: Boolean = true

    /** `canUseDeviceCredential` 的返回值，默认 true。 */
    @Volatile
    var deviceCredentialAvailable: Boolean = true

    /** `isKeyHardwareBacked` 的返回值，默认 false。 */
    @Volatile
    var hardwareBacked: Boolean = false

    /** createKey 调用次数。 */
    val createKeyCalls = AtomicInteger()

    /** beginWrap 调用次数。 */
    val beginWrapCalls = AtomicInteger()

    /** finishWrap 调用次数（用于断言认证成功前未生成/包装 DEK）。 */
    val finishWrapCalls = AtomicInteger()

    /** beginUnwrap 调用次数。 */
    val beginUnwrapCalls = AtomicInteger()

    /** finishUnwrap 调用次数。 */
    val finishUnwrapCalls = AtomicInteger()

    /** invalidateIfNeeded 调用次数。 */
    val invalidateCalls = AtomicInteger()

    /** beginWrap 收到的 AAD 副本列表。 */
    private val wrapAadList = mutableListOf<ByteArray>()

    /** beginUnwrap 收到的 AAD 副本列表。 */
    private val unwrapAadList = mutableListOf<ByteArray>()

    /** 返回当前 KEK 的引用（测试用于模拟重启后复用同一 KEK）。 */
    val currentKek: SecretKey?
        get() = synchronized(lock) { kek }

    /** beginWrap 收到的 AAD 副本快照。 */
    val wrapAads: List<ByteArray>
        get() = synchronized(lock) { wrapAadList.map { it.copyOf() } }

    /** beginUnwrap 收到的 AAD 副本快照。 */
    val unwrapAads: List<ByteArray>
        get() = synchronized(lock) { unwrapAadList.map { it.copyOf() } }

    /**
     * 判断强生物识别是否可用（由测试配置决定）。
     *
     * @return [strongBiometricAvailable]。
     */
    override fun isStrongBiometricAvailable(): Boolean = strongBiometricAvailable

    /**
     * 判断设备凭据是否可用（由测试配置决定）。
     *
     * @return [deviceCredentialAvailable]。
     */
    override fun canUseDeviceCredential(): Boolean = deviceCredentialAvailable

    /**
     * 创建或复用软件 KEK。
     *
     * @return 已存在的 KEK；不存在时生成新的随机 AES-256 KEK。
     */
    override fun createKey(): SecretKey {
        createKeyCalls.incrementAndGet()
        return synchronized(lock) {
            kek ?: newKek().also { kek = it }
        }
    }

    /**
     * 初始化用于包装 DEK 的 AES-GCM 加密 Cipher，并绑定 AAD。
     *
     * @param key 待使用的 KEK（由管理器传入）。
     * @param aad 包装 AAD。
     * @return 已初始化且已 updateAAD 的 Cipher。
     * @throws PhraseKeyException [PhraseKeyError.KEY_INVALIDATED] 模拟密钥失效时抛出。
     */
    override fun beginWrap(key: SecretKey, aad: ByteArray): Cipher {
        beginWrapCalls.incrementAndGet()
        synchronized(lock) { wrapAadList.add(aad.copyOf()) }
        if (invalidated) {
            throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED)
        }
        val nonce = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES).also { random.nextBytes(it) }
        return try {
            Cipher.getInstance(PhraseCryptoConstants.TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(PhraseCryptoConstants.TAG_SIZE_BITS, nonce))
                updateAAD(aad)
            }
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        }
    }

    /**
     * 完成 DEK 包装，返回 wrappedDek 与 wrapNonce。
     *
     * @param cipher [beginWrap] 返回的 Cipher。
     * @param dek 待包装的 AES-256 DEK。
     * @return 包装结果。
     * @throws PhraseKeyException 包装失败时抛出 [PhraseKeyError.WRAP_FAILED]。
     */
    override fun finishWrap(cipher: Cipher, dek: SecretKey): WrappedDek {
        finishWrapCalls.incrementAndGet()
        val dekBytes = dek.encoded
        if (dekBytes == null || dekBytes.size != PhraseCryptoConstants.KEY_SIZE_BYTES) {
            throw PhraseKeyException(PhraseKeyError.INVALID_DEK)
        }
        try {
            val wrapped = cipher.doFinal(dekBytes)
            val nonce = cipher.iv
            if (wrapped.isEmpty() || nonce == null || nonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES) {
                throw PhraseKeyException(PhraseKeyError.WRAP_FAILED)
            }
            return WrappedDek(wrapped, nonce.copyOf())
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        } catch (e: IllegalStateException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        } finally {
            dekBytes.fill(0)
        }
    }

    /**
     * 初始化用于解包 DEK 的 AES-GCM 解密 Cipher，并绑定 AAD。
     *
     * @param ciphertext 待解包的 wrappedDek 与 nonce。
     * @param aad 包装 AAD。
     * @return 已初始化且已 updateAAD 的 Cipher。
     * @throws PhraseKeyException 密钥缺失/失效或参数非法时抛出。
     */
    override fun beginUnwrap(ciphertext: WrappedDek, aad: ByteArray): Cipher {
        beginUnwrapCalls.incrementAndGet()
        synchronized(lock) { unwrapAadList.add(aad.copyOf()) }
        if (invalidated) {
            throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED)
        }
        if (ciphertext.wrappedDek.isEmpty() || ciphertext.wrapNonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES) {
            throw PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK)
        }
        val key = synchronized(lock) { kek } ?: throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE)
        return try {
            Cipher.getInstance(PhraseCryptoConstants.TRANSFORMATION).apply {
                init(
                    Cipher.DECRYPT_MODE,
                    key,
                    GCMParameterSpec(PhraseCryptoConstants.TAG_SIZE_BITS, ciphertext.wrapNonce),
                )
                updateAAD(aad)
            }
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        }
    }

    /**
     * 完成 DEK 解包。
     *
     * @param cipher [beginUnwrap] 返回的 Cipher。
     * @param ciphertext 待解包的 wrappedDek 与 nonce。
     * @return 解包出的 AES-256 DEK。
     * @throws PhraseKeyException 认证失败或长度非法时抛出。
     */
    override fun finishUnwrap(cipher: Cipher, ciphertext: WrappedDek): SecretKey {
        finishUnwrapCalls.incrementAndGet()
        if (ciphertext.wrappedDek.isEmpty() || ciphertext.wrapNonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES) {
            throw PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK)
        }
        try {
            val dekBytes = cipher.doFinal(ciphertext.wrappedDek)
            try {
                if (dekBytes.size != PhraseCryptoConstants.KEY_SIZE_BYTES) {
                    throw PhraseKeyException(PhraseKeyError.INVALID_DEK)
                }
                return SecretKeySpec(dekBytes, PhraseCryptoConstants.KEY_ALGORITHM)
            } finally {
                dekBytes.fill(0)
            }
        } catch (e: AEADBadTagException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        }
    }

    /**
     * 模拟失效清理：若标记为失效则丢弃当前 KEK 并清除标记。
     */
    override fun invalidateIfNeeded() {
        invalidateCalls.incrementAndGet()
        synchronized(lock) {
            if (invalidated) {
                kek = null
                invalidated = false
            }
        }
    }

    /**
     * 返回测试配置的硬件保护标记。
     *
     * @return [hardwareBacked]。
     */
    override fun isKeyHardwareBacked(): Boolean = hardwareBacked

    /** 生成随机 AES-256 软件 KEK。 */
    private fun newKek(): SecretKey {
        val bytes = ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES)
        try {
            random.nextBytes(bytes)
            return SecretKeySpec(bytes, PhraseCryptoConstants.KEY_ALGORITHM)
        } finally {
            bytes.fill(0)
        }
    }

    /** 测试专用随机源；仅用于生成 nonce/KEK，不参与安全边界证明。 */
    private companion object {
        val random = SecureRandom()
    }
}
