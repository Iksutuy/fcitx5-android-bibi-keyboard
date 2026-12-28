/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputType
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.input.phrase.PhraseEditorKey

/**
 * 手写隐私策略（纯 JVM 可测）。
 *
 * 复用 [PhraseEditorKey.isPasswordOrSensitive]（覆盖文本密码/Web 密码/可见密码/数字 PIN 与
 * 应用敏感标记）以及新鲜的 [CapabilityFlags] 中 Password/Sensitive 位；任一命中即视为敏感并
 * 强制退出/拒绝手写。`EditorInfo` 为 null 或 `inputType == TYPE_NULL (0)` 时 fail-closed，
 * 不把未声明输入类型的字段当普通输入。
 *
 * 已知限制：纯数字 OTP 字段若应用未设置密码变体或 `IME_FLAG_NO_PERSONALIZED_LEARNING`，
 * 在系统输入类型层面与普通数字输入不可区分，不承诺覆盖；设备验收需纳入该场景评估。
 */
object HandwritingPrivacyPolicy {
    /**
     * 从 `EditorInfo` 构造字段身份指纹（只保留 hint 的 SHA-256 指纹）。
     *
     * @param info 当前 EditorInfo；null 返回 null。
     * @return 字段身份指纹；未知时 null。
     */
    fun editorKeyOf(info: EditorInfo?): PhraseEditorKey? = info?.let {
        PhraseEditorKey.from(
            inputType = it.inputType,
            fieldId = it.fieldId,
            imeOptions = it.imeOptions,
            hintText = it.hintText?.toString(),
        )
    }

    /**
     * 判断字段是否敏感（禁止手写）。
     *
     * @param editorKey 字段身份指纹；null 或 inputType==TYPE_NULL 表示未知/未声明类型，fail-closed 返回 true。
     * @param capFlags 根据新鲜 EditorInfo 计算的 CapabilityFlags。
     * @return 敏感/不可用手写返回 true。
     */
    fun isSensitive(editorKey: PhraseEditorKey?, capFlags: CapabilityFlags): Boolean {
        if (editorKey == null) return true
        if (editorKey.inputType == InputType.TYPE_NULL || editorKey.inputType == 0) return true
        return editorKey.isPasswordOrSensitive ||
            capFlags.has(CapabilityFlag.Password) ||
            capFlags.has(CapabilityFlag.Sensitive)
    }

    /**
     * 直接从 EditorInfo 判断敏感（便捷重载）。
     *
     * @param info 当前 EditorInfo；null fail-closed。
     * @param capFlags 新鲜 CapabilityFlags。
     * @return 敏感返回 true。
     */
    fun isSensitive(info: EditorInfo?, capFlags: CapabilityFlags): Boolean =
        isSensitive(editorKeyOf(info), capFlags)
}

/**
 * 手写候选提交守卫（纯 JVM）。
 *
 * 识别可能在后台迟到返回；提交瞬间必须复核输入会话 token 未变、非敏感、已绑定输入连接且
 * 常用语浮层未激活，任一不满足都拒绝提交，窗口保留笔迹/候选。
 */
object HandwritingCommitPolicy {
    /**
     * 是否允许提交手写候选文本。
     *
     * @param expectedSessionToken 打开手写窗口时捕获的输入会话 token。
     * @param currentSessionToken 当前 `InputSessionTracker.current()?.inputSessionId`。
     * @param sensitive 当前字段是否敏感。
     * @param inputConnectionAvailable 当前是否存在 InputConnection。
     * @param phraseOverlayActive 常用语新增浮层是否激活。
     * @param text 待提交文本。
     * @return 允许提交返回 true。
     */
    fun canCommit(
        expectedSessionToken: Long?,
        currentSessionToken: Long?,
        sensitive: Boolean,
        inputConnectionAvailable: Boolean,
        phraseOverlayActive: Boolean,
        text: String,
    ): Boolean = text.isNotBlank() &&
        expectedSessionToken != null &&
        currentSessionToken != null &&
        expectedSessionToken == currentSessionToken &&
        !sensitive &&
        inputConnectionAvailable &&
        !phraseOverlayActive
}
