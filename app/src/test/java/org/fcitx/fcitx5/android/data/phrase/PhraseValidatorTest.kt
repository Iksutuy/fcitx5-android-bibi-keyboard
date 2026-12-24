/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [PhraseValidator] 的纯 JVM 边界测试。
 *
 * 覆盖 trim、空白拒绝、中文/emoji 码点计数与长度上下界；不依赖 Android 运行时，
 * 线程安全性依赖被测对象无状态实现。
 */
class PhraseValidatorTest {

    /** 断言校验通过并返回规范化后的文本；失败时抛出 [AssertionError]。 */
    private fun validValue(result: PhraseValidationResult<String>): String {
        if (result !is PhraseValidationResult.Valid) {
            throw AssertionError("expected Valid but was $result")
        }
        return result.value
    }

    /** 断言校验失败并返回错误码；失败时抛出 [AssertionError]。 */
    private fun errorOf(result: PhraseValidationResult<String>): PhraseError {
        if (result !is PhraseValidationResult.Invalid) {
            throw AssertionError("expected Invalid but was $result")
        }
        return result.error
    }

    /** 标题首尾空白被去除后再判断长度；内部空白保留。 */
    @Test
    fun titleIsTrimmedBeforeLengthCheck() {
        assertEquals("你好", validValue(PhraseValidator.validateTitle(" \t你好\n ")))
        assertEquals("你好 世界", validValue(PhraseValidator.validateTitle("  你好 世界  ")))
        val max = "a".repeat(PhraseLimits.MAX_TITLE_LENGTH)
        assertEquals(max, validValue(PhraseValidator.validateTitle("  $max  ")))
    }

    /** 标题拒绝空串与只含空白的输入（半角/全角空白、制表符、换行）。 */
    @Test
    fun titleRejectsBlankInputs() {
        listOf("", " ", "\t\n", "\u3000\u3000").forEach { raw ->
            assertEquals("raw=<$raw>", PhraseError.EmptyTitle, errorOf(PhraseValidator.validateTitle(raw)))
        }
    }

    /** 标题按 Unicode 码点计数：中文与单个 emoji 都计 1，超出 120 拒绝。 */
    @Test
    fun titleEnforcesCodePointLimit() {
        val ascii = "a".repeat(PhraseLimits.MAX_TITLE_LENGTH)
        assertEquals(ascii, validValue(PhraseValidator.validateTitle(ascii)))
        assertEquals(
            PhraseError.TitleTooLong,
            errorOf(PhraseValidator.validateTitle("a".repeat(PhraseLimits.MAX_TITLE_LENGTH + 1)))
        )

        val chinese = "中".repeat(PhraseLimits.MAX_TITLE_LENGTH)
        assertEquals(chinese, validValue(PhraseValidator.validateTitle(chinese)))
        assertEquals(
            PhraseError.TitleTooLong,
            errorOf(PhraseValidator.validateTitle("中".repeat(PhraseLimits.MAX_TITLE_LENGTH + 1)))
        )

        val emoji = "😀".repeat(PhraseLimits.MAX_TITLE_LENGTH)
        assertEquals(emoji, validValue(PhraseValidator.validateTitle(emoji)))
        assertEquals(
            PhraseError.TitleTooLong,
            errorOf(PhraseValidator.validateTitle("😀".repeat(PhraseLimits.MAX_TITLE_LENGTH + 1)))
        )
    }

    /** 内容保持原样（不 trim），只拒绝纯空白；保留首尾空格与换行。 */
    @Test
    fun contentIsNotTrimmedAndRejectsBlank() {
        val raw = "  保留前后空格\n第二行  "
        assertEquals(raw, validValue(PhraseValidator.validateContent(raw)))
        listOf("", " ", "\t\n", "\u3000").forEach { blank ->
            assertEquals(
                "blank=<$blank>",
                PhraseError.EmptyContent,
                errorOf(PhraseValidator.validateContent(blank))
            )
        }
    }

    /** 内容按原始文本的 Unicode 码点计数，上界 8192；首尾空格也计入长度。 */
    @Test
    fun contentEnforcesCodePointLimit() {
        val max = "a".repeat(PhraseLimits.MAX_CONTENT_LENGTH)
        assertEquals(max, validValue(PhraseValidator.validateContent(max)))
        assertEquals(
            PhraseError.ContentTooLong,
            errorOf(PhraseValidator.validateContent("a".repeat(PhraseLimits.MAX_CONTENT_LENGTH + 1)))
        )
        assertEquals(
            PhraseError.ContentTooLong,
            errorOf(PhraseValidator.validateContent(" $max"))
        )

        val emoji = "😀".repeat(PhraseLimits.MAX_CONTENT_LENGTH)
        assertEquals(emoji, validValue(PhraseValidator.validateContent(emoji)))
        assertEquals(
            PhraseError.ContentTooLong,
            errorOf(PhraseValidator.validateContent("😀".repeat(PhraseLimits.MAX_CONTENT_LENGTH + 1)))
        )

        val mixed = "a".repeat(PhraseLimits.MAX_CONTENT_LENGTH - 1) + "😀"
        assertEquals(mixed, validValue(PhraseValidator.validateContent(mixed)))
    }

    /** 分组名去除首尾空白后必须为 1..40 个码点；中文与 emoji 同样各计 1。 */
    @Test
    fun groupNameIsTrimmedAndBounded() {
        assertEquals("工作", validValue(PhraseValidator.validateGroupName("  工作  ")))
        assertEquals(PhraseError.GroupNameEmpty, errorOf(PhraseValidator.validateGroupName(" \u3000 ")))

        val max = "组".repeat(PhraseLimits.MAX_GROUP_NAME_LENGTH)
        assertEquals(max, validValue(PhraseValidator.validateGroupName("  $max  ")))
        assertEquals(
            PhraseError.GroupNameTooLong,
            errorOf(PhraseValidator.validateGroupName("组".repeat(PhraseLimits.MAX_GROUP_NAME_LENGTH + 1)))
        )

        val emoji = "😀".repeat(PhraseLimits.MAX_GROUP_NAME_LENGTH)
        assertEquals(emoji, validValue(PhraseValidator.validateGroupName(emoji)))
        assertEquals(
            PhraseError.GroupNameTooLong,
            errorOf(PhraseValidator.validateGroupName("😀".repeat(PhraseLimits.MAX_GROUP_NAME_LENGTH + 1)))
        )
    }
}
