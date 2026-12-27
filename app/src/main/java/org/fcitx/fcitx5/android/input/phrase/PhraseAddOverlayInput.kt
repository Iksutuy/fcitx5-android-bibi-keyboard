/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * Fcitx 输入事件 → 新增常用语浮层的进程内接收器桥（单一所有者，纯 JVM 可测）。
 *
 * 浮层打开时由 `InputView` 注册当前接收器；`FcitxInputMethodService.handleFcitxEvent` 在正常
 * `commitText`/按键转发**之前**调用 [consumeCommitText]/[consumeBackspace]/[consumeReturn]：
 * 返回 true 表示事件已被浮层消费，服务必须直接返回，绝不向宿主 `InputConnection` 提交/删除/
 * 发送按键。返回 false 只在未注册时出现，此时走原输入路径。
 *
 * 关闭期：`beginClosing` 后仍消费事件但丢弃内容（吞掉 Fcitx `reset()` 可能补发的 preedit 提交），
 * 直到统一关闭流程在 reset 完成 + 宽限期后调用 `unregister`；生命周期清理（InputView 卸载/替换、
 * 服务销毁、锁屏/锁定、窗口切换、键盘隐藏/失焦）同样走该流程，不直接清空桥。
 * [releaseActive] 仅作为无所有者的兜底/测试清理，生产生命周期不得绕过 reset 直接调用。
 *
 * 线程：注册/派发都在 IME 主线程；内部短锁保护字段，绝不在持锁时调用接收器。
 */
object PhraseAddOverlayInput {

    /** 浮层输入接收器：只接收已净化的文本/退格/回车意图，不接触 Android 视图或宿主连接。 */
    interface Receiver {
        /**
         * 收到 Fcitx 提交的文本（含拼音候选选中的 committed text、emoji、多行）。
         *
         * @param text 提交文本。
         */
        fun onCommitText(text: String)

        /** 收到未被 Fcitx 组合态消费的退格键。 */
        fun onBackspace()

        /** 收到未被 Fcitx 组合态消费的 Return 键。 */
        fun onReturn()
    }

    /** 保护 [owner]/[receiver]/[closing] 的短锁。 */
    private val lock = Any()

    /** 当前注册所有者（仅允许当前所有者注销自己）。 */
    private var owner: Any? = null

    /** 当前浮层接收器；为 null 表示未激活。 */
    private var receiver: Receiver? = null

    /** 关闭期标记：仍消费事件但不再转发给接收器。 */
    private var closing: Boolean = false

    /**
     * 注册当前浮层接收器（后注册者覆盖先注册者）。
     *
     * @param owner 所有者标记（通常为 `InputView`）。
     * @param receiver 浮层接收器。
     */
    fun register(owner: Any, receiver: Receiver) {
        synchronized(lock) {
            this.owner = owner
            this.receiver = receiver
            closing = false
        }
    }

    /**
     * 注销指定所有者的接收器；只有当前所有者匹配时才清空，避免旧视图误删新视图接收器。
     *
     * @param owner 注册时的所有者标记。
     */
    fun unregister(owner: Any) {
        synchronized(lock) {
            if (this.owner !== owner) return
            this.owner = null
            this.receiver = null
            closing = false
        }
    }

    /** 兜底/测试清理：无条件清空当前接收器与关闭标记，不依赖某个所有者；生产退出路径应先完成 reset。 */
    fun releaseActive() {
        synchronized(lock) {
            owner = null
            receiver = null
            closing = false
        }
    }

    /** 进入关闭期：继续消费事件但丢弃内容，直至 [unregister]/[releaseActive]。 */
    fun beginClosing() {
        synchronized(lock) {
            if (receiver != null) closing = true
        }
    }

    /** 当前是否有浮层接收器（关闭期仍为 true，确保事件被消费而不是漏给宿主）。 */
    fun isActive(): Boolean = synchronized(lock) { receiver != null }

    /** 是否处于关闭期（仅测试/诊断使用）。 */
    fun isClosing(): Boolean = synchronized(lock) { receiver != null && closing }

    /**
     * 消费一条提交文本。
     *
     * @param text 提交文本。
     * @return true 表示浮层激活并已消费（关闭期丢弃）；false 表示未激活，应走原路径。
     */
    fun consumeCommitText(text: String): Boolean = dispatch { it.onCommitText(text) }

    /**
     * 消费一次退格。
     *
     * @return true 表示已消费；false 表示未激活。
     */
    fun consumeBackspace(): Boolean = dispatch { it.onBackspace() }

    /**
     * 消费一次 Return。
     *
     * @return true 表示已消费；false 表示未激活。
     */
    fun consumeReturn(): Boolean = dispatch { it.onReturn() }

    /** 派发事件到接收器；不持锁调用，关闭期直接消费并丢弃。 */
    private fun dispatch(action: (Receiver) -> Unit): Boolean {
        var active: Receiver? = null
        var discard = false
        synchronized(lock) {
            active = receiver
            discard = closing
        }
        val current = active ?: return false
        if (!discard) action(current)
        return true
    }

    /**
     * 仅测试：清空注册与关闭状态。
     *
     * 生产代码不得调用。
     */
    internal fun clearForTest() {
        synchronized(lock) {
            owner = null
            receiver = null
            closing = false
        }
    }
}
