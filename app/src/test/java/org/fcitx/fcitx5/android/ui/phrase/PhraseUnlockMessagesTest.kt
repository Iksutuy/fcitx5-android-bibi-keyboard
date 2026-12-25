/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhraseUnlockMessages] 的纯 JVM 测试。
 *
 * 验证错误码到 UI 消息枚举的稳定映射（不依赖 Android 资源 id），以及“去系统设置”动作
 * 只对用户可在系统设置中修复的错误开放。
 */
class PhraseUnlockMessagesTest {

    /** 每个错误码都有确定的提示消息，未知/内部错误归为 INTERNAL_ERROR。 */
    @Test
    fun `every vault error maps to a stable message`() {
        assertEquals(PhraseUnlockMessage.CANCELLED, PhraseUnlockMessages.fromVaultError(PhraseVaultError.CANCELLED))
        assertEquals(
            PhraseUnlockMessage.AUTH_FAILED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.AUTHENTICATION_FAILED),
        )
        assertEquals(PhraseUnlockMessage.TIMEOUT, PhraseUnlockMessages.fromVaultError(PhraseVaultError.TIMEOUT))
        assertEquals(PhraseUnlockMessage.LOCKED_OUT, PhraseUnlockMessages.fromVaultError(PhraseVaultError.LOCKED_OUT))
        assertEquals(
            PhraseUnlockMessage.PERMANENTLY_LOCKED_OUT,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.PERMANENTLY_LOCKED_OUT),
        )
        assertEquals(
            PhraseUnlockMessage.NO_BIOMETRICS,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.NO_BIOMETRICS),
        )
        assertEquals(
            PhraseUnlockMessage.HARDWARE_UNAVAILABLE,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.HARDWARE_UNAVAILABLE),
        )
        assertEquals(
            PhraseUnlockMessage.DEVICE_CREDENTIAL_UNAVAILABLE,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.DEVICE_CREDENTIAL_UNAVAILABLE),
        )
        assertEquals(
            PhraseUnlockMessage.DEVICE_CREDENTIAL_REQUIRES_API_30,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.DEVICE_CREDENTIAL_REQUIRES_API_30),
        )
        assertEquals(
            PhraseUnlockMessage.NO_SECURE_LOCK_SCREEN,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.NO_SECURE_LOCK_SCREEN),
        )
        assertEquals(
            PhraseUnlockMessage.API_UNSUPPORTED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.API_UNSUPPORTED),
        )
        assertEquals(
            PhraseUnlockMessage.KEY_INVALIDATED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.KEY_INVALIDATED),
        )
        assertEquals(
            PhraseUnlockMessage.KEY_UNAVAILABLE,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.KEY_UNAVAILABLE),
        )
        assertEquals(
            PhraseUnlockMessage.KEY_STATE_MISMATCH,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.KEY_STATE_MISMATCH),
        )
        assertEquals(
            PhraseUnlockMessage.HANDLE_INVALID,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.HANDLE_INVALID),
        )
        assertEquals(
            PhraseUnlockMessage.HANDLE_EXPIRED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.HANDLE_EXPIRED),
        )
        assertEquals(
            PhraseUnlockMessage.STATE_CHANGED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.STATE_CHANGED),
        )
        assertEquals(
            PhraseUnlockMessage.NOT_UNLOCKED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.NOT_UNLOCKED),
        )
        assertEquals(
            PhraseUnlockMessage.GROUP_NOT_FOUND,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.GROUP_NOT_FOUND),
        )
        assertEquals(
            PhraseUnlockMessage.GROUP_NOT_ENCRYPTED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.GROUP_NOT_ENCRYPTED),
        )
        assertEquals(
            PhraseUnlockMessage.INTERNAL_ERROR,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.INTERNAL_ERROR),
        )
        assertEquals(
            PhraseUnlockMessage.WRONG_PASSWORD,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.WRONG_PASSWORD),
        )
        assertEquals(
            PhraseUnlockMessage.PASSWORD_TOO_SHORT,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.PASSWORD_TOO_SHORT),
        )
        assertEquals(
            PhraseUnlockMessage.PASSWORD_TOO_LONG,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.PASSWORD_TOO_LONG),
        )
        assertEquals(
            PhraseUnlockMessage.PASSWORD_CONTAINS_WHITESPACE,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.PASSWORD_CONTAINS_WHITESPACE),
        )
        assertEquals(
            PhraseUnlockMessage.PASSWORD_INVALID_CHARACTER,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.PASSWORD_INVALID_CHARACTER),
        )
        assertEquals(
            PhraseUnlockMessage.PASSWORD_COOLDOWN,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.PASSWORD_COOLDOWN),
        )
        assertEquals(
            PhraseUnlockMessage.PASSWORD_NOT_CONFIGURED,
            PhraseUnlockMessages.fromVaultError(PhraseVaultError.PASSWORD_NOT_CONFIGURED),
        )
        // 枚举新增时本断言会迫使补充映射（避免静默落到 INTERNAL_ERROR）。
        assertEquals(
            PhraseVaultError.entries.size,
            PhraseVaultError.entries.map { PhraseUnlockMessages.fromVaultError(it) }.size,
        )
    }

    /** 去系统设置入口只对系统设置可修复的问题显示，密钥失效/状态错误不提供假修复。 */
    @Test
    fun `security settings action only for fixable errors`() {
        assertTrue(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.NO_BIOMETRICS))
        assertTrue(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.NO_SECURE_LOCK_SCREEN))
        assertTrue(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.PERMANENTLY_LOCKED_OUT))
        assertTrue(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.DEVICE_CREDENTIAL_UNAVAILABLE))
        assertFalse(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.KEY_INVALIDATED))
        assertFalse(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.CANCELLED))
        assertFalse(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.STATE_CHANGED))
        assertFalse(PhraseUnlockMessages.canOpenSecuritySettings(PhraseUnlockMessage.DEVICE_LOCKED))
    }

    /** 取消/设备锁屏属于用户离开，不应写成“认证失败”来诱导重试。 */
    @Test
    fun `cancel and device locked are distinct messages`() {
        assertEquals(PhraseUnlockMessage.DEVICE_LOCKED, PhraseUnlockMessages.deviceLockedMessage())
        assertTrue(PhraseUnlockMessages.canRetry(PhraseUnlockMessage.DEVICE_LOCKED))
        assertFalse(PhraseUnlockMessages.canRetry(PhraseUnlockMessage.CANCELLED))
    }

    /** 不可恢复错误不显示“重试”，仅允许关闭；用户/环境可恢复错误仍可重试。 */
    @Test
    fun `unrecoverable errors cannot be retried`() {
        listOf(
            PhraseUnlockMessage.KEY_INVALIDATED,
            PhraseUnlockMessage.KEY_UNAVAILABLE,
            PhraseUnlockMessage.KEY_STATE_MISMATCH,
            PhraseUnlockMessage.API_UNSUPPORTED,
            PhraseUnlockMessage.DEVICE_CREDENTIAL_REQUIRES_API_30,
        ).forEach { message ->
            assertFalse("$message must not be retryable", PhraseUnlockMessages.canRetry(message))
        }
        listOf(
            PhraseUnlockMessage.AUTH_FAILED,
            PhraseUnlockMessage.TIMEOUT,
            PhraseUnlockMessage.LOCKED_OUT,
            PhraseUnlockMessage.NO_BIOMETRICS,
            PhraseUnlockMessage.NO_SECURE_LOCK_SCREEN,
            PhraseUnlockMessage.DEVICE_CREDENTIAL_UNAVAILABLE,
            PhraseUnlockMessage.STATE_CHANGED,
            PhraseUnlockMessage.HANDLE_EXPIRED,
            PhraseUnlockMessage.DEVICE_LOCKED,
            PhraseUnlockMessage.WRONG_PASSWORD,
            PhraseUnlockMessage.PASSWORD_TOO_SHORT,
            PhraseUnlockMessage.PASSWORD_TOO_LONG,
            PhraseUnlockMessage.PASSWORD_CONTAINS_WHITESPACE,
            PhraseUnlockMessage.PASSWORD_INVALID_CHARACTER,
            PhraseUnlockMessage.PASSWORD_COOLDOWN,
            PhraseUnlockMessage.PASSWORD_SETUP_REQUIRES_FINGERPRINT,
        ).forEach { message ->
            assertTrue("$message should be retryable", PhraseUnlockMessages.canRetry(message))
        }
        assertFalse(PhraseUnlockMessages.canRetry(PhraseUnlockMessage.PASSWORD_NOT_CONFIGURED))
    }
}
