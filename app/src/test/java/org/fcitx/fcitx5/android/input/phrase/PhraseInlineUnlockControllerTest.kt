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
    ): Long {
        val token = controller.open(groupId)
        assertTrue(
            "ready() must accept the current token",
            controller.ready(token, groupId, mode, failure, cooldownRemainingMs),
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
}
