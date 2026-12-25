/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseValidationResult
import org.fcitx.fcitx5.android.data.phrase.PhraseValidator

/**
 * 编辑页草稿校验结果。
 *
 * [Valid] 携带规范化后的标题与原始内容；[Invalid] 只携带错误码，界面必须把错误码映射到
 * `strings.xml`，不得直接展示异常 message 或用户输入。
 */
sealed interface PhraseDraftResult {
    /**
     * 草稿合法。
     *
     * @property title 去除首尾空白后的标题。
     * @property content 未 trim 的内容（保留首尾空白与换行）。
     */
    data class Valid(val title: String, val content: String) : PhraseDraftResult

    /**
     * 草稿非法。
     *
     * @property error 具体失败原因。
     */
    data class Invalid(val error: PhraseError) : PhraseDraftResult
}

/**
 * 新建普通分组名校验结果。
 *
 * [Valid] 携带 trim 后的组名；[Invalid] 只携带 [PhraseError]，由界面映射本地化文案。
 */
sealed interface PhraseGroupNameResult {
    /**
     * 组名合法。
     *
     * @property name 去除首尾空白后的组名。
     */
    data class Valid(val name: String) : PhraseGroupNameResult

    /**
     * 组名非法。
     *
     * @property error 具体失败原因。
     */
    data class Invalid(val error: PhraseError) : PhraseGroupNameResult
}

/**
 * 保存目标分类，决定调用普通仓库还是加密管理器。
 *
 * [Plain] 走 `PhraseRepository.addPlainEntry/updatePlainEntry`；[Encrypted] 走
 * `PhraseVaultManager.addEncryptedEntry/updateEncryptedEntry`；[RequiresUnlock] 必须先由
 * `PhraseUnlockActivity` 完成认证后才能保存。
 */
sealed interface PhraseSaveTarget {
    /**
     * 普通分组保存目标。
     *
     * @property groupId 普通分组 id。
     */
    data class Plain(val groupId: Long) : PhraseSaveTarget

    /**
     * 加密分组保存目标（会话已解锁）。
     *
     * @property groupId 固定加密分组 id。
     */
    data class Encrypted(val groupId: Long) : PhraseSaveTarget

    /**
     * 加密分组保存目标（会话未解锁，需要先认证）。
     *
     * @property groupId 固定加密分组 id。
     */
    data class RequiresUnlock(val groupId: Long) : PhraseSaveTarget
}

/**
 * 编辑页分组下拉选项。
 *
 * 只允许 [Existing] 既有分组（普通组 + 固定加密组）与 [NewPlainGroup] 新建普通分组；
 * 不存在“新建加密组”选项，固定加密组只能由数据层 seed 创建。
 */
sealed interface PhraseGroupOption {
    /**
     * 既有分组。
     *
     * @property group 分组展示模型。
     */
    data class Existing(val group: PhraseGroup) : PhraseGroupOption

    /** 新建普通分组（弹组名对话框，长度 1..40 码点）。 */
    data object NewPlainGroup : PhraseGroupOption
}

/**
 * 编辑页的纯策略集合：校验草稿/组名、生成分组选项、判定保存目标。
 *
 * 不依赖 Android API、无状态、线程安全。规范化规则全部复用 [PhraseValidator] 与数据层，
 * 避免在点击回调里重复实现 trim/长度判断；加密/普通分流只由数据层的 `encrypted` 标记决定。
 */
object PhraseEditPolicy {

    /**
     * 校验标题与内容草稿。
     *
     * 标题 trim 后 1..120 码点，内容不 trim、非纯空白、1..8192 码点（按 Unicode 码点计数）。
     *
     * @param title 标题输入框原始文本。
     * @param content 内容输入框原始文本。
     * @return 合法时返回规范化标题与原始内容；非法时返回对应 [PhraseError]。
     */
    fun validateDraft(title: String, content: String): PhraseDraftResult {
        val normalizedTitle = when (val result = PhraseValidator.validateTitle(title)) {
            is PhraseValidationResult.Valid -> result.value
            is PhraseValidationResult.Invalid -> return PhraseDraftResult.Invalid(result.error)
        }
        val normalizedContent = when (val result = PhraseValidator.validateContent(content)) {
            is PhraseValidationResult.Valid -> result.value
            is PhraseValidationResult.Invalid -> return PhraseDraftResult.Invalid(result.error)
        }
        return PhraseDraftResult.Valid(normalizedTitle, normalizedContent)
    }

    /**
     * 校验新建普通分组名。
     *
     * 只做纯校验（trim 后 1..40 码点）；重名、占用固定加密组名、是否允许创建加密组等
     * 由 `PhraseRepository.createGroup` 在事务内最终裁决。
     *
     * @param raw 组名输入框原始文本。
     * @return 合法时返回 trim 后的组名；非法时返回对应 [PhraseError]。
     */
    fun validateNewGroupName(raw: String): PhraseGroupNameResult =
        when (val result = PhraseValidator.validateGroupName(raw)) {
            is PhraseValidationResult.Valid -> PhraseGroupNameResult.Valid(result.value)
            is PhraseValidationResult.Invalid -> PhraseGroupNameResult.Invalid(result.error)
        }

    /**
     * 生成分组下拉选项。
     *
     * 新增模式：按原顺序列出全部既有分组（普通组与固定加密组），末尾追加
     * [PhraseGroupOption.NewPlainGroup]；编辑模式：只列出条目当前所在分组，不允许移动分组，
     * 也不提供新建选项（数据层的更新接口不支持跨组移动）。
     *
     * @param groups 当前全部分组（普通组在前、固定加密组在后）。
     * @param currentGroupId 新增时的预选分组 id，或编辑时条目当前所在分组 id；可为 null。
     * @param editing 是否为编辑既有条目。
     * @return 分组下拉选项；编辑模式找不到当前分组时返回空列表。
     */
    fun groupOptions(
        groups: List<PhraseGroup>,
        currentGroupId: Long?,
        editing: Boolean,
    ): List<PhraseGroupOption> {
        if (editing) {
            val current = groups.firstOrNull { it.id == currentGroupId } ?: return emptyList()
            return listOf(PhraseGroupOption.Existing(current))
        }
        val existing = groups.map { PhraseGroupOption.Existing(it) }
        return existing + PhraseGroupOption.NewPlainGroup
    }

    /**
     * 根据目标分组与当前解锁状态判定保存目标。
     *
     * @param group 目标分组。
     * @param isUnlocked 加密分组会话是否仍解锁（对普通组无意义）。
     * @return 普通组返回 [PhraseSaveTarget.Plain]；加密组已解锁返回
     * [PhraseSaveTarget.Encrypted]，未解锁返回 [PhraseSaveTarget.RequiresUnlock]。
     */
    fun saveTarget(group: PhraseGroup, isUnlocked: Boolean): PhraseSaveTarget =
        when {
            !group.encrypted -> PhraseSaveTarget.Plain(group.id)
            isUnlocked -> PhraseSaveTarget.Encrypted(group.id)
            else -> PhraseSaveTarget.RequiresUnlock(group.id)
        }

    /**
     * 保存前是否需要先拉起解锁认证。
     *
     * @param group 目标分组。
     * @param isUnlocked 加密分组会话是否仍解锁。
     * @return 仅加密组且未解锁时返回 true。
     */
    fun requiresUnlockForSave(group: PhraseGroup, isUnlocked: Boolean): Boolean =
        saveTarget(group, isUnlocked) is PhraseSaveTarget.RequiresUnlock
}
