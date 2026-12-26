/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import android.os.SystemClock
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.SecretKey
import kotlin.concurrent.withLock

/**
 * 常用语加密分组的进程内解锁会话表。
 *
 * 只保存 `groupId -> DEK` 与最近活动时间；超时由设置动态调整，默认设置“直到熄屏”对应
 * [PhraseVaultPolicy.NO_TIMEOUT_MS]（不按时间过期，仅事件锁定），未注入设置时兜底为 60 秒；
 * `lock`/`lockAll` 之后立即去除引用。
 * DEK 永不写入数据库、文件、日志或备份，进程死亡后随内存消失。
 *
 * 线程安全：所有读写都在 [ReentrantLock] 保护下完成；`clock` 应返回单调毫秒
 * （默认 [SystemClock.elapsedRealtime]）。本类不包含 Android UI/Keystore 调用，JVM 测试可注入
 * fake 时钟。
 *
 * @param clock 单调毫秒时钟；默认 `SystemClock.elapsedRealtime`。
 * @param timeoutMsProvider 会话无操作超时毫秒的提供者，每次过期判断/`remainingTtlMs`/`sweepExpired`
 *   时动态读取，必须 > 0；生产环境读取设置页的“解锁后自动锁定”选项（默认“直到熄屏”，返回
 *   [PhraseVaultPolicy.NO_TIMEOUT_MS] 表示不按时间过期），未注入设置时兜底
 *   [PhraseVaultPolicy.SESSION_TIMEOUT_MS]（60 秒）。设置变更会对当前会话按 lastActivity 立即
 *   重新计算，并影响新会话。
 * @throws IllegalArgumentException 构造时提供者返回值 <= 0 时抛出；运行期每次读取也会校验。
 */
class PhraseVault(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val timeoutMsProvider: () -> Long = { PhraseVaultPolicy.SESSION_TIMEOUT_MS },
) {
    /**
     * 兼容旧调用方的固定超时构造器（测试与无需动态设置场景）。
     *
     * @param clock 单调毫秒时钟。
     * @param timeoutMs 固定会话超时毫秒，必须 > 0。
     */
    constructor(clock: () -> Long, timeoutMs: Long) : this(clock, { timeoutMs })

    init {
        require(timeoutMsProvider() > 0L) { "timeoutMs must be positive" }
    }

    /**
     * 读取当前生效的会话超时；每次调用重新读取设置提供者并校验为正数。
     *
     * @return 当前超时毫秒。
     * @throws IllegalArgumentException 提供者返回 <= 0 时抛出。
     */
    private fun timeoutMs(): Long {
        val timeout = timeoutMsProvider()
        require(timeout > 0L) { "timeoutMs must be positive" }
        return timeout
    }

    /** 保护 [sessions] 的锁；不在持锁期间调用外部回调/阻塞 I/O。 */
    private val lock = ReentrantLock()

    /** groupId -> 会话（DEK 与最近活动时间）。 */
    private val sessions = mutableMapOf<Long, Session>()

    /**
     * 单个分组的会话记录。
     *
     * @property key 该分组的 AES-256 DEK。
     * @property lastActivityMs 最近一次解锁或 touch 的单调毫秒。
     */
    private class Session(
        val key: SecretKey,
        var lastActivityMs: Long,
    )

    /**
     * 判断指定分组当前是否存在未过期的解锁会话。
     *
     * 若会话已过期，本方法会移除它并返回 false；不刷新活动时间（续期需显式调用 [touch]）。
     *
     * @param groupId 加密分组 id。
     * @return 会话存在且未过期返回 true。
     */
    fun isUnlocked(groupId: Long): Boolean = lock.withLock {
        val session = sessions[groupId] ?: return false
        if (isExpired(session, clock())) {
            sessions.remove(groupId)
            false
        } else {
            true
        }
    }

    /**
     * 取出指定分组的 DEK 以供内存内加解密。
     *
     * 只读操作，不刷新活动时间；已过期会话会被移除并返回 null。调用方不得记录/持久化返回的 key，
     * 并应在操作完成后调用 [touch] 记录用户活动。
     *
     * @param groupId 加密分组 id。
     * @return 未过期会话的 DEK；锁定/过期/不存在返回 null。
     */
    fun get(groupId: Long): SecretKey? = lock.withLock {
        val session = sessions[groupId] ?: return null
        if (isExpired(session, clock())) {
            sessions.remove(groupId)
            null
        } else {
            session.key
        }
    }

    /**
     * 查询指定分组当前剩余的会话 TTL。
     *
     * 只读、不续期；会话不存在或已过期时返回 0，并移除过期会话（丢弃 DEK 引用）。控制器可据此
     * 统一判断超时（TTL 由设置动态决定，默认“直到熄屏”即 [PhraseVaultPolicy.NO_TIMEOUT_MS]，
     * 此时恒大于 0，不会因到期而锁定）并在剩余为 0 时清空界面明文；`touch` 才会刷新活动时间。
     *
     * @param groupId 加密分组 id。
     * @return 剩余毫秒，范围 `[0, timeoutMs]`；0 表示未解锁/已过期。
     */
    fun remainingTtlMs(groupId: Long): Long = lock.withLock {
        val session = sessions[groupId] ?: return 0L
        val remaining = PhraseVaultPolicy.remainingTtlMs(clock(), session.lastActivityMs, timeoutMs())
        if (remaining == 0L) {
            sessions.remove(groupId)
        }
        remaining
    }

    /**
     * 建立或替换指定分组的解锁会话。
     *
     * 新会话的最近活动时间设为当前时钟并覆盖旧 DEK；旧 key 引用被丢弃等待 GC。仅接受 AES-256 key，
     * 防止弱密钥/错误类型进入会话。
     *
     * @param groupId 加密分组 id。
     * @param dek 已认证并解包/生成的 AES-256 DEK。
     * @throws IllegalArgumentException [dek] 不是 AES-256 key 时抛出；异常不包含密钥内容。
     */
    fun put(groupId: Long, dek: SecretKey) {
        require(PhraseCryptoConstants.isAes256Key(dek)) { "DEK must be an AES-256 key" }
        lock.withLock {
            sessions[groupId] = Session(dek, clock())
        }
    }

    /**
     * 刷新指定分组的最近活动时间（用户交互续期）。
     *
     * 已过期或不存在的会话不会被复活；过期会话会被移除。
     *
     * @param groupId 加密分组 id。
     */
    fun touch(groupId: Long) {
        lock.withLock {
            val session = sessions[groupId] ?: return
            val now = clock()
            if (isExpired(session, now)) {
                sessions.remove(groupId)
            } else {
                session.lastActivityMs = now
            }
        }
    }

    /**
     * 立即锁定指定分组，丢弃其 DEK 引用。
     *
     * @param groupId 加密分组 id。
     */
    fun lock(groupId: Long) {
        lock.withLock { sessions.remove(groupId) }
    }

    /**
     * 立即锁定全部加密分组，清空所有 DEK 引用。
     *
     * 用于面板关闭、键盘隐藏、屏幕关闭、设备锁定、用户主动锁定与认证失败等场景。
     */
    fun lockAll() {
        lock.withLock { sessions.clear() }
    }

    /**
     * 清理所有已过期会话。
     *
     * 可被定时器或控制器重复调用；幂等且线程安全，不影响未过期会话。
     */
    fun sweepExpired() {
        lock.withLock {
            val now = clock()
            val iterator = sessions.entries.iterator()
            while (iterator.hasNext()) {
                if (isExpired(iterator.next().value, now)) {
                    iterator.remove()
                }
            }
        }
    }

    /**
     * 判断会话在 [now] 是否已过期（剩余 TTL 为 0）。
     *
     * @param session 待检查会话。
     * @param now 当前单调毫秒。
     * @return 已过期返回 true。
     */
    private fun isExpired(session: Session, now: Long): Boolean =
        PhraseVaultPolicy.remainingTtlMs(now, session.lastActivityMs, timeoutMs()) == 0L
}
