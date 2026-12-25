/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [PhraseEditDraftHolder] 的纯 JVM 测试。
 *
 * 覆盖编辑页等待解锁期间的临时草稿一次性取回、覆盖、清理与脱敏字符串，确保取消/离开/锁屏后
 * 不残留明文引用，且草稿不会通过 `toString` 泄漏到日志。
 */
class PhraseEditDraftHolderTest {

    @Before
    fun setUp() {
        PhraseEditDraftHolder.clearForTest()
    }

    @After
    fun tearDown() {
        PhraseEditDraftHolder.clearForTest()
    }

    /** 暂存后一次性取出，再次取出为空；覆盖时保留最新草稿。 */
    @Test
    fun `draft is one shot and latest wins`() {
        PhraseEditDraftHolder.stash("title", "content")
        PhraseEditDraftHolder.stash("title2", "content2")
        assertEquals(PhraseEditDraft("title2", "content2"), PhraseEditDraftHolder.take())
        assertNull(PhraseEditDraftHolder.take())
    }

    /** clear 会丢弃草稿，取消/离开/锁屏后不残留明文。 */
    @Test
    fun `clear drops the draft`() {
        PhraseEditDraftHolder.stash("title", "content")
        PhraseEditDraftHolder.clear()
        assertNull(PhraseEditDraftHolder.take())
    }

    /** 调试字符串不包含标题/内容明文。 */
    @Test
    fun `draft toString redacts title and content`() {
        val draft = PhraseEditDraft("secret-title", "secret-content")
        val text = draft.toString()
        assertTrue(text.contains("redacted"))
        assertFalse(text.contains("secret-title"))
        assertFalse(text.contains("secret-content"))
    }
}
