/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError

/**
 * 解锁流程的用户可见错误类别。
 *
 * 只用于把 [PhraseVaultError] 与界面级状态（如设备锁屏、认证尝试失败）映射到
 * `strings.xml`；不包含异常 message、用户输入、标题、内容或密钥。
 */
enum class PhraseUnlockMessage {
    /** 用户取消（返回键/取消按钮/系统取消）。 */
    CANCELLED,

    /** 认证失败（凭证错误、厂商错误等），可重试。 */
    AUTH_FAILED,

    /** 认证超时。 */
    TIMEOUT,

    /** 生物识别暂时锁定（多次失败后冷却）。 */
    LOCKED_OUT,

    /** 生物识别永久锁定（需系统设置解除）。 */
    PERMANENTLY_LOCKED_OUT,

    /** 未录入强生物识别。 */
    NO_BIOMETRICS,

    /** 生物识别硬件不可用/不存在。 */
    HARDWARE_UNAVAILABLE,

    /** 设备未设置安全锁屏凭据。 */
    DEVICE_CREDENTIAL_UNAVAILABLE,

    /** 当前系统版本不支持设备凭据组合（API 23–29）。 */
    DEVICE_CREDENTIAL_REQUIRES_API_30,

    /** 设备未设置安全锁屏。 */
    NO_SECURE_LOCK_SCREEN,

    /** 系统版本低于支持的最低 API。 */
    API_UNSUPPORTED,

    /** KEK 已永久失效，不能自动重建或降级明文。 */
    KEY_INVALIDATED,

    /** KEK 不存在或创建失败。 */
    KEY_UNAVAILABLE,

    /** 包装密钥元数据与密文状态不一致，或解包认证失败。 */
    KEY_STATE_MISMATCH,

    /** 一次性 pending handle 不存在/已被消费。 */
    HANDLE_INVALID,

    /** 一次性 pending handle 已过期。 */
    HANDLE_EXPIRED,

    /** prepare 与 complete 之间状态变化，或解锁期间发生锁定。 */
    STATE_CHANGED,

    /** 加密分组当前未解锁或会话已过期。 */
    NOT_UNLOCKED,

    /** 目标分组不存在。 */
    GROUP_NOT_FOUND,

    /** 目标分组不是加密分组。 */
    GROUP_NOT_ENCRYPTED,

    /** 未分类内部错误。 */
    INTERNAL_ERROR,

    /** 设备处于锁屏状态，暂不发起认证（界面级状态）。 */
    DEVICE_LOCKED,

    /** 备用密码错误（可重试；Activity 会额外展示剩余次数/冷却提示）。 */
    WRONG_PASSWORD,

    /** 备用密码过短（少于 4 个字符）。 */
    PASSWORD_TOO_SHORT,

    /** 备用密码过长（超过 64 个字符）。 */
    PASSWORD_TOO_LONG,

    /** 备用密码包含空白字符。 */
    PASSWORD_CONTAINS_WHITESPACE,

    /** 备用密码包含非法 Unicode 代理项。 */
    PASSWORD_INVALID_CHARACTER,

    /** 错误密码尝试次数过多，处于冷却期（可稍后重试）。 */
    PASSWORD_COOLDOWN,

    /** 尚未设置备用密码（需先在已解锁的管理页设置）。 */
    PASSWORD_NOT_CONFIGURED,

    /** 提示：已有条目的加密组需先用指纹/系统认证解锁后再设置备用密码（界面级提示）。 */
    PASSWORD_SETUP_REQUIRES_FINGERPRINT,
}

/**
 * 解锁错误码到界面消息的纯映射，以及按钮可用性判断。
 *
 * 映射结果确定且不依赖本地化；Activity 通过 [stringRes] 取 `strings.xml` 文案。
 * 所有函数无副作用、线程安全。
 */
object PhraseUnlockMessages {

    /**
     * 把数据层错误码映射为界面消息类别。
     *
     * @param error 常用语加密/解锁链路错误码。
     * @return 稳定的消息类别；每个错误码都有唯一映射，不会落到未分类状态。
     */
    fun fromVaultError(error: PhraseVaultError): PhraseUnlockMessage = when (error) {
        PhraseVaultError.CANCELLED -> PhraseUnlockMessage.CANCELLED
        PhraseVaultError.AUTHENTICATION_FAILED -> PhraseUnlockMessage.AUTH_FAILED
        PhraseVaultError.TIMEOUT -> PhraseUnlockMessage.TIMEOUT
        PhraseVaultError.LOCKED_OUT -> PhraseUnlockMessage.LOCKED_OUT
        PhraseVaultError.PERMANENTLY_LOCKED_OUT -> PhraseUnlockMessage.PERMANENTLY_LOCKED_OUT
        PhraseVaultError.NO_BIOMETRICS -> PhraseUnlockMessage.NO_BIOMETRICS
        PhraseVaultError.HARDWARE_UNAVAILABLE -> PhraseUnlockMessage.HARDWARE_UNAVAILABLE
        PhraseVaultError.DEVICE_CREDENTIAL_UNAVAILABLE -> PhraseUnlockMessage.DEVICE_CREDENTIAL_UNAVAILABLE
        PhraseVaultError.DEVICE_CREDENTIAL_REQUIRES_API_30 -> PhraseUnlockMessage.DEVICE_CREDENTIAL_REQUIRES_API_30
        PhraseVaultError.NO_SECURE_LOCK_SCREEN -> PhraseUnlockMessage.NO_SECURE_LOCK_SCREEN
        PhraseVaultError.API_UNSUPPORTED -> PhraseUnlockMessage.API_UNSUPPORTED
        PhraseVaultError.KEY_INVALIDATED -> PhraseUnlockMessage.KEY_INVALIDATED
        PhraseVaultError.KEY_UNAVAILABLE -> PhraseUnlockMessage.KEY_UNAVAILABLE
        PhraseVaultError.KEY_STATE_MISMATCH -> PhraseUnlockMessage.KEY_STATE_MISMATCH
        PhraseVaultError.HANDLE_INVALID -> PhraseUnlockMessage.HANDLE_INVALID
        PhraseVaultError.HANDLE_EXPIRED -> PhraseUnlockMessage.HANDLE_EXPIRED
        PhraseVaultError.STATE_CHANGED -> PhraseUnlockMessage.STATE_CHANGED
        PhraseVaultError.NOT_UNLOCKED -> PhraseUnlockMessage.NOT_UNLOCKED
        PhraseVaultError.GROUP_NOT_FOUND -> PhraseUnlockMessage.GROUP_NOT_FOUND
        PhraseVaultError.GROUP_NOT_ENCRYPTED -> PhraseUnlockMessage.GROUP_NOT_ENCRYPTED
        PhraseVaultError.INTERNAL_ERROR -> PhraseUnlockMessage.INTERNAL_ERROR
        PhraseVaultError.WRONG_PASSWORD -> PhraseUnlockMessage.WRONG_PASSWORD
        PhraseVaultError.PASSWORD_TOO_SHORT -> PhraseUnlockMessage.PASSWORD_TOO_SHORT
        PhraseVaultError.PASSWORD_TOO_LONG -> PhraseUnlockMessage.PASSWORD_TOO_LONG
        PhraseVaultError.PASSWORD_CONTAINS_WHITESPACE -> PhraseUnlockMessage.PASSWORD_CONTAINS_WHITESPACE
        PhraseVaultError.PASSWORD_INVALID_CHARACTER -> PhraseUnlockMessage.PASSWORD_INVALID_CHARACTER
        PhraseVaultError.PASSWORD_COOLDOWN -> PhraseUnlockMessage.PASSWORD_COOLDOWN
        PhraseVaultError.PASSWORD_NOT_CONFIGURED -> PhraseUnlockMessage.PASSWORD_NOT_CONFIGURED
    }

    /**
     * 取消息类别对应的字符串资源 id。
     *
     * @param message 消息类别。
     * @return `strings.xml` 中的字符串资源 id（values 与 values-zh-rCN 均已定义）。
     */
    @StringRes
    fun stringRes(message: PhraseUnlockMessage): Int = when (message) {
        PhraseUnlockMessage.CANCELLED -> R.string.phrase_unlock_error_cancelled
        PhraseUnlockMessage.AUTH_FAILED -> R.string.phrase_unlock_error_auth_failed
        PhraseUnlockMessage.TIMEOUT -> R.string.phrase_unlock_error_timeout
        PhraseUnlockMessage.LOCKED_OUT -> R.string.phrase_unlock_error_locked_out
        PhraseUnlockMessage.PERMANENTLY_LOCKED_OUT -> R.string.phrase_unlock_error_permanently_locked_out
        PhraseUnlockMessage.NO_BIOMETRICS -> R.string.phrase_unlock_error_no_biometrics
        PhraseUnlockMessage.HARDWARE_UNAVAILABLE -> R.string.phrase_unlock_error_hardware_unavailable
        PhraseUnlockMessage.DEVICE_CREDENTIAL_UNAVAILABLE -> R.string.phrase_unlock_error_device_credential_unavailable
        PhraseUnlockMessage.DEVICE_CREDENTIAL_REQUIRES_API_30 -> R.string.phrase_unlock_error_device_credential_requires_api_30
        PhraseUnlockMessage.NO_SECURE_LOCK_SCREEN -> R.string.phrase_unlock_error_no_secure_lock_screen
        PhraseUnlockMessage.API_UNSUPPORTED -> R.string.phrase_unlock_error_api_unsupported
        PhraseUnlockMessage.KEY_INVALIDATED -> R.string.phrase_unlock_error_key_invalidated
        PhraseUnlockMessage.KEY_UNAVAILABLE -> R.string.phrase_unlock_error_key_unavailable
        PhraseUnlockMessage.KEY_STATE_MISMATCH -> R.string.phrase_unlock_error_key_state_mismatch
        PhraseUnlockMessage.HANDLE_INVALID -> R.string.phrase_unlock_error_handle_invalid
        PhraseUnlockMessage.HANDLE_EXPIRED -> R.string.phrase_unlock_error_handle_expired
        PhraseUnlockMessage.STATE_CHANGED -> R.string.phrase_unlock_error_state_changed
        PhraseUnlockMessage.NOT_UNLOCKED -> R.string.phrase_unlock_error_not_unlocked
        PhraseUnlockMessage.GROUP_NOT_FOUND -> R.string.phrase_unlock_error_group_not_found
        PhraseUnlockMessage.GROUP_NOT_ENCRYPTED -> R.string.phrase_unlock_error_group_not_encrypted
        PhraseUnlockMessage.INTERNAL_ERROR -> R.string.phrase_unlock_error_internal
        PhraseUnlockMessage.DEVICE_LOCKED -> R.string.phrase_unlock_error_device_locked
        PhraseUnlockMessage.WRONG_PASSWORD -> R.string.phrase_unlock_error_wrong_password
        PhraseUnlockMessage.PASSWORD_TOO_SHORT -> R.string.phrase_unlock_error_password_too_short
        PhraseUnlockMessage.PASSWORD_TOO_LONG -> R.string.phrase_unlock_error_password_too_long
        PhraseUnlockMessage.PASSWORD_CONTAINS_WHITESPACE -> R.string.phrase_unlock_error_password_contains_whitespace
        PhraseUnlockMessage.PASSWORD_INVALID_CHARACTER -> R.string.phrase_unlock_error_password_invalid_character
        PhraseUnlockMessage.PASSWORD_COOLDOWN -> R.string.phrase_unlock_error_password_cooldown
        PhraseUnlockMessage.PASSWORD_NOT_CONFIGURED -> R.string.phrase_unlock_error_password_not_configured
        PhraseUnlockMessage.PASSWORD_SETUP_REQUIRES_FINGERPRINT -> R.string.phrase_password_requires_fingerprint
    }

    /**
     * 是否应显示“去系统设置”按钮。
     *
     * 仅当用户可在系统安全/生物识别设置中修复时返回 true；密钥失效、状态变化、取消等
     * 不提供无法解决问题的设置入口（避免假修复）。
     *
     * @param message 消息类别。
     * @return 需要显示设置入口返回 true。
     */
    fun canOpenSecuritySettings(message: PhraseUnlockMessage): Boolean = when (message) {
        PhraseUnlockMessage.NO_BIOMETRICS,
        PhraseUnlockMessage.NO_SECURE_LOCK_SCREEN,
        PhraseUnlockMessage.PERMANENTLY_LOCKED_OUT,
        PhraseUnlockMessage.DEVICE_CREDENTIAL_UNAVAILABLE -> true
        else -> false
    }

    /**
     * 设备锁屏时使用的界面消息。
     *
     * @return [PhraseUnlockMessage.DEVICE_LOCKED]。
     */
    fun deviceLockedMessage(): PhraseUnlockMessage = PhraseUnlockMessage.DEVICE_LOCKED

    /**
     * 是否允许在错误面板显示“重试”按钮。
     *
     * 用户操作/环境可恢复的错误允许重试；密钥永久失效、密钥状态不一致、密钥不可用、
     * 系统版本不支持设备凭据等不可恢复错误只允许关闭（避免误导用户反复重试）。
     * 设备锁屏在用户解锁设备后可重试；取消不进入错误面板，仍返回 false。
     *
     * @param message 消息类别。
     * @return 允许重试返回 true。
     */
    fun canRetry(message: PhraseUnlockMessage): Boolean = when (message) {
        PhraseUnlockMessage.KEY_INVALIDATED,
        PhraseUnlockMessage.KEY_UNAVAILABLE,
        PhraseUnlockMessage.KEY_STATE_MISMATCH,
        PhraseUnlockMessage.API_UNSUPPORTED,
        PhraseUnlockMessage.DEVICE_CREDENTIAL_REQUIRES_API_30,
        PhraseUnlockMessage.CANCELLED,
        PhraseUnlockMessage.GROUP_NOT_FOUND,
        PhraseUnlockMessage.GROUP_NOT_ENCRYPTED,
        PhraseUnlockMessage.PASSWORD_NOT_CONFIGURED -> false
        else -> true
    }
}
