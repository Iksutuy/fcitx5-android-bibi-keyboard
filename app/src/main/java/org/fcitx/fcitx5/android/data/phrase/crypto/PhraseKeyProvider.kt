/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import javax.crypto.Cipher
import javax.crypto.SecretKey

/**
 * 被 KEK 包装后的 DEK 模型。
 *
 * [wrappedDek] 为 AES-GCM 密文（含认证标签），[wrapNonce] 为包装时使用的 96-bit 随机 nonce；
 * 二者会与 `keyVersion` 一起写入加密分组元数据，但本模型不包含版本。数组按内容参与相等性比较，
 * [toString] 已脱敏；不得把本对象字节写入日志、崩溃报告或备份。
 *
 * @property wrappedDek 被 KEK 包装后的 DEK 密文（非空）。
 * @property wrapNonce 包装用 96-bit nonce（12 字节）。
 */
data class WrappedDek(
    val wrappedDek: ByteArray,
    val wrapNonce: ByteArray,
) {
    /**
     * 按字节内容比较两个包装结果。
     *
     * @param other 待比较对象。
     * @return wrappedDek 与 wrapNonce 都相同时返回 true。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WrappedDek) return false
        return wrappedDek.contentEquals(other.wrappedDek) && wrapNonce.contentEquals(other.wrapNonce)
    }

    /**
     * 与 [equals] 一致的哈希值。
     *
     * @return 组合哈希。
     */
    override fun hashCode(): Int {
        var result = wrappedDek.contentHashCode()
        result = 31 * result + wrapNonce.contentHashCode()
        return result
    }

    /**
     * 返回不包含密钥字节的调试字符串。
     *
     * @return 已脱敏描述。
     */
    override fun toString(): String = "WrappedDek(wrappedDek=<redacted>, wrapNonce=<redacted>)"
}

/**
 * 密钥提供者失败原因。
 *
 * 错误码用于解锁错误映射与测试断言；任何实现都不得在异常消息中放入 KEK、DEK、密文或 nonce。
 */
enum class PhraseKeyError {
    /** Keystore/alias 不可用，或已有包装 DEK 但对应 KEK 不存在。 */
    KEY_UNAVAILABLE,

    /** 创建 KEK 失败（设备不支持、Keystore 异常、已有不兼容 KEK 等）。 */
    KEY_CREATION_FAILED,

    /** KEK 已永久失效（例如锁屏凭据被移除/重置，或生物识别重新录入触发失效）。 */
    KEY_INVALIDATED,

    /** 传入的 KEK 不是期望的 AES KEK。 */
    INVALID_KEK,

    /** 待包装/解包出的 DEK 不是 32 字节 AES-256 key。 */
    INVALID_DEK,

    /** wrappedDek/wrapNonce 为空或 nonce 长度非法。 */
    INVALID_WRAPPED_DEK,

    /** 包装 DEK 失败（包含未完成用户认证导致的失败）。 */
    WRAP_FAILED,

    /** 解包 DEK 失败（认证失败、密钥不匹配、wrapped 数据损坏等）。 */
    UNWRAP_FAILED,
}

/**
 * 密钥提供者异常。
 *
 * 消息只包含 [error] 的错误码名；[cause] 仅供调试，不得把其 message 或堆栈中的敏感字段展示给
 * 用户或写入日志/崩溃附加信息。
 *
 * @property error 机器可判定的失败原因。
 * @param error 失败原因。
 * @param cause 底层异常。
 */
class PhraseKeyException(
    val error: PhraseKeyError,
    cause: Throwable? = null,
) : Exception("Phrase key operation failed: ${error.name}", cause)

/**
 * 加密分组 KEK/DEK 包装抽象。
 *
 * 生产实现 [AndroidPhraseKeyProvider] 使用 Android Keystore 中不可导出的 auth-per-use AES-256
 * KEK 包装随机 DEK；[beginWrap]/[beginUnwrap] 返回的 [Cipher] 必须交给
 * `BiometricPrompt.CryptoObject`，只有用户认证成功后 `finishWrap`/`finishUnwrap` 才能完成操作。
 *
 * 与计划草图相比，`beginWrap`/`beginUnwrap` 增加 `aad` 参数（包装 AAD 必须绑定 groupId 与
 * keyVersion），`finishUnwrap` 增加 `ciphertext` 参数（解密必须先初始化 Cipher、认证后再 feed
 * 密文）；这是实现 AAD 绑定与 auth-per-use `CryptoObject` 流程所必需的最小调整。
 *
 * 实现不得持久化 DEK、不得导出 KEK、不得把密钥/密文写入日志；所有方法失败时 fail-closed，
 * 不返回伪造/明文密钥。线程模型由实现规定；生产实现除 Keystore 外无可变状态，可被 UI 线程与
 * 后台线程调用（但同一 pending Cipher 只应由一次认证流程使用）。
 */
interface PhraseKeyProvider {
    /**
     * 查询强生物识别（Class 3 / BIOMETRIC_STRONG）当前是否可用且已录入。
     *
     * @return 可用返回 true；无硬件、未录入或被锁定返回 false。不得抛出未捕获异常。
     */
    fun isStrongBiometricAvailable(): Boolean

    /**
     * 查询是否允许使用设备锁屏凭据作为降级认证。
     *
     * 仅在 API 30+ 且设备设置了安全锁屏（PIN/图案/密码）时返回 true；API 23–29 始终 false，
     * 对应界面必须明确提示不支持设备凭据降级，不得静默改为明文。
     *
     * @return 允许设备凭据降级返回 true，否则 false。
     */
    fun canUseDeviceCredential(): Boolean

    /**
     * 获取或创建用于包装 DEK 的 KEK。
     *
     * 若 alias 已存在且与当前安全参数兼容，应复用已有 KEK（例如上次初始化认证取消后留下的
     * KEK），避免无意义重建；不存在时创建 auth-per-use AES-256-GCM KEK。KEK 永不导出。
     *
     * @return 可用的 AES-256 [SecretKey]（Android Keystore 引用）。
     * @throws PhraseKeyException [PhraseKeyError.KEY_INVALIDATED] 表示已有 KEK 已失效；
     * [PhraseKeyError.KEY_CREATION_FAILED]/[PhraseKeyError.KEY_UNAVAILABLE] 表示创建或读取失败。
     */
    fun createKey(): SecretKey

    /**
     * 初始化用于包装 DEK 的加密 Cipher，并绑定 AAD。
     *
     * 调用方必须把返回的 Cipher 放入 `BiometricPrompt.CryptoObject`；认证成功后再调用
     * [finishWrap]。本方法不得生成 DEK；DEK 只能在认证成功后生成。
     *
     * @param key [createKey] 返回的 KEK。
     * @param aad 包装 AAD，必须为 [PhraseAad.wrap] 生成的值。
     * @return 已初始化并已调用 `updateAAD` 的加密 Cipher。
     * @throws PhraseKeyException [PhraseKeyError.KEY_INVALIDATED]/[PhraseKeyError.INVALID_KEK]/
     * [PhraseKeyError.WRAP_FAILED]；不得返回未授权 Cipher 冒充成功。
     */
    fun beginWrap(key: SecretKey, aad: ByteArray): Cipher

    /**
     * 在用户认证成功后完成 DEK 包装。
     *
     * 对 auth-per-use Keystore key，若 [cipher] 未经过 `CryptoObject` 认证，`doFinal` 会失败并
     * 抛出 [PhraseKeyException]；本方法不信任任何调用方布尔值。
     *
     * @param cipher [beginWrap] 返回且已认证的 Cipher。
     * @param dek 认证成功后生成的随机 32 字节 DEK。
     * @return 包装后的 DEK 与 [WrappedDek.wrapNonce]。
     * @throws PhraseKeyException 认证未完成或包装失败时抛出；不得返回空/伪造包装结果。
     */
    fun finishWrap(cipher: Cipher, dek: SecretKey): WrappedDek

    /**
     * 初始化用于解包 DEK 的解密 Cipher，并绑定 AAD 与 wrapNonce。
     *
     * 调用方必须把返回的 Cipher 放入 `BiometricPrompt.CryptoObject`；认证成功后调用
     * [finishUnwrap]。
     *
     * @param ciphertext 从数据库读取的 wrappedDek 与 nonce。
     * @param aad 包装 AAD，必须为 [PhraseAad.wrap] 生成的值（含当前 keyVersion）。
     * @return 已初始化并已调用 `updateAAD` 的解密 Cipher。
     * @throws PhraseKeyException [PhraseKeyError.KEY_INVALIDATED]/[PhraseKeyError.KEY_UNAVAILABLE]/
     * [PhraseKeyError.INVALID_WRAPPED_DEK]/[PhraseKeyError.UNWRAP_FAILED]。
     */
    fun beginUnwrap(ciphertext: WrappedDek, aad: ByteArray): Cipher

    /**
     * 在用户认证成功后完成 DEK 解包。
     *
     * @param cipher [beginUnwrap] 返回且已认证的 Cipher。
     * @param ciphertext 与 [beginUnwrap] 相同的 wrappedDek/nonce。
     * @return 解包出的 AES-256 DEK（仅存在于进程内存）。
     * @throws PhraseKeyException 认证未完成、认证标签失败、密钥失效或 DEK 长度非法时抛出；
     * 失败时不得返回部分密钥或新生成的随机密钥。
     */
    fun finishUnwrap(cipher: Cipher, ciphertext: WrappedDek): SecretKey

    /**
     * 在检测到 KEK 永久失效后清理失效 alias。
     *
     * 仅供“用户确认删除加密条目并重建”的重置流程显式调用；正常解锁路径不得调用它自动重建
     * 密钥，以免把不可解密的数据静默替换为新密钥。实现只应在确认 alias 确实已永久失效时删除，
     * 无法判定或密钥仍可用时不得删除。
     *
     * @throws PhraseKeyException 底层 Keystore 异常无法安全判定时可选抛出；实现需在 KDoc 说明。
     */
    fun invalidateIfNeeded()

    /**
     * 查询当前 KEK 是否由安全硬件（TEE/StrongBox）保护。
     *
     * 软件 Keystore/无 TEE 设备无法提供硬件级密钥保护，界面应展示明确警告；本方法不假设设备
     * 一定具备硬件支持。
     *
     * @return KEK 存在且 `KeyInfo.isInsideSecureHardware` 为 true 时返回 true；否则 false。
     */
    fun isKeyHardwareBacked(): Boolean
}
