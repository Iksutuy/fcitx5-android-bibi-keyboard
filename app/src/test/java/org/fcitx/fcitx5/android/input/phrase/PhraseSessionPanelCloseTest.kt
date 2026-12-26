/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseAutoLockTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhraseSessionController.onPanelClosed] 的“关闭面板立即锁定”开关协作测试。
 *
 * 验证 lockVault=true（默认）保持原有立即锁定；lockVault=false 只清理 UI/待填充状态、不丢弃
 * 已解锁会话，且保留跟踪分组让 TTL 到期时 `onTimeoutTick` 仍能强制锁定；内部 Activity 流程
 * 期间两种模式都不锁定。
 */
class PhraseSessionPanelCloseTest {

    /** 记录 lockAll/sweep/touch 的假 vault。 */
    private class FakeVault : PhraseVaultSession {
        var lockAllCount: Int = 0
        var cancelPendingCount: Int = 0
        var sweepCount: Int = 0
        val touchedGroups: MutableList<Long> = mutableListOf()
        val remaining: MutableMap<Long, Long> = mutableMapOf()

        override fun lockAll() {
            lockAllCount += 1
            remaining.clear()
        }

        override fun cancelPendingUnlocks() {
            cancelPendingCount += 1
        }

        override fun sweepExpired() {
            sweepCount += 1
        }

        override fun touch(groupId: Long) {
            touchedGroups += groupId
        }

        override fun remainingTtlMs(groupId: Long): Long = remaining[groupId] ?: 0L
    }

    /** 记录清理调用的假 UI 状态钩子。 */
    private class FakeUiState : PhraseUiStateHooks {
        var activityFlowActive: Boolean = false
        var restorePending: Boolean = false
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

    /** 测试夹具：控制器 + fake vault/UI 状态 + 锁定原因记录。 */
    private class Fixture {
        val vault = FakeVault()
        val uiState = FakeUiState()
        val reasons = mutableListOf<PhraseLockReason>()
        val controller = PhraseSessionController(
            clock = { 10_000L },
            pendingFill = PendingPhraseFill(clock = { 10_000L }),
            vault = vault,
            currentTarget = { null },
            uiState = uiState,
            restoreWindowEnabled = false,
        ).apply {
            addLockListener(this) { reason, _ -> reasons += reason }
        }
    }

    /** 默认 lockVault=true：面板关闭立即锁定并清理 UI 状态、通知监听器。 */
    @Test
    fun `panel close with default lockVault locks vault and clears ui`() {
        val fixture = Fixture()
        fixture.controller.onPanelClosed()
        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertEquals(listOf(PhraseLockReason.PANEL_CLOSED), fixture.reasons)
    }

    /** lockVault=false：不丢弃已解锁会话，但仍清理 UI 状态并通知监听器清空明文。 */
    @Test
    fun `panel close with lockVault false keeps session but clears ui`() {
        val fixture = Fixture()
        fixture.controller.onEncryptedGroupVisible(7L)
        fixture.controller.onPanelClosed(vaultLocked = true, lockVault = false)

        assertEquals("vault session must survive panel close when setting is off", 0, fixture.vault.lockAllCount)
        assertEquals("pending unlock contexts must not outlive the panel", 1, fixture.vault.cancelPendingCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertEquals(listOf(PhraseLockReason.PANEL_CLOSED), fixture.reasons)
        assertFalse("no lock reason should be emitted as a session lock count", fixture.vault.lockAllCount > 0)
    }

    /** lockVault=false 仍保留跟踪分组：TTL 到期后 onTimeoutTick 强制锁定。 */
    @Test
    fun `ttl timeout still locks after ui-only panel close`() {
        val fixture = Fixture()
        fixture.controller.onEncryptedGroupVisible(7L)
        fixture.vault.remaining[7L] = 5_000L
        fixture.controller.onPanelClosed(vaultLocked = true, lockVault = false)
        assertEquals(0, fixture.vault.lockAllCount)

        fixture.vault.remaining[7L] = 0L
        assertTrue(
            "expired tracked group must trigger forced lock",
            fixture.controller.onTimeoutTick(),
        )
        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals("timeout lock reason must be recorded", PhraseLockReason.TIMEOUT, fixture.reasons.last())
        assertFalse("tracked groups must be cleared after timeout lock", fixture.controller.onTimeoutTick())
    }

    /** 内部 Activity 流程期间，无论 lockVault 取值都忽略面板关闭锁定。 */
    @Test
    fun `internal flow protects panel close for both modes`() {
        val fixture = Fixture()
        fixture.uiState.activityFlowActive = true
        fixture.controller.onPanelClosed(vaultLocked = false, lockVault = true)
        fixture.controller.onPanelClosed(vaultLocked = true, lockVault = false)
        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(0, fixture.uiState.clearSelectionCount)
        assertEquals(0, fixture.uiState.clearRestoreCount)
        assertTrue(fixture.reasons.isEmpty())
    }

    /** 直到熄屏模式禁用/忽略“关闭面板立即锁定”：其他超时模式保持原行为。 */
    @Test
    fun `until screen off disables panel close lock setting`() {
        assertFalse(
            PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(
                lockOnPanelClose = true,
                internalFlowActive = false,
                autoLockTimeout = PhraseAutoLockTimeout.UNTIL_SCREEN_OFF,
            )
        )
        assertTrue(
            PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(
                lockOnPanelClose = true,
                internalFlowActive = false,
                autoLockTimeout = PhraseAutoLockTimeout.ONE_MINUTE,
            )
        )
        assertFalse(
            PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(
                lockOnPanelClose = false,
                internalFlowActive = false,
                autoLockTimeout = PhraseAutoLockTimeout.ONE_MINUTE,
            )
        )
        assertFalse(
            PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose(
                lockOnPanelClose = true,
                internalFlowActive = true,
                autoLockTimeout = PhraseAutoLockTimeout.ONE_MINUTE,
            )
        )
    }
}
