/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhrasePasswordPolicy] 与 [PhrasePasswordThrottle] 的纯 JVM 测试。
 *
 * 覆盖 4–64 码点边界、Unicode 码点计数、空白字符拒绝、失败计数与递增冷却、成功后清零、
 * 不同分组隔离；不依赖 Android 运行时。
 */
class PhrasePasswordPolicyTest {

    /** 断言密码校验结果为指定错误。 */
    private fun assertInvalid(expected: PhrasePasswordError, password: String) {
        val result = PhrasePasswordPolicy.validate(password.toCharArray())
        assertTrue("expected Invalid($expected) but was $result", result is PhrasePasswordValidation.Invalid)
        assertEquals(expected, (result as PhrasePasswordValidation.Invalid).error)
    }

    /** 4 个码点为最短合法密码；3 个码点、空串都拒绝。 */
    @Test
    fun minimumLengthIsFourCodePoints() {
        assertEquals(4, PhraseLimits.MIN_PASSWORD_LENGTH)
        assertTrue(PhrasePasswordPolicy.validate("1234".toCharArray()) is PhrasePasswordValidation.Valid)
        assertTrue(PhrasePasswordPolicy.validate("abcd".toCharArray()) is PhrasePasswordValidation.Valid)
        assertInvalid(PhrasePasswordError.TOO_SHORT, "")
        assertInvalid(PhrasePasswordError.TOO_SHORT, "1")
        assertInvalid(PhrasePasswordError.TOO_SHORT, "123")
    }

    /** 64 个码点为最长合法密码；65 个码点拒绝；emoji 按码点而非 UTF-16 单元计数。 */
    @Test
    fun maximumLengthIsSixtyFourCodePoints() {
        assertEquals(64, PhraseLimits.MAX_PASSWORD_LENGTH)
        val max = "a".repeat(64)
        assertTrue(PhrasePasswordPolicy.validate(max.toCharArray()) is PhrasePasswordValidation.Valid)
        assertInvalid(PhrasePasswordError.TOO_LONG, "a".repeat(65))
        // 4 个补充平面字符 = 8 个 UTF-16 char，但只有 4 个码点，必须合法。
        val emoji = "\uD83D\uDE00".repeat(4)
        assertEquals(8, emoji.length)
        assertTrue(PhrasePasswordPolicy.validate(emoji.toCharArray()) is PhrasePasswordValidation.Valid)
        assertInvalid(PhrasePasswordError.TOO_LONG, "\uD83D\uDE00".repeat(65))
    }

    /** 任意非空白字符均允许（中文、符号、emoji），空白字符（含空格、制表符、换行、NBSP）拒绝。 */
    @Test
    fun acceptsNonWhitespaceAndRejectsWhitespace() {
        assertTrue(PhrasePasswordPolicy.validate("密码!@#123".toCharArray()) is PhrasePasswordValidation.Valid)
        assertTrue(PhrasePasswordPolicy.validate("ab\uD83D\uDE00!".toCharArray()) is PhrasePasswordValidation.Valid)
        assertInvalid(PhrasePasswordError.CONTAINS_WHITESPACE, "abcd efgh")
        assertInvalid(PhrasePasswordError.CONTAINS_WHITESPACE, "abcd\tefgh")
        assertInvalid(PhrasePasswordError.CONTAINS_WHITESPACE, "abcd\nefgh")
        assertInvalid(PhrasePasswordError.CONTAINS_WHITESPACE, "abcd\u00A0efgh")
        assertInvalid(PhrasePasswordError.CONTAINS_WHITESPACE, "    ")
        // 未配对的代理项无法稳定编码为 UTF-8，必须拒绝而不是静默替换为相同码点数。
        assertInvalid(PhrasePasswordError.INVALID_CHARACTER, String(charArrayOf(0xD800.toChar())))
        assertInvalid(PhrasePasswordError.INVALID_CHARACTER, String(charArrayOf(0xDC00.toChar())))
        assertInvalid(PhrasePasswordError.INVALID_CHARACTER, "abc" + String(charArrayOf(0xD800.toChar())))
        assertInvalid(PhrasePasswordError.INVALID_CHARACTER, String(charArrayOf(0xDC00.toChar())) + "abc")
    }

    /** 允许 5 次失败；前 4 次失败不冷却，第 5 次失败后开始冷却 30 秒，之后每次失败翻倍并封顶 300 秒。 */
    @Test
    fun cooldownStartsAtFiveFailuresAndIsCapped() {
        assertEquals(0L, PhrasePasswordPolicy.cooldownMsForFailures(0))
        assertEquals(0L, PhrasePasswordPolicy.cooldownMsForFailures(4))
        assertEquals(30_000L, PhrasePasswordPolicy.cooldownMsForFailures(5))
        assertEquals(60_000L, PhrasePasswordPolicy.cooldownMsForFailures(6))
        assertEquals(120_000L, PhrasePasswordPolicy.cooldownMsForFailures(7))
        assertEquals(240_000L, PhrasePasswordPolicy.cooldownMsForFailures(8))
        assertEquals(300_000L, PhrasePasswordPolicy.cooldownMsForFailures(9))
        assertEquals(300_000L, PhrasePasswordPolicy.cooldownMsForFailures(20))
        assertEquals(5, PhrasePasswordPolicy.remainingAttempts(0))
        assertEquals(2, PhrasePasswordPolicy.remainingAttempts(3))
        assertEquals(1, PhrasePasswordPolicy.remainingAttempts(4))
        assertEquals(0, PhrasePasswordPolicy.remainingAttempts(5))
        assertEquals(0, PhrasePasswordPolicy.remainingAttempts(9))
    }

    /** 节流器按分组记录失败；冷却到期后可重试，成功清零，锁定不在此类中自动重置。 */
    @Test
    fun throttleTracksFailuresAndCooldownPerGroup() {
        var now = 1_000L
        val throttle = PhrasePasswordThrottle { now }
        assertEquals(PhrasePasswordThrottleState(0, 0L), throttle.state(1L))
        assertFalse(throttle.state(1L).isCoolingDown)

        repeat(4) { index ->
            val state = throttle.recordFailure(1L)
            assertEquals(index + 1, state.failedAttempts)
            assertEquals(0L, state.remainingCooldownMs)
            assertEquals(5 - (index + 1), state.remainingAttempts)
        }
        val fifth = throttle.recordFailure(1L)
        assertEquals(5, fifth.failedAttempts)
        assertEquals(30_000L, fifth.remainingCooldownMs)
        assertTrue(fifth.isCoolingDown)
        assertEquals(0, fifth.remainingAttempts)

        now += 29_999L
        assertEquals(1L, throttle.state(1L).remainingCooldownMs)
        now += 1L
        assertEquals(0L, throttle.state(1L).remainingCooldownMs)
        assertEquals(5, throttle.state(1L).failedAttempts)

        val sixth = throttle.recordFailure(1L)
        assertEquals(6, sixth.failedAttempts)
        assertEquals(60_000L, sixth.remainingCooldownMs)

        // 不同分组互不影响。
        assertEquals(0, throttle.state(2L).failedAttempts)
        assertEquals(0L, throttle.state(2L).remainingCooldownMs)

        throttle.recordSuccess(1L)
        assertEquals(PhrasePasswordThrottleState(0, 0L), throttle.state(1L))
    }

    /** 时钟回拨按已等待 0 处理，不把冷却放大；失败次数仍保留。 */
    @Test
    fun throttleClampsClockRollback() {
        var now = 10_000L
        val throttle = PhrasePasswordThrottle { now }
        repeat(5) { throttle.recordFailure(1L) }
        now = 9_000L
        assertEquals(30_000L, throttle.state(1L).remainingCooldownMs)
        now = 40_000L
        assertEquals(0L, throttle.state(1L).remainingCooldownMs)
    }
}
