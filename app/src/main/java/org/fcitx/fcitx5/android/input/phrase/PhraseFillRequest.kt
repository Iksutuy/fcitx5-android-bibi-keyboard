/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 一次性常用语填充请求（进程内存句柄）。
 *
 * 只保存随机 handle、目标身份、敏感类别、请求代际与 TTL 时间戳，**不保存**任何明文、标题、
 * 内容、密码或密钥。真正明文由调用方在消费时从已解锁会话/内存条目读取，并只在主线程的提交
 * 调用栈中短暂存在；请求对象被消费、替换、取消、过期或锁定后，其 handle 立即失效。
 *
 * 不可变数据类，线程安全（时间判定只读字段）；`toString` 不输出 handle，也不输出目标 hint 原文。
 *
 * @property handle 一次性随机句柄；只在进程内使用，不写入持久化存储/Intent/日志/剪贴板。
 * @property target 绑定的输入目标身份；消费时必须与当前活跃输入连接/字段匹配。
 * @property kind 内容敏感类别；`SECRET` 需要强目标或用户显式确认。
 * @property generation 请求代际；每次 `offer`/`clear` 递增，用于拒绝迟到/旧请求。
 * @property issuedAtMs 发放时的单调毫秒时间戳。
 * @property expiresAtMs 过期时间戳（`issuedAtMs + TTL`）；到达或超过即过期。
 */
data class PhraseFillRequest(
    val handle: String,
    val target: PhraseTarget,
    val kind: PhraseFillKind,
    val generation: Long,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
) {
    /**
     * 判断请求是否已过期。
     *
     * 采用 fail-closed：到达 [expiresAtMs] 即过期；时钟回拨（`nowMs < issuedAtMs`）也视为过期，
     * 避免异常时钟把旧请求当作有效。
     *
     * @param nowMs 当前单调毫秒。
     * @return 过期返回 true；否则 false。
     */
    fun isExpired(nowMs: Long): Boolean = nowMs >= expiresAtMs || nowMs < issuedAtMs

    /** 脱敏字符串：不输出 handle 与 hint 原文。 */
    override fun toString(): String =
        "PhraseFillRequest(kind=$kind, generation=$generation, target=$target)"
}

/**
 * `PendingPhraseFill.takeForCommit` 的校验结果。
 *
 * - [Accepted]：请求已通过校验并被一次性消费，调用方可读取 `request` 并在同一主线程调用栈中提交明文；
 * - [ConfirmationRequired]：secret 目标不够强（非密码/敏感字段、Web 字段、fieldId 不稳定或连接身份
 *   无法证明等），请求仍保留，必须由用户显式确认目标后再以 `confirmed = true` 消费；
 * - [Rejected]：请求不存在、handle 过期/不匹配、TTL 过期或目标不匹配；pending 已被清空（若 handle
 *   不属于当前 pending，则不会清掉更新的请求）。
 */
sealed class PhraseFillTakeResult {
    /** 请求已通过校验并消费；[request] 不含明文。 */
    data class Accepted(val request: PhraseFillRequest) : PhraseFillTakeResult()

    /** secret 需要用户显式确认目标；pending 保留。 */
    data object ConfirmationRequired : PhraseFillTakeResult()

    /** 请求被拒绝（过期/不匹配/无连接/本应用等）。 */
    data object Rejected : PhraseFillTakeResult()
}
