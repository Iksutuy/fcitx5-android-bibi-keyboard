/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [summarizePhraseContent] 的纯 JVM 测试：限制面板摘要的行数与每行字符数，
 * 保持短内容与换行语义，避免把超长内容整段交给 TextView。
 */
class PhraseEntryUiTest {

    /** 短单行内容保持原样。 */
    @Test
    fun `short single line content is kept`() {
        assertEquals("你好，世界", summarizePhraseContent("你好，世界"))
    }

    /** 超长单行按每行字符上限截断。 */
    @Test
    fun `long line is truncated to per-line limit`() {
        val long = "a".repeat(200)
        val summary = summarizePhraseContent(long)
        assertEquals("a".repeat(PHRASE_SUMMARY_MAX_CHARS_PER_LINE), summary)
        assertEquals(PHRASE_SUMMARY_MAX_CHARS_PER_LINE, summary.length)
    }

    /** 超过最大行数时只保留前面的行。 */
    @Test
    fun `only max lines are kept`() {
        val content = (1..10).joinToString("\n") { "line$it" }
        assertEquals("line1\nline2\nline3\nline4", summarizePhraseContent(content))
    }

    /** 空内容生成空摘要。 */
    @Test
    fun `empty content yields empty summary`() {
        assertEquals("", summarizePhraseContent(""))
    }

    /** 摘要范围内的空行被保留。 */
    @Test
    fun `blank lines are preserved within limit`() {
        val content = "first\n\nthird\nfourth\nfifth"
        assertEquals("first\n\nthird\nfourth", summarizePhraseContent(content))
    }

    /** 自定义行数与每行字符上限生效。 */
    @Test
    fun `custom limits are honored`() {
        assertEquals(
            "ab\nef",
            summarizePhraseContent("abcd\nefgh\nij", maxLines = 2, maxCharsPerLine = 2),
        )
    }

    /** 默认上限是命名常量：4 行、每行 128 字符。 */
    @Test
    fun `default limits use named constants`() {
        assertEquals(4, PHRASE_SUMMARY_MAX_LINES)
        assertEquals(128, PHRASE_SUMMARY_MAX_CHARS_PER_LINE)
        val summary = summarizePhraseContent("x".repeat(600))
        assertTrue(summary.length <= PHRASE_SUMMARY_MAX_CHARS_PER_LINE)
    }
}
