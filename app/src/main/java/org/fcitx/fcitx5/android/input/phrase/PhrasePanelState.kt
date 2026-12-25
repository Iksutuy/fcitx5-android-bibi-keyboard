/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup

/**
 * 常用语面板错误类别。
 *
 * 只描述可安全展示给用户的错误类别，不携带异常消息，避免把条目内容、标题、密文或密钥
 * 等敏感信息带进 UI/日志。
 */
enum class PhrasePanelError {
    /** 读取分组或条目失败（存储层错误、分组不存在等）。 */
    LoadFailed,

    /** 加密条目解密失败（fail-closed），需要重新解锁分组。 */
    DecryptFailed,
}

/**
 * 常用语面板主体的显示状态。
 *
 * 由 [PhrasePanelReducer] 根据分组、选中项、条目、加密会话锁定状态与错误推导；
 * UI 只负责把状态映射到列表/空/锁定/错误四种视图，不在点击回调里做状态判断。
 */
sealed class PhrasePanelState {
    /** 没有分组，或当前分组没有任何可展示条目。 */
    data object Empty : PhrasePanelState()

    /** 当前选中的是未解锁的加密分组；不得展示任何条目。 */
    data object Locked : PhrasePanelState()

    /** 当前分组有可展示条目（普通组明文，或已解锁加密组的解密结果）。 */
    data class Content(val entries: List<PhraseEntry>) : PhrasePanelState()

    /** 加载或解密失败；UI 根据 [error] 显示对应的说明文案。 */
    data class Error(val error: PhrasePanelError) : PhrasePanelState()
}

/**
 * 常用语面板 reducer 的完整输入。
 *
 * @property groups 当前分组列表（普通组在前、固定加密组在后）。
 * @property selectedGroupId 用户选中的分组 id；为 null 或已不存在时由 reducer 回退到第一组。
 * @property entries 当前已加载的条目（普通组明文或已解锁加密组的解密结果）；仅属于当前分组的条目会被采用。
 * @property vaultLocked 当前选中的加密分组是否处于锁定（未解锁/已过期）状态；普通组忽略该字段。
 * @property error 当前错误类别；非空时优先于其他状态显示。
 */
data class PhrasePanelInput(
    val groups: List<PhraseGroup>,
    val selectedGroupId: Long?,
    val entries: List<PhraseEntry>,
    val vaultLocked: Boolean,
    val error: PhrasePanelError?,
)

/**
 * 常用语面板 reducer 的输出快照。
 *
 * @property groups 原样透传的分组列表，供分组 tab 渲染。
 * @property selectedGroup 解析后的选中分组（保证属于 [groups]）；无分组时为 null。
 * @property state 由 [selectedGroup]、条目、锁定状态与错误推导出的面板主体状态。
 */
data class PhrasePanelSnapshot(
    val groups: List<PhraseGroup>,
    val selectedGroup: PhraseGroup?,
    val state: PhrasePanelState,
)
