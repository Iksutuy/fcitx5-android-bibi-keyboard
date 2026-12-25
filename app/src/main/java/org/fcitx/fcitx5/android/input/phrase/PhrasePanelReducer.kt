/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 常用语面板的纯逻辑 reducer（无 Android/协程依赖，JVM 可直接测试）。
 *
 * 负责三件事：
 * 1. 解析当前选中分组：选中 id 不存在或为 null 时回退到第一组；无分组时为 null；
 * 2. 按优先级推导面板状态：错误 > 无分组 > 加密组锁定 > 空条目 > 内容；
 * 3. 过滤不属于当前分组的条目，避免切换分组或锁定瞬间把旧分组/旧明文带入新状态。
 *
 * 本对象只包含纯函数，无状态、线程安全，可在任意线程调用；UI 更新仍需在数据所属线程
 * （Android 主线程）执行。
 */
object PhrasePanelReducer {

    /**
     * 将面板输入归约为可渲染快照。
     *
     * 状态优先级：
     * - [PhrasePanelInput.error] 非空：`Error`（即使在锁定组或无分组时也优先显示错误）；
     * - 无分组：`Empty`；
     * - 选中的是加密分组且 [PhrasePanelInput.vaultLocked] 为 true：`Locked`，不展示任何条目；
     * - 过滤出 `groupId == selectedGroup.id` 的条目后为空：`Empty`；
     * - 否则：`Content`。
     *
     * @param input 分组、选中 id、已加载条目、加密会话锁定状态与错误类别。
     * @return 包含解析后选中分组与面板状态的快照；不会修改 [input]。
     */
    fun reduce(input: PhrasePanelInput): PhrasePanelSnapshot {
        val selectedGroup = input.groups.firstOrNull { it.id == input.selectedGroupId }
            ?: input.groups.firstOrNull()
        val error = input.error
        val state: PhrasePanelState = if (error != null) {
            PhrasePanelState.Error(error)
        } else if (selectedGroup == null) {
            PhrasePanelState.Empty
        } else if (selectedGroup.encrypted && input.vaultLocked) {
            PhrasePanelState.Locked
        } else {
            val groupEntries = input.entries.filter { it.groupId == selectedGroup.id }
            if (groupEntries.isEmpty()) {
                PhrasePanelState.Empty
            } else {
                PhrasePanelState.Content(groupEntries)
            }
        }
        return PhrasePanelSnapshot(
            groups = input.groups,
            selectedGroup = selectedGroup,
            state = state,
        )
    }
}
