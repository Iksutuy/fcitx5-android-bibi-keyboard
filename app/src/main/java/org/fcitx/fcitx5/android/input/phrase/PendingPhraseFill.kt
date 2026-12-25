/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import java.security.SecureRandom

/**
 * 一次性、带 TTL 与目标绑定的常用语填充请求存储（进程内存）。
 *
 * 设计目标：
 * - 同一时刻只允许一个 pending 请求；重复 [offer] 会替换旧请求并递增代际，旧 handle 立即失效；
 * - 请求只保存 handle/目标/代际/TTL 等元数据，**不保存**明文、标题、内容或密码；明文由调用方
 *   在消费时从已解锁会话/内存条目读取，并在同一主线程调用栈中提交；
 * - 消费时必须同时满足：handle 属于当前 pending、代际未变、未过期、当前目标与绑定目标匹配；
 * - secret 只有强目标（见 [PhraseTarget.isStrong]）才自动消费；弱目标保留为待确认，必须由用户
 *   显式确认（`confirmed = true`）后消费；
 * - 不落盘、不写 Intent/剪贴板/日志；进程死亡即消失。
 *
 * 线程安全：所有状态在 [lock] 内读写；[clock] 应返回单调毫秒。可在任意线程调用，但生产环境的
 * 提交路径应在 IME 主线程执行，以保证“校验—消费—提交”原子。
 *
 * @param clock 单调毫秒时钟（测试可注入）；默认生产使用 `SystemClock.elapsedRealtime`。
 * @param ttlMs 请求有效期（毫秒），必须 > 0；默认 [DEFAULT_TTL_MS]（30 秒）。
 */
class PendingPhraseFill(
    private val clock: () -> Long,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    init {
        require(ttlMs > 0L) { "ttlMs must be positive" }
    }

    companion object {
        /** 一次性填充请求的默认有效期（30 秒）。 */
        const val DEFAULT_TTL_MS: Long = 30_000L

        /** 随机 handle 字节数（128-bit，足够进程内一次性使用）。 */
        private const val HANDLE_SIZE_BYTES: Int = 16

        /** 十六进制字符表。 */
        private const val HEX_DIGITS: String = "0123456789abcdef"
    }

    /** 保护 [generation] 与 [pending] 的短锁。 */
    private val lock = Any()

    /** 进程内随机源；只用于生成不透明 handle，不用于密钥。 */
    private val secureRandom = SecureRandom()

    /** 请求代际：每次 offer/clear 递增，用于拒绝迟到/旧请求。 */
    private var generation: Long = 0L

    /** 当前唯一的 pending 请求；不包含明文。 */
    private var pending: PhraseFillRequest? = null

    /**
     * 登记一个待填充请求并替换旧请求。
     *
     * 目标不可填充（空包名、本应用、null 输入类型）时清空旧请求并返回 null。目标允许当前暂无
     * 连接（`connectionToken == 0`），但消费时会被 [PhraseTargetVerifier] 拒绝，不会误提交。
     *
     * @param target 绑定的输入目标身份。
     * @param kind 内容敏感类别。
     * @return 新的一次性请求（含 handle）；目标不可填充时返回 null。
     */
    fun offer(target: PhraseTarget, kind: PhraseFillKind): PhraseFillRequest? {
        synchronized(lock) {
            if (!target.isFillable) {
                clearLocked()
                return null
            }
            val now = clock()
            generation += 1L
            val request = PhraseFillRequest(
                handle = newHandleLocked(),
                target = target,
                kind = kind,
                generation = generation,
                issuedAtMs = now,
                expiresAtMs = now + ttlMs,
            )
            pending = request
            return request
        }
    }

    /**
     * 读取当前 pending 请求但不清除；过期请求会被顺带清理。
     *
     * @return 当前未过期的请求；没有或已过期返回 null。仅用于判断/诊断，返回对象不含明文。
     */
    fun peek(): PhraseFillRequest? {
        synchronized(lock) {
            val request = pending ?: return null
            if (request.isExpired(clock())) {
                clearLocked()
                return null
            }
            return request
        }
    }

    /**
     * 校验并一次性消费指定 handle 的请求；本方法是填充提交的唯一消费入口。
     *
     * 校验顺序与失败语义：
     * - pending 不存在或 handle 不匹配：返回 [PhraseFillTakeResult.Rejected]，**不清理**当前 pending
     *   （迟到的旧回调不得清掉更新的请求）；
     * - 代际变化或 TTL 过期：[PhraseFillTakeResult.Rejected] 并清理 pending；
     * - 目标校验结果 [PhraseTargetVerdict.AUTO_FILL]：清理 pending 并返回
     *   [PhraseFillTakeResult.Accepted]；
     * - [PhraseTargetVerdict.CONFIRMATION_REQUIRED]：`confirmed == false` 时保留 pending 并返回
     *   [PhraseFillTakeResult.ConfirmationRequired]；`confirmed == true` 时清理 pending 并返回
     *   [PhraseFillTakeResult.Accepted]；
     * - [PhraseTargetVerdict.REJECTED]：清理 pending 并返回 [PhraseFillTakeResult.Rejected]。
     *
     * @param handle 请求 handle。
     * @param currentTarget 当前活跃输入目标；无连接时传 null 或 token 0 的目标。
     * @param confirmed 用户是否已显式确认目标（仅对 weak secret 生效）。
     * @param nowMs 当前单调毫秒；默认读取注入时钟。
     * @return 校验/消费结果；仅 [PhraseFillTakeResult.Accepted] 允许提交。
     */
    fun takeForCommit(
        handle: String,
        currentTarget: PhraseTarget?,
        confirmed: Boolean = false,
        nowMs: Long = clock(),
    ): PhraseFillTakeResult {
        synchronized(lock) {
            val request = pending ?: return PhraseFillTakeResult.Rejected
            if (request.handle != handle) return PhraseFillTakeResult.Rejected
            if (request.generation != generation || request.isExpired(nowMs)) {
                clearLocked()
                return PhraseFillTakeResult.Rejected
            }
            return when (PhraseTargetVerifier.verify(request, currentTarget, nowMs)) {
                PhraseTargetVerdict.AUTO_FILL -> {
                    clearLocked()
                    PhraseFillTakeResult.Accepted(request)
                }

                PhraseTargetVerdict.CONFIRMATION_REQUIRED -> {
                    if (confirmed) {
                        clearLocked()
                        PhraseFillTakeResult.Accepted(request)
                    } else {
                        PhraseFillTakeResult.ConfirmationRequired
                    }
                }

                PhraseTargetVerdict.REJECTED -> {
                    clearLocked()
                    PhraseFillTakeResult.Rejected
                }
            }
        }
    }

    /**
     * 输入会话变化时复核当前 pending。
     *
     * 目标过期、当前无目标、当前目标不可填充（本应用/null 类型）或包名/字段指纹不匹配时清空并
     * 返回 true；包名+字段仍匹配时保留（secret 是否自动提交由消费时的 verifier 决定，弱目标
     * 保留给用户显式确认）。这样 Activity 返回后同字段的待确认 secret 不会丢失，同时切换应用/
     * 字段的旧请求会被立即丢弃。
     *
     * @param currentTarget 当前输入目标；可为 null。
     * @return 是否清空了请求。
     */
    fun onInputSessionChanged(currentTarget: PhraseTarget?): Boolean {
        synchronized(lock) {
            val request = pending ?: return false
            val mismatch = request.isExpired(clock()) ||
                currentTarget == null ||
                !currentTarget.isFillable ||
                !PhraseTargetVerifier.isSameHostField(request.target, currentTarget)
            if (mismatch) {
                clearLocked()
                return true
            }
            return false
        }
    }

    /**
     * 清空当前 pending（锁定/取消/面板关闭/超时/替换等）。
     *
     * 递增代际使所有旧 handle 失效；不会清理不存在的请求。
     *
     * @return 是否确实清空了一个 pending 请求。
     */
    fun clear(): Boolean {
        synchronized(lock) {
            val hadPending = pending != null
            clearLocked()
            return hadPending
        }
    }

    /**
     * 读取当前代际（诊断/测试用）。
     *
     * @return 当前请求代际；每次 offer/clear 递增。
     */
    fun currentGeneration(): Long = synchronized(lock) { generation }

    /** 清空 pending 并递增代际；调用方必须已持有 [lock]。 */
    private fun clearLocked() {
        pending = null
        generation += 1L
    }

    /** 生成不透明随机 handle；调用方必须已持有 [lock]。 */
    private fun newHandleLocked(): String {
        val bytes = ByteArray(HANDLE_SIZE_BYTES)
        secureRandom.nextBytes(bytes)
        val builder = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            builder.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
        }
        return builder.toString()
    }

    /** 脱敏字符串：不输出 handle/目标 hint 原文。 */
    override fun toString(): String = "PendingPhraseFill(pending=${pending != null})"
}
