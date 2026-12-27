/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.fcitx.fcitx5.android.ui.phrase.PhraseDraftResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhraseAddDraftModel] 的纯 JVM 测试。
 *
 * 覆盖 IME 提交文本追加（中文/emoji/多行）、标题单行与长度截断、内容多行与上限、退格按 Unicode
 * 码点删除、Return 焦点切换/换行、字段切换、清空与既有校验规则复用。不依赖 Android/Robolectric。
 */
class PhraseAddDraftModelTest {

    /** 标题默认聚焦；换行/回车被丢弃，超过 120 码点截断。 */
    @Test
    fun `title is single line and truncated by code point limit`() {
        val model = PhraseAddDraftModel()
        assertEquals(PhraseAddField.TITLE, model.focusedField)
        assertTrue(model.appendText("你\n好\r！"))
        assertEquals("你好！", model.titleText)
        assertTrue(model.appendText("a".repeat(PhraseLimits.MAX_TITLE_LENGTH)))
        assertEquals(PhraseLimits.MAX_TITLE_LENGTH, model.titleCodePointCount)
        assertFalse(model.appendText("b"))
        assertEquals("你好！" + "a".repeat(PhraseLimits.MAX_TITLE_LENGTH - 3), model.titleText)
    }

    /** 内容允许多行；中文与 emoji 按码点追加；退格删除末尾一个码点（代理对整体删除）。 */
    @Test
    fun `content appends unicode and backspace removes one code point`() {
        val model = PhraseAddDraftModel()
        model.focus(PhraseAddField.CONTENT)
        assertTrue(model.appendText("第一行\n第二行😀"))
        assertEquals("第一行\n第二行😀", model.contentText)
        assertTrue(model.backspace())
        assertEquals("第一行\n第二行", model.contentText)
        assertTrue(model.backspace())
        assertEquals("第一行\n第二", model.contentText)
        assertTrue(model.appendText("✨"))
        assertEquals("第一行\n第二✨", model.contentText)
    }

    /** 退格在空字段上无变化。 */
    @Test
    fun `backspace on empty field is a no-op`() {
        val model = PhraseAddDraftModel()
        assertFalse(model.backspace())
        model.focus(PhraseAddField.CONTENT)
        assertFalse(model.backspace())
        assertFalse(model.appendText(""))
    }

    /** Return 在标题上切到内容；在内容上追加换行；达到内容上限后不再追加换行。 */
    @Test
    fun `return switches from title to content and inserts newline in content`() {
        val model = PhraseAddDraftModel()
        model.appendText("标题")
        assertTrue(model.returnKey())
        assertEquals(PhraseAddField.CONTENT, model.focusedField)
        model.appendText("内容")
        assertTrue(model.returnKey())
        assertEquals("内容\n", model.contentText)
        assertFalse(model.focus(PhraseAddField.CONTENT))
        assertTrue(model.appendText("a".repeat(PhraseLimits.MAX_CONTENT_LENGTH)))
        assertEquals(PhraseLimits.MAX_CONTENT_LENGTH, model.contentCodePointCount)
        assertFalse(model.returnKey())
        assertEquals(PhraseLimits.MAX_CONTENT_LENGTH, model.contentCodePointCount)
    }

    /** 字段切换后提交文本进入新字段；重复切换同一字段返回 false。 */
    @Test
    fun `focus routes subsequent text to selected field`() {
        val model = PhraseAddDraftModel()
        assertFalse(model.focus(PhraseAddField.TITLE))
        assertTrue(model.focus(PhraseAddField.CONTENT))
        assertTrue(model.appendText("正文"))
        assertEquals("", model.titleText)
        assertEquals("正文", model.contentText)
        assertTrue(model.focus(PhraseAddField.TITLE))
        assertTrue(model.appendText("标题"))
        assertEquals("标题", model.titleText)
    }

    /** 内容上限 8192 码点，超出部分不追加；标题上限 120 码点，emoji 计 1 个码点。 */
    @Test
    fun `limits count code points for title and content`() {
        val model = PhraseAddDraftModel()
        assertTrue(model.appendText("😀".repeat(PhraseLimits.MAX_TITLE_LENGTH + 5)))
        assertEquals(PhraseLimits.MAX_TITLE_LENGTH, model.titleCodePointCount)
        model.focus(PhraseAddField.CONTENT)
        assertTrue(model.appendText("😀".repeat(PhraseLimits.MAX_CONTENT_LENGTH + 5)))
        assertEquals(PhraseLimits.MAX_CONTENT_LENGTH, model.contentCodePointCount)
        assertFalse(model.appendText("x"))
    }

    /** 校验复用编辑页规则：标题 trim 后 1..120、内容不 trim 且非空白。 */
    @Test
    fun `validation reuses edit policy rules`() {
        val model = PhraseAddDraftModel()
        assertEquals(PhraseDraftResult.Invalid(PhraseError.EmptyTitle), model.validate())
        model.appendText("  标题  ")
        assertEquals(PhraseDraftResult.Invalid(PhraseError.EmptyContent), model.validate())
        model.focus(PhraseAddField.CONTENT)
        model.appendText("   ")
        assertEquals(PhraseDraftResult.Invalid(PhraseError.EmptyContent), model.validate())
        model.backspace()
        model.backspace()
        model.backspace()
        model.appendText("  内容  ")
        assertEquals(
            PhraseDraftResult.Valid("标题", "  内容  "),
            model.validate(),
        )
    }

    /** 清空同时清空两个字段并把焦点恢复到标题。 */
    @Test
    fun `clear resets fields and focus`() {
        val model = PhraseAddDraftModel()
        model.appendText("标题")
        model.focus(PhraseAddField.CONTENT)
        model.appendText("内容")
        model.clear()
        assertEquals("", model.titleText)
        assertEquals("", model.contentText)
        assertEquals(PhraseAddField.TITLE, model.focusedField)
    }
}
