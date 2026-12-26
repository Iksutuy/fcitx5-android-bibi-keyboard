/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板内解锁物理键盘路由策略的 JVM 测试。
 *
 * 覆盖：可打印非空白 ASCII（含大写/符号）→ 输入；Backspace/Enter → 退格/提交；空白/控制/
 * 非 ASCII/抬起事件/仅指纹或 Opening 状态 → 仅消费（绝不路由/转发）。
 */
class PhraseInlineUnlockHardwareInputPolicyTest {

    /** 构造默认 ACTION_DOWN、密码输入可用的解析结果。 */
    private fun resolve(
        unicodeChar: Int,
        isBackspaceKey: Boolean = false,
        isSubmitKey: Boolean = false,
        isActionDown: Boolean = true,
        passwordEntryEnabled: Boolean = true,
    ): PhraseInlineHardwareAction = PhraseInlineUnlockHardwareInputPolicy.resolve(
        isActionDown = isActionDown,
        isBackspaceKey = isBackspaceKey,
        isSubmitKey = isSubmitKey,
        unicodeChar = unicodeChar,
        passwordEntryEnabled = passwordEntryEnabled,
    )

    /** 可打印非空白 ASCII（0x21..0x7E）全部路由为对应字符输入。 */
    @Test
    fun `printable non-whitespace ascii maps to input`() {
        (0x21..0x7E).forEach { code ->
            val expected = PhraseInlineHardwareAction.Input(code.toChar())
            assertEquals("code 0x${code.toString(16)}", expected, resolve(code))
        }
        assertEquals(PhraseInlineHardwareAction.Input('A'), resolve('A'.code))
        assertEquals(PhraseInlineHardwareAction.Input('!'), resolve('!'.code))
        assertEquals(PhraseInlineHardwareAction.Input('~'), resolve('~'.code))
    }

    /** 空白、控制字符、非 ASCII（中文/emoji 代理项）与 0 只消费不输入。 */
    @Test
    fun `whitespace control non-ascii and zero chars are consumed only`() {
        listOf(0, ' '.code, '\t'.code, '\n'.code, 0x7F, '中'.code, 0x1F600).forEach { code ->
            assertEquals(
                "code 0x${code.toString(16)}",
                PhraseInlineHardwareAction.Consume,
                resolve(code),
            )
        }
    }

    /** 退格键优先于 unicodeChar；回车键路由为提交。 */
    @Test
    fun `backspace and enter map to editing and submit`() {
        assertEquals(PhraseInlineHardwareAction.Backspace, resolve(0, isBackspaceKey = true))
        assertEquals(
            PhraseInlineHardwareAction.Backspace,
            resolve('x'.code, isBackspaceKey = true),
        )
        assertEquals(PhraseInlineHardwareAction.Submit, resolve(0, isSubmitKey = true))
        assertEquals(PhraseInlineHardwareAction.Submit, resolve('\n'.code, isSubmitKey = true))
    }

    /** 按键抬起、密码输入不可用（仅指纹/Opening/Failed）时不产生任何输入动作。 */
    @Test
    fun `key up and disabled password entry never route input`() {
        assertEquals(
            PhraseInlineHardwareAction.Consume,
            resolve('a'.code, isActionDown = false),
        )
        assertEquals(
            PhraseInlineHardwareAction.Consume,
            resolve(0, isBackspaceKey = true, isActionDown = false),
        )
        listOf(
            resolve('a'.code, passwordEntryEnabled = false),
            resolve(0, isBackspaceKey = true, passwordEntryEnabled = false),
            resolve(0, isSubmitKey = true, passwordEntryEnabled = false),
        ).forEach { action ->
            assertEquals(PhraseInlineHardwareAction.Consume, action)
        }
    }

    /** 所有返回值都属于消费语义；策略自身不声明透传动作，服务对激活状态总是返回 true。 */
    @Test
    fun `policy has only consume-capable outcomes`() {
        val outcomes = setOf(
            resolve('a'.code),
            resolve(0, isBackspaceKey = true),
            resolve(0, isSubmitKey = true),
            resolve(' '.code),
        )
        assertEquals(4, outcomes.size)
        assertTrue(outcomes.contains(PhraseInlineHardwareAction.Input('a')))
        assertTrue(outcomes.contains(PhraseInlineHardwareAction.Backspace))
        assertTrue(outcomes.contains(PhraseInlineHardwareAction.Submit))
        assertTrue(outcomes.contains(PhraseInlineHardwareAction.Consume))
    }
}
