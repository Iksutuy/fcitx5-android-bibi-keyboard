/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [PhraseUiController] 的纯 JVM 测试。
 *
 * 控制器只承载 id/来源/错误码等非敏感状态：验证一次性消费语义、覆盖语义与清理，
 * 确保 Activity 返回后 IME 只能取到待恢复分组/条目引用，不会有明文字段。
 */
class PhraseUiControllerTest {

    @Before
    fun setUp() {
        PhraseUiController.clearForTest()
    }

    @After
    fun tearDown() {
        PhraseUiController.clearForTest()
    }

    /** 初始状态为空。 */
    @Test
    fun `initial state is empty`() {
        assertNull(PhraseUiController.selectedGroupId())
        assertNull(PhraseUiController.consumeRestore())
        assertNull(PhraseUiController.consumeSelection())
        assertNull(PhraseUiController.consumeUnlockError())
    }

    /** 选中分组可读写，供搜索默认当前组与面板恢复使用。 */
    @Test
    fun `selected group is stored and overwritten`() {
        PhraseUiController.selectGroup(3L)
        assertEquals(3L, PhraseUiController.selectedGroupId())
        PhraseUiController.selectGroup(5L)
        assertEquals(5L, PhraseUiController.selectedGroupId())
    }

    /** 待恢复请求是一次性的：peek 不消费，consume 后清空，重复写入取最新值。 */
    @Test
    fun `restore request is one shot and latest wins`() {
        PhraseUiController.requestRestore(1L, PhraseActivitySource.PANEL)
        PhraseUiController.requestRestore(2L, PhraseActivitySource.SEARCH)
        assertEquals(
            PhraseRestoreRequest(2L, PhraseActivitySource.SEARCH),
            PhraseUiController.peekRestore(),
        )
        assertEquals(
            PhraseRestoreRequest(2L, PhraseActivitySource.SEARCH),
            PhraseUiController.consumeRestore(),
        )
        assertNull(PhraseUiController.consumeRestore())
        assertNull(PhraseUiController.peekRestore())
    }

    /** 待恢复请求允许未知分组（新增后清空选择等场景），仍保持一次性语义。 */
    @Test
    fun `restore request supports null group`() {
        PhraseUiController.requestRestore(null, PhraseActivitySource.SEARCH)
        assertEquals(
            PhraseRestoreRequest(null, PhraseActivitySource.SEARCH),
            PhraseUiController.consumeRestore(),
        )
        assertNull(PhraseUiController.consumeRestore())
    }

    /** 搜索结果只保存条目/分组 id，一次性消费，最新覆盖旧值。 */
    @Test
    fun `selection is one shot and id only`() {
        PhraseUiController.offerSelection(10L, 2L)
        PhraseUiController.offerSelection(11L, 2L)
        assertEquals(PhraseEntryRef(11L, 2L), PhraseUiController.consumeSelection())
        assertNull(PhraseUiController.consumeSelection())
    }

    /** 解锁错误按分组 id + 错误码记录，一次性消费并可显式清除。 */
    @Test
    fun `unlock error is reported and consumed once`() {
        PhraseUiController.reportUnlockError(2L, PhraseVaultError.KEY_INVALIDATED)
        assertEquals(
            PhraseUnlockError(2L, PhraseVaultError.KEY_INVALIDATED),
            PhraseUiController.consumeUnlockError(),
        )
        assertNull(PhraseUiController.consumeUnlockError())

        PhraseUiController.reportUnlockError(
            3L,
            PhraseVaultError.CANCELLED,
            PhraseUnlockMessage.DEVICE_LOCKED,
        )
        assertEquals(
            PhraseUnlockError(3L, PhraseVaultError.CANCELLED, PhraseUnlockMessage.DEVICE_LOCKED),
            PhraseUiController.consumeUnlockError(),
        )

        PhraseUiController.reportUnlockError(1L, PhraseVaultError.CANCELLED)
        PhraseUiController.clearUnlockError()
        assertNull(PhraseUiController.consumeUnlockError())
    }

    /** 测试清理会清空选中组、待恢复、选中条目与解锁错误等全部状态。 */
    @Test
    fun `clearForTest resets all state`() {
        PhraseUiController.selectGroup(1L)
        PhraseUiController.requestRestore(1L, PhraseActivitySource.MANAGE)
        PhraseUiController.offerSelection(7L, 1L)
        PhraseUiController.reportUnlockError(1L, PhraseVaultError.CANCELLED)
        PhraseUiController.beginActivityFlow()
        PhraseUiController.beginPhraseAddOverlayFlow()
        PhraseUiController.clearForTest()
        PhraseEditDraftHolder.clearForTest()
        assertNull(PhraseUiController.selectedGroupId())
        assertNull(PhraseUiController.consumeRestore())
        assertNull(PhraseUiController.consumeSelection())
        assertNull(PhraseUiController.consumeUnlockError())
        assertNull(PhraseUiController.consumePhraseAddUnlock())
        assertFalse(PhraseUiController.isActivityFlowActive())
        assertFalse(PhraseUiController.isPhraseAddOverlayFlowActive())
    }

    /** Activity 流程计数支持嵌套、成对结束，重复结束不会变成负数。 */
    @Test
    fun `activity flow depth is balanced and never negative`() {
        assertFalse(PhraseUiController.isActivityFlowActive())
        PhraseUiController.endActivityFlow()
        assertFalse(PhraseUiController.isActivityFlowActive())
        PhraseUiController.beginActivityFlow()
        PhraseUiController.beginActivityFlow()
        assertTrue(PhraseUiController.isActivityFlowActive())
        PhraseUiController.endActivityFlow()
        assertTrue(PhraseUiController.isActivityFlowActive())
        PhraseUiController.endActivityFlow()
        assertFalse(PhraseUiController.isActivityFlowActive())
        PhraseUiController.endActivityFlow()
        assertFalse(PhraseUiController.isActivityFlowActive())
    }

    /** 新增浮层流程计数独立于 Activity 流程，支持嵌套、成对结束且不会变成负数。 */
    @Test
    fun `add overlay flow depth is balanced and independent`() {
        assertFalse(PhraseUiController.isPhraseAddOverlayFlowActive())
        PhraseUiController.endPhraseAddOverlayFlow()
        assertFalse(PhraseUiController.isPhraseAddOverlayFlowActive())
        PhraseUiController.beginPhraseAddOverlayFlow()
        PhraseUiController.beginPhraseAddOverlayFlow()
        assertTrue(PhraseUiController.isPhraseAddOverlayFlowActive())
        assertFalse(PhraseUiController.isActivityFlowActive())
        PhraseUiController.endPhraseAddOverlayFlow()
        assertTrue(PhraseUiController.isPhraseAddOverlayFlowActive())
        PhraseUiController.endPhraseAddOverlayFlow()
        assertFalse(PhraseUiController.isPhraseAddOverlayFlowActive())
        PhraseUiController.endPhraseAddOverlayFlow()
        assertFalse(PhraseUiController.isPhraseAddOverlayFlowActive())
    }

    /** 新增浮层“去解锁”请求只保存分组 id、一次性消费，并可显式清除。 */
    @Test
    fun `phrase add unlock request is one shot and clearable`() {
        PhraseUiController.clearPhraseAddUnlock()
        assertNull(PhraseUiController.consumePhraseAddUnlock())
        PhraseUiController.requestPhraseAddUnlock(2L)
        PhraseUiController.requestPhraseAddUnlock(3L)
        assertEquals(3L, PhraseUiController.consumePhraseAddUnlock())
        assertNull(PhraseUiController.consumePhraseAddUnlock())

        PhraseUiController.requestPhraseAddUnlock(4L)
        PhraseUiController.clearPhraseAddUnlock()
        assertNull(PhraseUiController.consumePhraseAddUnlock())
    }

}
