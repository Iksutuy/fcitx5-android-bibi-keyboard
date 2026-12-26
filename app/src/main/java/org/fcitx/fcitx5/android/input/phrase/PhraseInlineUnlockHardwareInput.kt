/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.view.KeyEvent

/**
 * IME 服务与当前 [PhraseWindow] 之间的物理键盘路由桥（进程内、单一所有者）。
 *
 * 面板内解锁激活时，`FcitxInputMethodService.onKeyDown/onKeyUp` 在最前面调用 [dispatch]：
 * 返回 true 表示本事件由解锁页消费，服务直接返回 true，不调用 `forwardKeyEvent`、不写入 Fcitx
 * 引擎、不向 `InputConnection` 发送按键。`PhraseWindow` 在 `onAttached` 注册、`onDetached` 注销；
 * handler 仅在状态机非 Idle 时返回 true，其余时间返回 false 让原键盘/引擎路径继续工作。
 *
 * 线程：注册/派发都在 IME 主线程；内部用短锁保护 handler 引用，handler 在锁外执行，避免与
 * `PhraseWindow` 状态机/渲染互相阻塞或死锁。
 */
object PhraseInlineUnlockHardwareInput {

    /** 保护 [owner]/[handler] 的短锁。 */
    private val lock = Any()

    /** 注册所有者（仅允许当前窗口注销自己）。 */
    private var owner: Any? = null

    /** 当前物理按键处理器；返回 true 表示事件已被消费。 */
    private var handler: ((KeyEvent) -> Boolean)? = null

    /**
     * 注册当前面板窗口的物理按键处理器（后注册者覆盖先注册者）。
     *
     * @param owner 所有者标记（通常为 `PhraseWindow` 实例）。
     * @param handler 事件处理器；仅在内联解锁激活时返回 true。
     */
    fun register(owner: Any, handler: (KeyEvent) -> Boolean) {
        synchronized(lock) {
            this.owner = owner
            this.handler = handler
        }
    }

    /**
     * 注销指定所有者的处理器；只有当前所有者匹配时才清空，避免旧窗口误删新窗口处理器。
     *
     * @param owner 注册时的所有者标记。
     */
    fun unregister(owner: Any) {
        synchronized(lock) {
            if (this.owner === owner) {
                this.owner = null
                this.handler = null
            }
        }
    }

    /**
     * 将物理按键派发给当前处理器。
     *
     * @param event 物理按键事件。
     * @return true 表示事件被消费（不得转发给宿主/InputConnection）；false 表示无处理器或未激活。
     */
    fun dispatch(event: KeyEvent): Boolean {
        val currentHandler = synchronized(lock) { handler } ?: return false
        return currentHandler(event)
    }

    /**
     * 仅测试：清空注册状态。
     *
     * 生产代码不得调用。
     */
    internal fun clearForTest() {
        synchronized(lock) {
            owner = null
            handler = null
        }
    }
}
