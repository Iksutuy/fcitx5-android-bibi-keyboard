/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 填充请求与当前输入目标的校验结论。
 *
 * - [AUTO_FILL]：目标匹配且策略允许直接提交（普通明文，或强目标 secret）；
 * - [CONFIRMATION_REQUIRED]：包名与字段指纹匹配，但 secret 目标不够强，必须由用户显式确认目标；
 * - [REJECTED]：过期、无活跃连接、本应用、包名/字段不匹配等，绝不提交。
 */
enum class PhraseTargetVerdict {
    /** 可直接提交。 */
    AUTO_FILL,

    /** 需要用户显式确认目标（仅 secret 的弱目标）。 */
    CONFIRMATION_REQUIRED,

    /** 拒绝提交并清理待填充状态。 */
    REJECTED,
}

/**
 * 常用语填充的目标校验策略（纯函数，无状态、线程安全）。
 *
 * 策略：
 * - TTL 过期、当前无目标/无活跃连接、本应用、包名或字段指纹不匹配：一律 [PhraseTargetVerdict.REJECTED]；
 * - 普通明文：包名与字段指纹匹配即可 [PhraseTargetVerdict.AUTO_FILL]（Activity 返回后连接重建也可）；
 * - secret：只有请求目标为强目标且当前 `connectionToken` 与请求绑定的一致时才
 *   [PhraseTargetVerdict.AUTO_FILL]；否则保留给用户显式确认（[PhraseTargetVerdict.CONFIRMATION_REQUIRED]）。
 *
 * 强目标要求稳定 fieldId、明确密码变体（`IME_FLAG_NO_PERSONALIZED_LEARNING` 单独不算）、非 Web
 * 字段、非浏览器/WebView 宿主、非本应用，并由 [PhraseTarget.isStrong] 统一表达。浏览器/WebView 即
 * 使上报普通 `TYPE_TEXT_VARIATION_PASSWORD` + fieldId，也只会得到 [PhraseTargetVerdict.CONFIRMATION_REQUIRED]。
 * 本对象不读取存储、不打印日志、不持有状态，可在纯 JVM 测试中直接调用。
 */
object PhraseTargetVerifier {

    /**
     * 校验一次填充请求是否仍可提交到当前目标。
     *
     * @param request 待消费的一次性填充请求。
     * @param currentTarget 当前活跃输入目标（由服务根据 `InputSessionTracker` 与当前
     * `InputConnection` 构造）；无连接时传入 null 或 token 0 的目标。
     * @param nowMs 当前单调毫秒，用于判断请求 TTL。
     * @return 校验结论；[PhraseTargetVerdict.AUTO_FILL] 之外均不得直接提交。
     */
    fun verify(
        request: PhraseFillRequest,
        currentTarget: PhraseTarget?,
        nowMs: Long,
    ): PhraseTargetVerdict {
        if (request.isExpired(nowMs)) return PhraseTargetVerdict.REJECTED
        val current = currentTarget ?: return PhraseTargetVerdict.REJECTED
        if (!current.isFillable || current.connectionToken == 0L) return PhraseTargetVerdict.REJECTED
        if (!isSameHostField(request.target, current)) return PhraseTargetVerdict.REJECTED
        return when (request.kind) {
            PhraseFillKind.PLAIN -> PhraseTargetVerdict.AUTO_FILL
            PhraseFillKind.SECRET -> {
                val sameConnection = current.connectionToken == request.target.connectionToken
                if (request.target.isStrong && sameConnection) {
                    PhraseTargetVerdict.AUTO_FILL
                } else {
                    PhraseTargetVerdict.CONFIRMATION_REQUIRED
                }
            }
        }
    }

    /**
     * 判断两个目标是否指向同一宿主应用的同一字段（包名 + 字段指纹）。
     *
     * 不比较 `connectionToken`/`inputSessionId`：Activity 返回后输入会话会重建；调用方根据
     * [PhraseFillKind] 决定是否还需要证明同一连接。
     *
     * @param target 原目标。
     * @param current 当前目标。
     * @return 包名与字段指纹都相同返回 true。
     */
    fun isSameHostField(target: PhraseTarget, current: PhraseTarget): Boolean =
        target.packageName == current.packageName && target.editorKey == current.editorKey
}
