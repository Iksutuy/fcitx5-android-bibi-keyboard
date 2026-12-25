/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import java.security.GeneralSecurityException
import java.security.ProviderException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OEM KEK 生成兼容重试策略的纯 JVM 测试。 */
class PhraseKeygenFallbackPolicyTest {
    /** 仅 ProviderException 允许降级重试。 */
    @Test
    fun onlyProviderExceptionAllowsBiometricInvalidationFallback() {
        assertTrue(PhraseKeygenFallbackPolicy.shouldRetryWithoutBiometricInvalidation(ProviderException()))
        assertFalse(PhraseKeygenFallbackPolicy.shouldRetryWithoutBiometricInvalidation(GeneralSecurityException()))
        assertFalse(PhraseKeygenFallbackPolicy.shouldRetryWithoutBiometricInvalidation(IllegalArgumentException()))
    }
}
