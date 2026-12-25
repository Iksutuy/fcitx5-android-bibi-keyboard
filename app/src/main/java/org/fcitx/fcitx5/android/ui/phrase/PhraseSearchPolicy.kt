/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup

/**
 * 搜索页的查询与范围策略（纯函数，不访问 Android/Room/Keystore）。
 *
 * 搜索范围规则：
 * - 默认只搜索当前选中分组；其他分组不参与；
 * - 加密分组只有在已解锁会话中才参与（通过 `PhraseVaultManager.entries` 在内存解密后过滤，
 *   绝不把密文交给 SQL LIKE）；
 * - 锁定加密组永远不产生搜索目标；
 * - 管理页可切换为“所有未锁定分组”（普通组 + 已解锁加密组）。
 *
 * 查询匹配规则与 SQLite LIKE 对齐：`%`、`_`、`\` 按字面量匹配，ASCII 大小写不敏感
 * （非 ASCII 字符大小写不折叠，与 SQLite 默认 LIKE 语义一致）。
 */
object PhraseSearchPolicy {

    /** 搜索关键词最大 Unicode 码点数；超长输入在归一化时截断，避免把超长查询传给底层。 */
    const val MAX_QUERY_LENGTH: Int = 200

    /**
     * 搜索目标分类。
     *
     * [Plain] 由 `PhraseRepository.searchPlainEntries` 执行 SQL LIKE；[EncryptedInMemory]
     * 在已解锁会话内对 `PhraseVaultManager.entries` 的结果调用 [filterEntries]。
     */
    sealed interface SearchTarget {
        /** 目标分组 id。 */
        val groupId: Long

        /** 目标分组名（明文，仅用于结果展示）。 */
        val groupName: String

        /** 归一化后的查询词（已 trim 且不超过 [MAX_QUERY_LENGTH]）。 */
        val query: String

        /**
         * 普通分组：使用仓库的明文 LIKE 搜索。
         *
         * @property groupId 目标分组 id。
         * @property groupName 目标分组名。
         * @property query 归一化查询词。
         */
        data class Plain(
            override val groupId: Long,
            override val groupName: String,
            override val query: String,
        ) : SearchTarget

        /**
         * 已解锁加密分组：在内存中解密后过滤。
         *
         * @property groupId 目标分组 id。
         * @property groupName 目标分组名。
         * @property query 归一化查询词。
         */
        data class EncryptedInMemory(
            override val groupId: Long,
            override val groupName: String,
            override val query: String,
        ) : SearchTarget
    }

    /**
     * 归一化用户输入：trim 后截断到 [MAX_QUERY_LENGTH] 个 UTF-16 单元以内的有效文本。
     *
     * 说明：截断按 `take` 的 UTF-16 单元计数，极端情况下可能截断代理对；搜索仅用于展示过滤，
     * 不持久化查询词，不影响标题/内容的码点校验规则。
     *
     * @param raw 搜索框原始文本。
     * @return 归一化后的查询词；纯空白返回空串。
     */
    fun normalizeQuery(raw: String): String = raw.trim().take(MAX_QUERY_LENGTH)

    /**
     * 计算本次搜索应访问的分组与搜索方式。
     *
     * @param groups 全部分组（普通组在前、固定加密组在后）。
     * @param currentGroupId 当前选中分组 id；[searchAllGroups] 为 true 时忽略，可为 null。
     * @param searchAllGroups true 表示管理页搜索所有未锁定分组；false 表示只搜当前分组。
     * @param isUnlocked 判断加密分组当前是否处于已解锁会话；仅对 `encrypted=true` 的分组调用。
     * @param rawQuery 搜索框原始文本。
     * @return 搜索目标列表；空查询、当前分组不存在或目标被锁定时返回空列表。
     */
    fun searchTargets(
        groups: List<PhraseGroup>,
        currentGroupId: Long?,
        searchAllGroups: Boolean,
        isUnlocked: (Long) -> Boolean,
        rawQuery: String,
    ): List<SearchTarget> {
        val query = normalizeQuery(rawQuery)
        if (query.isEmpty()) return emptyList()
        val candidates = if (searchAllGroups) {
            groups.filter { group -> !group.encrypted || isUnlocked(group.id) }
        } else {
            listOfNotNull(
                groups.firstOrNull { it.id == currentGroupId }
                    ?.takeIf { group -> !group.encrypted || isUnlocked(group.id) }
            )
        }
        return candidates.map { group ->
            if (group.encrypted) {
                SearchTarget.EncryptedInMemory(group.id, group.name, query)
            } else {
                SearchTarget.Plain(group.id, group.name, query)
            }
        }
    }

    /**
     * 判断单条已解密条目是否匹配查询。
     *
     * @param entry 已解密条目（标题/内容只在内存中）。
     * @param rawQuery 搜索框原始文本或已归一化查询词。
     * @return 标题或内容包含查询词返回 true；空查询返回 false。
     */
    fun matches(entry: PhraseEntry, rawQuery: String): Boolean {
        val query = normalizeQuery(rawQuery)
        if (query.isEmpty()) return false
        return containsIgnoreAsciiCase(entry.title, query) ||
            containsIgnoreAsciiCase(entry.content, query)
    }

    /**
     * 在已解锁加密分组的条目列表中做内存过滤。
     *
     * 保持入参顺序（调用方保证入参已按 `sortOrder`/`id` 排序）；空查询返回空列表，
     * 与“空查询不产生搜索目标”保持一致。
     *
     * @param entries 同一加密分组的已解密条目。
     * @param rawQuery 搜索框原始文本或已归一化查询词。
     * @return 匹配的条目列表（原对象引用，不复制明文）。
     */
    fun filterEntries(entries: List<PhraseEntry>, rawQuery: String): List<PhraseEntry> {
        val query = normalizeQuery(rawQuery)
        if (query.isEmpty()) return emptyList()
        return entries.filter { containsIgnoreAsciiCase(it.title, query) || containsIgnoreAsciiCase(it.content, query) }
    }

    /**
     * 仅按 ASCII 字母做大小写不敏感的包含判断，模拟 SQLite 默认 LIKE 行为。
     *
     * @param text 被搜索文本。
     * @param query 非空查询词。
     * @return 命中返回 true。
     */
    private fun containsIgnoreAsciiCase(text: String, query: String): Boolean {
        if (query.isEmpty()) return true
        if (query.length > text.length) return false
        val lastStart = text.length - query.length
        for (start in 0..lastStart) {
            var matched = true
            for (offset in query.indices) {
                if (asciiLower(text[start + offset]) != asciiLower(query[offset])) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }

    /**
     * 把 ASCII 大写字母转小写；其他字符原样返回。
     *
     * @param ch 输入字符。
     * @return 折叠后的字符。
     */
    private fun asciiLower(ch: Char): Char = if (ch in 'A'..'Z') ch + 32 else ch
}
