/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.fcitx.fcitx5.android.ui.phrase.PhraseDraftResult
import org.fcitx.fcitx5.android.ui.phrase.PhraseEditPolicy

/**
 * 新增常用语浮层当前聚焦的字段（仅标题/内容两个可编辑字段）。
 */
enum class PhraseAddField {
    /** 标题：单行输入，不允许换行。 */
    TITLE,

    /** 内容：允许多行输入。 */
    CONTENT,
}

/**
 * 新增常用语浮层的纯 JVM 草稿模型。
 *
 * 不依赖 Android/系统 EditText/IME，仅保存内存中的 `StringBuilder`，由 IME 事件拦截器把 Fcitx 的
 * committed text、退格与 Return 路由进来；不写日志、Intent、SharedPreferences 或磁盘。标题最多
 * [PhraseLimits.MAX_TITLE_LENGTH] 个 Unicode 码点（丢弃换行与回车），内容最多
 * [PhraseLimits.MAX_CONTENT_LENGTH] 个码点并保留换行；退格按 Unicode 码点删除（emoji 代理对不会
 * 被拆开）。校验复用 [PhraseEditPolicy.validateDraft]，与编辑页规则一致。
 *
 * 非线程安全：所有调用都在 IME 主线程。
 */
class PhraseAddDraftModel {

    /** 标题缓冲（原始输入，校验时由策略 trim）。 */
    private val title = StringBuilder()

    /** 内容缓冲（原始输入，保留首尾空白与换行）。 */
    private val content = StringBuilder()

    /** 当前接收 IME 输入的字段；默认标题。 */
    var focusedField: PhraseAddField = PhraseAddField.TITLE
        private set

    /** 当前标题文本。 */
    val titleText: String get() = title.toString()

    /** 当前内容文本。 */
    val contentText: String get() = content.toString()

    /** 标题当前 Unicode 码点数。 */
    val titleCodePointCount: Int get() = title.codePointCount(0, title.length)

    /** 内容当前 Unicode 码点数。 */
    val contentCodePointCount: Int get() = content.codePointCount(0, content.length)

    /**
     * 切换当前聚焦字段（不影响已有草稿）。
     *
     * @param field 目标字段。
     * @return 焦点发生变化返回 true；已是该字段返回 false。
     */
    fun focus(field: PhraseAddField): Boolean {
        if (focusedField == field) return false
        focusedField = field
        return true
    }

    /**
     * 把 IME 提交的文本追加到当前聚焦字段。
     *
     * 标题模式丢弃 `\n`/`\r` 实现单行；两字段都按 Unicode 码点截断到数据层上限，绝不因超长抛异常。
     *
     * @param text 提交文本（可包含中文、emoji、多行）。
     * @return 至少有内容被追加返回 true；空文本/已达上限返回 false。
     */
    fun appendText(text: String): Boolean {
        if (text.isEmpty()) return false
        return when (focusedField) {
            PhraseAddField.TITLE -> appendTo(
                target = title,
                text = text,
                maxCodePoints = PhraseLimits.MAX_TITLE_LENGTH,
                singleLine = true,
            )
            PhraseAddField.CONTENT -> appendTo(
                target = content,
                text = text,
                maxCodePoints = PhraseLimits.MAX_CONTENT_LENGTH,
                singleLine = false,
            )
        }
    }

    /**
     * 删除当前聚焦字段末尾一个 Unicode 码点（不拆开代理对）。
     *
     * @return 有内容被删除返回 true；字段为空返回 false。
     */
    fun backspace(): Boolean {
        val target = when (focusedField) {
            PhraseAddField.TITLE -> title
            PhraseAddField.CONTENT -> content
        }
        if (target.isEmpty()) return false
        val start = target.offsetByCodePoints(target.length, -1)
        target.delete(start, target.length)
        return true
    }

    /**
     * 处理 Return 键：标题聚焦时切到内容字段；内容聚焦时在末尾追加换行（受内容上限约束）。
     *
     * @return 焦点切换或换行插入成功返回 true；内容已达上限时不插入并返回 false（标题切换仍返回 true）。
     */
    fun returnKey(): Boolean = when (focusedField) {
        PhraseAddField.TITLE -> {
            focusedField = PhraseAddField.CONTENT
            true
        }
        PhraseAddField.CONTENT -> appendNewline()
    }

    /**
     * 使用编辑页同一套策略校验草稿。
     *
     * @return 合法时返回 trim 后标题与原始内容；非法时返回数据层错误码。
     */
    fun validate(): PhraseDraftResult = PhraseEditPolicy.validateDraft(titleText, contentText)

    /** 清空标题/内容并把焦点恢复到标题；关闭/锁定/detach 时清理明文引用。 */
    fun clear() {
        title.setLength(0)
        content.setLength(0)
        focusedField = PhraseAddField.TITLE
    }

    /** 向目标缓冲按码点追加文本，返回是否追加了至少一个码点。 */
    private fun appendTo(
        target: StringBuilder,
        text: String,
        maxCodePoints: Int,
        singleLine: Boolean,
    ): Boolean {
        var remaining = maxCodePoints - target.codePointCount(0, target.length)
        if (remaining <= 0) return false
        var changed = false
        var offset = 0
        while (offset < text.length && remaining > 0) {
            val codePoint = text.codePointAt(offset)
            offset += Character.charCount(codePoint)
            if (singleLine && (codePoint == '\n'.code || codePoint == '\r'.code)) continue
            target.appendCodePoint(codePoint)
            remaining -= 1
            changed = true
        }
        return changed
    }

    /** 在内容末尾追加单个换行符；内容已达 [PhraseLimits.MAX_CONTENT_LENGTH] 时不追加。 */
    private fun appendNewline(): Boolean {
        if (content.codePointCount(0, content.length) >= PhraseLimits.MAX_CONTENT_LENGTH) return false
        content.append('\n')
        return true
    }
}

/**
 * 浮层可展示的错误（只保存错误码，不保存用户文本/异常 message；由 UI 映射到字符串资源）。
 */
sealed interface PhraseAddError {
    /** 草稿校验失败（复用数据层 [PhraseError]）。 */
    data class Validation(val error: PhraseError) : PhraseAddError

    /** 目标加密分组未解锁（拒绝保存并提示先解锁）。 */
    data object GroupLocked : PhraseAddError

    /** 目标分组不存在（可能被其他页面删除）。 */
    data object GroupNotFound : PhraseAddError

    /** Fcitx 仍有未提交的拼音/预编辑文本（保存前需先完成或清空当前输入）。 */
    data object ComposingPending : PhraseAddError

    /** 仓库/加密写入失败（通用保存失败）。 */
    data object SaveFailed : PhraseAddError
}

/**
 * 保存前检查结果（纯 JVM，便于测试）：决定提示校验错误/要求解锁/交给仓库或 vault 写入。
 */
sealed interface PhraseAddSavePlan {
    /**
     * 可以保存。
     *
     * @property group 目标分组。
     * @property title 校验并 trim 后的标题。
     * @property content 校验后的原始内容。
     * @property encrypted 是否走加密管理器写入。
     */
    data class Ready(
        val group: PhraseGroup,
        val title: String,
        val content: String,
        val encrypted: Boolean,
    ) : PhraseAddSavePlan

    /** 草稿非法，提示对应字段错误。 */
    data class Invalid(val error: PhraseError) : PhraseAddSavePlan

    /** 目标加密分组未解锁，拒绝保存并提示。 */
    data class NeedsUnlock(val group: PhraseGroup) : PhraseAddSavePlan

    /** 目标分组不存在。 */
    data object GroupNotFound : PhraseAddSavePlan
}

/**
 * 新增常用语浮层的状态与输入路由（纯 JVM）。
 *
 * 生命周期：`open` 时清空草稿并按传入分组/当前选中组确定目标组；`close` 清空草稿与列表引用；
 * 保存中禁止继续输入/重复保存。所有草稿只存在本控制器与 [PhraseAddDraftModel] 的内存中，
 * 保存成功或关闭/锁定/生命周期清理时清空。
 */
class PhraseAddOverlayController {

    /** 当前草稿模型。 */
    val draft = PhraseAddDraftModel()

    /** 浮层是否打开。 */
    var isOpen: Boolean = false
        private set

    /** 可选择的既有分组（打开时由面板传入，不含明文条目）。 */
    var groups: List<PhraseGroup> = emptyList()
        private set

    /** 当前目标分组 id；打开时尽量沿用面板选中分组。 */
    var selectedGroupId: Long? = null
        private set

    /** 最近一次错误；编辑/切换分组/输入时清理。 */
    var error: PhraseAddError? = null
        private set

    /** 是否正在保存（禁止继续输入与重复保存）。 */
    var saving: Boolean = false
        private set

    /**
     * 打开浮层并重置状态。
     *
     * @param selectedGroupId 面板当前选中分组 id（可能不存在或为 null）。
     * @param groups 可选分组列表；为空时拒绝打开。
     * @return 成功打开返回 true；无分组返回 false。
     */
    fun open(selectedGroupId: Long?, groups: List<PhraseGroup>): Boolean {
        if (groups.isEmpty()) return false
        draft.clear()
        this.groups = groups
        this.selectedGroupId = selectedGroupId?.takeIf { id -> groups.any { it.id == id } }
            ?: groups.firstOrNull { !it.encrypted }?.id
            ?: groups.firstOrNull()?.id
        error = null
        saving = false
        isOpen = true
        return true
    }

    /** 关闭浮层并清空草稿/分组引用/错误/保存状态。 */
    fun close() {
        isOpen = false
        saving = false
        error = null
        selectedGroupId = null
        groups = emptyList()
        draft.clear()
    }

    /**
     * 切换聚焦字段；编辑动作会清理旧错误。
     *
     * @param field 目标字段。
     * @return 状态发生变化返回 true。
     */
    fun focus(field: PhraseAddField): Boolean {
        if (!isOpen || saving) return false
        val changed = draft.focus(field)
        if (changed) error = null
        return changed
    }

    /**
     * 追加 IME 提交文本到当前字段；保存中/关闭时忽略。
     *
     * @param text 提交文本。
     * @return 草稿变化或错误被清理返回 true。
     */
    fun appendText(text: String): Boolean {
        if (!isOpen || saving) return false
        val changed = draft.appendText(text)
        if (changed) error = null
        return changed
    }

    /**
     * 删除当前字段末尾一个码点；保存中/关闭时忽略。
     *
     * @return 草稿变化返回 true。
     */
    fun backspace(): Boolean {
        if (!isOpen || saving) return false
        val changed = draft.backspace()
        if (changed) error = null
        return changed
    }

    /**
     * 处理 Return：标题切到内容 / 内容插入换行；保存中/关闭时忽略。
     *
     * @return 状态变化返回 true。
     */
    fun returnKey(): Boolean {
        if (!isOpen || saving) return false
        val changed = draft.returnKey()
        if (changed) error = null
        return changed
    }

    /**
     * 选择目标分组；未知 id 或当前已选中时忽略，切换成功清理错误。
     *
     * @param groupId 目标分组 id。
     * @return 选择发生变化返回 true。
     */
    fun selectGroup(groupId: Long): Boolean {
        if (!isOpen || saving) return false
        if (groups.none { it.id == groupId } || selectedGroupId == groupId) return false
        selectedGroupId = groupId
        error = null
        return true
    }

    /**
     * 保存前检查：校验草稿、解析目标分组并判定加密组是否已解锁。
     *
     * @param unlockedGroupIds 当前已解锁的加密分组 id 集合（由调用方从 vault 管理器读取）。
     * @return 保存计划（见 [PhraseAddSavePlan]）。
     */
    fun prepareSave(unlockedGroupIds: Set<Long>): PhraseAddSavePlan {
        val group = groups.firstOrNull { it.id == selectedGroupId }
            ?: return PhraseAddSavePlan.GroupNotFound
        return when (val result = draft.validate()) {
            is PhraseDraftResult.Invalid -> PhraseAddSavePlan.Invalid(result.error)
            is PhraseDraftResult.Valid -> {
                if (group.encrypted && group.id !in unlockedGroupIds) {
                    PhraseAddSavePlan.NeedsUnlock(group)
                } else {
                    PhraseAddSavePlan.Ready(
                        group = group,
                        title = result.title,
                        content = result.content,
                        encrypted = group.encrypted,
                    )
                }
            }
        }
    }

    /** 记录当前展示的错误。 */
    fun setError(error: PhraseAddError) {
        this.error = error
    }

    /** 清除当前错误提示（不改变草稿/保存态；保存中不清理，避免覆盖保存结果）。 */
    fun clearError() {
        if (!saving) {
            this.error = null
        }
    }

    /**
     * 标记保存开始；关闭/保存中/重复调用返回 false。
     *
     * @return 成功进入保存态返回 true。
     */
    fun beginSave(): Boolean {
        if (!isOpen || saving) return false
        saving = true
        error = null
        return true
    }

    /** 保存成功结束保存态（随后调用方关闭浮层并清空草稿）。 */
    fun finishSave() {
        saving = false
    }

    /** 保存失败：结束保存态、保留草稿并展示错误，允许用户修改后重试。 */
    fun failSave(error: PhraseAddError) {
        saving = false
        this.error = error
    }
}
