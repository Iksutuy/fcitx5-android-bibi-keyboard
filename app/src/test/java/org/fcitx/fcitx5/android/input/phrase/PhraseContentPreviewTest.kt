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
 * [PhraseContentPreview] 的纯 JVM 测试（不依赖 Android/Room）。
 *
 * 覆盖：普通长文本单行截断并追加省略号、多行合并单行、空内容、Unicode 码点（emoji 代理对）
 * 截断；加密内容短/长/`≤2` 码点全遮罩、长按展开全文。明确加密折叠态绝不返回完整内容。
 */
class PhraseContentPreviewTest {

    /** 普通短文本保持原样。 */
    @Test
    fun `plain short content stays unchanged`() {
        assertEquals("你好，世界", PhraseContentPreview.collapsed("你好，世界", encrypted = false))
    }

    /** 普通长文本按 128 码点截断并追加省略号，避免整段 8192 字符进入 TextView。 */
    @Test
    fun `plain long content is truncated with ellipsis`() {
        val content = "a".repeat(PhraseContentPreview.PLAIN_MAX_CODE_POINTS + 10)
        val preview = PhraseContentPreview.collapsed(content, encrypted = false)
        assertEquals("a".repeat(PhraseContentPreview.PLAIN_MAX_CODE_POINTS) + PhraseContentPreview.ELLIPSIS, preview)
        assertEquals(PhraseContentPreview.PLAIN_MAX_CODE_POINTS + 1, preview.codePointCount(0, preview.length))
    }

    /** 普通多行内容合并为单行（换行/Tab/Unicode 行段分隔符替换为空格），不再因换行占用多行高度。 */
    @Test
    fun `plain multiline content collapses to single line`() {
        assertEquals("line1 line2 line3", PhraseContentPreview.collapsed("line1\nline2\r\nline3", encrypted = false))
        assertEquals("a b c", PhraseContentPreview.collapsed("a\tb\nc", encrypted = false))
        assertEquals("first  third", PhraseContentPreview.collapsed("first\n\nthird", encrypted = false))
        assertEquals(
            "a b c d e",
            PhraseContentPreview.collapsed("a\u0085b\u2028c\u2029d\u000Be", encrypted = false),
        )
        assertEquals("a b", PhraseContentPreview.collapsed("a\u000Cb", encrypted = false))
    }

    /** 普通空内容返回空串，不产生占位符。 */
    @Test
    fun `plain empty content yields empty preview`() {
        assertEquals("", PhraseContentPreview.collapsed("", encrypted = false))
    }

    /** 普通 emoji 长文本按 Unicode 码点截断，不拆开代理对。 */
    @Test
    fun `plain emoji truncation respects code points`() {
        val emoji = "😀"
        val preview = PhraseContentPreview.collapsed(
            emoji.repeat(PhraseContentPreview.PLAIN_MAX_CODE_POINTS + 5),
            encrypted = false,
        )
        assertEquals(emoji.repeat(PhraseContentPreview.PLAIN_MAX_CODE_POINTS) + PhraseContentPreview.ELLIPSIS, preview)
        assertEquals(PhraseContentPreview.PLAIN_MAX_CODE_POINTS + 1, preview.codePointCount(0, preview.length))
    }

    /** 加密内容 ≤2 个码点整体显示全遮罩，绝不完整显示。 */
    @Test
    fun `encrypted short content is fully masked`() {
        assertEquals(PhraseContentPreview.SECRET_MASK, PhraseContentPreview.collapsed("", encrypted = true))
        assertEquals(PhraseContentPreview.SECRET_MASK, PhraseContentPreview.collapsed("a", encrypted = true))
        assertEquals(PhraseContentPreview.SECRET_MASK, PhraseContentPreview.collapsed("ab", encrypted = true))
        assertEquals(PhraseContentPreview.SECRET_MASK, PhraseContentPreview.collapsed("😀a", encrypted = true))
    }

    /** 加密长内容只显示前 2 个 Unicode 码点 + 省略号，不完整显示。 */
    @Test
    fun `encrypted long content shows only two code point prefix`() {
        val content = "secret-token-123456"
        val preview = PhraseContentPreview.collapsed(content, encrypted = true)
        assertEquals("se" + PhraseContentPreview.ELLIPSIS, preview)
        assertFalse(preview.contains("cret"))
        assertTrue(preview.endsWith(PhraseContentPreview.ELLIPSIS))
    }

    /** 加密 emoji 内容按码点截取前 2 个，不拆开代理对。 */
    @Test
    fun `encrypted emoji prefix is not split`() {
        assertEquals("😀😀" + PhraseContentPreview.ELLIPSIS, PhraseContentPreview.collapsed("😀😀😀", encrypted = true))
        assertEquals("😀a" + PhraseContentPreview.ELLIPSIS, PhraseContentPreview.collapsed("😀abc", encrypted = true))
    }

    /** 加密多行内容先合并为单行，再取前 2 码点，避免折叠态换行。 */
    @Test
    fun `encrypted multiline content collapses before masking`() {
        assertEquals("ab" + PhraseContentPreview.ELLIPSIS, PhraseContentPreview.collapsed("ab\ncd", encrypted = true))
    }

    /** 展开态返回完整内容（仅应在明确长按展开后展示）。 */
    @Test
    fun `expanded content is full content`() {
        val content = "full\ncontent"
        assertEquals(content, PhraseContentPreview.expanded(content))
    }
}
