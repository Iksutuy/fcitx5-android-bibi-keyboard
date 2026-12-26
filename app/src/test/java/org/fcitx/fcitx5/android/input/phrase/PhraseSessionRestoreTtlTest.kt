/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.text.InputType
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 恢复保护 TTL 跟随自动锁定设置的测试（I2）。
 *
 * 验证 `RESTORE_TTL_MS` 不再固定 60 秒：`restoreTtlMsFor` 取 `max(60s, autoLock TTL)`，5 分钟/
 * 15 分钟设置下恢复保护不会提前过期；provider 每次判断动态读取；设置缩短后过期按新值生效。
 */
class PhraseSessionRestoreTtlTest {

    /** 可推进的单调假时钟。 */
    private class FakeClock(var now: Long = 10_000L) {
        /** 推进 [ms] 毫秒。 */
        fun advance(ms: Long) {
            now += ms
        }
    }

    /** 记录清理调用的假 UI 状态钩子。 */
    private class FakeUiState : PhraseUiStateHooks {
        var activityFlowActive: Boolean = false
        var restorePending: Boolean = true
        var clearSelectionCount: Int = 0
        var clearRestoreCount: Int = 0

        override fun isActivityFlowActive(): Boolean = activityFlowActive

        override fun isRestorePending(): Boolean = restorePending

        override fun clearSelection() {
            clearSelectionCount += 1
        }

        override fun clearRestore() {
            clearRestoreCount += 1
        }
    }

    /** 最小 fake vault（恢复保护测试不触碰会话）。 */
    private class FakeVault : PhraseVaultSession {
        override fun lockAll() = Unit

        override fun cancelPendingUnlocks() = Unit

        override fun sweepExpired() = Unit

        override fun touch(groupId: Long) = Unit

        override fun remainingTtlMs(groupId: Long): Long = 0L
    }

    /** 测试夹具：可调恢复 TTL provider + 已记录宿主目标的控制器。 */
    private class Fixture(
        autoLockTimeoutMs: Long,
        startMs: Long = 10_000L,
    ) {
        val clock = FakeClock(startMs)
        val uiState = FakeUiState()
        var autoLockMs: Long = autoLockTimeoutMs
        var current: PhraseTarget? = PhraseTarget(
            packageName = "com.example.app",
            editorKey = PhraseEditorKey.from(
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                fieldId = 42,
                imeOptions = 0,
                hintText = "password",
            ),
            connectionToken = 7L,
            inputSessionId = 1L,
            isOwnApp = false,
        )
        val controller = PhraseSessionController(
            clock = { clock.now },
            pendingFill = PendingPhraseFill(clock = { clock.now }),
            vault = FakeVault(),
            currentTarget = { current },
            uiState = uiState,
            restoreWindowEnabled = false,
            restoreTtlMsProvider = {
                PhraseSessionController.restoreTtlMsFor(autoLockMs)
            },
        ).apply {
            onInternalActivityLaunched()
        }
    }

    /** 纯函数：至少 60 秒，并跟随 5/15 分钟等更长设置。 */
    @Test
    fun `restoreTtlMsFor takes max of 60s and auto lock timeout`() {
        assertEquals(60_000L, PhraseSessionController.RESTORE_TTL_MS)
        assertEquals(60_000L, PhraseSessionController.restoreTtlMsFor(30_000L))
        assertEquals(60_000L, PhraseSessionController.restoreTtlMsFor(60_000L))
        assertEquals(300_000L, PhraseSessionController.restoreTtlMsFor(300_000L))
        assertEquals(900_000L, PhraseSessionController.restoreTtlMsFor(900_000L))
        assertEquals(60_000L, PhraseSessionController.restoreTtlMsFor(0L))
        assertEquals(60_000L, PhraseSessionController.restoreTtlMsFor(-1L))
    }

    /** “直到熄屏”的无限 TTL 不能把恢复保护变成永不过期，必须收敛回基础 60 秒。 */
    @Test
    fun `unlimited auto lock keeps restore ttl at base sixty seconds`() {
        assertEquals(60_000L, PhraseSessionController.restoreTtlMsFor(PhraseVaultPolicy.NO_TIMEOUT_MS))
        assertEquals(60_000L, PhraseSessionController.restoreTtlMsFor(Long.MAX_VALUE))

        val fixture = Fixture(autoLockTimeoutMs = PhraseVaultPolicy.NO_TIMEOUT_MS)
        assertTrue(fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(59_999L)
        assertTrue(fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(1L)
        assertFalse(
            "unlimited auto lock must not keep restore protection past 60s",
            fixture.controller.isRestoreProtectionActive(),
        )
    }

    /** 默认 60 秒设置：边界前有效，到达 60 秒过期并清理目标。 */
    @Test
    fun `default one minute restore ttl expires at sixty seconds`() {
        val fixture = Fixture(autoLockTimeoutMs = 60_000L)
        assertTrue(fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(59_999L)
        assertTrue(fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(1L)
        assertFalse("restore protection must expire at 60s", fixture.controller.isRestoreProtectionActive())
    }

    /** 5 分钟自动锁定：恢复保护延长到 5 分钟，不会在 60 秒提前过期。 */
    @Test
    fun `five minute auto lock extends restore protection`() {
        val fixture = Fixture(autoLockTimeoutMs = 300_000L)
        fixture.clock.advance(60_000L)
        assertTrue("5m setting must keep protection past 60s", fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(239_999L)
        assertTrue(fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(1L)
        assertFalse("restore protection must expire at 5m", fixture.controller.isRestoreProtectionActive())
    }

    /** 15 分钟自动锁定：恢复保护延长到 15 分钟。 */
    @Test
    fun `fifteen minute auto lock extends restore protection`() {
        val fixture = Fixture(autoLockTimeoutMs = 900_000L)
        fixture.clock.advance(300_000L)
        assertTrue("15m setting must keep protection past 5m", fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(599_999L)
        assertTrue(fixture.controller.isRestoreProtectionActive())
        fixture.clock.advance(1L)
        assertFalse("restore protection must expire at 15m", fixture.controller.isRestoreProtectionActive())
    }

    /** provider 动态读取：保护期内把设置从 60 秒延长到 5 分钟后立即延长；缩短后按新值过期。 */
    @Test
    fun `restore ttl provider is read dynamically`() {
        val fixture = Fixture(autoLockTimeoutMs = 60_000L)
        fixture.clock.advance(90_000L)
        // 60 秒设置在 90 秒时已过期；但若设置改为 5 分钟且尚未 prune，则按新值仍有效（动态读取）。
        fixture.autoLockMs = 300_000L
        assertTrue(
            "provider must be consulted on each check",
            fixture.controller.isRestoreProtectionActive(),
        )
        fixture.clock.advance(60_000L)
        fixture.autoLockMs = 60_000L
        assertFalse(
            "shortened setting must expire existing target immediately",
            fixture.controller.isRestoreProtectionActive(),
        )
    }

    /** 目标过期后不再保护面板关闭锁定（onPanelClosed 仍按普通路径锁定）。 */
    @Test
    fun `expired restore target no longer protects panel close`() {
        val fixture = Fixture(autoLockTimeoutMs = 60_000L)
        fixture.clock.advance(60_000L)
        assertFalse(fixture.controller.isRestoreProtectionActive())
        // 过期后 isInternalFlowProtected() 不再为 true；onPanelClosed 会正常清理 UI 状态。
        fixture.controller.onPanelClosed()
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
    }
}
