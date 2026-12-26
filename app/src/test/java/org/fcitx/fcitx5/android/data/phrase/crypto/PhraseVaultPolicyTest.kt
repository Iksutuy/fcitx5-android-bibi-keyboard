/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import androidx.biometric.BiometricPrompt
import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhraseVaultPolicy] 的纯函数测试。
 *
 * 覆盖 60 秒 TTL 边界、触摸/锁定事件判断、API 30+ 强生物+设备凭据组合、API 23–29 仅强生物、
 * 设备凭据降级限制、API 23 不自动失效分支，以及 BiometricPrompt 取消/失败/密钥失效错误映射。
 */
class PhraseVaultPolicyTest {

    /** 断言认证策略为使用指定模式的认证。 */
    private fun assertAuthenticate(expected: PhraseAuthMode, decision: PhraseAuthDecision) {
        assertEquals(PhraseAuthDecision.Authenticate(expected), decision)
    }

    /** 断言 [block] 抛出 [IllegalArgumentException]。 */
    private fun expectIllegalArgument(block: () -> Unit) {
        val thrown = try {
            block()
            false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertTrue("expected IllegalArgumentException", thrown)
    }

    /** 断言认证策略为因指定原因不可用。 */
    private fun assertUnavailable(expected: PhraseVaultError, decision: PhraseAuthDecision) {
        assertEquals(PhraseAuthDecision.Unavailable(expected), decision)
    }

    /** 会话与 pending 解锁超时都必须固定为 60 秒，避免 UI/测试使用不一致的魔法数字。 */
    @Test
    fun sessionAndPendingTimeoutsAreSixtySeconds() {
        assertEquals(60_000L, PhraseVaultPolicy.SESSION_TIMEOUT_MS)
        assertEquals(60_000L, PhraseVaultPolicy.PENDING_UNLOCK_TIMEOUT_MS)
    }

    /** remainingTtlMs 在 [0, timeout] 内钳制，时钟回拨时按未过期处理（elapsed=0）。 */
    @Test
    fun remainingTtlMsClampsToBounds() {
        assertEquals(60_000L, PhraseVaultPolicy.remainingTtlMs(nowMs = 1_000L, lastActivityMs = 1_000L))
        assertEquals(30_000L, PhraseVaultPolicy.remainingTtlMs(nowMs = 31_000L, lastActivityMs = 1_000L))
        assertEquals(1L, PhraseVaultPolicy.remainingTtlMs(nowMs = 60_999L, lastActivityMs = 1_000L))
        assertEquals(0L, PhraseVaultPolicy.remainingTtlMs(nowMs = 61_000L, lastActivityMs = 1_000L))
        assertEquals(0L, PhraseVaultPolicy.remainingTtlMs(nowMs = 100_000L, lastActivityMs = 1_000L))
        assertEquals(60_000L, PhraseVaultPolicy.remainingTtlMs(nowMs = 500L, lastActivityMs = 1_000L))
        assertEquals(400L, PhraseVaultPolicy.remainingTtlMs(nowMs = 1_100L, lastActivityMs = 1_000L, timeoutMs = 500L))

        val thrown = try {
            PhraseVaultPolicy.remainingTtlMs(nowMs = 1_000L, lastActivityMs = 1_000L, timeoutMs = 0L)
            false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertTrue("expected IllegalArgumentException for timeoutMs=0", thrown)
    }

    /** 已锁定或已过期的会话需要重新解锁；未过期会话不需要。 */
    @Test
    fun shouldUnlockWhenLockedOrExpired() {
        assertTrue(PhraseVaultPolicy.shouldUnlock(isUnlocked = false, nowMs = 1_000L, lastActivityMs = 1_000L))
        assertFalse(PhraseVaultPolicy.shouldUnlock(isUnlocked = true, nowMs = 1_000L, lastActivityMs = 1_000L))
        assertFalse(
            PhraseVaultPolicy.shouldUnlock(
                isUnlocked = true,
                nowMs = 1_000L + PhraseVaultPolicy.SESSION_TIMEOUT_MS - 1,
                lastActivityMs = 1_000L,
            )
        )
        assertTrue(
            PhraseVaultPolicy.shouldUnlock(
                isUnlocked = true,
                nowMs = 1_000L + PhraseVaultPolicy.SESSION_TIMEOUT_MS,
                lastActivityMs = 1_000L,
            )
        )
    }

    /** 面板关闭、键盘隐藏、屏幕关闭、设备锁定与用户主动锁定都必须触发锁定；非锁定事件不触发。 */
    @Test
    fun shouldLockOnLifecycleEvents() {
        listOf(
            PhraseVaultEvent.PANEL_CLOSED,
            PhraseVaultEvent.IME_HIDDEN,
            PhraseVaultEvent.SCREEN_OFF,
            PhraseVaultEvent.DEVICE_LOCKED,
            PhraseVaultEvent.USER_LOCK_REQUESTED,
        ).forEach { event ->
            assertTrue("expected lock for $event", PhraseVaultPolicy.shouldLockOnEvent(event))
        }
        listOf(
            PhraseVaultEvent.PANEL_OPENED,
            PhraseVaultEvent.ENTRY_ACCESSED,
        ).forEach { event ->
            assertFalse("expected no lock for $event", PhraseVaultPolicy.shouldLockOnEvent(event))
        }
    }

    /** 无限超时（直到熄屏）：仅熄屏/设备锁定/用户主动锁定触发锁定；面板关闭/键盘隐藏不锁定。 */
    @Test
    fun shouldLockOnLifecycleEventsInUntilScreenOffMode() {
        listOf(
            PhraseVaultEvent.SCREEN_OFF,
            PhraseVaultEvent.DEVICE_LOCKED,
            PhraseVaultEvent.USER_LOCK_REQUESTED,
        ).forEach { event ->
            assertTrue(
                "expected lock for $event in until-screen-off mode",
                PhraseVaultPolicy.shouldLockOnEvent(event, PhraseVaultPolicy.NO_TIMEOUT_MS),
            )
        }
        listOf(
            PhraseVaultEvent.PANEL_OPENED,
            PhraseVaultEvent.ENTRY_ACCESSED,
            PhraseVaultEvent.PANEL_CLOSED,
            PhraseVaultEvent.IME_HIDDEN,
        ).forEach { event ->
            assertFalse(
                "expected no lock for $event in until-screen-off mode",
                PhraseVaultPolicy.shouldLockOnEvent(event, PhraseVaultPolicy.NO_TIMEOUT_MS),
            )
        }
        expectIllegalArgument {
            PhraseVaultPolicy.shouldLockOnEvent(PhraseVaultEvent.SCREEN_OFF, 0L)
        }
    }

    /** 无限超时的剩余 TTL 恒大于 0，不会因时间推进而过期；有限模式保持原语义。 */
    @Test
    fun unlimitedTimeoutNeverExpiresByTime() {
        assertTrue(PhraseVaultPolicy.isUnlimitedTimeout(PhraseVaultPolicy.NO_TIMEOUT_MS))
        assertFalse(PhraseVaultPolicy.isUnlimitedTimeout(PhraseVaultPolicy.SESSION_TIMEOUT_MS))
        assertEquals(
            PhraseVaultPolicy.NO_TIMEOUT_MS - 1_000L,
            PhraseVaultPolicy.remainingTtlMs(
                nowMs = 1_000L,
                lastActivityMs = 0L,
                timeoutMs = PhraseVaultPolicy.NO_TIMEOUT_MS,
            ),
        )
        assertFalse(
            PhraseVaultPolicy.shouldUnlock(
                isUnlocked = true,
                nowMs = 365L * 24 * 60 * 60 * 1000,
                lastActivityMs = 0L,
                timeoutMs = PhraseVaultPolicy.NO_TIMEOUT_MS,
            )
        )
    }

    /** 设备凭据降级仅在 API 30+ 且存在安全锁屏时允许；低版本/无安全锁屏一律拒绝。 */
    @Test
    fun canUseFallbackRequiresApi30AndSecureLockScreen() {
        assertTrue(PhraseVaultPolicy.canUseFallback(apiLevel = 30, secureLockScreenAvailable = true))
        assertTrue(PhraseVaultPolicy.canUseFallback(apiLevel = 36, secureLockScreenAvailable = true))
        assertFalse(PhraseVaultPolicy.canUseFallback(apiLevel = 29, secureLockScreenAvailable = true))
        assertFalse(PhraseVaultPolicy.canUseFallback(apiLevel = 23, secureLockScreenAvailable = true))
        assertFalse(PhraseVaultPolicy.canUseFallback(apiLevel = 30, secureLockScreenAvailable = false))
        assertFalse(PhraseVaultPolicy.canUseFallback(apiLevel = 36, secureLockScreenAvailable = false))
    }

    /** API 30+ 使用强生物识别或设备凭据组合；仅设备凭据可用时也可认证；都不可用则不可用。 */
    @Test
    fun authenticationStrategyOnApi30OrAboveAllowsCombinedAuthenticators() {
        assertAuthenticate(
            PhraseAuthMode.BIOMETRIC_STRONG_OR_DEVICE_CREDENTIAL,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 30,
                strongBiometricAvailable = true,
                secureLockScreenAvailable = true,
            ),
        )
        assertAuthenticate(
            PhraseAuthMode.BIOMETRIC_STRONG_OR_DEVICE_CREDENTIAL,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 30,
                strongBiometricAvailable = false,
                secureLockScreenAvailable = true,
            ),
        )
        assertAuthenticate(
            PhraseAuthMode.BIOMETRIC_STRONG_OR_DEVICE_CREDENTIAL,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 36,
                strongBiometricAvailable = true,
                secureLockScreenAvailable = true,
            ),
        )
        assertUnavailable(
            PhraseVaultError.NO_SECURE_LOCK_SCREEN,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 30,
                strongBiometricAvailable = false,
                secureLockScreenAvailable = false,
            ),
        )
    }

    /** API 23–29 仅允许强生物识别；仅有设备凭据/无强生物时明确拒绝，不静默降级。 */
    @Test
    fun authenticationStrategyPre30RequiresStrongBiometric() {
        assertAuthenticate(
            PhraseAuthMode.BIOMETRIC_STRONG,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 29,
                strongBiometricAvailable = true,
                secureLockScreenAvailable = true,
            ),
        )
        assertAuthenticate(
            PhraseAuthMode.BIOMETRIC_STRONG,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 23,
                strongBiometricAvailable = true,
                secureLockScreenAvailable = true,
            ),
        )
        assertUnavailable(
            PhraseVaultError.DEVICE_CREDENTIAL_REQUIRES_API_30,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 29,
                strongBiometricAvailable = false,
                secureLockScreenAvailable = true,
            ),
        )
        assertUnavailable(
            PhraseVaultError.DEVICE_CREDENTIAL_REQUIRES_API_30,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 28,
                strongBiometricAvailable = false,
                secureLockScreenAvailable = true,
            ),
        )
        assertUnavailable(
            PhraseVaultError.DEVICE_CREDENTIAL_REQUIRES_API_30,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 23,
                strongBiometricAvailable = false,
                secureLockScreenAvailable = true,
            ),
        )
        assertUnavailable(
            PhraseVaultError.NO_SECURE_LOCK_SCREEN,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 23,
                strongBiometricAvailable = false,
                secureLockScreenAvailable = false,
            ),
        )
        assertUnavailable(
            PhraseVaultError.API_UNSUPPORTED,
            PhraseVaultPolicy.authenticationStrategy(
                apiLevel = 22,
                strongBiometricAvailable = true,
                secureLockScreenAvailable = true,
            ),
        )
    }

    /** API 30+ 的 Keystore key 允许强生物+设备凭据；API 23–29 仅强生物，且 API 23 不自动失效。 */
    @Test
    fun keyProtectionAndBiometricInvalidationFollowApiLevel() {
        assertEquals(
            PhraseKeyProtection.AUTH_PER_USE_BIOMETRIC_OR_DEVICE_CREDENTIAL,
            PhraseVaultPolicy.keyProtectionFor(30),
        )
        assertEquals(
            PhraseKeyProtection.AUTH_PER_USE_BIOMETRIC_OR_DEVICE_CREDENTIAL,
            PhraseVaultPolicy.keyProtectionFor(36),
        )
        (23..29).forEach { apiLevel ->
            assertEquals(
                "api=$apiLevel",
                PhraseKeyProtection.AUTH_PER_USE_STRONG_BIOMETRIC,
                PhraseVaultPolicy.keyProtectionFor(apiLevel),
            )
        }
        assertFalse(PhraseVaultPolicy.shouldInvalidateKeyOnBiometricEnrollment(23))
        (24..36).forEach { apiLevel ->
            assertTrue(
                "api=$apiLevel",
                PhraseVaultPolicy.shouldInvalidateKeyOnBiometricEnrollment(apiLevel),
            )
        }
    }

    /** 旧 KEK 兼容策略：仅完全匹配当前安全参数才复用，旧配置一律 fail-closed 不静默升级/覆盖。 */
    @Test
    fun legacyKekCompatibilityIsFailClosed() {
        // KeyProperties.AUTH_BIOMETRIC_STRONG(2) or AUTH_DEVICE_CREDENTIAL(1)
        val requiredMask = 3
        fun compatible(
            apiLevel: Int = 30,
            algorithm: String = "AES",
            keySizeBits: Int = 256,
            blockModes: Array<String> = arrayOf("GCM"),
            encryptionPaddings: Array<String> = arrayOf("NoPadding"),
            userAuthenticationRequired: Boolean = true,
            authenticationValidityDurationSeconds: Int = 0,
            userAuthenticationType: Int = requiredMask,
            requiredAuthenticationTypeMask: Int = requiredMask,
        ): Boolean = PhraseVaultPolicy.isCompatibleKek(
            apiLevel = apiLevel,
            algorithm = algorithm,
            keySizeBits = keySizeBits,
            blockModes = blockModes,
            encryptionPaddings = encryptionPaddings,
            userAuthenticationRequired = userAuthenticationRequired,
            authenticationValidityDurationSeconds = authenticationValidityDurationSeconds,
            userAuthenticationType = userAuthenticationType,
            requiredAuthenticationTypeMask = requiredAuthenticationTypeMask,
        )

        assertTrue(compatible())
        assertTrue(compatible(apiLevel = 36))
        assertTrue(
            compatible(
                apiLevel = 23,
                userAuthenticationType = 0,
                requiredAuthenticationTypeMask = 0,
            )
        )
        assertTrue(
            compatible(
                apiLevel = 29,
                userAuthenticationType = 2,
                requiredAuthenticationTypeMask = requiredMask,
            )
        )

        // 旧 KEK：仅强生物、仅设备凭据、缺少认证类型位。
        assertFalse(compatible(userAuthenticationType = 2))
        assertFalse(compatible(userAuthenticationType = 1))
        assertFalse(compatible(userAuthenticationType = 0))
        assertFalse(
            compatible(
                apiLevel = 30,
                requiredAuthenticationTypeMask = 0,
                userAuthenticationType = requiredMask,
            )
        )
        // 旧 KEK：时间窗口认证、非 auth-per-use、非 AES-256、非 GCM/NoPadding、未要求认证。
        assertFalse(compatible(authenticationValidityDurationSeconds = 30))
        assertFalse(compatible(userAuthenticationRequired = false))
        assertFalse(compatible(algorithm = "RSA"))
        assertFalse(compatible(keySizeBits = 128))
        assertFalse(compatible(blockModes = arrayOf("CBC")))
        assertFalse(compatible(encryptionPaddings = arrayOf("PKCS7Padding")))
        assertFalse(compatible(blockModes = emptyArray<String>()))
        assertFalse(compatible(encryptionPaddings = emptyArray<String>()))
    }

    /** BiometricPrompt 错误码必须映射为明确的取消/锁定/无硬件/无凭据/失败结果，未知码 fail-closed。 */
    @Test
    fun biometricErrorsMapToStableVaultErrors() {
        mapOf(
            BiometricPrompt.ERROR_USER_CANCELED to PhraseVaultError.CANCELLED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON to PhraseVaultError.CANCELLED,
            BiometricPrompt.ERROR_CANCELED to PhraseVaultError.CANCELLED,
            BiometricPrompt.ERROR_TIMEOUT to PhraseVaultError.TIMEOUT,
            BiometricPrompt.ERROR_LOCKOUT to PhraseVaultError.LOCKED_OUT,
            BiometricPrompt.ERROR_LOCKOUT_PERMANENT to PhraseVaultError.PERMANENTLY_LOCKED_OUT,
            BiometricPrompt.ERROR_NO_BIOMETRICS to PhraseVaultError.NO_BIOMETRICS,
            BiometricPrompt.ERROR_HW_UNAVAILABLE to PhraseVaultError.HARDWARE_UNAVAILABLE,
            BiometricPrompt.ERROR_HW_NOT_PRESENT to PhraseVaultError.HARDWARE_UNAVAILABLE,
            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL to PhraseVaultError.DEVICE_CREDENTIAL_UNAVAILABLE,
            BiometricPrompt.ERROR_UNABLE_TO_PROCESS to PhraseVaultError.AUTHENTICATION_FAILED,
            BiometricPrompt.ERROR_NO_SPACE to PhraseVaultError.AUTHENTICATION_FAILED,
            BiometricPrompt.ERROR_VENDOR to PhraseVaultError.AUTHENTICATION_FAILED,
            9999 to PhraseVaultError.INTERNAL_ERROR,
        ).forEach { (code, expected) ->
            assertEquals("code=$code", expected, PhraseVaultPolicy.mapBiometricError(code))
        }
    }

    /** 解锁链路异常映射：密钥失效保持独立，wrapped/状态错误 fail-closed，数据层错误映射为对应原因。 */
    @Test
    fun unlockFailuresMapToStableVaultErrors() {
        mapOf(
            PhraseKeyException(PhraseKeyError.KEY_INVALIDATED) to PhraseVaultError.KEY_INVALIDATED,
            PhraseKeyException(PhraseKeyError.KEY_UNAVAILABLE) to PhraseVaultError.KEY_UNAVAILABLE,
            PhraseKeyException(PhraseKeyError.KEY_CREATION_FAILED) to PhraseVaultError.KEY_UNAVAILABLE,
            PhraseKeyException(PhraseKeyError.INVALID_KEK) to PhraseVaultError.KEY_UNAVAILABLE,
            PhraseKeyException(PhraseKeyError.INVALID_DEK) to PhraseVaultError.KEY_UNAVAILABLE,
            PhraseKeyException(PhraseKeyError.WRAP_FAILED) to PhraseVaultError.KEY_UNAVAILABLE,
            PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK) to PhraseVaultError.KEY_STATE_MISMATCH,
            PhraseKeyException(PhraseKeyError.UNWRAP_FAILED) to PhraseVaultError.KEY_STATE_MISMATCH,
            PhraseException(PhraseError.KeyStateMismatch) to PhraseVaultError.KEY_STATE_MISMATCH,
            PhraseException(PhraseError.GroupNotFound) to PhraseVaultError.GROUP_NOT_FOUND,
            PhraseException(PhraseError.GroupNotEncrypted) to PhraseVaultError.GROUP_NOT_ENCRYPTED,
            PhraseException(PhraseError.EntryNotFound) to PhraseVaultError.INTERNAL_ERROR,
            PhraseVaultException(PhraseVaultError.HANDLE_EXPIRED) to PhraseVaultError.HANDLE_EXPIRED,
            PhraseVaultException(PhraseVaultError.NOT_UNLOCKED) to PhraseVaultError.NOT_UNLOCKED,
            PhraseCryptoException(PhraseCryptoError.AUTHENTICATION_FAILED) to PhraseVaultError.INTERNAL_ERROR,
            IllegalStateException("unknown") to PhraseVaultError.INTERNAL_ERROR,
        ).forEach { (throwable, expected) ->
            assertEquals(expected, PhraseVaultPolicy.mapUnlockFailure(throwable))
        }
    }

    /** 异常消息只暴露错误码名，不包含用户输入或密钥内容。 */
    @Test
    fun vaultExceptionMessageOnlyContainsErrorCode() {
        val exception = PhraseVaultException(PhraseVaultError.KEY_INVALIDATED)
        assertEquals("Phrase vault operation failed: KEY_INVALIDATED", exception.message)
    }
}
