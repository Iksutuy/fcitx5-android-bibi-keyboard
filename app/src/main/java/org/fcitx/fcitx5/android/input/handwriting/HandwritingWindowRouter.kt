/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

/** 路由事件类别。 */
enum class HandwritingRouteEvent {
    /** `onStartInput`/`onStartInputView` 新会话或重启。 */
    StartInput,

    /** IME 窗口隐藏/失焦隐藏。 */
    WindowHidden,

    /** `onFinishInput` 结束输入会话。 */
    FinishInput,

    /** 用户在更多菜单/窗口按钮切换手写开关。 */
    Toggle,
}

/** 当前 IME 窗口类别（路由输入）。 */
enum class HandwritingWindowKind {
    /** 当前没有窗口或无法识别。 */
    None,

    /** 普通键盘窗口。 */
    Keyboard,

    /** 当前已挂载手写窗口。 */
    Handwriting,

    /** 其他窗口（更多菜单、常用语、剪贴板等）。 */
    Other,
}

/** 路由输出。 */
sealed interface HandwritingWindowRoute {
    /**
     * 进入手写窗口。
     *
     * @property replace true 表示需要新建窗口（当前不是手写或属于旧输入会话）；false 表示复用
     *   当前同一会话的手写窗口（仅确保会话存在）。
     */
    data class ShowHandwriting(val replace: Boolean) : HandwritingWindowRoute

    /** 切回键盘窗口（清理手写状态）。 */
    data object ShowKeyboard : HandwritingWindowRoute

    /** 仅清理手写状态/窗口（窗口隐藏/输入结束，不主动切换窗口）。 */
    data object Clear : HandwritingWindowRoute
}

/**
 * 路由输入快照（纯 JVM）。
 *
 * @property enabled 持久化的手写开关。
 * @property editorInfoKnown 是否存在新鲜 `currentInputEditorInfo`；false 表示未知，fail-closed。
 * @property sensitive 隐私策略判定是否敏感。
 * @property inputSessionToken 当前输入会话 id；null 表示无会话，fail-closed。
 * @property currentWindow 当前窗口类别。
 * @property activeHandwritingSessionToken 当前手写窗口捕获的会话 token。
 * @property physicalKeyboard 是否物理键盘模式。
 * @property phraseOverlayActive 常用语浮层是否激活（激活时拒绝打开手写）。
 */
data class HandwritingRouteRequest(
    val enabled: Boolean,
    val editorInfoKnown: Boolean,
    val sensitive: Boolean,
    val inputSessionToken: Long?,
    val currentWindow: HandwritingWindowKind,
    val activeHandwritingSessionToken: Long?,
    val physicalKeyboard: Boolean,
    val phraseOverlayActive: Boolean,
)

/**
 * 手写窗口纯逻辑路由（无 Android 依赖）。
 *
 * 规则：
 * - `WindowHidden`/`FinishInput` → [HandwritingWindowRoute.Clear]；
 * - `StartInput`/`Toggle` 时，只有同时满足 `enabled`、新鲜 EditorInfo、会话 token 非空、
 *   非敏感、非物理键盘、无常用语浮层才进入手写；否则强制键盘（fail-closed）；
 * - 已挂载同会话手写窗口时复用（`replace=false`），否则要求新建窗口（`replace=true`）。
 */
class HandwritingWindowRouter {
    /**
     * 根据事件与请求计算路由动作。
     *
     * @param event 路由事件。
     * @param request 路由输入快照。
     * @return 路由输出。
     */
    fun route(event: HandwritingRouteEvent, request: HandwritingRouteRequest): HandwritingWindowRoute {
        return when (event) {
            HandwritingRouteEvent.WindowHidden,
            HandwritingRouteEvent.FinishInput -> HandwritingWindowRoute.Clear
            HandwritingRouteEvent.StartInput,
            HandwritingRouteEvent.Toggle -> {
                val eligible = request.enabled &&
                    request.editorInfoKnown &&
                    request.inputSessionToken != null &&
                    !request.sensitive &&
                    !request.physicalKeyboard &&
                    !request.phraseOverlayActive
                if (!eligible) {
                    HandwritingWindowRoute.ShowKeyboard
                } else {
                    val sameSession = request.currentWindow == HandwritingWindowKind.Handwriting &&
                        request.activeHandwritingSessionToken == request.inputSessionToken
                    HandwritingWindowRoute.ShowHandwriting(replace = !sameSession)
                }
            }
        }
    }
}
