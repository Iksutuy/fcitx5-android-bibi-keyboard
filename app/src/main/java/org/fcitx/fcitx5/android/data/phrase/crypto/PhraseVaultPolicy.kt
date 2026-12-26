/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import androidx.biometric.BiometricPrompt
import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseException

/**
 * 加密分组需要锁定的生命周期事件。
 *
 * 由 IME/面板/Activity 在对应时机上报给 [PhraseVaultPolicy.shouldLockOnEvent]；真正清理会话与
 * pending 仍需调用 `PhraseVaultManager.lock`/`lockAll`，本枚举只表达策略判断，不产生副作用。
 */
enum class PhraseVaultEvent {
    /** 打开常用语面板（不触发锁定）。 */
    PANEL_OPENED,

    /** 用户点击/查看条目等活动（由控制器按需 `touch` 续期，本身不触发锁定）。 */
    ENTRY_ACCESSED,

    /** 常用语面板关闭：其他超时模式立即锁定；[PhraseVaultPolicy.NO_TIMEOUT_MS] 模式不锁定。 */
    PANEL_CLOSED,

    /** 输入法键盘隐藏：其他超时模式立即锁定；[PhraseVaultPolicy.NO_TIMEOUT_MS] 模式不锁定。 */
    IME_HIDDEN,

    /** 屏幕关闭（`ACTION_SCREEN_OFF`）：任何模式都必须立即锁定。 */
    SCREEN_OFF,

    /** 设备进入锁屏（`KeyguardManager.isDeviceLocked` 等）：任何模式都必须立即锁定。 */
    DEVICE_LOCKED,

    /** 用户显式请求锁定（例如“锁定加密分组”操作）：任何模式都必须立即锁定。 */
    USER_LOCK_REQUESTED,
}

/**
 * 加密分组 KEK 的认证保护模式。
 *
 * [AUTH_PER_USE_STRONG_BIOMETRIC] 用于 API 23–29：Keystore key 仅能通过强生物识别 + CryptoObject
 * 按次授权；[AUTH_PER_USE_BIOMETRIC_OR_DEVICE_CREDENTIAL] 用于 API 30+：允许强生物识别或设备锁屏
 * 凭据（PIN/图案/密码）按次授权。两者均为 auth-per-use（timeout = 0），不设置时间窗口。
 */
enum class PhraseKeyProtection {
    /** API 23–29：按次强生物识别授权。 */
    AUTH_PER_USE_STRONG_BIOMETRIC,

    /** API 30+：按次强生物识别或设备凭据授权。 */
    AUTH_PER_USE_BIOMETRIC_OR_DEVICE_CREDENTIAL,
}

/**
 * BiometricPrompt 允许的认证器集合（策略层枚举，不直接暴露 Android 位掩码）。
 */
enum class PhraseAuthMode {
    /** API 23–29：仅允许强生物识别，禁止静默降级到设备凭据或明文。 */
    BIOMETRIC_STRONG,

    /** API 30+：允许强生物识别与设备锁屏凭据组合。 */
    BIOMETRIC_STRONG_OR_DEVICE_CREDENTIAL,
}

/**
 * 认证能力决策结果。
 *
 * [Authenticate] 表示可以使用指定模式拉起认证；[Unavailable] 表示设备/系统版本不满足安全要求，
 * 界面必须保持锁定并展示对应错误，不得降级为明文或跳过认证。
 */
sealed interface PhraseAuthDecision {
    /**
     * 可以认证。
     *
     * @property mode 应传给 BiometricPrompt 的认证器组合。
     */
    data class Authenticate(val mode: PhraseAuthMode) : PhraseAuthDecision

    /**
     * 不可认证。
     *
     * @property reason 不可用原因，取值限于认证能力相关错误码。
     */
    data class Unavailable(val reason: PhraseVaultError) : PhraseAuthDecision
}

/**
 * 常用语加密/解锁链路错误码。
 *
 * 由 [PhraseVaultPolicy.mapBiometricError]/[PhraseVaultPolicy.mapUnlockFailure] 产出，UI 必须映射到
 * `strings.xml`，不得直接展示异常 message。错误码本身不含任何敏感数据。
 */
enum class PhraseVaultError {
    /** 用户取消（返回键/取消按钮/系统取消）。 */
    CANCELLED,

    /** 认证失败（凭证错误、处理失败、厂商错误等），可重试。 */
    AUTHENTICATION_FAILED,

    /** 认证超时。 */
    TIMEOUT,

    /** 生物识别暂时锁定（多次失败后冷却）。 */
    LOCKED_OUT,

    /** 生物识别永久锁定（需系统设置解除）。 */
    PERMANENTLY_LOCKED_OUT,

    /** 未录入生物识别或无可用生物识别。 */
    NO_BIOMETRICS,

    /** 生物识别硬件不可用/不存在。 */
    HARDWARE_UNAVAILABLE,

    /** 设备未设置安全锁屏凭据。 */
    DEVICE_CREDENTIAL_UNAVAILABLE,

    /** 当前系统版本不支持设备凭据组合（API 23–29）。 */
    DEVICE_CREDENTIAL_REQUIRES_API_30,

    /** 设备未设置安全锁屏，无法满足认证前提。 */
    NO_SECURE_LOCK_SCREEN,

    /** 系统版本低于支持的最低 API（23）。 */
    API_UNSUPPORTED,

    /** KEK 已永久失效（锁屏重置/生物识别变化等），不得自动降级或重建。 */
    KEY_INVALIDATED,

    /** KEK 不存在或创建失败（例如备份恢复到新设备但 Keystore 无 key）。 */
    KEY_UNAVAILABLE,

    /** wrappedDek/keyVersion 等元数据与密文状态不一致，或解包认证失败。 */
    KEY_STATE_MISMATCH,

    /** pending handle 不存在、与 group/cipher 不匹配、已被消费或已取消。 */
    HANDLE_INVALID,

    /** pending handle 已超过解锁认证等待时限。 */
    HANDLE_EXPIRED,

    /** prepare 与 complete 之间数据库状态/密钥版本发生变化，或解锁期间发生锁定。 */
    STATE_CHANGED,

    /** 加密分组当前未解锁（或解锁会话已过期；TTL 由设置动态决定，默认“直到熄屏”即无限 TTL），拒绝访问/写入加密条目。 */
    NOT_UNLOCKED,

    /** 目标分组不存在。 */
    GROUP_NOT_FOUND,

    /** 目标分组不是加密分组。 */
    GROUP_NOT_ENCRYPTED,

    /** 备用密码错误（AEAD 认证失败；不区分具体原因，不泄露密码或包装细节）。 */
    WRONG_PASSWORD,

    /** 备用密码少于 4 个 Unicode 码点。 */
    PASSWORD_TOO_SHORT,

    /** 备用密码超过 64 个 Unicode 码点。 */
    PASSWORD_TOO_LONG,

    /** 备用密码包含空白字符。 */
    PASSWORD_CONTAINS_WHITESPACE,

    /** 备用密码包含未配对的 Unicode 代理项（非法字符）。 */
    PASSWORD_INVALID_CHARACTER,

    /** 错误密码尝试次数过多，当前处于冷却期；可稍后重试。 */
    PASSWORD_COOLDOWN,

    /** 该加密分组尚未设置备用密码包装。 */
    PASSWORD_NOT_CONFIGURED,

    /** 未分类内部错误；界面显示通用失败提示，不展示底层异常。 */
    INTERNAL_ERROR,
}

/**
 * 常用语加密/解锁异常。
 *
 * 消息只包含 [error] 的错误码名，不含用户输入、密码、标题、内容、密钥、密文或 handle。
 *
 * @property error 机器可判定的失败原因。
 * @param error 失败原因。
 * @param cause 底层异常（仅用于调试，不得展示 message）。
 */
class PhraseVaultException(
    val error: PhraseVaultError,
    cause: Throwable? = null,
) : Exception("Phrase vault operation failed: ${error.name}", cause)

/**
 * 常用语加密分组的会话、认证与密钥策略纯函数集合。
 *
 * 所有函数无副作用、不访问 Android 运行时状态（仅使用编译期常量），因此可在 JVM 单元测试中
 * 直接验证；输入的时间均为单调毫秒（elapsedRealtime 语义）。安全边界：
 * - 平台不支持强生物识别/设备凭据组合时返回 [PhraseAuthDecision.Unavailable]，绝不降级明文；
 * - API 23–29 不支持设备凭据降级，API 23 不支持生物识别变化自动失效 KEK（记录为限制）；
 * - 错误映射不包含敏感数据，未知错误一律归为 [PhraseVaultError.INTERNAL_ERROR]。
 */
object PhraseVaultPolicy {
    /**
     * 解锁会话无操作超时的兜底默认值（60 秒）；实际 TTL 由设置页“解锁后自动锁定”动态决定，
     * 见 `PhraseVault.timeoutMsProvider`。设置页默认选项为“直到熄屏”（[NO_TIMEOUT_MS]），
     * 该常量只作为未注入设置时（测试/旧调用方）的有限超时兜底。`touch` 可续期。
     */
    const val SESSION_TIMEOUT_MS: Long = 60_000L

    /**
     * 无限超时哨兵：表示解锁会话不按时间过期，只由熄屏/锁屏、服务销毁、显式锁定与安全事件锁定。
     *
     * 作为 [remainingTtlMs] 的 `timeoutMs` 时结果恒为正值（`NO_TIMEOUT_MS - elapsed` 不会为 0），
     * 因此 `PhraseVault` 的过期判断、`sweepExpired` 与 `PhraseSessionController.onTimeoutTick`
     * 都不会因时间到期而锁定。
     */
    const val NO_TIMEOUT_MS: Long = Long.MAX_VALUE

    /**
     * 判断超时值是否为无限（不按时间过期）。
     *
     * @param timeoutMs 超时毫秒。
     * @return 大于等于 [NO_TIMEOUT_MS] 时返回 true。
     */
    fun isUnlimitedTimeout(timeoutMs: Long): Boolean = timeoutMs >= NO_TIMEOUT_MS

    /** pending 解锁 handle 的有效期（60 秒）；超时后必须重新 prepare 并认证。 */
    const val PENDING_UNLOCK_TIMEOUT_MS: Long = 60_000L

    /** 支持设备凭据组合的最低 API（Android 11 / R）。 */
    const val MIN_DEVICE_CREDENTIAL_API: Int = 30

    /** `setInvalidatedByBiometricEnrollment` 可用的最低 API（Android 7.0 / N）。 */
    const val MIN_BIOMETRIC_INVALIDATION_API: Int = 24

    /** 支持加密分组的最低 API（minSdk 23）。 */
    const val MIN_SUPPORTED_API: Int = 23

    /**
     * 计算剩余会话 TTL。
     *
     * 时钟按单调递增设计；若 `nowMs < lastActivityMs`（异常回拨）按 elapsed=0 处理，避免把仍有效
     * 的会话误判为过期。返回值始终限制在 `[0, timeoutMs]`。
     *
     * @param nowMs 当前单调毫秒。
     * @param lastActivityMs 最近一次解锁或 `touch` 的单调毫秒。
     * @param timeoutMs 超时毫秒，必须 > 0；[NO_TIMEOUT_MS] 表示无限（不按时间过期）。
     * @return 剩余毫秒；0 表示已过期；无限超时下恒大于 0。
     * @throws IllegalArgumentException [timeoutMs] <= 0 时抛出。
     */
    fun remainingTtlMs(
        nowMs: Long,
        lastActivityMs: Long,
        timeoutMs: Long = SESSION_TIMEOUT_MS,
    ): Long {
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        val elapsed = (nowMs - lastActivityMs).coerceAtLeast(0L)
        return (timeoutMs - elapsed).coerceIn(0L, timeoutMs)
    }

    /**
     * 判断当前是否需要重新解锁。
     *
     * @param isUnlocked 当前会话是否存在且未过期（通常来自 `PhraseVault.isUnlocked`）。
     * @param nowMs 当前单调毫秒。
     * @param lastActivityMs 最近活动单调毫秒。
     * @param timeoutMs 超时毫秒，必须 > 0。
     * @return 未解锁或已过期返回 true；会话仍有效返回 false。
     * @throws IllegalArgumentException [timeoutMs] <= 0 时抛出。
     */
    fun shouldUnlock(
        isUnlocked: Boolean,
        nowMs: Long,
        lastActivityMs: Long,
        timeoutMs: Long = SESSION_TIMEOUT_MS,
    ): Boolean = !isUnlocked || remainingTtlMs(nowMs, lastActivityMs, timeoutMs) == 0L

    /**
     * 判断生命周期事件是否强制锁定加密会话。
     *
     * 默认按有限超时模式判断：面板关闭、键盘隐藏、屏幕关闭、设备锁定、用户请求锁定都锁定。
     * 当 [timeoutMs] 为 [NO_TIMEOUT_MS]（“直到熄屏”模式）时，仅屏幕关闭、设备锁定与用户显式
     * 请求锁定返回 true；面板关闭/键盘隐藏不锁定，与 `PhraseSessionController` 的会话锁定策略
     * 保持一致。
     *
     * @param event 面板/IME/设备生命周期事件。
     * @param timeoutMs 当前自动锁定超时（毫秒，必须 > 0）。
     * @return 是否应锁定加密会话。
     * @throws IllegalArgumentException [timeoutMs] <= 0 时抛出。
     */
    fun shouldLockOnEvent(
        event: PhraseVaultEvent,
        timeoutMs: Long = SESSION_TIMEOUT_MS,
    ): Boolean {
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        if (isUnlimitedTimeout(timeoutMs)) {
            return when (event) {
                PhraseVaultEvent.SCREEN_OFF,
                PhraseVaultEvent.DEVICE_LOCKED,
                PhraseVaultEvent.USER_LOCK_REQUESTED -> true

                PhraseVaultEvent.PANEL_OPENED,
                PhraseVaultEvent.ENTRY_ACCESSED,
                PhraseVaultEvent.PANEL_CLOSED,
                PhraseVaultEvent.IME_HIDDEN -> false
            }
        }
        return when (event) {
            PhraseVaultEvent.PANEL_OPENED,
            PhraseVaultEvent.ENTRY_ACCESSED -> false
            PhraseVaultEvent.PANEL_CLOSED,
            PhraseVaultEvent.IME_HIDDEN,
            PhraseVaultEvent.SCREEN_OFF,
            PhraseVaultEvent.DEVICE_LOCKED,
            PhraseVaultEvent.USER_LOCK_REQUESTED -> true
        }
    }

    /**
     * 判断是否允许设备锁屏凭据降级。
     *
     * 只有 API 30+ 且设备已设置安全锁屏时才允许；API 23–29 即使有设备凭据也不能用于 Keystore
     * auth-per-use 解锁，必须明确拒绝而不是静默降级。
     *
     * @param apiLevel 当前 `Build.VERSION.SDK_INT`。
     * @param secureLockScreenAvailable 设备是否设置了安全锁屏（PIN/图案/密码）。
     * @return 允许设备凭据降级返回 true。
     */
    fun canUseFallback(apiLevel: Int, secureLockScreenAvailable: Boolean): Boolean =
        apiLevel >= MIN_DEVICE_CREDENTIAL_API && secureLockScreenAvailable

    /**
     * 根据 API 与设备能力选择认证策略。
     *
     * 规则：
     * - API < 23：不支持；
     * - API 30+：强生物识别或安全锁屏任一可用即允许 `BIOMETRIC_STRONG_OR_DEVICE_CREDENTIAL`；
     * - API 23–29：仅强生物识别可用；若只有设备凭据则返回
     *   [PhraseVaultError.DEVICE_CREDENTIAL_REQUIRES_API_30]；无安全锁屏返回
     *   [PhraseVaultError.NO_SECURE_LOCK_SCREEN]。
     *
     * @param apiLevel 当前 `Build.VERSION.SDK_INT`。
     * @param strongBiometricAvailable 强生物识别是否可用且已录入。
     * @param secureLockScreenAvailable 是否存在安全锁屏。
     * @return 认证决策；不可用时保持锁定并展示原因。
     */
    fun authenticationStrategy(
        apiLevel: Int,
        strongBiometricAvailable: Boolean,
        secureLockScreenAvailable: Boolean,
    ): PhraseAuthDecision {
        if (apiLevel < MIN_SUPPORTED_API) {
            return PhraseAuthDecision.Unavailable(PhraseVaultError.API_UNSUPPORTED)
        }
        if (apiLevel >= MIN_DEVICE_CREDENTIAL_API) {
            return if (strongBiometricAvailable || secureLockScreenAvailable) {
                PhraseAuthDecision.Authenticate(PhraseAuthMode.BIOMETRIC_STRONG_OR_DEVICE_CREDENTIAL)
            } else {
                PhraseAuthDecision.Unavailable(PhraseVaultError.NO_SECURE_LOCK_SCREEN)
            }
        }
        return when {
            strongBiometricAvailable -> PhraseAuthDecision.Authenticate(PhraseAuthMode.BIOMETRIC_STRONG)
            secureLockScreenAvailable -> PhraseAuthDecision.Unavailable(PhraseVaultError.DEVICE_CREDENTIAL_REQUIRES_API_30)
            else -> PhraseAuthDecision.Unavailable(PhraseVaultError.NO_SECURE_LOCK_SCREEN)
        }
    }

    /**
     * 返回当前 API 应使用的 Keystore key 认证保护模式。
     *
     * @param apiLevel 当前 `Build.VERSION.SDK_INT`。
     * @return API 30+ 返回强生物识别或设备凭据组合；API < 30 返回仅强生物识别。
     */
    fun keyProtectionFor(apiLevel: Int): PhraseKeyProtection =
        if (apiLevel >= MIN_DEVICE_CREDENTIAL_API) {
            PhraseKeyProtection.AUTH_PER_USE_BIOMETRIC_OR_DEVICE_CREDENTIAL
        } else {
            PhraseKeyProtection.AUTH_PER_USE_STRONG_BIOMETRIC
        }

    /**
     * 判断当前 API 是否支持在新增/删除生物识别后自动失效 KEK。
     *
     * API 24+ 支持 `setInvalidatedByBiometricEnrollment(true)`；API 23 不支持该能力，属于已知
     * 安全限制（用户新增指纹后旧 KEK 不会自动失效），必须在文档/真机验收中记录，不能假设已覆盖。
     *
     * @param apiLevel 当前 `Build.VERSION.SDK_INT`。
     * @return API 24+ 返回 true；API 23 返回 false。
     */
    fun shouldInvalidateKeyOnBiometricEnrollment(apiLevel: Int): Boolean =
        apiLevel >= MIN_BIOMETRIC_INVALIDATION_API

    /**
     * 判断已有 KEK 的安全参数是否与当前实现兼容（决定 `createKey()` 能否复用）。
     *
     * 兼容条件：
     * - 算法必须为 AES、密钥必须为 256-bit；
     * - block modes 必须包含 [PhraseCryptoConstants.BLOCK_MODE_GCM]，加密填充必须包含
     *   [PhraseCryptoConstants.ENCRYPTION_PADDING_NONE]；
     * - 必须要求用户认证，且必须是 auth-per-use（`authenticationValidityDurationSeconds <= 0`）；
     * - API 30+ 还必须同时包含强生物识别与设备凭据认证类型：`userAuthenticationType` 需覆盖
     *   `requiredAuthenticationTypeMask`（由调用方按 `KeyProperties.AUTH_*` 组合提供，通常为
     *   `AUTH_BIOMETRIC_STRONG or AUTH_DEVICE_CREDENTIAL`）。API 23–29 的 `KeyInfo` 无法区分认证
     *   类型，忽略该两项检查，只要求 auth-per-use。
     *
     * 旧 KEK 兼容策略（fail-closed）：旧版本可能创建过仅强生物识别、带正时间窗口、非 AES-256
     * 或缺少设备凭据位的 KEK。此类 KEK 一律判定不兼容，由 `AndroidPhraseKeyProvider.createKey()`
     * 抛 `PhraseKeyError.KEY_UNAVAILABLE`；不会自动删除、覆盖或“升级”旧 KEK（旧 DEK 包装数据
     * 可能仍依赖它）。只有用户确认清空加密条目并走显式重置流程（`invalidateIfNeeded` + 重建）
     * 后，才允许替换 KEK。
     *
     * @param apiLevel 当前 `Build.VERSION.SDK_INT`。
     * @param algorithm 密钥算法名（`SecretKey.algorithm`/`KeyInfo` 对应值）。
     * @param keySizeBits 密钥位数（`KeyInfo.keySize`）。
     * @param blockModes 支持的 block modes（`KeyInfo.blockModes`）。
     * @param encryptionPaddings 支持的加密填充（`KeyInfo.encryptionPaddings`）。
     * @param userAuthenticationRequired 是否要求用户认证（`KeyInfo.isUserAuthenticationRequired`）。
     * @param authenticationValidityDurationSeconds 认证有效期秒数（`KeyInfo` 对应值）；`<= 0`
     * 表示按次认证（auth-per-use），正数表示时间窗口认证，不兼容。
     * @param userAuthenticationType `KeyInfo.userAuthenticationType`（API 30+ 有效；低版本可传 0）。
     * @param requiredAuthenticationTypeMask API 30+ 要求的认证类型位掩码；API 30+ 传 0 视为不兼容。
     * @return 兼容可复用返回 true；不兼容返回 false。纯函数、线程安全、无副作用。
     */
    fun isCompatibleKek(
        apiLevel: Int,
        algorithm: String,
        keySizeBits: Int,
        blockModes: Array<String>,
        encryptionPaddings: Array<String>,
        userAuthenticationRequired: Boolean,
        authenticationValidityDurationSeconds: Int,
        userAuthenticationType: Int,
        requiredAuthenticationTypeMask: Int,
    ): Boolean {
        if (algorithm != PhraseCryptoConstants.KEY_ALGORITHM) return false
        if (keySizeBits != PhraseCryptoConstants.KEY_SIZE_BYTES * 8) return false
        if (blockModes.none { it == PhraseCryptoConstants.BLOCK_MODE_GCM }) return false
        if (encryptionPaddings.none { it == PhraseCryptoConstants.ENCRYPTION_PADDING_NONE }) return false
        if (!userAuthenticationRequired) return false
        if (authenticationValidityDurationSeconds > 0) return false
        if (apiLevel >= MIN_DEVICE_CREDENTIAL_API) {
            if (requiredAuthenticationTypeMask == 0) return false
            if ((userAuthenticationType and requiredAuthenticationTypeMask) != requiredAuthenticationTypeMask) {
                return false
            }
        }
        return true
    }

    /**
     * 把 `BiometricPrompt.AuthenticationCallback.onAuthenticationError` 的错误码映射为稳定错误码。
     *
     * 取消类错误（用户取消/取消按钮/系统取消）统一映射为 [PhraseVaultError.CANCELLED]；锁定、
     * 无硬件、无凭据、超时分别映射；未知错误码 fail-closed 为 [PhraseVaultError.INTERNAL_ERROR]。
     *
     * @param errorCode `BiometricPrompt.ERROR_*` 错误码。
     * @return 稳定错误码；不包含任何敏感信息。
     */
    fun mapBiometricError(errorCode: Int): PhraseVaultError = when (errorCode) {
        BiometricPrompt.ERROR_USER_CANCELED,
        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
        BiometricPrompt.ERROR_CANCELED -> PhraseVaultError.CANCELLED
        BiometricPrompt.ERROR_TIMEOUT -> PhraseVaultError.TIMEOUT
        BiometricPrompt.ERROR_LOCKOUT -> PhraseVaultError.LOCKED_OUT
        BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> PhraseVaultError.PERMANENTLY_LOCKED_OUT
        BiometricPrompt.ERROR_NO_BIOMETRICS -> PhraseVaultError.NO_BIOMETRICS
        BiometricPrompt.ERROR_HW_UNAVAILABLE,
        BiometricPrompt.ERROR_HW_NOT_PRESENT -> PhraseVaultError.HARDWARE_UNAVAILABLE
        BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL -> PhraseVaultError.DEVICE_CREDENTIAL_UNAVAILABLE
        BiometricPrompt.ERROR_UNABLE_TO_PROCESS,
        BiometricPrompt.ERROR_NO_SPACE,
        BiometricPrompt.ERROR_VENDOR,
        BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED -> PhraseVaultError.AUTHENTICATION_FAILED
        else -> PhraseVaultError.INTERNAL_ERROR
    }

    /**
     * 把解锁链路抛出的异常映射为稳定错误码。
     *
     * 映射保持密钥失效独立（[PhraseVaultError.KEY_INVALIDATED]），wrapped 解包失败/状态不一致
     * fail-closed 为 [PhraseVaultError.KEY_STATE_MISMATCH]，数据层分组/状态错误映射对应原因；
     * 任何未知异常归为 [PhraseVaultError.INTERNAL_ERROR]。本函数不读取/记录异常 message 到结果。
     *
     * @param error 解锁准备/完成或密钥提供者/仓库抛出的异常。
     * @return 稳定错误码。
     */
    fun mapUnlockFailure(error: Throwable): PhraseVaultError = when (error) {
        is PhraseVaultException -> error.error
        is PhraseKeyException -> when (error.error) {
            PhraseKeyError.KEY_INVALIDATED -> PhraseVaultError.KEY_INVALIDATED
            PhraseKeyError.KEY_UNAVAILABLE,
            PhraseKeyError.KEY_CREATION_FAILED,
            PhraseKeyError.INVALID_KEK,
            PhraseKeyError.INVALID_DEK,
            PhraseKeyError.WRAP_FAILED -> PhraseVaultError.KEY_UNAVAILABLE
            PhraseKeyError.INVALID_WRAPPED_DEK,
            PhraseKeyError.UNWRAP_FAILED -> PhraseVaultError.KEY_STATE_MISMATCH
        }
        is PhraseException -> when (error.error) {
            PhraseError.KeyStateMismatch -> PhraseVaultError.KEY_STATE_MISMATCH
            PhraseError.GroupNotFound -> PhraseVaultError.GROUP_NOT_FOUND
            PhraseError.GroupNotEncrypted -> PhraseVaultError.GROUP_NOT_ENCRYPTED
            else -> PhraseVaultError.INTERNAL_ERROR
        }
        is PhraseCryptoException -> PhraseVaultError.INTERNAL_ERROR
        else -> PhraseVaultError.INTERNAL_ERROR
    }
}
