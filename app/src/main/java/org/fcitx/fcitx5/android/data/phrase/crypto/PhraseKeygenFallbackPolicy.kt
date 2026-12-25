/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import java.security.ProviderException

/**
 * Android Keystore KEK 生成失败时的 OEM 兼容重试策略。
 *
 * 部分小米/OPPO Keymaster 在 `setInvalidatedByBiometricEnrollment(true)` 时抛出
 * [ProviderException]；Android Keystore 会把多种 KeyStoreException 包装为该异常，
 * 因而无法只按类型可靠区分根因。策略明确：仅在平台支持该失效标志（API 24+）时，
 * 对任意 [ProviderException] 做一次关闭标志的降级重试；二次失败继续抛给调用方
 * fail-closed。API 23 不设置该标志，不重试。降级成功后该 KEK 不再随生物识别变更
 * 自动失效，这是已记录的安全残余。
 */
object PhraseKeygenFallbackPolicy {
    /**
     * 执行一次 KEK 生成；必要时对 [ProviderException] 降级重试一次。
     *
     * @param supportsBiometricInvalidation 当前平台是否实际支持该失效标志（API 24+）。
     * @param generate 接收失效标志并生成密钥的回调；可注入以便 JVM 测试。
     * @return 首次成功或降级成功生成的密钥。
     * @throws ProviderException API 23 首次失败，或降级重试仍失败时抛出。
     */
    fun <T> generateWithFallback(
        supportsBiometricInvalidation: Boolean,
        generate: (Boolean) -> T,
    ): T {
        return try {
            generate(supportsBiometricInvalidation)
        } catch (e: ProviderException) {
            if (!supportsBiometricInvalidation) throw e
            generate(false)
        }
    }
}
