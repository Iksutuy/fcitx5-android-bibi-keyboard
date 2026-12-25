/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import org.fcitx.fcitx5.android.data.phrase.PhraseLimits

/**
 * 备用密码格式校验失败原因。
 *
 * 仅用于界面提示与测试断言，不包含密码内容；错误码本身不是密码学结论。
 */
enum class PhrasePasswordError {
    /** 密码少于 [PhraseLimits.MIN_PASSWORD_LENGTH] 个 Unicode 码点。 */
    TOO_SHORT,

    /** 密码超过 [PhraseLimits.MAX_PASSWORD_LENGTH] 个 Unicode 码点。 */
    TOO_LONG,

    /** 密码包含空白字符（空格、制表符、换行、NBSP 等）。 */
    CONTAINS_WHITESPACE,

    /** 密码包含非法 Unicode 代理项（未配对的 high/low surrogate，无法按 UTF-8 正确编码）。 */
    INVALID_CHARACTER,
}

/**
 * 备用密码格式校验结果。
 *
 * [Valid] 表示满足长度与非空白约束；[Invalid] 携带具体原因。结果不含密码内容。
 */
sealed interface PhrasePasswordValidation {
    /** 密码格式合法。 */
    data object Valid : PhrasePasswordValidation

    /**
     * 密码格式非法。
     *
     * @property error 失败原因。
     */
    data class Invalid(val error: PhrasePasswordError) : PhrasePasswordValidation
}

/**
 * 备用密码格式与失败节流策略（纯函数/内存状态，不接触 Android 运行时）。
 *
 * 密码规则：4–64 个 Unicode 码点（emoji 等补充平面字符按 1 个码点计数），任意非空白字符；
 * 空白字符一律拒绝（不 trim，避免“看起来相同”的密码实际不同）。密码只在内存中短暂存在，
 * 由 PhraseVaultManager 在 KDF 后清零调用方字符数组；本对象不保存密码。
 *
 * 失败节流：仅内存记录每个分组的失败次数与冷却截止时间；允许 5 次失败（初始剩余 5 次），
 * 前 4 次失败不冷却，第 5 次失败后开始 30 秒冷却，之后每次失败翻倍，封顶 300 秒；成功后清零；
 * 冷却期间一律不放行（即使密码正确）；锁定/进程重启不保留（进程重启后计数归零，属于已知残余
 * 风险，4 位数字密码的离线暴力风险另见 KDF/验收文档）。
 */
object PhrasePasswordPolicy {
    /**
     * 允许的最大失败次数（也就是剩余次数初始值）；第 5 次失败后开始首次冷却。
     */
    const val MAX_ATTEMPTS_BEFORE_COOLDOWN: Int = 5

    /** 第 5 次失败后的基础冷却时长（毫秒）；之后每次失败翻倍。 */
    const val BASE_COOLDOWN_MS: Long = 30_000L

    /** 单次冷却时长上限（毫秒）。 */
    const val MAX_COOLDOWN_MS: Long = 300_000L

    /**
     * 校验密码格式。
     *
     * @param password 密码字符数组；不会被本方法修改或清零（由调用方/KDF 管理生命周期）。
     * @return [PhrasePasswordValidation.Valid] 或携带具体原因的 [PhrasePasswordValidation.Invalid]。
     */
    fun validate(password: CharArray): PhrasePasswordValidation {
        var codePoints = 0
        var index = 0
        while (index < password.size) {
            val codePoint = Character.codePointAt(password, index)
            val charCount = Character.charCount(codePoint)
            // 未配对的 high/low surrogate 会让 codePointAt 返回代理项码元本身，UTF-8 编码会被替换；
            // 明确拒绝而不是静默替换成相同密码的不同字节。
            if (charCount == 1 && Character.isSurrogate(password[index])) {
                return PhrasePasswordValidation.Invalid(PhrasePasswordError.INVALID_CHARACTER)
            }
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                return PhrasePasswordValidation.Invalid(PhrasePasswordError.CONTAINS_WHITESPACE)
            }
            index += charCount
            codePoints++
            if (codePoints > PhraseLimits.MAX_PASSWORD_LENGTH) {
                return PhrasePasswordValidation.Invalid(PhrasePasswordError.TOO_LONG)
            }
        }
        return if (codePoints < PhraseLimits.MIN_PASSWORD_LENGTH) {
            PhrasePasswordValidation.Invalid(PhrasePasswordError.TOO_SHORT)
        } else {
            PhrasePasswordValidation.Valid
        }
    }

    /**
     * 计算指定失败次数对应的冷却时长。
     *
     * 失败次数 < [MAX_ATTEMPTS_BEFORE_COOLDOWN] 返回 0；达到阈值（第 5 次失败后）返回
     * [BASE_COOLDOWN_MS]，之后每次翻倍并封顶 [MAX_COOLDOWN_MS]。
     *
     * @param failedAttempts 连续失败次数（>= 0）。
     * @return 冷却时长毫秒，范围 `[0, MAX_COOLDOWN_MS]`。
     */
    fun cooldownMsForFailures(failedAttempts: Int): Long {
        if (failedAttempts < MAX_ATTEMPTS_BEFORE_COOLDOWN) return 0L
        val exponent = (failedAttempts - MAX_ATTEMPTS_BEFORE_COOLDOWN).coerceIn(0, 4)
        val multiplier = 1L shl exponent
        return (BASE_COOLDOWN_MS * multiplier).coerceAtMost(MAX_COOLDOWN_MS)
    }

    /**
     * 计算尚未使用的错误尝试次数：`(MAX_ATTEMPTS_BEFORE_COOLDOWN - failedAttempts)` 的下界 0。
     *
     * 初始（0 次失败）为 5；4 次失败后为 1（还可失败 1 次）；第 5 次失败后为 0 并进入冷却；
     * 冷却期间即使密码正确也不放行。
     *
     * @param failedAttempts 连续失败次数（>= 0）。
     * @return 剩余次数，最小为 0；冷却期间为 0。
     */
    fun remainingAttempts(failedAttempts: Int): Int =
        (MAX_ATTEMPTS_BEFORE_COOLDOWN - failedAttempts).coerceAtLeast(0)
}

/**
 * 密码失败节流的只读快照。
 *
 * @property failedAttempts 连续失败次数。
 * @property remainingCooldownMs 当前剩余冷却毫秒；0 表示可立即尝试。
 */
data class PhrasePasswordThrottleState(
    val failedAttempts: Int,
    val remainingCooldownMs: Long,
) {
    /** 当前是否处于冷却中。 */
    val isCoolingDown: Boolean get() = remainingCooldownMs > 0L

    /** 尚未使用的错误尝试次数（初始 5，4 次失败后 1，第 5 次失败后 0 并进入冷却）。 */
    val remainingAttempts: Int get() = PhrasePasswordPolicy.remainingAttempts(failedAttempts)
}

/**
 * 进程内密码失败节流器（按分组隔离）。
 *
 * 线程安全：内部短锁保护 map；[clock] 返回单调毫秒（生产传 `SystemClock.elapsedRealtime`，JVM
 * 测试可注入 fake 时钟）。仅成功的密码解锁/纯密码初始化通过 [recordSuccess] 清零；指纹/设备
 * 凭据解锁成功、设置/修改/移除备用密码以及锁定事件均不会重置节流（避免通过其他路径绕过冷却）；
 * 进程重启后内存状态归零。仅保存失败次数与时间戳，不保存密码/派生密钥。
 *
 * @param clock 单调毫秒时钟。
 */
class PhrasePasswordThrottle(
    private val clock: () -> Long,
) {
    /** 单个分组的失败记录。 */
    private class Entry(
        var failedAttempts: Int,
        var lastFailureMs: Long,
    )

    /** 保护 [entries] 的短锁。 */
    private val lock = Any()

    /** groupId -> 失败记录。 */
    private val entries = mutableMapOf<Long, Entry>()

    /**
     * 读取指定分组当前的节流状态（按当前时钟计算剩余冷却，不修改状态）。
     *
     * @param groupId 加密分组 id。
     * @return 节流快照。
     */
    fun state(groupId: Long): PhrasePasswordThrottleState = synchronized(lock) {
        val entry = entries[groupId] ?: return PhrasePasswordThrottleState(0, 0L)
        val now = clock()
        val cooldown = PhrasePasswordPolicy.cooldownMsForFailures(entry.failedAttempts)
        val elapsed = (now - entry.lastFailureMs).coerceAtLeast(0L)
        val remaining = (cooldown - elapsed).coerceIn(0L, cooldown)
        PhrasePasswordThrottleState(entry.failedAttempts, remaining)
    }

    /**
     * 记录一次错误密码并返回更新后的状态。
     *
     * @param groupId 加密分组 id。
     * @return 更新后的节流快照（含新冷却时长）。
     */
    fun recordFailure(groupId: Long): PhrasePasswordThrottleState = synchronized(lock) {
        val now = clock()
        val entry = entries.getOrPut(groupId) { Entry(0, now) }
        entry.failedAttempts++
        entry.lastFailureMs = now
        val cooldown = PhrasePasswordPolicy.cooldownMsForFailures(entry.failedAttempts)
        PhrasePasswordThrottleState(entry.failedAttempts, cooldown)
    }

    /**
     * 密码验证成功后清零该分组的失败次数与冷却。
     *
     * @param groupId 加密分组 id。
     */
    fun recordSuccess(groupId: Long) {
        synchronized(lock) { entries.remove(groupId) }
    }
}
