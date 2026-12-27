/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhraseAddOverlayController] 的纯 JVM 测试。
 *
 * 覆盖打开时分组选择/回退、关闭后拒绝输入、保存前校验与加密组解锁判定、保存中状态与错误清理。
 */
class PhraseAddOverlayControllerTest {

    /** 构造普通/加密分组（测试只关心 id/名称/加密标记）。 */
    private fun group(id: Long, encrypted: Boolean, name: String = "g$id") = PhraseGroup(
        id = id,
        name = name,
        encrypted = encrypted,
        sortOrder = id.toInt(),
        createdAt = 0L,
        updatedAt = 0L,
    )

    private val plain = group(1, encrypted = false)
    private val encrypted = group(2, encrypted = true)
    private val groups = listOf(plain, encrypted)

    /** 打开时使用请求分组；不存在或 null 时回退到第一个普通组，再回退第一组。 */
    @Test
    fun `open selects requested group or falls back to plain group`() {
        val controller = PhraseAddOverlayController()
        assertTrue(controller.open(selectedGroupId = 2L, groups = groups))
        assertTrue(controller.isOpen)
        assertEquals(2L, controller.selectedGroupId)

        controller.close()
        assertTrue(controller.open(selectedGroupId = 999L, groups = groups))
        assertEquals(1L, controller.selectedGroupId)

        val onlyEncrypted = listOf(encrypted)
        controller.close()
        assertTrue(controller.open(selectedGroupId = null, groups = onlyEncrypted))
        assertEquals(2L, controller.selectedGroupId)

        controller.close()
        assertFalse(controller.open(selectedGroupId = 1L, groups = emptyList()))
        assertFalse(controller.isOpen)
    }

    /** 关闭后所有输入/校验都返回 false，且草稿与状态清空。 */
    @Test
    fun `closed controller ignores input and clears draft`() {
        val controller = PhraseAddOverlayController()
        controller.open(1L, groups)
        assertTrue(controller.appendText("标题"))
        controller.close()
        assertFalse(controller.appendText("x"))
        assertFalse(controller.backspace())
        assertFalse(controller.returnKey())
        assertFalse(controller.focus(PhraseAddField.CONTENT))
        assertEquals("", controller.draft.titleText)
        assertEquals("", controller.draft.contentText)
        assertNull(controller.selectedGroupId)
        assertTrue(controller.groups.isEmpty())
        assertFalse(controller.isOpen)
    }

    /** 编辑文本/切换字段/切换分组会清理已有错误，并路由到当前字段。 */
    @Test
    fun `editing clears error and routes to focused field`() {
        val controller = PhraseAddOverlayController()
        controller.open(1L, groups)
        controller.setError(PhraseAddError.SaveFailed)
        assertTrue(controller.appendText("标题"))
        assertNull(controller.error)
        assertTrue(controller.focus(PhraseAddField.CONTENT))
        controller.setError(PhraseAddError.GroupNotFound)
        assertTrue(controller.appendText("内容"))
        assertNull(controller.error)
        controller.setError(PhraseAddError.GroupNotFound)
        assertTrue(controller.selectGroup(2L))
        assertNull(controller.error)
        assertEquals(2L, controller.selectedGroupId)
        assertFalse(controller.selectGroup(999L))
        assertFalse(controller.selectGroup(2L))
        controller.setError(PhraseAddError.ComposingPending)
        controller.clearError()
        assertNull(controller.error)
    }

    /** 保存前校验：非法草稿返回错误；加密组未解锁要求解锁；解锁后返回待保存快照。 */
    @Test
    fun `prepareSave validates draft and encrypted unlock state`() {
        val controller = PhraseAddOverlayController()
        controller.open(1L, groups)
        assertEquals(PhraseAddSavePlan.Invalid(PhraseError.EmptyTitle), controller.prepareSave(emptySet()))
        assertTrue(controller.appendText("  标题  "))
        controller.focus(PhraseAddField.CONTENT)
        assertTrue(controller.appendText("内容"))
        assertEquals(
            PhraseAddSavePlan.Ready(plain, "标题", "内容", encrypted = false),
            controller.prepareSave(emptySet()),
        )
        assertTrue(controller.selectGroup(2L))
        assertEquals(
            PhraseAddSavePlan.NeedsUnlock(encrypted),
            controller.prepareSave(emptySet()),
        )
        assertEquals(
            PhraseAddSavePlan.Ready(encrypted, "标题", "内容", encrypted = true),
            controller.prepareSave(setOf(2L)),
        )
    }

    /** 保存中禁止重复保存与继续输入；失败恢复可编辑并保留草稿；成功结束保存态。 */
    @Test
    fun `saving state guards input and supports fail or finish`() {
        val controller = PhraseAddOverlayController()
        controller.open(1L, groups)
        controller.appendText("标题")
        controller.focus(PhraseAddField.CONTENT)
        controller.appendText("内容")
        assertTrue(controller.beginSave())
        assertTrue(controller.saving)
        assertFalse(controller.beginSave())
        assertFalse(controller.appendText("x"))
        assertFalse(controller.backspace())
        assertFalse(controller.focus(PhraseAddField.TITLE))
        assertFalse(controller.selectGroup(2L))
        controller.failSave(PhraseAddError.GroupLocked)
        assertFalse(controller.saving)
        assertEquals(PhraseAddError.GroupLocked, controller.error)
        assertEquals("内容", controller.draft.contentText)
        assertTrue(controller.beginSave())
        controller.finishSave()
        assertFalse(controller.saving)
        assertTrue(controller.isOpen)
    }
}
