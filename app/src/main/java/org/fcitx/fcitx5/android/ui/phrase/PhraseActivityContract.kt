/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.content.Context
import android.content.Intent

/**
 * 常用语 Activities 的 Intent 契约（extra 常量与 Intent 构造/解析）。
 *
 * 安全约束：Intent 只携带分组 id、条目 id、流程来源与搜索范围布尔值，**绝不**携带标题、
 * 内容、密码、密文、密钥或 pending handle；所有明文都从本地库/解锁会话在 Activity 内读取。
 * 返回结果不走 Intent extra，而是写入进程内 [PhraseUiController]（只含 id/错误码）；
 * `setResult` 仅用于同一 Activity 栈内部（例如编辑页等待解锁结果）。
 */
object PhraseActivityContract {

    /** 分组 id extra 键；值为 Long，缺失/非正数视为无分组。 */
    const val EXTRA_GROUP_ID = "org.fcitx.fcitx5.android.phrase.extra.GROUP_ID"

    /** 条目 id extra 键；值为 Long，缺失/非正数视为新增。 */
    const val EXTRA_ENTRY_ID = "org.fcitx.fcitx5.android.phrase.extra.ENTRY_ID"

    /** 流程来源 extra 键；值为 [PhraseActivitySource] 的枚举名。 */
    const val EXTRA_SOURCE = "org.fcitx.fcitx5.android.phrase.extra.SOURCE"

    /** 搜索范围 extra 键；true 表示管理页的“所有未锁定分组”范围。 */
    const val EXTRA_SEARCH_ALL_GROUPS = "org.fcitx.fcitx5.android.phrase.extra.SEARCH_ALL_GROUPS"

    /**
     * 浮窗模式 extra 键；仅布尔值，true 表示新增常用语使用底部浮窗（不跳转整页）。
     * 仅新增入口使用；编辑已有条目时即使值为 true 也忽略，保持原整页编辑行为。
     */
    const val EXTRA_DIALOG_MODE = "org.fcitx.fcitx5.android.phrase.extra.DIALOG_MODE"

    /** 缺失/非法 id 的哨兵值；与 Room 自增主键（正数）区分。 */
    const val NO_ID = -1L

    /**
     * 读取分组 id。
     *
     * @param intent 启动 Intent。
     * @return 正数分组 id；缺失或非正数返回 null。
     */
    fun parseGroupId(intent: Intent): Long? =
        intent.getLongExtra(EXTRA_GROUP_ID, NO_ID).takeIf { it > 0L }

    /**
     * 读取条目 id。
     *
     * @param intent 启动 Intent。
     * @return 正数条目 id；缺失或非正数返回 null。
     */
    fun parseEntryId(intent: Intent): Long? =
        intent.getLongExtra(EXTRA_ENTRY_ID, NO_ID).takeIf { it > 0L }

    /**
     * 读取流程来源。
     *
     * @param intent 启动 Intent。
     * @return 来源枚举；缺失或无法识别时回退到 [PhraseActivitySource.PANEL]。
     */
    fun parseSource(intent: Intent): PhraseActivitySource {
        val raw = intent.getStringExtra(EXTRA_SOURCE) ?: return PhraseActivitySource.PANEL
        return PhraseActivitySource.entries.firstOrNull { it.name == raw } ?: PhraseActivitySource.PANEL
    }

    /**
     * 读取搜索范围。
     *
     * @param intent 启动 Intent。
     * @return true 表示搜索所有未锁定分组；默认 false（只搜当前分组）。
     */
    fun parseSearchAllGroups(intent: Intent): Boolean =
        intent.getBooleanExtra(EXTRA_SEARCH_ALL_GROUPS, false)

    /**
     * 读取浮窗模式开关。
     *
     * @param intent 启动 Intent。
     * @return true 表示新增入口请求底部浮窗模式；缺失时默认 false（整页编辑）。
     */
    fun parseDialogMode(intent: Intent): Boolean =
        intent.getBooleanExtra(EXTRA_DIALOG_MODE, false)

    /**
     * 构造编辑页 Intent。
     *
     * @param context 上下文。
     * @param groupId 新增时预选分组 id，或编辑时条目所属分组 id（可为 null）。
     * @param entryId 编辑的条目 id；新增时为 null。
     * @param source 流程来源。
     * @param dialogMode true 表示新增走底部浮窗（仅布尔 extra，不携带明文）；默认 false。
     * @return 显式指向 [PhraseEditActivity] 的 Intent；不包含任何明文字段。
     */
    fun editIntent(
        context: Context,
        groupId: Long?,
        entryId: Long?,
        source: PhraseActivitySource,
        dialogMode: Boolean = false,
    ): Intent = Intent(context, PhraseEditActivity::class.java).apply {
        groupId?.let { putExtra(EXTRA_GROUP_ID, it) }
        entryId?.let { putExtra(EXTRA_ENTRY_ID, it) }
        putExtra(EXTRA_SOURCE, source.name)
        putExtra(EXTRA_DIALOG_MODE, dialogMode)
    }

    /**
     * 构造搜索页 Intent。
     *
     * @param context 上下文。
     * @param groupId 当前选中分组 id（默认搜索范围）；可为 null。
     * @param source 流程来源。
     * @param allGroups true 表示搜索所有未锁定分组（管理页使用）。
     * @return 显式指向 [PhraseSearchActivity] 的 Intent。
     */
    fun searchIntent(
        context: Context,
        groupId: Long?,
        source: PhraseActivitySource,
        allGroups: Boolean,
    ): Intent = Intent(context, PhraseSearchActivity::class.java).apply {
        groupId?.let { putExtra(EXTRA_GROUP_ID, it) }
        putExtra(EXTRA_SOURCE, source.name)
        putExtra(EXTRA_SEARCH_ALL_GROUPS, allGroups)
    }

    /**
     * 构造管理页 Intent。
     *
     * @param context 上下文。
     * @param source 流程来源。
     * @return 显式指向 [PhraseManageActivity] 的 Intent。
     */
    fun manageIntent(context: Context, source: PhraseActivitySource): Intent =
        Intent(context, PhraseManageActivity::class.java).apply {
            putExtra(EXTRA_SOURCE, source.name)
        }

    /**
     * 构造解锁页 Intent。
     *
     * @param context 上下文。
     * @param groupId 目标加密分组 id（必须为正数）。
     * @param source 流程来源。
     * @return 显式指向 [PhraseUnlockActivity] 的 Intent。
     */
    fun unlockIntent(
        context: Context,
        groupId: Long,
        source: PhraseActivitySource,
    ): Intent = Intent(context, PhraseUnlockActivity::class.java).apply {
        putExtra(EXTRA_GROUP_ID, groupId)
        putExtra(EXTRA_SOURCE, source.name)
    }
}
