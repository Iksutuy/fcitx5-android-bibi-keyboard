/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import java.security.ProviderException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** OEM KEK 生成兼容重试策略的纯 JVM 测试。 */
class PhraseKeygenFallbackPolicyTest {
    /** 首次 true 被 OEM 拒绝后，仅降级重试一次 false 并返回成功结果。 */
    @Test
    fun providerExceptionRetriesOnceWithInvalidationDisabled() {
        val calls = mutableListOf<Boolean>()
        val result = PhraseKeygenFallbackPolicy.generateWithFallback(
            supportsBiometricInvalidation = true,
            generate = { flag ->
                calls += flag
                if (flag) throw ProviderException("Keystore key generation failed")
                "key"
            },
        )
        assertEquals("key", result)
        assertEquals(listOf(true, false), calls)
    }

    /** API 23 不支持失效标志时不做无意义重试。 */
    @Test
    fun api23DoesNotRetry() {
        val calls = mutableListOf<Boolean>()
        assertThrows(ProviderException::class.java) {
            PhraseKeygenFallbackPolicy.generateWithFallback(
                supportsBiometricInvalidation = false,
                generate = { flag ->
                    calls += flag
                    throw ProviderException("Keystore key generation failed")
                },
            )
        }
        assertEquals(listOf(false), calls)
    }

    /** 降级重试仍失败时向调用方抛出，由 createKey 映射为 KEY_CREATION_FAILED。 */
    @Test
    fun secondFailurePropagatesAfterOneRetry() {
        val calls = mutableListOf<Boolean>()
        assertThrows(ProviderException::class.java) {
            PhraseKeygenFallbackPolicy.generateWithFallback(
                supportsBiometricInvalidation = true,
                generate = { flag ->
                    calls += flag
                    throw ProviderException("Keystore key generation failed")
                },
            )
        }
        assertEquals(listOf(true, false), calls)
    }
}
