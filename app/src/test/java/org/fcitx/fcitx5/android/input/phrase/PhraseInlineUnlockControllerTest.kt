/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordFallbackState
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordValidation
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板内解锁状态机、密码输入缓冲与纯策略的 JVM 测试。
 *
 * 覆盖：密码包装状态→交互模式映射与指纹策略、4–64 位非空白密码输入与字符过滤、空/过短校验、
 * SETUP 两轮确认/不一致重置/取消清除、提交清空缓冲、取消/后台锁屏清理、冷却阻止输入、
 * 仅指纹模式隔离密码入口、迟到结果隔离、Opening 取消、面板关闭立即锁定策略与冷却秒数换算。
 */
class PhraseInlineUnlockControllerTest {

    /** 打开并进入 Ready 状态，断言成功。 */
    private fun openReady(
        controller: PhraseInlineUnlockController,
        groupId: Long = 1L,
        mode: PhraseInlineUnlockMode = PhraseInlineUnlockMode.PASSWORD,
        failure: PhraseInlineUnlockFailure? = null,
        cooldownRemainingMs: Long = 0L,
        expectedPasswordLength: Int? = null,
    ): Long {
        val token = controller.open(groupId)
        assertTrue(
            "ready() must accept the current token",
            controller.ready(
                token,
                groupId,
                mode,
                failure,
                cooldownRemainingMs,
                expectedPasswordLength = expectedPasswordLength,
            ),
        )
        return token
    }

    /** 输入一串字符并断言全部被接受。 */
    private fun type(controller: PhraseInlineUnlockController, text: String) {
        text.forEach { char ->
            assertTrue("input must accept '$char'", controller.input(char))
        }
    }

    /** 密码包装状态映射到面板内模式；仅指纹包装只显示指纹次要入口。 */
    @Test
    fun `fallback states map to inline modes and isolate fingerprint`() {
        assertEquals(
            PhraseInlineUnlockMode.SETUP_PASSWORD,
            PhraseInlineUnlockPolicy.modeFor(PhrasePasswordFallbackState.NOT_CONFIGURED_EMPTY),
        )
        assertEquals(
            PhraseInlineUnlockMode.FINGERPRINT_ONLY,
            PhraseInlineUnlockPolicy.modeFor(PhrasePasswordFallbackState.NOT_CONFIGURED_FINGERPRINT),
        )
        assertEquals(
            PhraseInlineUnlockMode.PASSWORD,
            PhraseInlineUnlockPolicy.modeFor(PhrasePasswordFallbackState.CONFIGURED_FINGERPRINT),
        )
        assertEquals(
            PhraseInlineUnlockMode.PASSWORD,
            PhraseInlineUnlockPolicy.modeFor(PhrasePasswordFallbackState.CONFIGURED_PASSWORD_ONLY),
        )

        assertFalse(PhraseInlineUnlockPolicy.allowsPasswordInput(PhraseInlineUnlockMode.FINGERPRINT_ONLY))
        assertTrue(PhraseInlineUnlockPolicy.showsFingerprint(PhraseInlineUnlockMode.FINGERPRINT_ONLY))

        assertTrue(PhraseInlineUnlockPolicy.allowsPasswordInput(PhraseInlineUnlockMode.PASSWORD))
        assertTrue(PhraseInlineUnlockPolicy.allowsPasswordInput(PhraseInlineUnlockMode.SETUP_PASSWORD))
        assertFalse(PhraseInlineUnlockPolicy.showsFingerprint(PhraseInlineUnlockMode.PASSWORD))
        assertFalse(PhraseInlineUnlockPolicy.showsFingerprint(PhraseInlineUnlockMode.SETUP_PASSWORD))

        // I3：按密码包装状态判断指纹次要入口——CONFIGURED_FINGERPRINT 与 FINGERPRINT_ONLY 都显示。
        assertTrue(
            PhraseInlineUnlockPolicy.showsFingerprint(PhrasePasswordFallbackState.CONFIGURED_FINGERPRINT)
        )
        assertTrue(
            PhraseInlineUnlockPolicy.showsFingerprint(PhrasePasswordFallbackState.NOT_CONFIGURED_FINGERPRINT)
        )
        assertFalse(
            PhraseInlineUnlockPolicy.showsFingerprint(PhrasePasswordFallbackState.CONFIGURED_PASSWORD_ONLY)
        )
        assertFalse(
            PhraseInlineUnlockPolicy.showsFingerprint(PhrasePasswordFallbackState.NOT_CONFIGURED_EMPTY)
        )
    }

    /** open 进入 Opening；新 open 使旧 token 失效，迟到 ready/failOpen 不会覆盖新状态。 */
    @Test
    fun `opening token guards stale async results`() {
        val controller = PhraseInlineUnlockController()
        assertEquals(PhraseInlineUnlockState.Idle, controller.state())
        assertFalse(controller.isActive())

        val firstToken = controller.open(1L)
        assertEquals(PhraseInlineUnlockState.Opening(1L), controller.state())
        assertTrue(controller.isActive())

        val secondToken = controller.open(2L)
        assertFalse(controller.ready(firstToken, 1L, PhraseInlineUnlockMode.PASSWORD))
        assertFalse(controller.failOpen(firstToken, 1L, PhraseInlineUnlockFailure.WrongPassword))
        assertEquals(PhraseInlineUnlockState.Opening(2L), controller.state())

        assertFalse(controller.ready(secondToken, 3L, PhraseInlineUnlockMode.PASSWORD))
        assertTrue(controller.ready(secondToken, 2L, PhraseInlineUnlockMode.PASSWORD))
        assertEquals(PhraseInlineUnlockState.Ready(2L, PhraseInlineUnlockMode.PASSWORD, 0, false, null, 0L), controller.state())
    }

    /** failOpen 只接受 Opening 当前 token；进入 Failed 后只能取消。 */
    @Test
    fun `failOpen enters failed state and cancel returns group id`() {
        val controller = PhraseInlineUnlockController()
        val token = controller.open(9L)
        assertTrue(
            controller.failOpen(
                token,
                9L,
                PhraseInlineUnlockFailure.Vault(PhraseVaultError.KEY_STATE_MISMATCH),
            )
        )
        assertEquals(
            PhraseInlineUnlockState.Failed(
                9L,
                PhraseInlineUnlockFailure.Vault(PhraseVaultError.KEY_STATE_MISMATCH),
            ),
            controller.state(),
        )
        assertFalse(controller.input('a'))
        assertNull(controller.submit())
        assertEquals(9L, controller.cancel())
        assertEquals(PhraseInlineUnlockState.Idle, controller.state())
    }

    /** 安全输入缓冲拒绝空白/控制/代理项与超过 64 字符的输入，退格只删除最后字符。 */
    @Test
    fun `input buffer filters whitespace control surrogates and enforces 64 limit`() {
        val buffer = PhraseUnlockInputBuffer()
        assertTrue(buffer.isEmpty)
        assertEquals(0, buffer.size)
        assertFalse(buffer.append(' '))
        assertFalse(buffer.append('\t'))
        assertFalse(buffer.append('\n'))
        assertFalse(buffer.append('\u0000'))
        assertFalse(buffer.append('\uD800'))
        assertEquals(0, buffer.size)

        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!@"
        assertEquals(PhraseLimits.MAX_PASSWORD_LENGTH, chars.length)
        chars.forEach { assertTrue(buffer.append(it)) }
        assertEquals(PhraseLimits.MAX_PASSWORD_LENGTH, buffer.size)
        assertFalse("append beyond max must be rejected", buffer.append('x'))

        assertEquals(PhrasePasswordValidation.Valid, buffer.validate())
        assertTrue(buffer.backspace())
        assertEquals(PhraseLimits.MAX_PASSWORD_LENGTH - 1, buffer.size)
        assertEquals(chars.dropLast(1), String(buffer.snapshot()))

        buffer.clear()
        assertTrue(buffer.isEmpty)
        assertEquals(0, buffer.size)
        assertFalse(buffer.backspace())
    }

    /** 缓冲校验使用与 vault 相同的 4–64 位策略；toString 不泄露密码字符。 */
    @Test
    fun `input buffer validates minimum length and redacts toString`() {
        val buffer = PhraseUnlockInputBuffer()
        assertEquals(
            PhrasePasswordValidation.Invalid(PhrasePasswordError.TOO_SHORT),
            buffer.validate(),
        )
        buffer.append('a')
        buffer.append('b')
        buffer.append('c')
        assertEquals(
            PhrasePasswordValidation.Invalid(PhrasePasswordError.TOO_SHORT),
            buffer.validate(),
        )
        buffer.append('d')
        assertEquals(PhrasePasswordValidation.Valid, buffer.validate())
        assertFalse(buffer.toString().contains("abcd"))
        assertTrue(buffer.toString().contains("size=4"))
        buffer.clear()
    }

    /** 输入/退格更新掩码长度并清除旧失败提示；提交前不会调用 vault。 */
    @Test
    fun `input clears failure and updates mask length`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, failure = PhraseInlineUnlockFailure.WrongPassword)
        val initialState = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(PhraseInlineUnlockFailure.WrongPassword, initialState.failure)

        assertTrue(controller.input('a'))
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(1, state.inputLength)
        assertNull(state.failure)
        assertFalse(state.confirmEnabled)

        assertTrue(controller.backspace())
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(0, state.inputLength)
        assertFalse(controller.backspace())
    }

    /** 空/过短提交只设置 failure，不进入 submitting、不清空缓冲；达到 4 位后提交成功。 */
    @Test
    fun `submit validates locally then copies password and clears buffer`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller)

        assertNull(controller.submit())
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(PhraseInlineUnlockFailure.EmptyPassword, state.failure)
        assertFalse(state.submitting)

        type(controller, "abc")
        assertNull(controller.submit())
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(
            PhraseInlineUnlockFailure.Invalid(PhrasePasswordError.TOO_SHORT),
            state.failure,
        )
        assertEquals(3, state.inputLength)

        type(controller, "d")
        val submit = controller.submit()
        assertNotNull(submit)
        submit!!
        assertEquals(PhraseInlineUnlockMode.PASSWORD, submit.mode)
        assertEquals(1L, submit.groupId)
        assertEquals("abcd", String(submit.password))
        submit.password.fill('\u0000')

        state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.submitting)
        assertEquals(0, state.inputLength)
        assertNull(state.failure)
        assertNull("submitting must reject a second submit", controller.submit())
        assertFalse(controller.input('e'))
    }

    /** 设置模式需两轮一致输入才提交；成功回到 Idle 并拒绝重复/迟到完成。 */
    @Test
    fun `setup mode requires matching confirmation then succeeds once`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, groupId = 5L, mode = PhraseInlineUnlockMode.SETUP_PASSWORD)
        type(controller, "pass")

        // 第一轮：不提交，进入 confirming 阶段并清空当前输入。
        assertNull("first setup entry must wait for confirmation", controller.submit())
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.confirming)
        assertEquals(0, state.inputLength)
        assertNull(state.failure)
        assertFalse(state.submitting)

        // 第二轮：与第一轮一致才返回 SETUP_PASSWORD 提交。
        type(controller, "pass")
        val submit = controller.submit()
        assertNotNull("matching confirmation must produce submit", submit)
        submit!!
        assertEquals(PhraseInlineUnlockMode.SETUP_PASSWORD, submit.mode)
        assertEquals("pass", String(submit.password))
        submit.password.fill('\u0000')
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.submitting)
        assertFalse(state.confirming)

        assertTrue(controller.completeSuccess(5L, submit.attemptId))
        assertEquals(PhraseInlineUnlockState.Idle, controller.state())
        assertFalse(controller.completeSuccess(5L, submit.attemptId))
        assertFalse(
            controller.completeFailure(
                5L,
                submit.attemptId,
                PhraseInlineUnlockFailure.WrongPassword,
            )
        )
    }

    /** 设置模式两次输入不一致：提示 Mismatch、清空两轮缓冲并回到首轮重试，之后可成功。 */
    @Test
    fun `setup mode mismatch clears both entries and retries from first step`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, groupId = 6L, mode = PhraseInlineUnlockMode.SETUP_PASSWORD)
        type(controller, "abcd")
        assertNull(controller.submit())
        assertTrue((controller.state() as PhraseInlineUnlockState.Ready).confirming)

        type(controller, "abce")
        assertNull("mismatched confirmation must not submit", controller.submit())
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertFalse("mismatch must return to first step", state.confirming)
        assertFalse(state.submitting)
        assertEquals(0, state.inputLength)
        assertEquals(PhraseInlineUnlockFailure.Mismatch, state.failure)

        // 重新从第一轮开始：新输入清除错误，两轮一致后提交成功。
        type(controller, "wxyz")
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertNull(state.failure)
        assertNull(controller.submit())
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.confirming)
        assertNull(state.failure)

        type(controller, "wxyz")
        val submit = controller.submit()
        assertNotNull("retry with matching entries must submit", submit)
        submit!!
        assertEquals("wxyz", String(submit.password))
        submit.password.fill('\u0000')
    }

    /** 设置模式取消/重开必须清空首轮暂存密码，不能沿用旧确认值。 */
    @Test
    fun `setup pending password is cleared on cancel and reopen`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, groupId = 7L, mode = PhraseInlineUnlockMode.SETUP_PASSWORD)
        type(controller, "abcd")
        assertNull(controller.submit())
        assertTrue((controller.state() as PhraseInlineUnlockState.Ready).confirming)

        assertEquals(7L, controller.cancel())
        assertEquals(PhraseInlineUnlockState.Idle, controller.state())

        openReady(controller, groupId = 7L, mode = PhraseInlineUnlockMode.SETUP_PASSWORD)
        type(controller, "wxyz")
        assertNull(controller.submit())
        assertTrue((controller.state() as PhraseInlineUnlockState.Ready).confirming)
        type(controller, "wxyz")
        val submit = controller.submit()
        assertNotNull("old pending confirmation must not be reused", submit)
        submit!!
        assertEquals("wxyz", String(submit.password))
        submit.password.fill('\u0000')
    }

    /** 失败后缓冲为空、可继续输入；失败文案类别按节流状态传入。 */
    @Test
    fun `failure leaves empty buffer and allows retry`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller)
        type(controller, "abcd")
        val submit = controller.submit()!!
        submit.password.fill('\u0000')
        assertTrue(
            controller.completeFailure(
                groupId = 1L,
                attemptId = submit.attemptId,
                failure = PhraseInlineUnlockFailure.WrongPasswordRemaining(4),
            )
        )
        val state = controller.state() as PhraseInlineUnlockState.Ready
        assertFalse(state.submitting)
        assertEquals(0, state.inputLength)
        assertEquals(
            PhraseInlineUnlockFailure.WrongPasswordRemaining(4),
            state.failure,
        )

        assertTrue(controller.input('x'))
        assertEquals(1, (controller.state() as PhraseInlineUnlockState.Ready).inputLength)
        assertNull((controller.state() as PhraseInlineUnlockState.Ready).failure)
    }

    /** 取消会清零缓冲、回到 Idle，并使在途提交的迟到成功/失败全部失效。 */
    @Test
    fun `cancel clears input and invalidates late results`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, groupId = 3L)
        type(controller, "abcd")
        val submit = controller.submit()!!
        submit.password.fill('\u0000')

        assertEquals(3L, controller.cancel())
        assertEquals(PhraseInlineUnlockState.Idle, controller.state())
        assertFalse(controller.isActive())
        assertFalse(controller.completeSuccess(3L, submit.attemptId))
        assertFalse(
            controller.completeFailure(
                3L,
                submit.attemptId,
                PhraseInlineUnlockFailure.WrongPassword,
            )
        )
        assertNull("Idle must reject submit", controller.submit())
        assertFalse("Idle must reject input", controller.input('a'))
        assertNull("cancelling Idle returns null", controller.cancel())

        // 取消后重新打开会得到新代次，旧 attemptId 仍无效。
        openReady(controller, groupId = 3L)
        assertFalse(controller.completeSuccess(3L, submit.attemptId))
    }

    /** 冷却中禁止输入与提交；节流归零后清除冷却提示并恢复输入。 */
    @Test
    fun `cooldown blocks input until throttle clears`() {
        val controller = PhraseInlineUnlockController()
        openReady(
            controller,
            failure = PhraseInlineUnlockFailure.Cooldown(30_000L),
            cooldownRemainingMs = 30_000L,
        )
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.passwordEntryEnabled)
        assertFalse(state.confirmEnabled)
        assertFalse(controller.input('a'))
        assertFalse(controller.backspace())
        assertNull(controller.submit())

        assertTrue(controller.setCooldown(1L, 5_000L))
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(5_000L, state.cooldownRemainingMs)
        assertEquals(PhraseInlineUnlockFailure.Cooldown(5_000L), state.failure)
        assertFalse(controller.input('a'))

        assertTrue(controller.setCooldown(1L, 0L))
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(0L, state.cooldownRemainingMs)
        assertNull(state.failure)
        assertTrue(controller.input('a'))
    }

    /** 仅指纹模式拒绝密码输入/退格/提交，并只展示指纹次要入口。 */
    @Test
    fun `fingerprint-only mode isolates password path`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, mode = PhraseInlineUnlockMode.FINGERPRINT_ONLY)
        val state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.fingerprintAvailable)
        assertFalse(state.passwordEntryEnabled)
        assertFalse(state.confirmEnabled)
        assertFalse(controller.input('a'))
        assertFalse(controller.backspace())
        assertNull(controller.submit())
        assertEquals(state, controller.state())
    }

    /** I3：密码模式 + CONFIGURED_FINGERPRINT 时密码仍主路径，同时显示指纹次要入口。 */
    @Test
    fun `password mode with configured fingerprint keeps password and shows fingerprint`() {
        val controller = PhraseInlineUnlockController()
        val token = controller.open(1L)
        assertTrue(
            controller.ready(
                token = token,
                groupId = 1L,
                mode = PhraseInlineUnlockMode.PASSWORD,
                fingerprintAvailable = true,
            )
        )
        val state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.passwordEntryEnabled)
        assertTrue(state.fingerprintAvailable)
        type(controller, "abcd")
        assertNotNull(controller.submit())
    }

    /** 密码模式 + 仅密码包装（无指纹）：密码主路径，不显示指纹次要入口。 */
    @Test
    fun `password-only mode hides fingerprint entry`() {
        val controller = PhraseInlineUnlockController()
        val token = controller.open(1L)
        assertTrue(
            controller.ready(
                token = token,
                groupId = 1L,
                mode = PhraseInlineUnlockMode.PASSWORD,
                fingerprintAvailable = false,
            )
        )
        assertFalse((controller.state() as PhraseInlineUnlockState.Ready).fingerprintAvailable)
    }

    /** I2/M2：Opening 超时/早退可取消；过期的取消请求不影响新一轮 Opening。 */
    @Test
    fun `cancelOpening only clears the matching opening token`() {
        val controller = PhraseInlineUnlockController()
        val first = controller.open(1L)
        assertFalse(controller.cancelOpening(first + 1, 1L))
        assertTrue(controller.cancelOpening(first, 1L))
        assertEquals(PhraseInlineUnlockState.Idle, controller.state())

        val second = controller.open(2L)
        assertTrue(controller.ready(second, 2L, PhraseInlineUnlockMode.PASSWORD))
        assertFalse(
            "cancelOpening must not clear Ready state",
            controller.cancelOpening(second, 2L),
        )
        assertEquals(
            PhraseInlineUnlockMode.PASSWORD,
            (controller.state() as PhraseInlineUnlockState.Ready).mode,
        )
        val next = controller.open(3L)
        assertFalse(controller.cancelOpening(second, 3L))
        assertEquals(PhraseInlineUnlockState.Opening(3L), controller.state())
        assertTrue(controller.cancelOpening(next, 3L))
    }

    /** 面板内解锁读取超时常量必须为正且不影响空闲超时语义。 */
    @Test
    fun `lookup timeout constant is positive`() {
        assertTrue(PhraseInlineUnlockPolicy.INLINE_LOOKUP_TIMEOUT_MS > 0L)
        assertTrue(
            PhraseInlineUnlockPolicy.INLINE_LOOKUP_TIMEOUT_MS <
                PhraseInlineUnlockPolicy.INLINE_IDLE_TIMEOUT_MS
        )
    }

    /** 面板关闭立即锁定策略：严格跟设置，内部 Activity 流程期间始终不锁。 */
    @Test
    fun `panel close policy respects setting and activity flow`() {
        assertTrue(PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(true, false))
        assertFalse(PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(false, false))
        assertFalse(PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(true, true))
        assertFalse(PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(false, true))
    }

    /** 冷却秒数向上取整；无操作超时常量为正。 */
    @Test
    fun `cooldown seconds round up and idle timeout is positive`() {
        assertEquals(0, PhraseInlineUnlockPolicy.cooldownSeconds(0L))
        assertEquals(0, PhraseInlineUnlockPolicy.cooldownSeconds(-10L))
        assertEquals(1, PhraseInlineUnlockPolicy.cooldownSeconds(1L))
        assertEquals(1, PhraseInlineUnlockPolicy.cooldownSeconds(1_000L))
        assertEquals(2, PhraseInlineUnlockPolicy.cooldownSeconds(1_001L))
        assertEquals(30, PhraseInlineUnlockPolicy.cooldownSeconds(30_000L))
        assertTrue(PhraseInlineUnlockPolicy.INLINE_IDLE_TIMEOUT_MS > 0L)
    }

    /** 密码模式下的 Ready 仍允许输入；确认键在 4 位后才可用。 */
    @Test
    fun `confirm key enables only at minimum length`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller)
        type(controller, "abc")
        assertFalse((controller.state() as PhraseInlineUnlockState.Ready).confirmEnabled)
        assertTrue(controller.input('d'))
        assertTrue((controller.state() as PhraseInlineUnlockState.Ready).confirmEnabled)
    }

    /** 已知密码长度：前缀不自动提交也不报错；达到长度只提交一次，提交中拒绝重复输入/提交。 */
    @Test
    fun `known password length auto submits once when full length is reached`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, expectedPasswordLength = 6)

        val prefix = "abcde"
        prefix.forEachIndexed { index, char ->
            assertTrue(controller.input(char))
            assertNull("prefix must not auto submit", controller.autoSubmitIfLengthReached())
            val state = controller.state() as PhraseInlineUnlockState.Ready
            assertEquals(index + 1, state.inputLength)
            assertNull("prefix must not flash an error", state.failure)
            assertFalse(state.submitting)
        }

        assertTrue(controller.input('f'))
        val submit = controller.autoSubmitIfLengthReached()
        assertNotNull("reaching the known length must auto submit", submit)
        submit!!
        assertEquals("abcdef", String(submit.password))
        submit.password.fill('\u0000')

        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue("auto submit must enter submitting", state.submitting)
        assertEquals("auto submit must clear the buffer", 0, state.inputLength)
        assertNull("auto submit must not invent a failure", state.failure)
        assertNull("second auto check must be a no-op", controller.autoSubmitIfLengthReached())
        assertFalse("input during submitting must be rejected", controller.input('g'))
        assertNull("repeated auto check while submitting must be a no-op", controller.autoSubmitIfLengthReached())

        assertTrue(
            controller.completeFailure(
                1L,
                submit.attemptId,
                PhraseInlineUnlockFailure.WrongPasswordRemaining(4),
            )
        )
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertFalse(state.submitting)
        assertEquals(0, state.inputLength)
        assertEquals(PhraseInlineUnlockFailure.WrongPasswordRemaining(4), state.failure)
        assertNull("failure must disarm known-length auto submit", state.expectedPasswordLength)
        assertFalse("failure must switch to manual hint", state.autoSubmitArmed)
    }

    /** 旧密码未知长度：不自动提交、不触发失败；手动“解锁”仍可用。 */
    @Test
    fun `unknown password length never auto submits and manual submit works`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, expectedPasswordLength = null)
        assertFalse((controller.state() as PhraseInlineUnlockState.Ready).autoSubmitArmed)

        val legacyPassword = "12345678"
        legacyPassword.forEach { char ->
            assertTrue(controller.input(char))
            assertNull("unknown length must not auto submit", controller.autoSubmitIfLengthReached())
        }
        val state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(legacyPassword.length, state.inputLength)
        assertNull("typing a legacy password must not flash an error", state.failure)

        val submit = controller.submit()
        assertNotNull("manual unlock must remain available for legacy passwords", submit)
        submit!!
        assertEquals(legacyPassword, String(submit.password))
        submit.password.fill('\u0000')
    }

    /** 越界/未通过策略的长度元数据被忽略；SETUP 模式不采用密码长度元数据。 */
    @Test
    fun `invalid expected password length is ignored and setup mode ignores metadata`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, expectedPasswordLength = PhraseLimits.MIN_PASSWORD_LENGTH - 1)
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertNull(state.expectedPasswordLength)
        assertFalse(state.autoSubmitArmed)
        type(controller, "abc")
        assertNull(controller.autoSubmitIfLengthReached())

        val tooLong = PhraseInlineUnlockController()
        openReady(tooLong, groupId = 2L, expectedPasswordLength = PhraseLimits.MAX_PASSWORD_LENGTH + 1)
        assertNull((tooLong.state() as PhraseInlineUnlockState.Ready).expectedPasswordLength)

        val setup = PhraseInlineUnlockController()
        openReady(
            setup,
            groupId = 3L,
            mode = PhraseInlineUnlockMode.SETUP_PASSWORD,
            expectedPasswordLength = 4,
        )
        state = setup.state() as PhraseInlineUnlockState.Ready
        assertNull("setup mode must not auto submit first round by password length", state.expectedPasswordLength)
        assertFalse(state.autoSubmitArmed)
    }

    /** SETUP 第二轮：输入达到首轮长度才自动比较；一致自动提交，首轮仍需手动“下一步”。 */
    @Test
    fun `setup confirmation auto submits when second entry reaches first length`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, mode = PhraseInlineUnlockMode.SETUP_PASSWORD)

        val first = "abcd"
        first.forEach { char ->
            assertTrue(controller.input(char))
            assertNull("setup first round must not auto submit", controller.autoSubmitIfLengthReached())
        }
        assertNull("setup first round still needs explicit next", controller.submit())
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.confirming)
        assertEquals(0, state.inputLength)
        assertNull(state.failure)

        val secondPrefix = "abc"
        secondPrefix.forEachIndexed { index, char ->
            assertTrue(controller.input(char))
            assertNull("second-round prefix must not auto compare", controller.autoSubmitIfLengthReached())
            state = controller.state() as PhraseInlineUnlockState.Ready
            assertEquals(index + 1, state.inputLength)
            assertTrue(state.confirming)
        }

        assertTrue(controller.input('d'))
        val submit = controller.autoSubmitIfLengthReached()
        assertNotNull("matching confirmation at first-round length must auto submit", submit)
        submit!!
        assertEquals(first, String(submit.password))
        submit.password.fill('\u0000')
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.submitting)
        assertEquals(0, state.inputLength)
        assertFalse(state.confirming)
        assertNull(controller.autoSubmitIfLengthReached())
    }

    /** SETUP 第二轮：同长度但内容不一致时自动比较失败，清空两轮、回到首轮并提示 Mismatch。 */
    @Test
    fun `setup confirmation auto compare mismatch resets and prompts retry`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, mode = PhraseInlineUnlockMode.SETUP_PASSWORD)
        "wxyz".forEach { assertTrue(controller.input(it)) }
        assertNull(controller.submit())
        assertTrue((controller.state() as PhraseInlineUnlockState.Ready).confirming)

        "wxy".forEach { char ->
            assertTrue(controller.input(char))
            assertNull(controller.autoSubmitIfLengthReached())
        }
        assertTrue(controller.input('q'))
        assertNull("mismatch must not produce a submit", controller.autoSubmitIfLengthReached())
        val state = controller.state() as PhraseInlineUnlockState.Ready
        assertFalse("mismatch must return to first round", state.confirming)
        assertFalse(state.submitting)
        assertEquals(0, state.inputLength)
        assertEquals(PhraseInlineUnlockFailure.Mismatch, state.failure)

        // 重新从首轮开始；两轮一致后仍可自动提交。
        "abcd".forEach { char ->
            assertTrue(controller.input(char))
            assertNull(controller.autoSubmitIfLengthReached())
        }
        assertNull(controller.submit())
        assertTrue((controller.state() as PhraseInlineUnlockState.Ready).confirming)
        "abcd".forEach { char ->
            assertTrue(controller.input(char))
        }
        val retrySubmit = controller.autoSubmitIfLengthReached()
        assertNotNull("retry with matching entries must auto submit", retrySubmit)
        retrySubmit!!
        assertEquals("abcd", String(retrySubmit.password))
        retrySubmit.password.fill('\u0000')
    }

    /** 冷却、提交中、取消与切换分组都不会重复提交或接受迟到结果。 */
    @Test
    fun `auto submit respects cooldown submitting cancel and group switch`() {
        // 冷却中拒绝输入与自动提交。
        val cooling = PhraseInlineUnlockController()
        openReady(cooling, cooldownRemainingMs = 5_000L, expectedPasswordLength = 4)
        assertFalse(cooling.input('a'))
        assertNull(cooling.autoSubmitIfLengthReached())

        // 提交中不再触发；取消后迟到成功必须被拒绝。
        val cancelling = PhraseInlineUnlockController()
        openReady(cancelling, groupId = 1L, expectedPasswordLength = 4)
        "abcd".forEach { assertTrue(cancelling.input(it)) }
        val cancelledSubmit = cancelling.autoSubmitIfLengthReached()
        assertNotNull(cancelledSubmit)
        cancelledSubmit!!
        assertNull(cancelling.autoSubmitIfLengthReached())
        assertEquals(1L, cancelling.cancel())
        assertFalse(
            "late success after cancel must be rejected",
            cancelling.completeSuccess(1L, cancelledSubmit.attemptId),
        )
        assertEquals(PhraseInlineUnlockState.Idle, cancelling.state())
        cancelledSubmit.password.fill('\u0000')

        // 切换分组后旧提交结果必须被拒绝，新分组重新武装自动提交。
        val switching = PhraseInlineUnlockController()
        openReady(switching, groupId = 1L, expectedPasswordLength = 4)
        "abcd".forEach { assertTrue(switching.input(it)) }
        val switchedSubmit = switching.autoSubmitIfLengthReached()
        assertNotNull(switchedSubmit)
        switchedSubmit!!
        val nextToken = switching.open(2L)
        assertFalse(
            "late success after switching group must be rejected",
            switching.completeSuccess(1L, switchedSubmit.attemptId),
        )
        assertTrue(switching.ready(nextToken, 2L, PhraseInlineUnlockMode.PASSWORD, expectedPasswordLength = 5))
        val switchedState = switching.state() as PhraseInlineUnlockState.Ready
        assertEquals(2L, switchedState.groupId)
        assertEquals(0, switchedState.inputLength)
        assertTrue(switchedState.autoSubmitArmed)
        "abcd".forEach { char ->
            assertTrue(switching.input(char))
            assertNull("new group must not auto submit before its own known length", switching.autoSubmitIfLengthReached())
        }
        assertTrue(switching.input('e'))
        val newSubmit = switching.autoSubmitIfLengthReached()
        assertNotNull("new group must auto submit at its own known length", newSubmit)
        newSubmit!!
        newSubmit.password.fill('\u0000')
        switchedSubmit.password.fill('\u0000')

        // 错误完整密码进入冷却后不再自动提交。
        val throttled = PhraseInlineUnlockController()
        openReady(throttled, expectedPasswordLength = 4)
        "abcd".forEach { assertTrue(throttled.input(it)) }
        val failedSubmit = throttled.autoSubmitIfLengthReached()
        assertNotNull(failedSubmit)
        failedSubmit!!
        assertTrue(
            throttled.completeFailure(
                1L,
                failedSubmit.attemptId,
                PhraseInlineUnlockFailure.Cooldown(30_000L),
                cooldownRemainingMs = 30_000L,
            )
        )
        failedSubmit.password.fill('\u0000')
        val throttledState = throttled.state() as PhraseInlineUnlockState.Ready
        assertTrue(throttledState.cooldownRemainingMs > 0L)
        assertFalse(throttled.input('a'))
        assertNull(throttled.autoSubmitIfLengthReached())
    }

    /**
     * 元数据偏短（实际 8 位、记录 4）：只自动提交一次错误前缀；失败后解除自动提交，手动输入完整
     * 8 位密码可成功，不会反复在 4 位处自动提交并累计失败/冷却。
     */
    @Test
    fun `short metadata auto submits once fails then disarms for manual full password`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, expectedPasswordLength = 4)

        "abcd".forEach { assertTrue(controller.input(it)) }
        val autoSubmit = controller.autoSubmitIfLengthReached()
        assertNotNull("short metadata must auto submit once at its recorded length", autoSubmit)
        autoSubmit!!
        assertEquals("abcd", String(autoSubmit.password))
        autoSubmit.password.fill('\u0000')

        assertTrue(
            controller.completeFailure(
                1L,
                autoSubmit.attemptId,
                PhraseInlineUnlockFailure.WrongPasswordRemaining(4),
            )
        )
        var state = controller.state() as PhraseInlineUnlockState.Ready
        assertNull("failed auto submit must disarm stale short length", state.expectedPasswordLength)
        assertFalse(state.autoSubmitArmed)
        assertEquals(PhraseInlineUnlockFailure.WrongPasswordRemaining(4), state.failure)

        val fullPassword = "abcdefgh"
        fullPassword.forEach { char ->
            assertTrue(controller.input(char))
            assertNull("disarmed session must never auto submit again", controller.autoSubmitIfLengthReached())
        }
        state = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(fullPassword.length, state.inputLength)
        assertNull("typing the full password after disarm must clear the failure", state.failure)

        val manual = controller.submit()
        assertNotNull("manual submit must accept the full password after disarm", manual)
        manual!!
        assertEquals(fullPassword, String(manual.password))
        manual.password.fill('\u0000')
    }

    /** 元数据偏长：手动在非元数据长度提交时立即解除自动提交，避免继续提示“将自动解锁”。 */
    @Test
    fun `long metadata disarms auto submit on manual length mismatch`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, expectedPasswordLength = 10)

        "abcdefgh".forEach { char ->
            assertTrue(controller.input(char))
            assertNull("actual password shorter than metadata must not auto submit", controller.autoSubmitIfLengthReached())
        }
        assertTrue((controller.state() as PhraseInlineUnlockState.Ready).autoSubmitArmed)

        val manual = controller.submit()
        assertNotNull("manual submit must still be allowed", manual)
        manual!!
        assertEquals("abcdefgh", String(manual.password))
        manual.password.fill('\u0000')
        val state = controller.state() as PhraseInlineUnlockState.Ready
        assertTrue(state.submitting)
        assertNull("manual mismatch must disarm without waiting for failure", state.expectedPasswordLength)
        assertFalse(state.autoSubmitArmed)
    }

    /** 退格可在达到已知长度前改错；到达边界后正常触发一次自动提交。 */
    @Test
    fun `backspace before known length boundary still triggers auto submit at exact length`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, expectedPasswordLength = 5)

        "abcd".forEach { char ->
            assertTrue(controller.input(char))
            assertNull(controller.autoSubmitIfLengthReached())
        }
        assertTrue(controller.backspace())
        assertEquals(3, (controller.state() as PhraseInlineUnlockState.Ready).inputLength)
        assertNull(controller.autoSubmitIfLengthReached())

        assertTrue(controller.input('e'))
        assertNull("one char below the boundary must not auto submit", controller.autoSubmitIfLengthReached())
        assertTrue(controller.input('f'))
        val submit = controller.autoSubmitIfLengthReached()
        assertNotNull("edited password reaching exact length must auto submit once", submit)
        submit!!
        assertEquals("abcef", String(submit.password))
        submit.password.fill('\u0000')
    }

    /** 取消会清空缓冲与自动提交上下文；重新打开后必须重新输入并重新武装。 */
    @Test
    fun `cancel clears partial input and armed auto submit state`() {
        val controller = PhraseInlineUnlockController()
        openReady(controller, expectedPasswordLength = 4)
        "abc".forEach { assertTrue(controller.input(it)) }
        assertEquals(1L, controller.cancel())
        assertEquals(PhraseInlineUnlockState.Idle, controller.state())
        assertNull(controller.autoSubmitIfLengthReached())
        assertFalse(controller.input('d'))

        val token = controller.open(1L)
        assertTrue(controller.ready(token, 1L, PhraseInlineUnlockMode.PASSWORD, expectedPasswordLength = 4))
        val reopened = controller.state() as PhraseInlineUnlockState.Ready
        assertEquals(0, reopened.inputLength)
        assertTrue(reopened.autoSubmitArmed)
        "abc".forEach { char ->
            assertTrue(controller.input(char))
            assertNull(controller.autoSubmitIfLengthReached())
        }
    }
}
