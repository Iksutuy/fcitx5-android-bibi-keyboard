/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 面板内安全键盘的字符页模式（仅本地视图使用，不接入系统输入法）。
 */
enum class PhraseUnlockKeyboardMode {
    /** 字母页（配合 Shift 输入大小写 A–Z）。 */
    Letters,

    /** 数字与常用符号页（默认页）。 */
    Digits,

    /** 其余符号页。 */
    Symbols,
}

/**
 * 面板内安全键盘的按键模型。
 *
 * 纯数据类，不引用 Android 视图；[Glyph] 同时保存普通与 Shift 输出，便于 JVM 测试验证
 * 可输入字符覆盖全部可打印 ASCII（不含空白）。
 */
sealed interface PhraseUnlockKey {
    /**
     * 字符键。
     *
     * @property normal 未按 Shift 时的字符。
     * @property shifted 按 Shift 时的字符（非字母与 [normal] 相同）。
     */
    data class Glyph(val normal: Char, val shifted: Char = normal) : PhraseUnlockKey {
        /**
         * 按当前 Shift 状态取实际输出字符。
         *
         * @param shifted 是否处于 Shift 状态。
         */
        fun output(shifted: Boolean): Char = if (shifted) this.shifted else normal
    }

    /** 大小写切换键。 */
    data object Shift : PhraseUnlockKey

    /** 退格键。 */
    data object Backspace : PhraseUnlockKey

    /**
     * 切换字符页。
     *
     * @property mode 目标页。
     */
    data class SwitchMode(val mode: PhraseUnlockKeyboardMode) : PhraseUnlockKey

    /** 取消并退出面板内解锁。 */
    data object Cancel : PhraseUnlockKey

    /** 确认提交（文案由调用方按模式设置）。 */
    data object Confirm : PhraseUnlockKey
}

/**
 * 面板内安全键盘布局（纯 JVM）。
 *
 * 三页覆盖全部 94 个可打印非空白 ASCII 字符：字母页通过 Shift 覆盖大小写 A–Z，数字页与
 * 符号页覆盖 0–9 与全部 32 个 ASCII 标点。默认页为数字页（见 [DEFAULT_MODE]），进入解锁
 * 界面与重置后直接显示数字页，仍可通过切页键进入字母页或符号页。每页都含退格、取消、确认
 * 与切页键，避免用户陷入无法退格/取消的状态；不产生空白、控制字符或非 ASCII 字符。
 */
object PhraseUnlockKeyboardLayout {

    /**
     * 默认字符页：进入解锁界面与 reset() 后展示的页面。
     *
     * 密码界面用户要求默认数字页；字母页与符号页仍可通过切页键进入。
     */
    val DEFAULT_MODE: PhraseUnlockKeyboardMode = PhraseUnlockKeyboardMode.Digits

    /** 生成字符键列表；提供 [shifted] 时为每个字符建立 Shift 映射。 */
    private fun glyphs(normal: String, shifted: String? = null): List<PhraseUnlockKey.Glyph> =
        normal.mapIndexed { index, char ->
            val upper = shifted?.getOrNull(index) ?: char
            PhraseUnlockKey.Glyph(char, upper)
        }

    /**
     * 返回指定页的按键行（从上到下）。
     *
     * @param mode 字符页。
     * @return 每行按键列表；行内按键从左到右。
     */
    fun rows(mode: PhraseUnlockKeyboardMode): List<List<PhraseUnlockKey>> =
        when (mode) {
            PhraseUnlockKeyboardMode.Letters -> listOf(
                glyphs("qwertyuiop", "QWERTYUIOP"),
                glyphs("asdfghjkl", "ASDFGHJKL"),
                buildList {
                    add(PhraseUnlockKey.Shift)
                    addAll(glyphs("zxcvbnm", "ZXCVBNM"))
                    add(PhraseUnlockKey.Backspace)
                },
                listOf(
                    PhraseUnlockKey.SwitchMode(PhraseUnlockKeyboardMode.Digits),
                    PhraseUnlockKey.SwitchMode(PhraseUnlockKeyboardMode.Symbols),
                    PhraseUnlockKey.Cancel,
                    PhraseUnlockKey.Confirm,
                ),
            )

            PhraseUnlockKeyboardMode.Digits -> listOf(
                glyphs("1234567890"),
                glyphs("-/:;()\$&@\""),
                buildList {
                    addAll(glyphs(".,?!'"))
                    add(PhraseUnlockKey.Backspace)
                },
                listOf(
                    PhraseUnlockKey.SwitchMode(PhraseUnlockKeyboardMode.Letters),
                    PhraseUnlockKey.SwitchMode(PhraseUnlockKeyboardMode.Symbols),
                    PhraseUnlockKey.Cancel,
                    PhraseUnlockKey.Confirm,
                ),
            )

            PhraseUnlockKeyboardMode.Symbols -> listOf(
                glyphs("#%*+<=>[]"),
                buildList {
                    addAll(glyphs("\\^_`{|}~"))
                    add(PhraseUnlockKey.Backspace)
                },
                listOf(
                    PhraseUnlockKey.SwitchMode(PhraseUnlockKeyboardMode.Letters),
                    PhraseUnlockKey.SwitchMode(PhraseUnlockKeyboardMode.Digits),
                    PhraseUnlockKey.Cancel,
                    PhraseUnlockKey.Confirm,
                ),
            )
        }

    /**
     * 返回指定页按键行数，供自适应高度/字号计算使用。
     *
     * 字母页与数字页为 4 行，符号页为 3 行；默认/最大行数（4）与
     * [PhraseUnlockKeyboardSizing.ROW_COUNT] 一致，调用方必须按当前页传入实际行数。
     *
     * @param mode 字符页。
     * @return 该页实际行数。
     */
    fun rowCount(mode: PhraseUnlockKeyboardMode): Int = rows(mode).size

    /**
     * 汇总键盘可输入的全部字符（字母含 Shift 大写字形）。
     *
     * @return 字符集合；应等于可打印非空白 ASCII 集合（94 个字符）。
     */
    fun typeableChars(): Set<Char> = buildSet {
        rows(PhraseUnlockKeyboardMode.Letters)
            .flatten()
            .filterIsInstance<PhraseUnlockKey.Glyph>()
            .forEach {
                add(it.normal)
                add(it.shifted)
            }
        rows(PhraseUnlockKeyboardMode.Digits)
            .flatten()
            .filterIsInstance<PhraseUnlockKey.Glyph>()
            .forEach { add(it.normal) }
        rows(PhraseUnlockKeyboardMode.Symbols)
            .flatten()
            .filterIsInstance<PhraseUnlockKey.Glyph>()
            .forEach { add(it.normal) }
    }
}
