/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * [PhraseVault] 动态会话 TTL 的 JVM 测试。
 *
 * 覆盖设置页“解锁后自动锁定”经 provider 即时生效：当前会话按 lastActivity 重新计算剩余时间，
 * 缩短超时可使现有会话立即过期、延长超时可延长现有会话；新会话使用新 TTL；默认仍为 60 秒；
 * 原有 `timeoutMs` 固定构造器、`remainingTtlMs`/`sweepExpired`/`touch` 语义保持不变。
 */
class PhraseVaultDynamicTimeoutTest {

    /** 可推进的单调假时钟。 */
    private class FakeClock(var now: Long = 0L) {
        /** 推进 [ms] 毫秒。 */
        fun advance(ms: Long) {
            now += ms
        }
    }

    /** 构造 32 字节 AES-256 测试 key。 */
    private fun key(seed: Int): SecretKey =
        SecretKeySpec(
            ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES) { index -> (index + seed).toByte() },
            PhraseCryptoConstants.KEY_ALGORITHM,
        )

    /** 断言 [block] 抛出 [IllegalArgumentException]。 */
    private fun expectIllegalArgument(block: () -> Unit) {
        val thrown = try {
            block()
            false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertTrue("expected IllegalArgumentException", thrown)
    }

    /** 当前会话的剩余 TTL 每次查询都读取 provider，延长/缩短立即反映。 */
    @Test
    fun `current session ttl follows provider changes`() {
        val clock = FakeClock()
        var timeoutMs = 60_000L
        val vault = PhraseVault(
            clock = clock::now,
            timeoutMsProvider = { timeoutMs },
        )
        vault.put(1L, key(1))
        clock.advance(40_000L)
        assertEquals(20_000L, vault.remainingTtlMs(1L))

        timeoutMs = 120_000L
        assertEquals(80_000L, vault.remainingTtlMs(1L))
        assertTrue(vault.isUnlocked(1L))

        timeoutMs = 30_000L
        assertEquals(0L, vault.remainingTtlMs(1L))
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))
    }

    /** 缩短超时后 sweepExpired 立即清除原本未过期会话；延长后保持存活。 */
    @Test
    fun `shortened timeout expires existing session and sweep removes it`() {
        val clock = FakeClock()
        var timeoutMs = 5 * 60_000L
        val vault = PhraseVault(
            clock = clock::now,
            timeoutMsProvider = { timeoutMs },
        )
        vault.put(2L, key(2))
        clock.advance(90_000L)
        assertTrue(vault.isUnlocked(2L))
        assertEquals(210_000L, vault.remainingTtlMs(2L))

        timeoutMs = 60_000L
        vault.sweepExpired()
        assertFalse("sweepExpired must drop session under new shorter ttl", vault.isUnlocked(2L))
        assertEquals(0L, vault.remainingTtlMs(2L))
    }

    /** 新会话采用当时设置；touch 刷新活动时间后按当前 TTL 重新计算。 */
    @Test
    fun `new session uses new timeout and touch resets activity under current ttl`() {
        val clock = FakeClock()
        var timeoutMs = 30_000L
        val vault = PhraseVault(
            clock = clock::now,
            timeoutMsProvider = { timeoutMs },
        )
        vault.put(3L, key(3))
        clock.advance(20_000L)
        assertEquals(10_000L, vault.remainingTtlMs(3L))

        vault.touch(3L)
        clock.advance(20_000L)
        assertEquals(10_000L, vault.remainingTtlMs(3L))

        timeoutMs = 90_000L
        assertTrue(vault.isUnlocked(3L))
        assertEquals(70_000L, vault.remainingTtlMs(3L))
    }

    /** 未注入 provider 时仍为默认 60 秒；固定 timeoutMs 构造器保持兼容。 */
    @Test
    fun `default and fixed timeout constructors keep working`() {
        val clock = FakeClock()
        val defaultVault = PhraseVault(clock = clock::now)
        defaultVault.put(4L, key(4))
        clock.advance(PhraseVaultPolicy.SESSION_TIMEOUT_MS - 1)
        assertEquals(1L, defaultVault.remainingTtlMs(4L))
        clock.advance(1L)
        assertFalse(defaultVault.isUnlocked(4L))

        val fixedClock = FakeClock()
        val fixedVault = PhraseVault(clock = fixedClock::now, timeoutMs = 1_000L)
        fixedVault.put(5L, key(5))
        fixedClock.advance(999L)
        assertNotNull(fixedVault.get(5L))
        fixedClock.advance(1L)
        assertFalse(fixedVault.isUnlocked(5L))
    }

    /** provider 运行期返回非正数被拒绝，不会把会话当作永不过期或立即误清。 */
    @Test
    fun `non-positive provider value is rejected at runtime`() {
        val clock = FakeClock()
        var timeoutMs = 60_000L
        val vault = PhraseVault(
            clock = clock::now,
            timeoutMsProvider = { timeoutMs },
        )
        vault.put(6L, key(6))
        timeoutMs = 0L
        expectIllegalArgument { vault.remainingTtlMs(6L) }
        timeoutMs = -1L
        expectIllegalArgument { vault.isUnlocked(6L) }
        expectIllegalArgument { vault.sweepExpired() }
    }

    /** 构造时 provider 非正数同样被拒绝。 */
    @Test
    fun `non-positive provider value is rejected at construction`() {
        expectIllegalArgument {
            PhraseVault(clock = { 0L }, timeoutMsProvider = { 0L })
        }
        expectIllegalArgument {
            PhraseVault(clock = { 0L }, timeoutMsProvider = { -1L })
        }
    }
}
