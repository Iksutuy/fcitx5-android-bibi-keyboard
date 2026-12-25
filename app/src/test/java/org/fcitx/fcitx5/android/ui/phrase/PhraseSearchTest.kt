/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhraseSearchPolicy] 的纯 JVM 测试。
 *
 * 覆盖计划要求的搜索范围/锁定组过滤：默认仅当前分组、锁定组无结果、加密组解锁后可搜、
 * 明文匹配（ASCII 大小写不敏感、`%`/`_`/`\` 按字面量）、空查询与超长查询。
 */
class PhraseSearchTest {

    /** 构造测试用分组。 */
    private fun group(id: Long, encrypted: Boolean = false, name: String = "group-$id") =
        PhraseGroup(
            id = id,
            name = name,
            encrypted = encrypted,
            sortOrder = id.toInt(),
            createdAt = 1L,
            updatedAt = 1L,
        )

    /** 构造测试用条目。 */
    private fun entry(id: Long, groupId: Long, title: String, content: String) =
        PhraseEntry(
            id = id,
            uid = "uid-$id",
            groupId = groupId,
            title = title,
            content = content,
            sortOrder = id.toInt(),
        )

    /** 查询先 trim，再截断到上限；纯空白归一为空串。 */
    @Test
    fun `query is trimmed and capped`() {
        assertEquals("hello", PhraseSearchPolicy.normalizeQuery("  hello  "))
        assertEquals("", PhraseSearchPolicy.normalizeQuery(" \n\t "))
        assertEquals(
            "a".repeat(PhraseSearchPolicy.MAX_QUERY_LENGTH),
            PhraseSearchPolicy.normalizeQuery("a".repeat(PhraseSearchPolicy.MAX_QUERY_LENGTH + 50)),
        )
        assertTrue(PhraseSearchPolicy.MAX_QUERY_LENGTH >= 1)
    }

    /** 空查询不产生搜索目标，界面不展示整组内容。 */
    @Test
    fun `blank query yields no targets`() {
        val groups = listOf(group(1, name = "常用语"), group(2, encrypted = true))
        assertTrue(
            PhraseSearchPolicy.searchTargets(
                groups = groups,
                currentGroupId = 1L,
                searchAllGroups = false,
                isUnlocked = { true },
                rawQuery = "   ",
            ).isEmpty(),
        )
    }

    /** 默认只搜索当前普通分组，不触碰其他分组（包括已解锁的加密组）。 */
    @Test
    fun `default scope only searches current plain group`() {
        val groups = listOf(
            group(1, name = "常用语"),
            group(2, name = "工作"),
            group(3, encrypted = true, name = "加密分组"),
        )
        val targets = PhraseSearchPolicy.searchTargets(
            groups = groups,
            currentGroupId = 2L,
            searchAllGroups = false,
            isUnlocked = { true },
            rawQuery = " 密码 ",
        )
        assertEquals(
            listOf(PhraseSearchPolicy.SearchTarget.Plain(2L, "工作", "密码")),
            targets,
        )
    }

    /** 当前分组为锁定加密组时不产生搜索目标（不读取/不过滤密文）。 */
    @Test
    fun `locked encrypted current group yields no targets`() {
        val groups = listOf(group(1, name = "常用语"), group(2, encrypted = true, name = "加密分组"))
        assertTrue(
            PhraseSearchPolicy.searchTargets(
                groups = groups,
                currentGroupId = 2L,
                searchAllGroups = false,
                isUnlocked = { false },
                rawQuery = "密码",
            ).isEmpty(),
        )
    }

    /** 当前分组为已解锁加密组时返回内存过滤目标。 */
    @Test
    fun `unlocked encrypted current group uses in-memory filtering`() {
        val groups = listOf(group(1, name = "常用语"), group(2, encrypted = true, name = "加密分组"))
        val targets = PhraseSearchPolicy.searchTargets(
            groups = groups,
            currentGroupId = 2L,
            searchAllGroups = false,
            isUnlocked = { it == 2L },
            rawQuery = "密码",
        )
        assertEquals(
            listOf(PhraseSearchPolicy.SearchTarget.EncryptedInMemory(2L, "加密分组", "密码")),
            targets,
        )
    }

    /** 管理页的“所有未锁定组”范围：普通组全部参与，只有已解锁加密组参与。 */
    @Test
    fun `all groups scope skips locked encrypted group`() {
        val groups = listOf(
            group(1, name = "常用语"),
            group(2, encrypted = true, name = "加密分组"),
        )
        val lockedTargets = PhraseSearchPolicy.searchTargets(
            groups = groups,
            currentGroupId = 1L,
            searchAllGroups = true,
            isUnlocked = { false },
            rawQuery = "abc",
        )
        assertEquals(
            listOf(PhraseSearchPolicy.SearchTarget.Plain(1L, "常用语", "abc")),
            lockedTargets,
        )
        val unlockedTargets = PhraseSearchPolicy.searchTargets(
            groups = groups,
            currentGroupId = 1L,
            searchAllGroups = true,
            isUnlocked = { it == 2L },
            rawQuery = "abc",
        )
        assertEquals(
            listOf(
                PhraseSearchPolicy.SearchTarget.Plain(1L, "常用语", "abc"),
                PhraseSearchPolicy.SearchTarget.EncryptedInMemory(2L, "加密分组", "abc"),
            ),
            unlockedTargets,
        )
    }

    /** 当前分组 id 不存在时不产生搜索目标。 */
    @Test
    fun `unknown current group yields no targets`() {
        val groups = listOf(group(1, name = "常用语"))
        assertTrue(
            PhraseSearchPolicy.searchTargets(
                groups = groups,
                currentGroupId = 99L,
                searchAllGroups = false,
                isUnlocked = { true },
                rawQuery = "abc",
            ).isEmpty(),
        )
    }

    /** 内存过滤匹配标题或内容；ASCII 大小写不敏感，非 ASCII 大小写与 SQLite LIKE 一致不折叠。 */
    @Test
    fun `in-memory filter matches title or content with ascii case folding`() {
        val entries = listOf(
            entry(1, 2, "Hello World", "body"),
            entry(2, 2, "title", "Contains HELLO inside"),
            entry(3, 2, "Äpfel", "other"),
            entry(4, 2, "unrelated", "nothing"),
        )
        assertEquals(listOf(1L, 2L), PhraseSearchPolicy.filterEntries(entries, "hello").map { it.id })
        assertEquals(listOf(3L), PhraseSearchPolicy.filterEntries(entries, "Äpfel").map { it.id })
        assertTrue(PhraseSearchPolicy.filterEntries(entries, "äpfel").isEmpty())
        assertTrue(PhraseSearchPolicy.filterEntries(entries, "missing").isEmpty())
        assertTrue(PhraseSearchPolicy.filterEntries(entries, "   ").isEmpty())
    }

    /** `%`、`_`、`\` 按字面量匹配，不是通配符。 */
    @Test
    fun `in-memory filter treats like wildcards literally`() {
        val entries = listOf(
            entry(1, 1, "100% done", "content"),
            entry(2, 1, "100 done", "content"),
            entry(3, 1, "under_score", "content"),
            entry(4, 1, "back\\slash", "content"),
        )
        assertEquals(listOf(1L), PhraseSearchPolicy.filterEntries(entries, "%").map { it.id })
        assertEquals(listOf(3L), PhraseSearchPolicy.filterEntries(entries, "_").map { it.id })
        assertEquals(listOf(4L), PhraseSearchPolicy.filterEntries(entries, "\\").map { it.id })
        assertEquals(listOf(1L, 2L), PhraseSearchPolicy.filterEntries(entries, "100").map { it.id })
    }

    /** 超长查询按上限截断后匹配；空查询返回空结果。 */
    @Test
    fun `filter uses normalized query length cap`() {
        val entries = listOf(
            entry(1, 1, "a".repeat(PhraseSearchPolicy.MAX_QUERY_LENGTH) + "tail", "content"),
            entry(2, 1, "short", "content"),
        )
        val overlong = "a".repeat(PhraseSearchPolicy.MAX_QUERY_LENGTH + 20)
        assertEquals(listOf(1L), PhraseSearchPolicy.filterEntries(entries, overlong).map { it.id })
        assertTrue(PhraseSearchPolicy.filterEntries(entries, "").isEmpty())
    }

    /** matches 对标题与内容分别判断，空查询不匹配任何条目。 */
    @Test
    fun `matches checks title and content then blank query`() {
        val e = entry(1, 1, "title", "content")
        assertTrue(PhraseSearchPolicy.matches(e, "tit"))
        assertTrue(PhraseSearchPolicy.matches(e, "ten"))
        assertFalse(PhraseSearchPolicy.matches(e, "missing"))
        assertFalse(PhraseSearchPolicy.matches(e, "   "))
    }
}
