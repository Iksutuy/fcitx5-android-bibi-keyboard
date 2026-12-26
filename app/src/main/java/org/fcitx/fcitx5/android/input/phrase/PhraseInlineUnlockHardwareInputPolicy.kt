/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 物理键盘按键在面板内解锁页中的语义动作（纯数据，JVM 可测）。
 */
sealed interface PhraseInlineHardwareAction {
    /**
     * 输入一个可打印非空白 ASCII 字符。
     *
     * @property char 输入字符。
     */
    data class Input(val char: Char) : PhraseInlineHardwareAction

    /** 退格。 */
    data object Backspace : PhraseInlineHardwareAction

    /** 确认/提交（Enter）。 */
    data object Submit : PhraseInlineHardwareAction

    /** 仅消费、不产生动作（修饰键/非 ASCII/空白/重复/按键抬起等）。 */
    data object Consume : PhraseInlineHardwareAction
}

/**
 * 面板内解锁物理键盘路由策略（纯 JVM，无 Android 依赖）。
 *
 * 内联解锁激活期间，IME 服务会把所有物理按键先交给解锁页处理并消费，绝不转发到宿主应用/
 * 输入连接。仅当按键为首次 ACTION_DOWN（`repeatCount == 0`）且面板内密码输入可用时：
 * - 退格键 → [PhraseInlineHardwareAction.Backspace]；
 * - 回车键 → [PhraseInlineHardwareAction.Submit]；
 * - 可打印非空白 ASCII（0x21..0x7E，含 Shift 后的大写/符号）→ [PhraseInlineHardwareAction.Input]；
 * - 其余（空白、非 ASCII、修饰键、仅指纹/Opening/Failed 状态）→ 消费但不动作。
 *
 * 长按 repeat 与 key-up 由 [PhraseInlineUnlockHardwareInput] 通过已消费 keyCode 跟踪直接消费，
 * 不进入本策略（避免 Enter 提交后状态回到 Idle 时把 key-up/repeat 转发给宿主应用，也避免长按
 * 重复输入/重复提交）。物理键盘仅支持可打印非空白 ASCII（不支持任意 Unicode）；非 ASCII 密码
 * 需使用“完整解锁页”出口或指纹。
 */
object PhraseInlineUnlockHardwareInputPolicy {

    /** 可打印非空白 ASCII 下限（'!'）。 */
    private const val PRINTABLE_ASCII_MIN = 0x21

    /** 可打印非空白 ASCII 上限（'~'）。 */
    private const val PRINTABLE_ASCII_MAX = 0x7E

    /**
     * 解析一次物理按键事件为解锁页动作。
     *
     * @param isActionDown 是否为首次 ACTION_DOWN；长按 repeat 与抬起事件由桥按已消费 keyCode 消费。
     * @param isBackspaceKey 是否为 DEL/FORWARD_DEL 键。
     * @param isSubmitKey 是否为 ENTER/NUMPAD_ENTER 键。
     * @param unicodeChar 按键产生的 Unicode 码点（已含 Shift 等修饰；无字符为 0）。
     * @param passwordEntryEnabled 当前状态是否允许面板内密码输入（仅指纹/Opening/Failed 为 false）。
     * @return 语义动作；任何情况下按键都应被 IME 服务消费。
     */
    fun resolve(
        isActionDown: Boolean,
        isBackspaceKey: Boolean,
        isSubmitKey: Boolean,
        unicodeChar: Int,
        passwordEntryEnabled: Boolean,
    ): PhraseInlineHardwareAction {
        if (!isActionDown || !passwordEntryEnabled) return PhraseInlineHardwareAction.Consume
        if (isBackspaceKey) return PhraseInlineHardwareAction.Backspace
        if (isSubmitKey) return PhraseInlineHardwareAction.Submit
        if (unicodeChar in PRINTABLE_ASCII_MIN..PRINTABLE_ASCII_MAX) {
            return PhraseInlineHardwareAction.Input(unicodeChar.toChar())
        }
        return PhraseInlineHardwareAction.Consume
    }
}

/**
 * 记录已被内联解锁消费的物理按键 keyCode（纯 JVM、非线程安全，由按键桥在锁内调用）。
 *
 * 目的：首次 ACTION_DOWN 被消费后，同一按键的长按 repeat 与最终 ACTION_UP 可能发生在解锁状态
 * 已回到 Idle 之后（例如 Enter 提交成功/取消/超时/InputView 替换）；若仅按当前状态判断，这些
 * follow-up 事件会被转发给宿主应用/InputConnection。本跟踪器按 keyCode 消费直至 ACTION_UP。
 */
internal class PhraseInlineUnlockConsumedKeys {

    /** 当前已消费、尚未收到 ACTION_UP 的 keyCode 集合。 */
    private val keyCodes = mutableSetOf<Int>()

    /**
     * 若 `keyCode` 已被消费记录覆盖，则消费本次 follow-up 事件；ACTION_UP 时移除记录。
     *
     * @param keyCode KeyEvent.keyCode。
     * @param isActionUp 是否为 ACTION_UP（true 时结束该按键的跟踪）。
     * @return true 表示事件属于已消费按键（长按 repeat 或抬起），必须直接消费且不再路由。
     */
    fun consumeIfTracked(keyCode: Int, isActionUp: Boolean): Boolean {
        if (keyCode !in keyCodes) return false
        if (isActionUp) keyCodes.remove(keyCode)
        return true
    }

    /**
     * 记录一次已被解锁页消费的 ACTION_DOWN（首次或 repeat 均幂等）。
     *
     * @param keyCode KeyEvent.keyCode。
     */
    fun recordDown(keyCode: Int) {
        keyCodes.add(keyCode)
    }

    /** 当前跟踪的 keyCode 数量（测试断言用）。 */
    fun trackedCount(): Int = keyCodes.size

    /** 清空全部跟踪（仅测试）。 */
    fun clear() {
        keyCodes.clear()
    }
}
