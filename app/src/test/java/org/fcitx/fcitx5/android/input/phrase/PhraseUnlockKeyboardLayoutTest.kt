/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板内安全键盘布局的纯 JVM 测试。
 *
 * 验证三页键盘覆盖全部 94 个可打印非空白 ASCII 字符（字母页含 Shift 大小写），不产生空白/
 * 控制字符；默认页为数字页；每页都提供退格、取消、确认与切到其余两页的入口，避免用户被困。
 */
class PhraseUnlockKeyboardLayoutTest {

    /** 全部可打印非空白 ASCII 字符（33..126）。 */
    private val printableAscii: Set<Char> = (33..126).map { it.toChar() }.toSet()

    /** 三页合计恰好覆盖全部可打印非空白 ASCII，且不含空白/控制字符。 */
    @Test
    fun `keyboard covers every printable non-whitespace ascii char`() {
        val typeable = PhraseUnlockKeyboardLayout.typeableChars()
        assertEquals(printableAscii, typeable)
        assertEquals(94, typeable.size)
        assertFalse(typeable.any { it.isWhitespace() })
        assertFalse(typeable.any { Character.isISOControl(it) })
    }

    /** 默认页为数字页：进入解锁界面与 reset() 后第一行直接是 0–9。 */
    @Test
    fun `default page is digits`() {
        assertEquals(
            PhraseUnlockKeyboardMode.Digits,
            PhraseUnlockKeyboardLayout.DEFAULT_MODE,
        )
        val firstRow = PhraseUnlockKeyboardLayout.rows(
            PhraseUnlockKeyboardLayout.DEFAULT_MODE,
        ).first()
        val glyphs = firstRow
            .filterIsInstance<PhraseUnlockKey.Glyph>()
            .joinToString("") { it.normal.toString() }
        assertEquals("1234567890", glyphs)
    }

    /** 行数必须等于真实 rows.size；默认/最大页行数与 ROW_COUNT 一致（Symbols 少一行）。 */
    @Test
    fun `every page matches adaptive sizing row count`() {
        val counts = PhraseUnlockKeyboardMode.entries.associateWith { mode ->
            val rowCount = PhraseUnlockKeyboardLayout.rowCount(mode)
            assertEquals(
                "rowCount must mirror rows size for $mode",
                PhraseUnlockKeyboardLayout.rows(mode).size,
                rowCount,
            )
            rowCount
        }
        assertEquals(
            "Letter page is the default row count",
            PhraseUnlockKeyboardSizing.ROW_COUNT,
            counts.getValue(PhraseUnlockKeyboardMode.Letters),
        )
        assertEquals(
            "Digits page uses the default row count",
            PhraseUnlockKeyboardSizing.ROW_COUNT,
            counts.getValue(PhraseUnlockKeyboardMode.Digits),
        )
        assertEquals(
            "ROW_COUNT must equal the maximum page row count",
            PhraseUnlockKeyboardSizing.ROW_COUNT,
            counts.values.maxOrNull(),
        )
        assertTrue(
            "Symbols page has fewer rows and must not be sized as ${PhraseUnlockKeyboardSizing.ROW_COUNT}",
            counts.getValue(PhraseUnlockKeyboardMode.Symbols) < PhraseUnlockKeyboardSizing.ROW_COUNT,
        )
    }

    /** 每页都有退格/取消/确认，并只能切换到其余两页。 */
    @Test
    fun `every page exposes editing cancel confirm and other pages`() {
        PhraseUnlockKeyboardMode.entries.forEach { mode ->
            val keys = PhraseUnlockKeyboardLayout.rows(mode).flatten()
            assertTrue("$mode must expose backspace", keys.contains(PhraseUnlockKey.Backspace))
            assertTrue("$mode must expose cancel", keys.contains(PhraseUnlockKey.Cancel))
            assertTrue("$mode must expose confirm", keys.contains(PhraseUnlockKey.Confirm))
            val switches = keys.filterIsInstance<PhraseUnlockKey.SwitchMode>()
            assertEquals(
                "$mode must switch to the other two pages",
                (PhraseUnlockKeyboardMode.entries.toSet() - mode),
                switches.map { it.mode }.toSet(),
            )
        }
    }

    /** 字母页按 Shift 映射到对应大写字母；普通键保持小写。 */
    @Test
    fun `letters page shift maps to uppercase`() {
        val glyphs = PhraseUnlockKeyboardLayout.rows(PhraseUnlockKeyboardMode.Letters)
            .flatten()
            .filterIsInstance<PhraseUnlockKey.Glyph>()
        assertEquals(26, glyphs.size)
        glyphs.forEach { glyph ->
            assertTrue("${glyph.normal} must be a lowercase letter", glyph.normal in 'a'..'z')
            assertEquals(glyph.normal.uppercaseChar(), glyph.shifted)
            assertEquals(glyph.normal, glyph.output(shifted = false))
            assertEquals(glyph.normal.uppercaseChar(), glyph.output(shifted = true))
        }
        assertTrue(
            PhraseUnlockKeyboardLayout.rows(PhraseUnlockKeyboardMode.Letters)
                .flatten()
                .contains(PhraseUnlockKey.Shift)
        )
    }

    /** 数字页与符号页不包含 Shift 键，字符键不需要 Shift。 */
    @Test
    fun `digits and symbols pages do not use shift`() {
        listOf(PhraseUnlockKeyboardMode.Digits, PhraseUnlockKeyboardMode.Symbols).forEach { mode ->
            val keys = PhraseUnlockKeyboardLayout.rows(mode).flatten()
            assertFalse("$mode must not contain Shift", keys.contains(PhraseUnlockKey.Shift))
            keys.filterIsInstance<PhraseUnlockKey.Glyph>().forEach { glyph ->
                assertEquals(glyph.normal, glyph.shifted)
                assertEquals(glyph.normal, glyph.output(shifted = true))
            }
        }
    }

    /** 每行至少 1 键，且不含重复字符键。 */
    @Test
    fun `rows are non-empty and do not duplicate glyphs within a page`() {
        PhraseUnlockKeyboardMode.entries.forEach { mode ->
            val rows = PhraseUnlockKeyboardLayout.rows(mode)
            assertTrue("$mode must have rows", rows.isNotEmpty())
            rows.forEach { row ->
                assertTrue("$mode row must not be empty", row.isNotEmpty())
            }
            val glyphs = rows.flatten().filterIsInstance<PhraseUnlockKey.Glyph>().map { it.normal }
            assertEquals("$mode must not repeat characters", glyphs.size, glyphs.toSet().size)
        }
    }
}
