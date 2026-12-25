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
 * [ProviderException]；仅该异常允许降级为 false 重试一次。其它异常（密钥永久失效、
 * Keystore 不可用、参数非法等）不得重试或掩盖。
 */
object PhraseKeygenFallbackPolicy {
    /**
     * 判断给定生成异常是否允许一次“关闭生物识别失效标志”的兼容重试。
     *
     * @param error 首次 KEK 生成抛出的异常。
     * @return 仅当异常是 [ProviderException] 时返回 true。
     */
    fun shouldRetryWithoutBiometricInvalidation(error: Throwable): Boolean =
        error is ProviderException
}
