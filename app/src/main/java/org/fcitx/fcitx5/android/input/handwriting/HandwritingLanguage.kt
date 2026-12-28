/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum

/**
 * 手写识别语言偏好选项（AppPrefs 持久化用）。
 *
 * 首期只提供中文简体；[mode] 映射到共享模型 `HandwritingMode`。不持久化笔迹/候选。
 *
 * @property stringRes 下拉项显示文案资源。
 */
enum class HandwritingLanguage(override val stringRes: Int) : ManagedPreferenceEnum {
    /** 中文简体 `zh-Hani-CN`。 */
    ChineseSimplified(R.string.handwriting_language_chinese_simplified);

    /** 对应的共享手写模式。 */
    val mode: HandwritingMode
        get() = when (this) {
            ChineseSimplified -> HandwritingMode.ChineseSimplified
        }
}
