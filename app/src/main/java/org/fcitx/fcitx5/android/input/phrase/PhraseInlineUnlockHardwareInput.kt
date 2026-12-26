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
 * 生命周期：`InputView` 卸载/替换、Service 销毁、新窗口挂载等路径不保证旧 `PhraseWindow.onDetached()`
 * 被调用，因此由 Service 级清理调用 [releaseActive] 无条件清空 handler/owner 并执行注册的释放回调
 * （取消解锁协程、清零密码缓冲、锁组等），不依赖单个窗口状态。
 *
 * 按键跟踪：首次 ACTION_DOWN 被消费后记录 keyCode；其长按 repeat 与 ACTION_UP 即使解锁状态
 * 已回到 Idle 或桥已被释放，也由 [PhraseInlineUnlockConsumedKeys] 直接消费并在 ACTION_UP 时
 * 移除，绝不转发给宿主应用（例如 Enter 提交成功后的 key-up）。
 *
 * 线程：注册/派发都在 IME 主线程；内部用短锁保护 handler/跟踪集合，handler 与释放回调在锁外
 * 执行，避免与 `PhraseWindow` 状态机/渲染互相阻塞或死锁。
 */
object PhraseInlineUnlockHardwareInput {

    /** 保护 [owner]/[handler]/[onRelease]/[consumedKeys] 的短锁。 */
    private val lock = Any()

    /** 注册所有者（仅允许当前窗口注销自己）。 */
    private var owner: Any? = null

    /** 当前物理按键处理器；返回 true 表示事件已被消费。 */
    private var handler: ((KeyEvent) -> Boolean)? = null

    /** 生命周期释放回调：清理解锁协程/密码缓冲/锁组等；不依赖窗口 `onDetached`。 */
    private var onRelease: (() -> Unit)? = null

    /** 已被消费、等待 ACTION_UP 的物理按键 keyCode 跟踪。 */
    private val consumedKeys = PhraseInlineUnlockConsumedKeys()

    /**
     * 注册当前面板窗口的物理按键处理器与生命周期释放回调（后注册者覆盖先注册者）。
     *
     * @param owner 所有者标记（通常为 `PhraseWindow` 实例）。
     * @param handler 事件处理器；仅在内联解锁激活时返回 true。
     * @param onRelease 由 [releaseActive] 调用的释放回调（取消解锁协程、清零密码缓冲并锁组）。
     */
    fun register(
        owner: Any,
        handler: (KeyEvent) -> Boolean,
        onRelease: (() -> Unit)? = null,
    ) {
        synchronized(lock) {
            this.owner = owner
            this.handler = handler
            this.onRelease = onRelease
        }
    }

    /**
     * 注销指定所有者的处理器；只有当前所有者匹配时才清空，避免旧窗口误删新窗口处理器。
     *
     * 已消费 keyCode 跟踪不清空：正常窗口切换/卸载后迟到的 key-up/repeat 仍需由 [dispatch] 消费。
     *
     * @param owner 注册时的所有者标记。
     */
    fun unregister(owner: Any) {
        synchronized(lock) {
            if (this.owner === owner) {
                this.owner = null
                this.handler = null
                this.onRelease = null
            }
        }
    }

    /**
     * 将物理按键派发给当前处理器。
     *
     * 顺序：
     * 1. 若 keyCode 已被消费且尚未收到 ACTION_UP，直接消费（长按 repeat / 迟到 key-up），
     *    即使当前状态为 Idle 或 handler 已释放；
     * 2. 否则交给当前 handler；若 handler 返回 true，记录/结束该 keyCode 的消费跟踪。
     *
     * @param event 物理按键事件。
     * @return true 表示事件被消费（不得转发给宿主/InputConnection）；false 表示无处理器/未激活。
     */
    fun dispatch(event: KeyEvent): Boolean {
        val isActionUp = event.action == KeyEvent.ACTION_UP
        val alreadyTracked = synchronized(lock) {
            consumedKeys.consumeIfTracked(event.keyCode, isActionUp)
        }
        if (alreadyTracked) return true
        val currentHandler = synchronized(lock) { handler } ?: return false
        val handled = currentHandler(event)
        if (handled) {
            synchronized(lock) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    consumedKeys.recordDown(event.keyCode)
                } else if (isActionUp) {
                    consumedKeys.consumeIfTracked(event.keyCode, isActionUp = true)
                }
            }
        }
        return handled
    }

    /**
     * 视图/服务生命周期清理：无条件清空当前 handler/owner 并调用释放回调。
     *
     * 由 `FcitxInputMethodService` 在 `InputView.onDetachedFromWindow`、`replaceInputView`、
     * `onDestroy` 以及新 `PhraseWindow.onAttached` 时调用；不依赖旧窗口的 `onDetached`。
     * 保留已消费 keyCode 跟踪，使清理后迟到的 key-up/repeat 仍被 [dispatch] 消费。
     */
    fun releaseActive() {
        val release = synchronized(lock) {
            val callback = onRelease
            owner = null
            handler = null
            onRelease = null
            callback
        }
        release?.invoke()
    }

    /**
     * 仅测试：清空注册与 keyCode 跟踪状态。
     *
     * 生产代码不得调用。
     */
    internal fun clearForTest() {
        synchronized(lock) {
            owner = null
            handler = null
            onRelease = null
            consumedKeys.clear()
        }
    }
}
