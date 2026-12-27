/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 常用语内容预览的纯函数（不依赖 Android/Room，不持久化、不记录明文）。
 *
 * 展示策略：
 * - 普通分组折叠态：合并换行/Tab 为单行，最多保留 [PLAIN_MAX_CODE_POINTS] 个 Unicode 码点，
 *   超出时追加省略号；配合 `TextView` 的单行 `ellipsize=END` 显示；
 * - 加密分组折叠态：只显示前 [SECRET_VISIBLE_CODE_POINTS] 个 Unicode 码点 + 省略号；若内容
 *   不超过 [SECRET_VISIBLE_CODE_POINTS] 个码点则整体显示 [SECRET_MASK]，绝不完整显示；
 * - 长按展开态：由 `PhraseWindow` 在用户明确长按并确认解锁会话后，直接展示完整标题/内容
 *   （[expanded] 原样返回），折叠态不会泄露完整内容。
 *
 * 所有截断按 Unicode 码点进行，不拆开 emoji/生僻字的代理对。
 */
object PhraseContentPreview {

    /** 普通分组单行预览最多保留的 Unicode 码点数（避免 8192 字符长内容整段交给 TextView）。 */
    const val PLAIN_MAX_CODE_POINTS: Int = 128

    /** 加密分组折叠态最多可见的 Unicode 码点数（只展示前缀）。 */
    const val SECRET_VISIBLE_CODE_POINTS: Int = 2

    /** 加密分组内容过短（不超过 [SECRET_VISIBLE_CODE_POINTS] 个码点）时的全遮罩。 */
    const val SECRET_MASK: String = "••••"

    /** 省略号（单字符，U+2026）。 */
    const val ELLIPSIS: String = "…"

    /**
     * 生成折叠态预览文本。
     *
     * @param content 原始内容（可能包含换行）。
     * @param encrypted 是否属于加密分组；true 时启用前缀遮罩。
     * @return 单行折叠预览；普通空内容返回空串，加密空内容返回 [SECRET_MASK]。
     */
    fun collapsed(content: String, encrypted: Boolean): String {
        val singleLine = toSingleLine(content)
        if (encrypted) {
            val codePoints = singleLine.codePointCount(0, singleLine.length)
            if (codePoints <= SECRET_VISIBLE_CODE_POINTS) return SECRET_MASK
            return codePointPrefix(singleLine, SECRET_VISIBLE_CODE_POINTS) + ELLIPSIS
        }
        if (singleLine.isEmpty()) return ""
        val codePoints = singleLine.codePointCount(0, singleLine.length)
        if (codePoints <= PLAIN_MAX_CODE_POINTS) return singleLine
        return codePointPrefix(singleLine, PLAIN_MAX_CODE_POINTS) + ELLIPSIS
    }

    /**
     * 生成展开态文本：原样返回完整内容，仅在用户明确长按展开后使用。
     *
     * @param content 原始内容。
     * @return 完整内容。
     */
    fun expanded(content: String): String = content

    /**
     * 把内容合并为单行展示文本：`\r\n`、`\r`、`\n` 与 Tab 各替换为一个空格，保留其余字符。
     *
     * @param content 原始内容。
     * @return 不含换行/Tab 的文本。
     */
    fun toSingleLine(content: String): String {
        val builder = StringBuilder(content.length)
        var index = 0
        while (index < content.length) {
            when (val char = content[index]) {
                '\r' -> {
                    builder.append(' ')
                    index += if (index + 1 < content.length && content[index + 1] == '\n') 2 else 1
                }
                '\n' -> {
                    builder.append(' ')
                    index++
                }
                '\t' -> {
                    builder.append(' ')
                    index++
                }
                else -> {
                    builder.append(char)
                    index++
                }
            }
        }
        return builder.toString()
    }

    /**
     * 取 [text] 的前 [maxCodePoints] 个 Unicode 码点，不拆分代理对。
     *
     * @param text 源文本。
     * @param maxCodePoints 最多保留的码点数，必须大于 0。
     * @return 前缀文本。
     */
    fun codePointPrefix(text: String, maxCodePoints: Int): String {
        require(maxCodePoints > 0) { "maxCodePoints must be positive" }
        var index = 0
        var count = 0
        while (index < text.length && count < maxCodePoints) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            count++
        }
        return text.substring(0, index)
    }
}
