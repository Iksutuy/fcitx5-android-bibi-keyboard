/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhraseEditPolicy] 的纯 JVM 测试。
 *
 * 覆盖编辑页计划要求的校验与选择策略：标题/内容/组名校验、新增与编辑的分组选项、
 * 加密组未解锁时保存必须先解锁，以及界面永远不提供“新建加密组”选项。
 */
class PhraseEditValidationTest {

    /** 构造测试用分组；时间戳固定，避免与用例无关的字段变化干扰断言。 */
    private fun group(id: Long, encrypted: Boolean = false, name: String = "group-$id") =
        PhraseGroup(
            id = id,
            name = name,
            encrypted = encrypted,
            sortOrder = id.toInt(),
            createdAt = 1L,
            updatedAt = 1L,
        )

    /** 标题与内容都合法时返回规范化后的标题与原始内容。 */
    @Test
    fun `valid draft trims title and preserves content`() {
        val result = PhraseEditPolicy.validateDraft("  hello  ", "  line1\nline2  ")
        assertEquals(PhraseDraftResult.Valid("hello", "  line1\nline2  "), result)
    }

    /** 空/纯空白标题返回 EmptyTitle，不进入保存流程。 */
    @Test
    fun `blank title is rejected`() {
        assertEquals(
            PhraseDraftResult.Invalid(PhraseError.EmptyTitle),
            PhraseEditPolicy.validateDraft("   ", "content"),
        )
    }

    /** 空/纯空白内容返回 EmptyContent。 */
    @Test
    fun `blank content is rejected`() {
        assertEquals(
            PhraseDraftResult.Invalid(PhraseError.EmptyContent),
            PhraseEditPolicy.validateDraft("title", "\n\t "),
        )
    }

    /** 标题按 Unicode 码点计数：120 个 emoji 合法，121 个超限。 */
    @Test
    fun `title length uses unicode code points`() {
        val emoji = "\uD83D\uDE00"
        val ok = PhraseEditPolicy.validateDraft(emoji.repeat(120), "content")
        assertTrue(ok is PhraseDraftResult.Valid)
        assertEquals(
            PhraseDraftResult.Invalid(PhraseError.TitleTooLong),
            PhraseEditPolicy.validateDraft(emoji.repeat(121), "content"),
        )
    }

    /** 内容按 Unicode 码点计数：8192 合法，8193 超限。 */
    @Test
    fun `content length uses unicode code points`() {
        val ok = PhraseEditPolicy.validateDraft("title", "a".repeat(8192))
        assertTrue(ok is PhraseDraftResult.Valid)
        assertEquals(
            PhraseDraftResult.Invalid(PhraseError.ContentTooLong),
            PhraseEditPolicy.validateDraft("title", "a".repeat(8193)),
        )
    }

    /** 新分组名 trim 后校验 1..40 码点，返回规范化名称。 */
    @Test
    fun `new group name validation trims and enforces length`() {
        assertEquals(
            PhraseGroupNameResult.Valid("新分组"),
            PhraseEditPolicy.validateNewGroupName("  新分组  "),
        )
        assertEquals(
            PhraseGroupNameResult.Invalid(PhraseError.GroupNameEmpty),
            PhraseEditPolicy.validateNewGroupName("  "),
        )
        assertEquals(
            PhraseGroupNameResult.Invalid(PhraseError.GroupNameTooLong),
            PhraseEditPolicy.validateNewGroupName("组".repeat(41)),
        )
        assertTrue(PhraseEditPolicy.validateNewGroupName("组".repeat(40)) is PhraseGroupNameResult.Valid)
    }

    /** 新增模式：普通组与固定加密组都可选，末尾只能出现“新建普通分组”，没有新建加密组选项。 */
    @Test
    fun `add mode offers existing groups and only new plain group option`() {
        val groups = listOf(
            group(1, name = "常用语"),
            group(2, encrypted = true, name = "加密分组"),
        )
        val options = PhraseEditPolicy.groupOptions(groups, currentGroupId = null, editing = false)
        assertEquals(
            listOf(
                PhraseGroupOption.Existing(groups[0]),
                PhraseGroupOption.Existing(groups[1]),
                PhraseGroupOption.NewPlainGroup,
            ),
            options,
        )
        val newOptions = options.filter { it !is PhraseGroupOption.Existing }
        assertEquals(listOf(PhraseGroupOption.NewPlainGroup), newOptions)
        assertTrue(
            "加密组只能以既有分组出现，不能作为新建选项",
            options.filterIsInstance<PhraseGroupOption.Existing>()
                .single { it.group.encrypted }
                .group.name == "加密分组",
        )
    }

    /** 编辑模式：分组固定为条目当前所在组，不提供“新建普通分组”选项。 */
    @Test
    fun `edit mode only offers current group`() {
        val groups = listOf(
            group(1, name = "常用语"),
            group(2, name = "工作"),
            group(3, encrypted = true, name = "加密分组"),
        )
        assertEquals(
            listOf(PhraseGroupOption.Existing(groups[1])),
            PhraseEditPolicy.groupOptions(groups, currentGroupId = 2L, editing = true),
        )
        assertTrue(PhraseEditPolicy.groupOptions(groups, currentGroupId = 99L, editing = true).isEmpty())
    }

    /** 普通组保存目标为 Plain；加密组已解锁为 Encrypted，未解锁必须要求先解锁。 */
    @Test
    fun `save target requires unlock for locked encrypted group`() {
        val plain = group(1, name = "常用语")
        val encrypted = group(2, encrypted = true, name = "加密分组")
        assertEquals(PhraseSaveTarget.Plain(1L), PhraseEditPolicy.saveTarget(plain, isUnlocked = false))
        assertEquals(PhraseSaveTarget.Plain(1L), PhraseEditPolicy.saveTarget(plain, isUnlocked = true))
        assertEquals(PhraseSaveTarget.Encrypted(2L), PhraseEditPolicy.saveTarget(encrypted, isUnlocked = true))
        assertEquals(
            PhraseSaveTarget.RequiresUnlock(2L),
            PhraseEditPolicy.saveTarget(encrypted, isUnlocked = false),
        )
        assertFalse(PhraseEditPolicy.requiresUnlockForSave(plain, isUnlocked = false))
        assertTrue(PhraseEditPolicy.requiresUnlockForSave(encrypted, isUnlocked = false))
        assertFalse(PhraseEditPolicy.requiresUnlockForSave(encrypted, isUnlocked = true))
    }
}
