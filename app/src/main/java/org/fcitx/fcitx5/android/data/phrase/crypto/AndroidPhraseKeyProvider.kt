/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.biometric.BiometricManager
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * 基于 Android Keystore 的 [PhraseKeyProvider] 生产实现。
 *
 * KEK 固定 alias [KEK_ALIAS]，算法 `AES/GCM/NoPadding`、AES-256、`setUserAuthenticationRequired(true)`；
 * API 30+ 使用 `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG | AUTH_DEVICE_CREDENTIAL)`，
 * API 23–29 仅强生物识别（auth-per-use + CryptoObject）。API 24+ 调用
 * `setInvalidatedByBiometricEnrollment(true)`；API 23 不支持该能力，属于已知限制（新增/删除生物识别
 * 不会自动失效 KEK），必须在文档与真机验收中记录。
 *
 * 安全边界：KEK 永不导出；DEK 只在认证成功后由管理器生成/解包于进程内存；本类不持久化 DEK，
 * 不记录日志，不访问网络。Keystore 可能由软件实现（无 TEE），[isKeyHardwareBacked] 返回 false 时
 * 界面/文档必须明确警告，不能假设硬件支撑。
 *
 * 线程安全：除 Android Keystore 自身外无可变状态；[Cipher] 与 [SecretKey] 按调用创建/传入。
 * 所有失败均映射为 [PhraseKeyException]，不返回伪造密钥或明文。
 *
 * @param context 用于获取 `BiometricManager`/`KeyguardManager` 的 Context（内部使用 applicationContext）。
 */
class AndroidPhraseKeyProvider(context: Context) : PhraseKeyProvider {

    /** 应用级 Context，避免持有 Activity 引用。 */
    private val appContext: Context = context.applicationContext ?: context

    /** 判断强生物识别当前是否可用且已录入。 */
    override fun isStrongBiometricAvailable(): Boolean = try {
        BiometricManager.from(appContext)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    } catch (e: RuntimeException) {
        false
    }

    /** 仅在 API 30+ 且设备设置安全锁屏时允许设备凭据降级。 */
    override fun canUseDeviceCredential(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val keyguardManager = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            ?: return false
        return keyguardManager.isDeviceSecure
    }

    /**
     * 获取或创建 KEK。
     *
     * alias 已存在时按 [PhraseVaultPolicy.isCompatibleKek] 检查算法、密钥长度、GCM/NoPadding、按次
     * 认证要求与认证类型是否兼容：兼容则复用（避免上次认证取消后无谓重建），不兼容则 fail-closed
     * 抛出 [PhraseKeyError.KEY_UNAVAILABLE]，不会静默覆盖、删除或升级旧 KEK。旧 KEK 兼容策略：
     * 仅强生物识别/带正时间窗口/非 AES-256/缺少设备凭据位等旧配置一律不兼容；旧 DEK 包装可能仍
     * 依赖旧 KEK，只有在用户确认清空加密条目并走显式重置流程（[invalidateIfNeeded] + 重建）后
     * 才能替换。不存在时按当前 API 生成。
     *
     * 失效映射与 [beginUnwrap] 的 `loadKek` 保持一致：`UnrecoverableKeyException` 的 cause 为
     * `KeyPermanentlyInvalidatedException` 时统一抛 [PhraseKeyError.KEY_INVALIDATED]；其它 Keystore
     * 读取失败在 create 路径映射为 [PhraseKeyError.KEY_CREATION_FAILED]，不会误报为“密钥失效”。
     *
     * OEM 兼容：部分小米/OPPO 设备的 Keymaster 会拒绝 `setInvalidatedByBiometricEnrollment(true)`
     * 并抛出 `ProviderException`。首次生成失败时仅对该异常做一次降级重试（false）；成功生成的
     * KEK 仍是 AES-256-GCM、auth-per-use、强生物/设备凭据，但该设备上新增/删除生物识别不会自动
     * 失效 KEK（安全残余，必须在真机验收记录中标注）。重试仍失败则 fail-closed，不删除/覆盖旧 alias。
     *
     * @return Android Keystore 中的 AES-256 KEK 引用。
     * @throws PhraseKeyException [PhraseKeyError.KEY_UNAVAILABLE] 旧 KEK 不兼容/Alias 类型异常；
     * [PhraseKeyError.KEY_INVALIDATED] 已有 KEK 已永久失效；
     * [PhraseKeyError.KEY_CREATION_FAILED] 创建/读取失败。
     */
    override fun createKey(): SecretKey {
        val keyStore = loadKeyStore()
        try {
            if (keyStore.containsAlias(KEK_ALIAS)) {
                val existing = keyStore.getKey(KEK_ALIAS, null)
                if (existing !is SecretKey || !isCompatibleKek(existing)) {
                    throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE)
                }
                return existing
            }
            return try {
                generateKey(invalidateOnBiometricEnrollment = true)
            } catch (e: ProviderException) {
                // 某些 OEM Keymaster 拒绝显式 true 的失效标志；仅对此异常降级重试一次。
                if (!PhraseKeygenFallbackPolicy.shouldRetryWithoutBiometricInvalidation(e)) throw e
                generateKey(invalidateOnBiometricEnrollment = false)
            }
        } catch (e: PhraseKeyException) {
            throw e
        } catch (e: UnrecoverableKeyException) {
            if (e.cause is KeyPermanentlyInvalidatedException) {
                throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED, e)
            }
            throw PhraseKeyException(PhraseKeyError.KEY_CREATION_FAILED, e)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.KEY_CREATION_FAILED, e)
        } catch (e: RuntimeException) {
            throw PhraseKeyException(PhraseKeyError.KEY_CREATION_FAILED, e)
        }
    }

    /**
     * 初始化用于包装 DEK 的加密 Cipher，并绑定包装 AAD。
     *
     * 使用 Android Keystore 生成的随机 IV（`setRandomizedEncryptionRequired(true)` 下不允许调用方
     * 指定 IV）；返回的 Cipher 需放入 `BiometricPrompt.CryptoObject`，认证成功后再调用 [finishWrap]。
     *
     * @param key [createKey] 返回的 KEK。
     * @param aad 包装 AAD（[PhraseAad.wrap]）。
     * @return 已初始化并已 `updateAAD` 的加密 Cipher。
     * @throws PhraseKeyException 密钥非法/失效或初始化失败时抛出。
     */
    override fun beginWrap(key: SecretKey, aad: ByteArray): Cipher {
        if (key.algorithm != KeyProperties.KEY_ALGORITHM_AES) {
            throw PhraseKeyException(PhraseKeyError.INVALID_KEK)
        }
        try {
            val cipher = Cipher.getInstance(PhraseCryptoConstants.TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            return cipher
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED, e)
        } catch (e: UserNotAuthenticatedException) {
            throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        } catch (e: IllegalArgumentException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        } catch (e: IllegalStateException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        }
    }

    /**
     * 在用户认证成功后完成 DEK 包装。
     *
     * 若 Cipher 未经过 `CryptoObject` 认证，Keystore 会在 `doFinal` 拒绝，本方法映射为
     * [PhraseKeyError.WRAP_FAILED]；不会返回伪造的包装结果。
     *
     * @param cipher [beginWrap] 返回且已认证的 Cipher。
     * @param dek 认证成功后生成的 AES-256 DEK。
     * @return wrappedDek 与 Keystore 随机 IV（作为 wrapNonce）。
     * @throws PhraseKeyException 认证未完成、密钥失效或包装失败时抛出。
     */
    override fun finishWrap(cipher: Cipher, dek: SecretKey): WrappedDek {
        val dekBytes = dek.encoded
        if (dek.algorithm != KeyProperties.KEY_ALGORITHM_AES ||
            dekBytes == null ||
            dekBytes.size != PhraseCryptoConstants.KEY_SIZE_BYTES
        ) {
            throw PhraseKeyException(PhraseKeyError.INVALID_DEK)
        }
        try {
            val wrapped = cipher.doFinal(dekBytes)
            val nonce = cipher.iv
            if (wrapped.isEmpty() || nonce == null ||
                nonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES
            ) {
                throw PhraseKeyException(PhraseKeyError.WRAP_FAILED)
            }
            return WrappedDek(wrapped, nonce.copyOf())
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED, e)
        } catch (e: UserNotAuthenticatedException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        } catch (e: IllegalStateException) {
            throw PhraseKeyException(PhraseKeyError.WRAP_FAILED, e)
        } finally {
            dekBytes.fill(0)
        }
    }

    /**
     * 初始化用于解包 DEK 的解密 Cipher，绑定 wrapNonce 与包装 AAD。
     *
     * @param ciphertext 数据库中的 wrappedDek 与 wrapNonce。
     * @param aad 包装 AAD（含当前 keyVersion）。
     * @return 已初始化并已 `updateAAD` 的解密 Cipher。
     * @throws PhraseKeyException [PhraseKeyError.KEY_INVALIDATED] 已失效；
     * [PhraseKeyError.KEY_UNAVAILABLE] KEK 不存在/不可用；[PhraseKeyError.INVALID_WRAPPED_DEK]
     * 数据格式非法；[PhraseKeyError.UNWRAP_FAILED] 初始化失败。
     */
    override fun beginUnwrap(ciphertext: WrappedDek, aad: ByteArray): Cipher {
        if (ciphertext.wrappedDek.isEmpty() ||
            ciphertext.wrapNonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES
        ) {
            throw PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK)
        }
        val key = loadKek() ?: throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE)
        try {
            val cipher = Cipher.getInstance(PhraseCryptoConstants.TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(PhraseCryptoConstants.TAG_SIZE_BITS, ciphertext.wrapNonce),
            )
            cipher.updateAAD(aad)
            return cipher
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED, e)
        } catch (e: UserNotAuthenticatedException) {
            throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
        } catch (e: java.security.InvalidAlgorithmParameterException) {
            throw PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK, e)
        } catch (e: java.security.InvalidKeyException) {
            throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        } catch (e: IllegalArgumentException) {
            throw PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK, e)
        } catch (e: IllegalStateException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        }
    }

    /**
     * 在用户认证成功后完成 DEK 解包。
     *
     * 校验 GCM 认证标签（AAD/groupId/keyVersion/wrapped 任一不匹配都会失败）；输出必须为 32 字节，
     * 否则 fail-closed。临时明文字节在构造 [SecretKey] 后清零。
     *
     * @param cipher [beginUnwrap] 返回且已认证的 Cipher。
     * @param ciphertext 与 [beginUnwrap] 相同的 wrappedDek/nonce。
     * @return 解包出的 AES-256 DEK。
     * @throws PhraseKeyException 认证未完成、认证标签失败、密钥失效或 DEK 长度非法时抛出。
     */
    override fun finishUnwrap(cipher: Cipher, ciphertext: WrappedDek): SecretKey {
        if (ciphertext.wrappedDek.isEmpty() ||
            ciphertext.wrapNonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES
        ) {
            throw PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK)
        }
        try {
            val dekBytes = cipher.doFinal(ciphertext.wrappedDek)
            try {
                if (dekBytes.size != PhraseCryptoConstants.KEY_SIZE_BYTES) {
                    throw PhraseKeyException(PhraseKeyError.INVALID_DEK)
                }
                // SecretKeySpec 会复制字节数组；随后清零临时明文，避免明文长期驻留内存。
                return javax.crypto.spec.SecretKeySpec(dekBytes, KeyProperties.KEY_ALGORITHM_AES)
            } finally {
                dekBytes.fill(0)
            }
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED, e)
        } catch (e: UserNotAuthenticatedException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        } catch (e: AEADBadTagException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        } catch (e: IllegalStateException) {
            throw PhraseKeyException(PhraseKeyError.UNWRAP_FAILED, e)
        }
    }

    /**
     * 检测当前 KEK 是否已永久失效；若检测到失效则删除 alias，否则不删除。
     *
     * 通过初始化一个不执行 `doFinal` 的 Cipher 触发失效检查；有效但未认证的密钥可能抛出
     * [UserNotAuthenticatedException]，此时不删除。无法判定时的异常被吞掉（不删除仍可用密钥），
     * 因此正常解锁路径不应依赖本方法自动恢复；仅在用户确认清空加密条目后调用。
     */
    override fun invalidateIfNeeded() {
        try {
            val keyStore = loadKeyStore()
            if (!keyStore.containsAlias(KEK_ALIAS)) return
            val key = keyStore.getKey(KEK_ALIAS, null) as? SecretKey ?: return
            val probe = Cipher.getInstance(PhraseCryptoConstants.TRANSFORMATION)
            try {
                probe.init(Cipher.ENCRYPT_MODE, key)
            } catch (e: KeyPermanentlyInvalidatedException) {
                keyStore.deleteEntry(KEK_ALIAS)
            } catch (e: UserNotAuthenticatedException) {
                // 密钥仍有效，只是当前未认证；不删除。
            }
        } catch (e: Exception) {
            // 无法安全判定时不删除已有密钥，避免误删仍可用的 KEK。
        }
    }

    /**
     * 查询当前 KEK 是否位于安全硬件（TEE/StrongBox）。
     *
     * @return alias 存在且 `KeyInfo.isInsideSecureHardware` 为 true 时返回 true；否则 false。
     */
    override fun isKeyHardwareBacked(): Boolean =
        try {
            val keyStore = loadKeyStore()
            val key = keyStore.getKey(KEK_ALIAS, null) as? SecretKey ?: return false
            keyInfoOf(key)?.isInsideSecureHardware == true
        } catch (e: Exception) {
            false
        }

    /**
     * 加载 AndroidKeyStore。
     *
     * @return 已加载的 KeyStore。
     * @throws PhraseKeyException [PhraseKeyError.KEY_UNAVAILABLE] 加载失败时抛出。
     */
    private fun loadKeyStore(): java.security.KeyStore = try {
        java.security.KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    } catch (e: GeneralSecurityException) {
        throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
    } catch (e: IOException) {
        throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
    } catch (e: RuntimeException) {
        throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
    }

    /**
     * 读取 alias 对应的 KEK。
     *
     * @return KEK；alias 不存在返回 null。
     * @throws PhraseKeyException [PhraseKeyError.KEY_INVALIDATED] 已失效；
     * [PhraseKeyError.KEY_UNAVAILABLE] 读取失败或 alias 不是 AES SecretKey。
     */
    private fun loadKek(): SecretKey? {
        val keyStore = loadKeyStore()
        return try {
            when (val key = keyStore.getKey(KEK_ALIAS, null)) {
                null -> null
                !is SecretKey -> throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE)
                else -> {
                    if (key.algorithm != KeyProperties.KEY_ALGORITHM_AES) {
                        throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE)
                    }
                    key
                }
            }
        } catch (e: PhraseKeyException) {
            throw e
        } catch (e: UnrecoverableKeyException) {
            if (e.cause is KeyPermanentlyInvalidatedException) {
                throw PhraseKeyException(PhraseKeyError.KEY_INVALIDATED, e)
            }
            throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
        } catch (e: GeneralSecurityException) {
            throw PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE, e)
        }
    }

    /**
     * 读取密钥的 [KeyInfo]。
     *
     * @param key Keystore 中的 AES SecretKey。
     * @return KeyInfo；读取失败返回 null（调用方按不兼容/非硬件处理）。
     */
    private fun keyInfoOf(key: SecretKey): KeyInfo? = try {
        val factory = SecretKeyFactory.getInstance(key.algorithm, KEYSTORE_PROVIDER)
        factory.getKeySpec(key, KeyInfo::class.java) as? KeyInfo
    } catch (e: Exception) {
        null
    }

    /**
     * 校验已有 KEK 是否与当前安全参数兼容（委托 [PhraseVaultPolicy.isCompatibleKek]）。
     *
     * 仅当 AES-256、GCM/NoPadding、必须用户认证、auth-per-use，且 API 30+ 的认证类型同时包含强
     * 生物识别与设备凭据时兼容。旧 KEK（例如仅强生物识别、带正时间窗口或缺少设备凭据位）一律
     * 返回 false，由 [createKey] fail-closed 抛 [PhraseKeyError.KEY_UNAVAILABLE]；不会删除/覆盖旧
     * KEK（旧 DEK 包装可能仍依赖它），必须经用户确认后的显式重置流程处理。
     *
     * @param key 已有 KEK。
     * @return 兼容可复用返回 true；KeyInfo 读取失败返回 false。
     */
    private fun isCompatibleKek(key: SecretKey): Boolean {
        if (key.algorithm != KeyProperties.KEY_ALGORITHM_AES) return false
        val info = keyInfoOf(key) ?: return false
        val apiLevel = Build.VERSION.SDK_INT
        val requiredMask = if (apiLevel >= Build.VERSION_CODES.R) {
            KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
        } else {
            0
        }
        return PhraseVaultPolicy.isCompatibleKek(
            apiLevel = apiLevel,
            algorithm = key.algorithm,
            keySizeBits = info.keySize,
            blockModes = info.blockModes,
            encryptionPaddings = info.encryptionPaddings,
            userAuthenticationRequired = info.isUserAuthenticationRequired,
            authenticationValidityDurationSeconds = info.userAuthenticationValidityDurationSeconds,
            userAuthenticationType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) info.userAuthenticationType else 0,
            requiredAuthenticationTypeMask = requiredMask,
        )
    }

    /**
     * 按当前 API 构造 KEK 的 KeyGenParameterSpec。
     *
     * - 固定 alias [KEK_ALIAS]、用途 ENCRYPT/DECRYPT、AES-256、GCM/NoPadding、随机 IV、强制用户认证；
     * - API 30+：`setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG | AUTH_DEVICE_CREDENTIAL)`；
     * - API 23–29：不调用 API 30 方法，由 auth-per-use 默认值 + `CryptoObject` 仅强生物授权；
     * - API 24+：`setInvalidatedByBiometricEnrollment(true)`；API 23 显式跳过并记录限制。
     *
     * @return 用于生成 KEK 的 KeyGenParameterSpec。
     */
    private fun buildKeyGenParameterSpec(
        invalidateOnBiometricEnrollment: Boolean = true,
    ): KeyGenParameterSpec {
        val apiLevel = Build.VERSION.SDK_INT
        val builder = KeyGenParameterSpec.Builder(
            KEK_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(PhraseCryptoConstants.KEY_SIZE_BYTES * 8)
            .setUserAuthenticationRequired(true)
            .setRandomizedEncryptionRequired(true)

        if (PhraseVaultPolicy.keyProtectionFor(apiLevel) ==
            PhraseKeyProtection.AUTH_PER_USE_BIOMETRIC_OR_DEVICE_CREDENTIAL &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        ) {
            builder.setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setInvalidatedByBiometricEnrollment(
                invalidateOnBiometricEnrollment &&
                    PhraseVaultPolicy.shouldInvalidateKeyOnBiometricEnrollment(apiLevel),
            )
        }
        return builder.build()
    }

    /**
     * 按给定失效标志生成 KEK；供 [createKey] 在 OEM 拒绝失效标志时做一次兼容重试。
     *
     * @param invalidateOnBiometricEnrollment 是否请求生物识别变更时失效 KEK。
     * @return 新生成的 AES-256 SecretKey。
     */
    private fun generateKey(invalidateOnBiometricEnrollment: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(buildKeyGenParameterSpec(invalidateOnBiometricEnrollment))
        return generator.generateKey()
    }

    /** Android Keystore 与 KEK 的固定常量。 */
    companion object {
        /** 加密分组 KEK 的固定 Keystore alias。 */
        const val KEK_ALIAS: String = "phrase_vault_kek_v1"

        /** Android Keystore provider 名称。 */
        const val KEYSTORE_PROVIDER: String = "AndroidKeyStore"
    }
}
