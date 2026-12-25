/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * IME 输入会话目标跟踪器（纯内存、线程安全）。
 *
 * 服务在 `onStartInput` 时调用 [onStartInput]，在 `onStartInputView` 中 EditorInfo 发生变化时调用
 * [onEditorInfoUpdated]，在 `InputConnection` 实例变化时调用 [onConnectionChanged]，在
 * `onFinishInput`/`onUnbindInput` 时调用 [onFinishInput]。每次新输入会话、字段/包名变化或连接
 * 变化都会递增 `inputSessionId`，生成新的 [PhraseTarget]；不会保存任何明文、标题或内容。
 *
 * 线程安全：所有读写都在同一短锁内完成；调用方仍应主要在 IME 主线程调用。本类不依赖 Android
 * 运行时，可在纯 JVM 测试中直接验证。
 *
 * @property nextSessionId 下一个会话 id（仅在本类内部使用）。
 * @property current 当前输入目标；无输入会话时为 null。
 */
class InputSessionTracker {

    /** 保护 [nextSessionId] 与 [current] 的短锁。 */
    private val lock = Any()

    /** 递增的会话 id 计数器；从 1 开始。 */
    private var nextSessionId: Long = 0L

    /** 当前输入目标；未开始输入或已 finish 时为 null。 */
    private var current: PhraseTarget? = null

    /**
     * 读取当前输入目标。
     *
     * @return 当前目标；未开始输入/已 finish 时为 null。
     */
    fun current(): PhraseTarget? = synchronized(lock) { current }

    /**
     * 记录一次新的 `onStartInput`；总是递增 `inputSessionId`。
     *
     * @param packageName 宿主包名；未知时传空串。
     * @param editorKey 当前 `EditorInfo` 字段指纹。
     * @param connectionToken 当前 `InputConnection` 实例身份；无连接传 0。
     * @param isOwnApp 宿主是否为本应用。
     * @return 新生成的输入目标。
     */
    fun onStartInput(
        packageName: String,
        editorKey: PhraseEditorKey,
        connectionToken: Long,
        isOwnApp: Boolean,
    ): PhraseTarget {
        synchronized(lock) {
            nextSessionId += 1L
            val target = PhraseTarget(
                packageName = packageName,
                editorKey = editorKey,
                connectionToken = connectionToken,
                inputSessionId = nextSessionId,
                isOwnApp = isOwnApp,
            )
            current = target
            return target
        }
    }

    /**
     * 在 `onStartInputView` 观察到 EditorInfo 时更新目标；只有字段/包名/连接/自身应用标记变化时
     * 才生成新会话并递增 `inputSessionId`。
     *
     * @param packageName 宿主包名。
     * @param editorKey 当前 `EditorInfo` 字段指纹。
     * @param connectionToken 当前 `InputConnection` 实例身份。
     * @param isOwnApp 宿主是否为本应用。
     * @return 发生变化时返回新目标；完全一致时返回 null（调用方无需重复处理）。
     */
    fun onEditorInfoUpdated(
        packageName: String,
        editorKey: PhraseEditorKey,
        connectionToken: Long,
        isOwnApp: Boolean,
    ): PhraseTarget? {
        synchronized(lock) {
            val existing = current
            if (existing != null &&
                existing.packageName == packageName &&
                existing.editorKey == editorKey &&
                existing.connectionToken == connectionToken &&
                existing.isOwnApp == isOwnApp
            ) {
                return null
            }
            nextSessionId += 1L
            val target = PhraseTarget(
                packageName = packageName,
                editorKey = editorKey,
                connectionToken = connectionToken,
                inputSessionId = nextSessionId,
                isOwnApp = isOwnApp,
            )
            current = target
            return target
        }
    }

    /**
     * 记录同一输入会话内 `InputConnection` 实例变化（token 改变）；token 相同则无操作。
     *
     * @param connectionToken 当前连接身份；0 表示连接丢失。
     * @return token 变化时返回带新 token/新 sessionId 的目标；无当前目标或 token 未变时返回 null。
     */
    fun onConnectionChanged(connectionToken: Long): PhraseTarget? {
        synchronized(lock) {
            val existing = current ?: return null
            if (existing.connectionToken == connectionToken) return null
            nextSessionId += 1L
            val target = existing.copy(
                connectionToken = connectionToken,
                inputSessionId = nextSessionId,
            )
            current = target
            return target
        }
    }

    /**
     * 清空当前输入目标（`onFinishInput`/`onUnbindInput`/服务销毁）。
     *
     * 下次 [onStartInput] 会继续递增 `inputSessionId`；不会保留旧目标或连接身份。
     */
    fun onFinishInput() {
        synchronized(lock) {
            current = null
        }
    }
}
