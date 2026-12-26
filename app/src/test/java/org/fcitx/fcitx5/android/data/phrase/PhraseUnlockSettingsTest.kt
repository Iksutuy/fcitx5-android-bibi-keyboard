/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 常用语解锁设置选项与默认值的 JVM 测试。
 *
 * 验证自动锁定时间选项为 直到熄屏（默认）/30 秒/1 分钟/5 分钟/15 分钟；默认“直到熄屏”对应
 * [PhraseVaultPolicy.NO_TIMEOUT_MS]（无限，不按时间过期），其余选项为正毫秒有限值并保持原有
 * 行为；每个选项有独立双语文案资源；偏好键非空/互不重复（不读写 SharedPreferences）。
 */
class PhraseUnlockSettingsTest {

    /** 下拉选项与顺序固定；“直到熄屏”为无限，其余为有限正毫秒。 */
    @Test
    fun `auto lock timeout options match product requirement`() {
        assertEquals(
            listOf(
                PhraseVaultPolicy.NO_TIMEOUT_MS,
                30_000L,
                60_000L,
                300_000L,
                900_000L,
            ),
            PhraseAutoLockTimeout.entries.map { it.timeoutMs },
        )
        assertEquals(PhraseAutoLockTimeout.UNTIL_SCREEN_OFF, PhraseAutoLockTimeout.DEFAULT)
        assertTrue(PhraseAutoLockTimeout.DEFAULT.isUntilScreenOff)
        assertEquals(PhraseVaultPolicy.NO_TIMEOUT_MS, PhraseAutoLockTimeout.DEFAULT.timeoutMs)
        assertEquals(Long.MAX_VALUE, PhraseVaultPolicy.NO_TIMEOUT_MS)
        assertTrue(PhraseVaultPolicy.isUnlimitedTimeout(PhraseAutoLockTimeout.DEFAULT.timeoutMs))

        val finite = PhraseAutoLockTimeout.entries.filter { !it.isUntilScreenOff }
        assertEquals(
            listOf(
                PhraseAutoLockTimeout.THIRTY_SECONDS,
                PhraseAutoLockTimeout.ONE_MINUTE,
                PhraseAutoLockTimeout.FIVE_MINUTES,
                PhraseAutoLockTimeout.FIFTEEN_MINUTES,
            ),
            finite,
        )
        assertTrue("finite options must be positive", finite.all { it.timeoutMs > 0L })
        assertTrue("finite options must not be unlimited", finite.none { it.isUntilScreenOff })
        assertFalse(PhraseVaultPolicy.isUnlimitedTimeout(PhraseAutoLockTimeout.ONE_MINUTE.timeoutMs))
    }

    /** 兜底会话默认超时保持 60 秒；默认设置已改为直到熄屏（无限），二者不再相等。 */
    @Test
    fun `default auto lock is until screen off while vault fallback stays one minute`() {
        assertEquals(60_000L, PhraseVaultPolicy.SESSION_TIMEOUT_MS)
        assertEquals(PhraseVaultPolicy.NO_TIMEOUT_MS, PhraseAutoLockTimeout.DEFAULT.timeoutMs)
        assertNotEquals(
            PhraseVaultPolicy.SESSION_TIMEOUT_MS,
            PhraseAutoLockTimeout.DEFAULT.timeoutMs,
        )
    }

    /** 每个选项映射到独立且非空的字符串资源。 */
    @Test
    fun `auto lock timeout options use distinct string resources`() {
        val expected = listOf(
            R.string.phrase_auto_lock_until_screen_off,
            R.string.phrase_auto_lock_30s,
            R.string.phrase_auto_lock_1m,
            R.string.phrase_auto_lock_5m,
            R.string.phrase_auto_lock_15m,
        )
        assertEquals(expected, PhraseAutoLockTimeout.entries.map { it.stringRes })
        assertEquals(expected.size, expected.toSet().size)
        expected.forEach { assertTrue("string resource id must not be zero", it != 0) }
    }

    /** 偏好键固定且互不冲突；只保存非敏感配置。 */
    @Test
    fun `preference keys are stable and distinct`() {
        assertEquals("phrase_auto_lock_timeout", PhraseUnlockPrefsKeys.AUTO_LOCK_TIMEOUT)
        assertEquals("phrase_lock_on_panel_close", PhraseUnlockPrefsKeys.LOCK_ON_PANEL_CLOSE)
        assertNotEquals(
            PhraseUnlockPrefsKeys.AUTO_LOCK_TIMEOUT,
            PhraseUnlockPrefsKeys.LOCK_ON_PANEL_CLOSE,
        )
    }
}
