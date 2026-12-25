/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.security.MessageDigest

/**
 * 常用语待填充内容的敏感类别。
 *
 * `PLAIN` 表示普通明文分组条目，可直接提交到当前输入框；`SECRET` 表示加密分组条目（以及未来
 * 的密码桥 secret），只有在强目标成立时才允许自动提交，否则必须由用户显式确认目标后提交。
 */
enum class PhraseFillKind {
    /** 普通明文短语（未加密分组）。 */
    PLAIN,

    /** 敏感内容（加密分组条目）：需要强目标或用户显式确认。 */
    SECRET,
}

/**
 * `EditorInfo` 的字段身份指纹。
 *
 * 字段身份由输入类型、字段 id、IME 选项与提示文本指纹共同组成，用于判断 Activity/搜索返回后
 * 是否仍是同一个输入目标。`hintText` 只保存 SHA-256 指纹，不保存原文，也不出现在 `toString`
 * 中；指纹只用于相等比较，不用于展示或日志。
 *
 * 不可变数据类，线程安全。密码/敏感字段判定只依赖 Android 公共常量（编译期内联），因此本类
 * 可在纯 JVM 单元测试中直接使用，不触发 Android 框架调用。
 *
 * @property inputType `EditorInfo.inputType` 原始值。
 * @property fieldId `EditorInfo.fieldId`；仅大于 0 视为稳定字段 id（`View.NO_ID` 等负值/0 视为未知）。
 * @property imeOptions `EditorInfo.imeOptions` 原始值。
 * @property hintFingerprint `EditorInfo.hintText` 的 SHA-256 十六进制指纹；空/无 hint 时为 `""`。
 */
data class PhraseEditorKey(
    val inputType: Int,
    val fieldId: Int,
    val imeOptions: Int,
    val hintFingerprint: String,
) {
    /** 输入类型类（text/number/...）。 */
    val inputClass: Int get() = inputType and InputType.TYPE_MASK_CLASS

    /** 输入类型变体（password/web/...）。 */
    val variation: Int get() = inputType and InputType.TYPE_MASK_VARIATION

    /**
     * 是否 Web/WebView 文本字段。
     *
     * 浏览器/WebView 的字段身份与连接复用不可靠，且会跨页面复用同一输入连接；即使提供了稳定
     * fieldId，也不允许对 secret 自动填充，必须由用户显式确认目标后提交。
     */
    val isWebField: Boolean
        get() = inputClass == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)

    /**
     * 是否为明确的密码变体。
     *
     * 仅识别 Android 明确的密码输入类型（文本密码、可见密码、Web 密码、数字密码）；Web 密码
     * 仍会被 [isWebField] 排除出强目标。`IME_FLAG_NO_PERSONALIZED_LEARNING` 不在此列。
     */
    val isPasswordField: Boolean
        get() = when (inputClass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD

            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }

    /** 是否被应用通过 `IME_FLAG_NO_PERSONALIZED_LEARNING` 标记为敏感输入。 */
    val isSensitiveFlag: Boolean
        get() = (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

    /**
     * 是否密码或敏感标记字段。
     *
     * = [isPasswordField] 或 [isSensitiveFlag]。**敏感标记本身不足以构成强目标**：非密码字段
     * 即使带 `IME_FLAG_NO_PERSONALIZED_LEARNING` 也只能按弱目标要求用户显式确认，不能自动提交
     * secret（见 [isStrongField]）。
     */
    val isPasswordOrSensitive: Boolean
        get() = isPasswordField || isSensitiveFlag

    /** 是否拥有可区分同包同型字段的稳定 fieldId。 */
    val hasStableFieldId: Boolean get() = fieldId > 0

    /**
     * 是否满足 secret 自动填充的字段条件：稳定 fieldId、明确密码变体、非 Web 字段。
     *
     * `IME_FLAG_NO_PERSONALIZED_LEARNING` 单独不会授予强目标资格；还需目标宿主不是浏览器/WebView、
     * 不是本应用、且能证明仍是同一 `InputConnection`（见 [PhraseTarget.isStrong]）。
     */
    val isStrongField: Boolean get() = hasStableFieldId && isPasswordField && !isWebField

    /** 字段身份指纹的构造与 hint 指纹计算（只保存哈希，不保留 hint 原文）。 */
    companion object {
        /**
         * 生成字段身份指纹。
         *
         * 只保存 hint 的 SHA-256 指纹；相同字段在不同输入会话中应得到相同指纹，hint 变化即视为
         * 不同字段（保守要求重新确认）。
         *
         * @param inputType `EditorInfo.inputType`。
         * @param fieldId `EditorInfo.fieldId`。
         * @param imeOptions `EditorInfo.imeOptions`。
         * @param hintText `EditorInfo.hintText` 转成的文本；null/空视为无 hint。
         * @return 字段身份指纹；可在多线程安全使用。
         */
        fun from(
            inputType: Int,
            fieldId: Int,
            imeOptions: Int,
            hintText: String?,
        ): PhraseEditorKey = PhraseEditorKey(
            inputType = inputType,
            fieldId = fieldId,
            imeOptions = imeOptions,
            hintFingerprint = fingerprintOf(hintText),
        )

        /** 计算 hint 文本的 SHA-256 十六进制指纹；空文本返回空串。 */
        private fun fingerprintOf(hintText: String?): String {
            if (hintText.isNullOrEmpty()) return ""
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(hintText.toByteArray(Charsets.UTF_8))
            val builder = StringBuilder(digest.size * 2)
            for (byte in digest) {
                val value = byte.toInt() and 0xFF
                builder.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
            }
            return builder.toString()
        }

        /** 十六进制字符表。 */
        private const val HEX_DIGITS = "0123456789abcdef"
    }
}

/**
 * 输入目标身份快照：一次填充请求所绑定的宿主输入框与输入连接。
 *
 * 由输入会话跟踪器在 `onStartInput`/字段变化/连接变化时产生，随 [PhraseFillRequest] 保存；
 * 不包含任何明文、标题、内容或密钥。`connectionToken` 是服务为每个 `InputConnection` 实例
 * 分配的单调递增身份（0 表示当前无连接），用于证明 secret 仍提交到同一输入连接；
 * `inputSessionId` 仅用于诊断/审计，Activity 返回后不要求相等（宿主会重建输入会话）。
 *
 * 不可变数据类，线程安全；`toString` 不包含 hint 原文或 handle。
 *
 * @property packageName 宿主应用包名；空串表示未知。本应用自己的包名会被标记为 [isOwnApp]。
 * @property editorKey 字段身份指纹。
 * @property connectionToken 当前 `InputConnection` 实例身份；0 表示无连接/未知。
 * @property inputSessionId 输入会话递增 id（每次 `onStartInput`/字段/连接变化递增）。
 * @property isOwnApp 宿主是否为本应用（Fcitx）；本应用输入框绝不接受自动填充。
 */
data class PhraseTarget(
    val packageName: String,
    val editorKey: PhraseEditorKey,
    val connectionToken: Long,
    val inputSessionId: Long,
    val isOwnApp: Boolean,
) {
    /** 基本可填充性：包名已知、非本应用、非 null 输入类型。 */
    val isFillable: Boolean
        get() = packageName.isNotEmpty() && !isOwnApp && editorKey.inputType != 0

    /**
     * 宿主包名是否属于已知浏览器/WebView 来源（保守黑名单 + 名称启发式）。
     *
     * 浏览器/WebView 可能把密码框上报成普通 `TYPE_TEXT_VARIATION_PASSWORD` + 正 fieldId；此类宿主
     * 一律不自动消费 secret，仅允许用户显式确认。普通密码应用不受影响。
     */
    val isWebHost: Boolean
        get() = PhraseWebHostPolicy.isWebHostPackage(packageName)

    /** 字段为 Web 变体或宿主为浏览器/WebView 时均视为 Web 目标（不得自动 secret）。 */
    val isWebField: Boolean
        get() = editorKey.isWebField || isWebHost

    /**
     * 是否为强目标：可填充 + 非 Web/浏览器宿主 + 存在活跃连接身份 + 稳定字段 + 明确密码变体。
     *
     * 只有强目标才允许 secret 自动提交；弱目标（弱字段、Web/浏览器宿主、非密码敏感标记字段、
     * Activity 返回后连接变化等）必须由用户显式确认目标后再提交。
     */
    val isStrong: Boolean
        get() = isFillable && !isWebField && connectionToken != 0L && editorKey.isStrongField

    /** 脱敏字符串：只包含包名、fieldId、强度与会话 id，不输出 hint 原文/handle。 */
    override fun toString(): String =
        "PhraseTarget(package=$packageName, fieldId=${editorKey.fieldId}, strong=$isStrong, session=$inputSessionId)"
}
