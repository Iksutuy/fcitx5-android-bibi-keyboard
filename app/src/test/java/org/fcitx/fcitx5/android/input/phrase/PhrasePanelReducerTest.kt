/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [PhrasePanelReducer] 的纯 JVM 测试（不依赖 Android/Room）。
 *
 * 覆盖计划要求的全部面板状态：无分组、普通空组、普通组有条目、加密组锁定、解锁后显示、
 * 锁定后清空（即使调用方仍传入旧条目）、错误优先级，以及选中分组的回退与跨组条目过滤。
 */
class PhrasePanelReducerTest {

    /** 构造测试用分组；时间戳固定，避免与用例无关的字段变化干扰断言。 */
    private fun group(id: Long, encrypted: Boolean = false) =
        PhraseGroup(
            id = id,
            name = "group-$id",
            encrypted = encrypted,
            sortOrder = id.toInt(),
            createdAt = 1L,
            updatedAt = 1L,
        )

    /** 构造测试用已解密条目。 */
    private fun entry(id: Long, groupId: Long) =
        PhraseEntry(
            id = id,
            uid = "uid-$id",
            groupId = groupId,
            title = "title-$id",
            content = "content-$id",
            sortOrder = 0,
        )

    /** 使用默认输入（选中第一组、无条目、未锁定、无错误）调用 reducer。 */
    private fun reduce(
        groups: List<PhraseGroup>,
        selectedGroupId: Long? = groups.firstOrNull()?.id,
        entries: List<PhraseEntry> = emptyList(),
        vaultLocked: Boolean = false,
        error: PhrasePanelError? = null,
    ): PhrasePanelSnapshot = PhrasePanelReducer.reduce(
        PhrasePanelInput(
            groups = groups,
            selectedGroupId = selectedGroupId,
            entries = entries,
            vaultLocked = vaultLocked,
            error = error,
        )
    )

    /** 无分组时显示空态，且没有选中分组。 */
    @Test
    fun `no groups renders empty without selection`() {
        val snapshot = reduce(emptyList())
        assertNull(snapshot.selectedGroup)
        assertEquals(PhrasePanelState.Empty, snapshot.state)
    }

    /** 普通空组显示空态。 */
    @Test
    fun `plain empty group renders empty`() {
        val plain = group(1)
        val snapshot = reduce(listOf(plain))
        assertEquals(plain, snapshot.selectedGroup)
        assertEquals(PhrasePanelState.Empty, snapshot.state)
    }

    /** 普通组有条目时显示内容态。 */
    @Test
    fun `plain group with entries renders content`() {
        val plain = group(1)
        val entries = listOf(entry(10, 1), entry(11, 1))
        val snapshot = reduce(listOf(plain), entries = entries)
        assertEquals(plain, snapshot.selectedGroup)
        assertEquals(PhrasePanelState.Content(entries), snapshot.state)
    }

    /** 普通组不受加密会话锁定标志影响。 */
    @Test
    fun `plain group ignores vault lock flag`() {
        val plain = group(1)
        val entries = listOf(entry(10, 1))
        val snapshot = reduce(listOf(plain), entries = entries, vaultLocked = true)
        assertEquals(PhrasePanelState.Content(entries), snapshot.state)
    }

    /** 未解锁的加密组显示锁定态，即使调用方仍残留旧条目也不得显示明文。 */
    @Test
    fun `encrypted locked group renders locked and hides entries`() {
        val plain = group(1)
        val encrypted = group(2, encrypted = true)
        val snapshot = reduce(
            groups = listOf(plain, encrypted),
            selectedGroupId = 2,
            entries = listOf(entry(20, 2)),
            vaultLocked = true,
        )
        assertEquals(encrypted, snapshot.selectedGroup)
        assertEquals(PhrasePanelState.Locked, snapshot.state)
    }

    /** 未解锁且没有条目的加密组仍显示锁定态。 */
    @Test
    fun `encrypted locked group without entries stays locked`() {
        val encrypted = group(2, encrypted = true)
        val snapshot = reduce(listOf(group(1), encrypted), selectedGroupId = 2, vaultLocked = true)
        assertEquals(PhrasePanelState.Locked, snapshot.state)
    }

    /** 解锁后的加密组显示已解密条目。 */
    @Test
    fun `encrypted unlocked group renders content`() {
        val encrypted = group(2, encrypted = true)
        val entries = listOf(entry(20, 2))
        val snapshot = reduce(
            groups = listOf(group(1), encrypted),
            selectedGroupId = 2,
            entries = entries,
            vaultLocked = false,
        )
        assertEquals(encrypted, snapshot.selectedGroup)
        assertEquals(PhrasePanelState.Content(entries), snapshot.state)
    }

    /** 解锁后没有条目的加密组显示空态。 */
    @Test
    fun `encrypted unlocked group without entries renders empty`() {
        val encrypted = group(2, encrypted = true)
        val snapshot = reduce(
            groups = listOf(group(1), encrypted),
            selectedGroupId = 2,
            vaultLocked = false,
        )
        assertEquals(PhrasePanelState.Empty, snapshot.state)
    }

    /** 从解锁转为锁定时，即使旧条目仍被传入，也必须立即回到锁定态并隐藏明文。 */
    @Test
    fun `locking after unlock clears content even if stale entries remain`() {
        val encrypted = group(2, encrypted = true)
        val groups = listOf(group(1), encrypted)
        val entries = listOf(entry(20, 2))

        val unlocked = reduce(groups, selectedGroupId = 2, entries = entries, vaultLocked = false)
        assertEquals(PhrasePanelState.Content(entries), unlocked.state)

        val locked = reduce(groups, selectedGroupId = 2, entries = entries, vaultLocked = true)
        assertEquals(PhrasePanelState.Locked, locked.state)

        val cleared = reduce(groups, selectedGroupId = 2, entries = emptyList(), vaultLocked = true)
        assertEquals(PhrasePanelState.Locked, cleared.state)
    }

    /** 错误优先级最高：加载失败/解密失败覆盖锁定态与内容态。 */
    @Test
    fun `error takes precedence over locked and content`() {
        val plain = group(1)
        val encrypted = group(2, encrypted = true)
        val entries = listOf(entry(20, 2))

        val loadFailed = reduce(
            groups = listOf(plain, encrypted),
            selectedGroupId = 2,
            entries = entries,
            vaultLocked = true,
            error = PhrasePanelError.LoadFailed,
        )
        assertEquals(PhrasePanelState.Error(PhrasePanelError.LoadFailed), loadFailed.state)

        val decryptFailed = reduce(
            groups = listOf(plain, encrypted),
            selectedGroupId = 2,
            entries = entries,
            vaultLocked = false,
            error = PhrasePanelError.DecryptFailed,
        )
        assertEquals(PhrasePanelState.Error(PhrasePanelError.DecryptFailed), decryptFailed.state)
    }

    /** 错误状态在没有任何分组时也优先于空态。 */
    @Test
    fun `error takes precedence over empty`() {
        val snapshot = reduce(emptyList(), error = PhrasePanelError.LoadFailed)
        assertEquals(PhrasePanelState.Error(PhrasePanelError.LoadFailed), snapshot.state)
    }

    /** 选中的分组 id 不存在时回退到第一组。 */
    @Test
    fun `missing selected group falls back to first group`() {
        val first = group(1)
        val snapshot = reduce(listOf(first, group(2)), selectedGroupId = 99)
        assertEquals(first, snapshot.selectedGroup)
        assertEquals(PhrasePanelState.Empty, snapshot.state)
    }

    /** 未选中分组（null）时回退到第一组。 */
    @Test
    fun `null selected group falls back to first group`() {
        val first = group(1)
        val snapshot = reduce(listOf(first, group(2)), selectedGroupId = null)
        assertEquals(first, snapshot.selectedGroup)
        assertEquals(PhrasePanelState.Empty, snapshot.state)
    }

    /** 不属于当前分组的条目会被过滤，避免切换分组时串组显示旧内容。 */
    @Test
    fun `entries from other groups are filtered out`() {
        val first = group(1)
        val second = group(2)

        val onlyForeign = reduce(
            groups = listOf(first, second),
            selectedGroupId = 1,
            entries = listOf(entry(20, 2)),
        )
        assertEquals(PhrasePanelState.Empty, onlyForeign.state)

        val mixed = reduce(
            groups = listOf(first, second),
            selectedGroupId = 1,
            entries = listOf(entry(10, 1), entry(20, 2)),
        )
        assertEquals(PhrasePanelState.Content(listOf(entry(10, 1))), mixed.state)
    }
}
