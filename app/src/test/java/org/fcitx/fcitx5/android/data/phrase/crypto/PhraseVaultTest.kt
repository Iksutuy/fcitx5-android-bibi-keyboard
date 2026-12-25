/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * [PhraseVault] 的纯 JVM 会话测试。
 *
 * 使用可推进的 fake 时钟与软件 AES-256 key，覆盖 60 秒无操作超时、touch 续期、过期不复活、
 * lock/lockAll、重复/并发 sweep、无效 key 拒绝与并发访问线程安全；不依赖 Android 运行时。
 */
class PhraseVaultTest {

    /** 可手动推进的单调毫秒时钟；默认从 1_000 开始避免 0 值边界混淆。 */
    private class FakeClock(var now: Long = 1_000L) {
        /** 将时钟向前推进 [ms] 毫秒。 */
        fun advance(ms: Long) {
            now += ms
        }
    }

    /** 构造 32 字节 AES-256 测试 key；[seed] 用于区分不同 key。 */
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

    /** put 后 60 秒内可读；到第 60 秒整即过期，isUnlocked/get 都返回锁定态。 */
    @Test
    fun sessionExpiresExactlyAtSixtySeconds() {
        val clock = FakeClock()
        val vault = PhraseVault(clock = clock::now)
        val dek = key(1)
        vault.put(1L, dek)
        assertTrue(vault.isUnlocked(1L))
        assertEquals(dek, vault.get(1L))

        clock.advance(PhraseVaultPolicy.SESSION_TIMEOUT_MS - 1)
        assertTrue(vault.isUnlocked(1L))
        assertNotNull(vault.get(1L))

        clock.advance(1)
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))
    }

    /** isUnlocked/get 只是读取，不应隐式续期；只有 touch 才刷新最近活动时间。 */
    @Test
    fun readsDoNotRefreshSessionButTouchDoes() {
        val clock = FakeClock()
        val vault = PhraseVault(clock = clock::now)
        vault.put(1L, key(1))

        clock.advance(30_000)
        assertTrue(vault.isUnlocked(1L))
        assertNotNull(vault.get(1L))
        clock.advance(30_000)
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))

        val secondClock = FakeClock()
        val secondVault = PhraseVault(clock = secondClock::now)
        secondVault.put(1L, key(1))
        secondClock.advance(50_000)
        secondVault.touch(1L)
        secondClock.advance(50_000)
        assertTrue(secondVault.isUnlocked(1L))
        secondClock.advance(10_000)
        assertFalse(secondVault.isUnlocked(1L))
    }

    /** 已过期的会话调用 touch 不得复活；会话 key 必须保持不可用。 */
    @Test
    fun touchDoesNotResurrectExpiredSession() {
        val clock = FakeClock()
        val vault = PhraseVault(clock = clock::now)
        vault.put(1L, key(1))
        clock.advance(PhraseVaultPolicy.SESSION_TIMEOUT_MS)
        vault.touch(1L)
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))
    }

    /** remainingTtlMs 报告剩余时间、不续期，并在 0 时移除过期会话；未解锁返回 0。 */
    @Test
    fun remainingTtlMsReportsAndClearsExpiredSessionWithoutRefreshing() {
        val clock = FakeClock()
        val vault = PhraseVault(clock = clock::now)
        assertEquals(0L, vault.remainingTtlMs(1L))

        vault.put(1L, key(1))
        assertEquals(PhraseVaultPolicy.SESSION_TIMEOUT_MS, vault.remainingTtlMs(1L))

        clock.advance(20_000)
        assertEquals(40_000L, vault.remainingTtlMs(1L))
        assertTrue(vault.isUnlocked(1L))
        clock.advance(40_000)
        assertEquals(0L, vault.remainingTtlMs(1L))
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))

        vault.put(2L, key(2))
        clock.advance(30_000)
        assertEquals(30_000L, vault.remainingTtlMs(2L))
        clock.advance(30_000)
        assertEquals(0L, vault.remainingTtlMs(2L))
        assertNull(vault.get(2L))
    }

    /** lock 只清除指定分组；lockAll 清除全部会话。 */
    @Test
    fun lockAndLockAllClearSessions() {
        val vault = PhraseVault(clock = { 1_000L })
        vault.put(1L, key(1))
        vault.put(2L, key(2))
        vault.lock(1L)
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertTrue(vault.isUnlocked(2L))
        assertNotNull(vault.get(2L))

        vault.lockAll()
        assertFalse(vault.isUnlocked(2L))
        assertNull(vault.get(2L))
        assertFalse(vault.isUnlocked(1L))
    }

    /** sweepExpired 只清理已过期会话；重复 sweep 幂等且不影响未过期会话。 */
    @Test
    fun sweepExpiredRemovesOnlyExpiredSessionsAndIsIdempotent() {
        val clock = FakeClock()
        val vault = PhraseVault(clock = clock::now)
        vault.put(1L, key(1))
        clock.advance(30_000)
        vault.put(2L, key(2))
        clock.advance(30_000)

        vault.sweepExpired()
        vault.sweepExpired()
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertTrue(vault.isUnlocked(2L))
        assertNotNull(vault.get(2L))

        clock.advance(30_000)
        vault.sweepExpired()
        assertFalse(vault.isUnlocked(2L))
        assertNull(vault.get(2L))
    }

    /** 重新 put 会替换 key 并以当前时间重置活动时间。 */
    @Test
    fun putReplacesKeyAndResetsActivityTime() {
        val clock = FakeClock()
        val vault = PhraseVault(clock = clock::now)
        val first = key(1)
        val second = key(2)
        vault.put(1L, first)
        clock.advance(50_000)
        vault.put(1L, second)
        assertEquals(second, vault.get(1L))
        clock.advance(50_000)
        assertTrue(vault.isUnlocked(1L))
        assertEquals(second, vault.get(1L))
        clock.advance(10_000)
        assertFalse(vault.isUnlocked(1L))
    }

    /** 仅接受 AES-256 key；非法 key 不进入会话。 */
    @Test
    fun putRejectsNonAes256Key() {
        val vault = PhraseVault(clock = { 1_000L })
        expectIllegalArgument {
            vault.put(1L, SecretKeySpec(ByteArray(16) { 1 }, PhraseCryptoConstants.KEY_ALGORITHM))
        }
        expectIllegalArgument {
            vault.put(1L, SecretKeySpec(ByteArray(32) { 1 }, "HmacSHA256"))
        }
        expectIllegalArgument {
            vault.put(1L, SecretKeySpec(ByteArray(31) { 1 }, PhraseCryptoConstants.KEY_ALGORITHM))
        }
        assertFalse(vault.isUnlocked(1L))
        assertNull(vault.get(1L))
    }

    /** 自定义 timeoutMs 生效；非正超时必须在构造时拒绝。 */
    @Test
    fun customTimeoutIsHonoredAndNonPositiveRejected() {
        val clock = FakeClock()
        val vault = PhraseVault(clock = clock::now, timeoutMs = 1_000L)
        vault.put(1L, key(1))
        clock.advance(999L)
        assertTrue(vault.isUnlocked(1L))
        clock.advance(1L)
        assertFalse(vault.isUnlocked(1L))

        expectIllegalArgument { PhraseVault(clock = clock::now, timeoutMs = 0L) }
        expectIllegalArgument { PhraseVault(clock = clock::now, timeoutMs = -1L) }
    }

    /** 多线程并发 put/get/touch/sweep/lock 不抛异常；最后 lockAll 后所有会话都不可用。 */
    @Test
    fun concurrentOperationsAreThreadSafe() = runBlocking {
        val vault = PhraseVault(clock = { 1_000L })
        val jobs = (0 until 8).map { worker ->
            launch(Dispatchers.Default) {
                repeat(200) { iteration ->
                    val groupId = ((iteration + worker) % 4).toLong() + 1L
                    when ((iteration + worker) % 6) {
                        0 -> vault.put(groupId, key(groupId.toInt()))
                        1 -> vault.touch(groupId)
                        2 -> vault.get(groupId)
                        3 -> vault.isUnlocked(groupId)
                        4 -> vault.sweepExpired()
                        else -> vault.lock(groupId)
                    }
                }
            }
        }
        jobs.joinAll()
        vault.lockAll()
        (1L..4L).forEach { groupId ->
            assertFalse(vault.isUnlocked(groupId))
            assertNull(vault.get(groupId))
        }
    }
}
