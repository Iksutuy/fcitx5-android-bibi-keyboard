/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 常用语解锁设置选项与默认值的 JVM 测试。
 *
 * 验证自动锁定时间选项为 30 秒/1 分钟/5 分钟/15 分钟、默认 1 分钟且与 vault 默认 TTL 一致，
 * 每个选项有独立双语文案资源，并确认偏好键非空/互不重复（不读写 SharedPreferences）。
 */
class PhraseUnlockSettingsTest {

    /** 下拉选项与顺序固定；每个值为正毫秒数。 */
    @Test
    fun `auto lock timeout options match product requirement`() {
        assertEquals(
            listOf(30_000L, 60_000L, 300_000L, 900_000L),
            PhraseAutoLockTimeout.entries.map { it.timeoutMs },
        )
        assertEquals(PhraseAutoLockTimeout.ONE_MINUTE, PhraseAutoLockTimeout.DEFAULT)
        assertEquals(60_000L, PhraseAutoLockTimeout.DEFAULT.timeoutMs)
        assertTrue(PhraseAutoLockTimeout.entries.all { it.timeoutMs > 0L })
    }

    /** 默认 TTL 与会话默认超时（60 秒）保持一致。 */
    @Test
    fun `default auto lock matches vault session default`() {
        assertEquals(
            PhraseVaultPolicy.SESSION_TIMEOUT_MS,
            PhraseAutoLockTimeout.DEFAULT.timeoutMs,
        )
        assertEquals(60_000L, PhraseVaultPolicy.SESSION_TIMEOUT_MS)
    }

    /** 每个选项映射到独立且非空的字符串资源。 */
    @Test
    fun `auto lock timeout options use distinct string resources`() {
        val expected = listOf(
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
