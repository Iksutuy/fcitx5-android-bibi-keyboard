/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.text.InputType
import org.fcitx.fcitx5.android.data.phrase.PhraseAutoLockTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PhraseSessionController` 纯 JVM 事件/生命周期测试（不依赖 Android 运行时）。
 *
 * 覆盖：面板关闭、键盘隐藏、屏幕关闭、设备锁定、应用后台、焦点丢失、输入解绑、超时 tick、
 * touch 续期、内部 Activity 流程白名单、Activity 返回目标校验、恢复目标 TTL/宿主返回后保护结束、
 * 无 Activity 流程时自身应用/不可填充目标清 restore 并锁定、每次输入会话变化清 pending、应用切换、
 * 字段切换、`onPanelClosed(vaultLocked = true)` 收敛重复 `lockAll`、锁监听通知与 `PendingPhraseFill`
 * 清理。Fake 实现替代 `PhraseVaultManager` 与 `PhraseUiController`，不接触真实 DEK/Keystore/Activity。
 *
 * 局限：真实 `ACTION_SCREEN_OFF` 接收、Activity 生命周期回调顺序与 InputConnection 身份需真机
 * 验收；本测试只证明控制器状态机在给定事件序列下的决策。
 */
class PhraseSessionControllerTest {

    /** 可控单调时钟（毫秒）。 */
    private class FakeClock(var nowMs: Long = 10_000L) {
        /** 推进时钟。 */
        fun advance(deltaMs: Long) {
            nowMs += deltaMs
        }
    }

    /** 记录锁定/touch/sweep 调用的假 vault。 */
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

    /** 假 UI/Activity 流程钩子，记录清除调用次数。 */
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

    /** 测试夹具：控制器 + 可变当前目标 + fake 依赖。 */
    private class Fixture(
        nowMs: Long = 10_000L,
        restoreWindowEnabled: Boolean = PhraseInputViewRestorePolicy.PHRASE_INPUT_VIEW_RESTORE_ENABLED,
    ) {
        val clock = FakeClock(nowMs)
        val vault = FakeVault()
        val uiState = FakeUiState()
        val pending = PendingPhraseFill(clock = { clock.nowMs })
        var current: PhraseTarget? = null
        var externalAuthActive: Boolean = false
        var autoLockTimeout: PhraseAutoLockTimeout = PhraseAutoLockTimeout.ONE_MINUTE

        /** 夹具默认记录的锁定/清理原因，便于直到熄屏模式与超时回归断言。 */
        val reasons = mutableListOf<PhraseLockReason>()

        /** 夹具记录的原因 + vault 是否真正锁定（false 表示仅清理界面明文）。 */
        val lockEvents = mutableListOf<Pair<PhraseLockReason, Boolean>>()
        val controller = PhraseSessionController(
            clock = { clock.nowMs },
            pendingFill = pending,
            vault = vault,
            currentTarget = { current },
            uiState = uiState,
            restoreWindowEnabled = restoreWindowEnabled,
            shouldPreserveRestoreTarget = { externalAuthActive },
            autoLockTimeoutProvider = { autoLockTimeout },
        )

        init {
            controller.addLockListener(this) { reason, vaultLocked ->
                reasons += reason
                lockEvents += reason to vaultLocked
            }
        }
    }

    /** 构造 Password 字段 key。 */
    private fun passwordKey(fieldId: Int = 42, hint: String? = "password"): PhraseEditorKey =
        PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            fieldId = fieldId,
            imeOptions = 0,
            hintText = hint,
        )

    /** 构造普通文本字段 key。 */
    private fun plainKey(fieldId: Int = 42, hint: String? = "note"): PhraseEditorKey =
        PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            fieldId = fieldId,
            imeOptions = 0,
            hintText = hint,
        )

    /** 构造目标快照。 */
    private fun newTarget(
        packageName: String = "com.example.app",
        editorKey: PhraseEditorKey = passwordKey(),
        connectionToken: Long = 7L,
        inputSessionId: Long = 1L,
        isOwnApp: Boolean = false,
    ): PhraseTarget = PhraseTarget(
        packageName = packageName,
        editorKey = editorKey,
        connectionToken = connectionToken,
        inputSessionId = inputSessionId,
        isOwnApp = isOwnApp,
    )

    /** 面板正常关闭：锁定 vault、清 pending 与恢复/选择状态、通知监听器。 */
    @Test
    fun `panel close locks vault and clears pending state`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        val request = fixture.controller.offerFill(PhraseFillKind.SECRET)
        assertNotNull(request)
        val reasons = mutableListOf<PhraseLockReason>()
        fixture.controller.addLockListener("window") { reason, _ -> reasons += reason }

        fixture.controller.onPanelClosed()

        assertEquals(1, fixture.vault.lockAllCount)
        assertNull(fixture.controller.peekPendingFill())
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertEquals(listOf(PhraseLockReason.PANEL_CLOSED), reasons)
    }

    /** 调用方已锁定 vault（PhraseWindow.onDetached）时不再重复 lockAll，但状态清理/通知仍各一次。 */
    @Test
    fun `panel close with caller vault lock skips duplicate lockAll`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.SECRET))
        val reasons = mutableListOf<PhraseLockReason>()
        fixture.controller.addLockListener("window") { reason, _ -> reasons += reason }

        fixture.controller.onPanelClosed(vaultLocked = true)

        assertEquals(0, fixture.vault.lockAllCount)
        assertNull(fixture.controller.peekPendingFill())
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertEquals(listOf(PhraseLockReason.PANEL_CLOSED), reasons)
    }

    /** 内部 Activity 流程期间键盘隐藏与面板 detach 事件不得误锁或清 restore。 */
    @Test
    fun `keyboard hide and panel close are skipped during internal activity flow`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.activityFlowActive = true
        fixture.uiState.restorePending = true
        val request = fixture.controller.offerFill(PhraseFillKind.SECRET)
        assertNotNull(request)

        fixture.controller.onKeyboardHidden()
        fixture.controller.onPanelClosed()

        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(0, fixture.uiState.clearRestoreCount)
        assertNotNull(
            "internal activity flow must not clear pending fill unexpectedly",
            fixture.controller.peekPendingFill(),
        )

        fixture.uiState.activityFlowActive = false
        fixture.uiState.restorePending = false
        fixture.controller.onKeyboardHidden()
        assertEquals(1, fixture.vault.lockAllCount)
    }

    /** 仅“启动前宿主目标未过期且尚未返回”的恢复请求才保护键盘隐藏；陈旧 restore 不保护。 */
    @Test
    fun `keyboard hide is skipped only while active restore target exists`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        assertTrue(fixture.controller.isRestoreProtectionActive())

        fixture.controller.onKeyboardHidden()
        assertEquals(0, fixture.vault.lockAllCount)

        fixture.uiState.restorePending = false
        fixture.controller.onKeyboardHidden()
        assertEquals(1, fixture.vault.lockAllCount)
    }

    /** 只有 Task 4 待恢复请求、但没有启动前宿主目标的陈旧状态不得长期跳过键盘隐藏。 */
    @Test
    fun `stale restore request without captured target does not protect keyboard hide`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.restorePending = true

        fixture.controller.onKeyboardHidden()

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
    }

    /** 恢复目标超过短 TTL：键盘隐藏/焦点丢失不再被跳过，清理 restore 并锁定。 */
    @Test
    fun `restore target expires and keyboard hide locks`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        fixture.clock.advance(PhraseSessionController.RESTORE_TTL_MS)

        fixture.controller.onKeyboardHidden()

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertFalse(fixture.controller.isRestoreProtectionActive())
        assertFalse(fixture.controller.shouldRestorePhraseWindow())
    }

    /** 恢复目标在 Activity 返回时已过期：按 RESTORE_EXPIRED 锁定，不恢复/不绑选中条目。 */
    @Test
    fun `expired restore target locks on host return`() {
        val fixture = Fixture()
        val original = newTarget()
        fixture.current = original
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        fixture.clock.advance(PhraseSessionController.RESTORE_TTL_MS)
        val reasons = mutableListOf<PhraseLockReason>()
        fixture.controller.addLockListener("test") { reason, _ -> reasons += reason }

        fixture.controller.onInputSessionStarted(original)

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(listOf(PhraseLockReason.RESTORE_EXPIRED), reasons)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertNull(fixture.controller.offerRestoredSelection(PhraseFillKind.PLAIN))
    }

    /** Activity 返回匹配宿主后恢复保护结束：即使 Task 4 restore 请求仍在，键盘隐藏也应锁定。 */
    @Test
    fun `keyboard hide locks after matching host return`() {
        val fixture = Fixture()
        val original = newTarget()
        fixture.current = original
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        fixture.controller.onInputSessionStarted(original)
        assertFalse(fixture.controller.isRestoreProtectionActive())

        fixture.controller.onKeyboardHidden()

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
    }

    /**
     * flag=true 时：宿主返回不提前结束保护；旧窗口 detach 不 lockAll/清 restore；新窗口消费
     * restore 后才结束保护，之后键盘隐藏仍能正常锁定。
     */
    @Test
    fun `enabled restore keeps protection through old window detach until new window consumes restore`() {
        val fixture = Fixture(restoreWindowEnabled = true)
        val original = newTarget(connectionToken = 7L, inputSessionId = 1L)
        fixture.current = original
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()

        val returned = newTarget(connectionToken = 9L, inputSessionId = 2L)
        fixture.current = returned
        fixture.controller.onInputSessionStarted(returned)
        assertTrue(
            "host return must keep protection while auto restore is enabled",
            fixture.controller.isRestoreProtectionActive(),
        )
        assertTrue(fixture.controller.shouldRestorePhraseWindow())
        assertTrue(
            "policy true must not end protection before new window attach consumes restore",
            fixture.controller.isRestoreProtectionActive(),
        )

        // 旧窗口 onDetached 先于新窗口 onAttached：保护期内不得 lockAll/清 restore/selection。
        fixture.controller.onPanelClosed()
        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(0, fixture.uiState.clearRestoreCount)
        assertEquals(0, fixture.uiState.clearSelectionCount)
        assertTrue(fixture.controller.isRestoreProtectionActive())

        // 新窗口 onAttached 消费 restore（无搜索结果选中条目路径）。
        fixture.controller.onRestoreCompleted()
        assertFalse(fixture.controller.isRestoreProtectionActive())
        assertEquals(0, fixture.vault.lockAllCount)

        fixture.controller.onKeyboardHidden()
        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
    }

    /** flag=true 时：旧窗口 detach 受保护后，新窗口按原宿主目标绑定选中条目；offer 后保护结束。 */
    @Test
    fun `enabled restore lets new window consume selection before protection ends`() {
        val fixture = Fixture(restoreWindowEnabled = true)
        val original = newTarget(connectionToken = 7L, inputSessionId = 1L)
        fixture.current = original
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()

        val returned = newTarget(connectionToken = 9L, inputSessionId = 2L)
        fixture.current = returned
        fixture.controller.onInputSessionStarted(returned)
        assertTrue(fixture.controller.shouldRestorePhraseWindow())

        // 旧窗口 detach：恢复保护仍有效，不锁定/不清 restore/selection。
        fixture.controller.onPanelClosed()
        assertEquals(0, fixture.vault.lockAllCount)

        val request = requireNotNull(fixture.controller.offerRestoredSelection(PhraseFillKind.PLAIN))
        assertFalse(
            "offerRestoredSelection clears host target and ends protection",
            fixture.controller.isRestoreProtectionActive(),
        )
        assertEquals(0, fixture.vault.lockAllCount)
        assertTrue(fixture.controller.takeForCommit(request.handle) is PhraseFillTakeResult.Accepted)

        // 新窗口挂载后再次隐藏键盘：此时应正常锁定。
        fixture.controller.onKeyboardHidden()
        assertEquals(1, fixture.vault.lockAllCount)
    }

    /** 任何 onStartInput/会话变化都清 pending，即使仍是同一包名+字段（计划硬约束，不跨会话保留）。 */
    @Test
    fun `input session start clears pending even for matching field`() {
        val fixture = Fixture()
        val target = newTarget()
        fixture.current = target
        fixture.controller.onInputSessionStarted(target)
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.SECRET))

        fixture.controller.onInputSessionStarted(target)

        assertNull(fixture.controller.peekPendingFill())
        assertEquals(0, fixture.vault.lockAllCount)
    }

    /** 键盘隐藏锁定后，迟到的提交回调不得再消费旧 handle。 */
    @Test
    fun `late fill callback after keyboard hide lock is rejected`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        val request = fixture.controller.offerFill(PhraseFillKind.SECRET)
        assertNotNull(request)
        fixture.controller.onKeyboardHidden()
        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(PhraseFillTakeResult.Rejected, fixture.controller.takeForCommit(request!!.handle))
    }

    /** 屏幕关闭/设备锁定/应用后台/服务销毁不受 Activity 白名单保护，必须锁定。 */
    @Test
    fun `screen off device locked app background and service destroy always lock`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.activityFlowActive = true
        fixture.uiState.restorePending = true

        fixture.controller.onScreenOff()
        fixture.controller.onDeviceLocked()
        fixture.controller.onAppBackgrounded()
        fixture.controller.onServiceDestroyed()

        assertEquals(4, fixture.vault.lockAllCount)
        assertEquals(4, fixture.uiState.clearRestoreCount)
        assertEquals(4, fixture.uiState.clearSelectionCount)
    }

    /** 外部授权期间后台锁定保留原始宿主目标；返回后跨应用目标被拒绝且不回退到当前目标。 */
    @Test
    fun `external auth preserves original target and rejects different app on return`() {
        val fixture = Fixture()
        val original = newTarget()
        fixture.current = original
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        fixture.externalAuthActive = true

        fixture.controller.onAppBackgrounded()
        assertEquals(1, fixture.vault.lockAllCount)
        // FakeUiState.clearRestore 只计数；模拟真实 PhraseUiController 清空 restore 后的状态。
        fixture.uiState.restorePending = false
        assertFalse(fixture.controller.isRestoreProtectionActive())

        fixture.uiState.restorePending = true
        fixture.current = newTarget(packageName = "com.other.app")
        fixture.controller.onInputSessionStarted(fixture.current)
        val request = requireNotNull(fixture.controller.offerRestoredSelection(PhraseFillKind.SECRET))
        assertEquals("com.example.app", request.target.packageName)
        assertEquals(PhraseTargetVerdict.REJECTED, fixture.controller.evaluate(request))
    }

    /** 外部授权返回后同一字段的新 InputConnection 不自动填充，必须走显式确认。 */
    @Test
    fun `external auth preserves original target and new connection requires confirmation`() {
        val fixture = Fixture()
        val original = newTarget(connectionToken = 7L, inputSessionId = 1L)
        fixture.current = original
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        fixture.externalAuthActive = true

        fixture.controller.onAppBackgrounded()
        fixture.uiState.restorePending = true
        val newConnection = original.copy(connectionToken = 8L, inputSessionId = 2L)
        fixture.current = newConnection
        fixture.controller.onInputSessionStarted(newConnection)

        val request = requireNotNull(fixture.controller.offerRestoredSelection(PhraseFillKind.SECRET))
        assertEquals(7L, request.target.connectionToken)
        assertEquals(PhraseTargetVerdict.CONFIRMATION_REQUIRED, fixture.controller.evaluate(request))
    }

    /** 外部授权期间保留的目标超过 TTL 后失效：offerRestoredSelection 返回 null，不绑定当前目标。 */
    @Test
    fun `external auth preserved target expires after ttl`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        fixture.externalAuthActive = true
        fixture.controller.onAppBackgrounded()

        fixture.clock.advance(PhraseSessionController.RESTORE_TTL_MS)
        assertNull(fixture.controller.offerRestoredSelection(PhraseFillKind.SECRET))
    }

    /** 焦点丢失与输入解绑在内部流程中跳过，正常状态下锁定。 */
    @Test
    fun `focus lost and unbind lock only outside internal flow`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.activityFlowActive = true
        fixture.controller.onFocusLost()
        fixture.controller.onInputUnbound()
        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(0, fixture.uiState.clearRestoreCount)

        fixture.uiState.activityFlowActive = false
        fixture.controller.onFocusLost()
        assertEquals(1, fixture.vault.lockAllCount)
        fixture.controller.onInputUnbound()
        assertEquals(2, fixture.vault.lockAllCount)
    }

    /**
     * Activity 返回原宿主字段：保留恢复目标，普通明文可直接消费，secret 走确认后可消费。
     *
     * Task 0 真机焦点恢复 spike 未通过前 feature flag 固定为 false，因此
     * [PhraseSessionController.shouldRestorePhraseWindow] 始终返回 false（InputView 回退键盘）；
     * 但返回目标校验/搜索选中条目绑定仍按计划工作。
     */
    @Test
    fun `activity return keeps same host target and supports restored selection while auto restore disabled`() {
        val fixture = Fixture()
        val original = newTarget(connectionToken = 7L, inputSessionId = 1L)
        fixture.current = original
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        assertTrue(fixture.controller.isRestoreProtectionActive())
        // 恢复决策调用会标记宿主已返回，并因 feature flag=false 返回 false。
        assertFalse(fixture.controller.shouldRestorePhraseWindow())
        assertFalse(fixture.controller.isRestoreProtectionActive())
        fixture.controller.onInputSessionStarted(original)
        assertEquals(0, fixture.vault.lockAllCount)

        // 返回宿主后连接身份重建（同包同字段）
        val returned = newTarget(connectionToken = 9L, inputSessionId = 2L)
        fixture.current = returned
        fixture.controller.onInputSessionStarted(returned)
        assertEquals(0, fixture.vault.lockAllCount)
        assertFalse(fixture.controller.shouldRestorePhraseWindow())
        assertEquals(0, fixture.uiState.clearRestoreCount)

        val plainRequest = requireNotNull(fixture.controller.offerRestoredSelection(PhraseFillKind.PLAIN))
        // offerRestoredSelection 已消费原宿主目标，后续由请求自身绑定
        assertFalse(fixture.controller.shouldRestorePhraseWindow())
        assertTrue(
            fixture.controller.takeForCommit(plainRequest.handle) is PhraseFillTakeResult.Accepted
        )

        fixture.controller.onInternalActivityLaunched()
        val secretRequest = requireNotNull(fixture.controller.offerRestoredSelection(PhraseFillKind.SECRET))
        val returnedAgain = newTarget(connectionToken = 10L, inputSessionId = 3L)
        fixture.current = returnedAgain
        assertEquals(PhraseTargetVerdict.CONFIRMATION_REQUIRED, fixture.controller.evaluate(secretRequest))
        assertEquals(
            PhraseFillTakeResult.ConfirmationRequired,
            fixture.controller.takeForCommit(secretRequest.handle),
        )
        assertTrue(
            "explicit confirmation may consume weak secret after return",
            fixture.controller.takeForCommit(secretRequest.handle, confirmed = true) is PhraseFillTakeResult.Accepted
        )
        fixture.controller.onRestoreCompleted()
        assertFalse(fixture.controller.shouldRestorePhraseWindow())
    }

    /** Activity 返回后目标字段/应用变化：清空并锁定，不恢复面板。 */
    @Test
    fun `activity return to different field clears and locks`() {
        val fixture = Fixture()
        fixture.current = newTarget(editorKey = passwordKey(fieldId = 42))
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()

        val differentField = newTarget(editorKey = passwordKey(fieldId = 99), connectionToken = 9L)
        fixture.current = differentField
        fixture.controller.onInputSessionStarted(differentField)

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertFalse(fixture.controller.shouldRestorePhraseWindow())
        assertNull(fixture.controller.offerRestoredSelection(PhraseFillKind.PLAIN))
    }

    /** Activity 返回但没有任何待恢复请求：不保留旧目标，直接锁定。 */
    @Test
    fun `activity return without restore request locks`() {
        val fixture = Fixture()
        val original = newTarget()
        fixture.current = original
        fixture.uiState.restorePending = false
        fixture.controller.onInternalActivityLaunched()
        fixture.controller.onInputSessionStarted(original)

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
    }

    /** 切换外部应用：锁定并清空 pending；同应用字段切换只清 pending 不锁。 */
    @Test
    fun `app switch locks while same app field change only clears pending`() {
        val fixture = Fixture()
        val fieldA = newTarget(editorKey = passwordKey(fieldId = 42))
        val fieldB = newTarget(editorKey = passwordKey(fieldId = 43))
        val otherApp = newTarget(packageName = "com.other.app")

        fixture.current = fieldA
        fixture.controller.onInputSessionStarted(fieldA)
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.SECRET))

        fixture.current = fieldB
        fixture.controller.onInputSessionStarted(fieldB)
        assertEquals(0, fixture.vault.lockAllCount)
        assertNull(fixture.controller.peekPendingFill())

        fixture.current = otherApp
        fixture.controller.onInputSessionStarted(otherApp)
        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)
    }

    /** 本应用自己的输入（例如编辑页 EditText）绝不自动填充、不锁 vault、不清 Activity 恢复状态。 */
    @Test
    fun `own app input clears pending but keeps restore and vault`() {
        val fixture = Fixture()
        fixture.current = newTarget(isOwnApp = true)
        fixture.uiState.restorePending = true
        fixture.uiState.activityFlowActive = true

        assertNull(fixture.controller.offerFill(PhraseFillKind.PLAIN))
        fixture.controller.onInputSessionStarted(newTarget(isOwnApp = true))

        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(0, fixture.uiState.clearRestoreCount)
        assertEquals(0, fixture.uiState.clearSelectionCount)
    }

    /** 无常用语 Activity 流程时切到本应用目标：清 restore/pendingHostTarget 并锁定。 */
    @Test
    fun `own app input without activity flow clears restore and locks`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        val reasons = mutableListOf<PhraseLockReason>()
        fixture.controller.addLockListener("test") { reason, _ -> reasons += reason }

        val ownApp = newTarget(isOwnApp = true)
        fixture.current = ownApp
        fixture.uiState.activityFlowActive = false
        fixture.controller.onInputSessionStarted(ownApp)

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(listOf(PhraseLockReason.SELF_APP_INPUT), reasons)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertFalse(fixture.controller.isRestoreProtectionActive())
        assertNull(fixture.controller.offerRestoredSelection(PhraseFillKind.PLAIN))
    }

    /** 无常用语 Activity 流程时切到不可填充目标（null 输入类型）：清 restore 并锁定。 */
    @Test
    fun `non fillable target without activity flow clears restore and locks`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.restorePending = true
        fixture.controller.onInternalActivityLaunched()
        val reasons = mutableListOf<PhraseLockReason>()
        fixture.controller.addLockListener("test") { reason, _ -> reasons += reason }

        val nullType = PhraseEditorKey.from(
            inputType = InputType.TYPE_NULL,
            fieldId = 42,
            imeOptions = 0,
            hintText = null,
        )
        val nonFillable = newTarget(editorKey = nullType)
        fixture.current = nonFillable
        fixture.uiState.activityFlowActive = false
        fixture.controller.onInputSessionStarted(nonFillable)

        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(listOf(PhraseLockReason.UNSUPPORTED_INPUT_TARGET), reasons)
        assertEquals(1, fixture.uiState.clearRestoreCount)
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertFalse(fixture.controller.isRestoreProtectionActive())
    }

    /** 超时 tick：已跟踪加密组剩余 TTL 为 0 时锁定并清 pending；touch 续期后不锁。 */
    @Test
    fun `timeout tick locks expired tracked group and touch keeps session alive`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.vault.remaining[1L] = 60_000L
        fixture.controller.onEncryptedGroupVisible(1L)
        fixture.controller.onGroupAccessed(1L)
        assertEquals(listOf(1L), fixture.vault.touchedGroups)

        fixture.controller.onTimeoutTick()
        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(1, fixture.vault.sweepCount)

        fixture.current = newTarget()
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.SECRET))
        fixture.vault.remaining[1L] = 0L
        assertTrue(fixture.controller.onTimeoutTick())
        assertEquals(1, fixture.vault.lockAllCount)
        assertNull(fixture.controller.peekPendingFill())
    }

    /** 无跟踪组时超时 tick 只 sweep，不误锁。 */
    @Test
    fun `timeout tick without tracked groups does not lock`() {
        val fixture = Fixture()
        assertFalse(fixture.controller.onTimeoutTick())
        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(1, fixture.vault.sweepCount)
    }

    /** 锁监听器可注册/移除，并在锁定时收到原因。 */
    @Test
    fun `lock listeners are notified and removable`() {
        val fixture = Fixture()
        val reasons = mutableListOf<PhraseLockReason>()
        fixture.controller.addLockListener("window") { reason, _ -> reasons += reason }
        fixture.controller.onScreenOff()
        fixture.controller.removeLockListener("window")
        fixture.controller.onScreenOff()
        assertEquals(listOf(PhraseLockReason.SCREEN_OFF), reasons)
    }

    /** onRestoreCompleted 清空待恢复目标；内部 Activity 启动会清除旧的 pending fill。 */
    @Test
    fun `restore completion clears host target and activity launch clears old fill`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        fixture.uiState.restorePending = true
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.SECRET))
        fixture.controller.onInternalActivityLaunched()
        assertNull("launching internal activity must not keep old pending fill", fixture.controller.peekPendingFill())
        assertTrue(fixture.controller.isRestoreProtectionActive())
        fixture.controller.onRestoreCompleted()
        assertFalse(fixture.controller.isRestoreProtectionActive())
        assertFalse(fixture.controller.shouldRestorePhraseWindow())
    }

    /** 无当前目标时 offerFill 失败并清理残留 pending；null 会话不锁 vault。 */
    @Test
    fun `no current target rejects offer and null session clears pending`() {
        val fixture = Fixture()
        fixture.current = newTarget()
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.PLAIN))
        fixture.current = null
        assertNull(fixture.controller.offerFill(PhraseFillKind.PLAIN))
        assertNull(fixture.controller.peekPendingFill())
        fixture.controller.onInputSessionStarted(null)
        assertEquals(0, fixture.vault.lockAllCount)
    }

    /** 普通字段上的 secret 直接点击也必须确认（不能仅凭包名+字段自动提交）。 */
    @Test
    fun `secret on non password field requires confirmation before commit`() {
        val fixture = Fixture()
        val plain = newTarget(editorKey = plainKey())
        fixture.current = plain
        fixture.uiState.restorePending = false
        val request = requireNotNull(fixture.controller.offerFill(PhraseFillKind.SECRET))
        assertEquals(PhraseTargetVerdict.CONFIRMATION_REQUIRED, fixture.controller.evaluate(request))
        assertEquals(PhraseFillTakeResult.ConfirmationRequired, fixture.controller.takeForCommit(request.handle))
        assertNotNull(fixture.controller.peekPendingFill())
        assertTrue(fixture.controller.takeForCommit(request.handle, confirmed = true) is PhraseFillTakeResult.Accepted)
    }

    /** 直到熄屏模式：仅熄屏/设备锁定/服务销毁丢弃 vault；其它生命周期事件只清理 UI 状态。 */
    @Test
    fun `until screen off locks vault only on screen off device lock and service destroy`() {
        val fixture = Fixture()
        fixture.autoLockTimeout = PhraseAutoLockTimeout.UNTIL_SCREEN_OFF
        fixture.current = newTarget()
        fixture.uiState.activityFlowActive = false
        fixture.uiState.restorePending = false

        fixture.controller.onPanelClosed()
        fixture.controller.onKeyboardHidden()
        fixture.controller.onFocusLost()
        fixture.controller.onInputUnbound()
        fixture.controller.onAppBackgrounded()
        assertFalse(fixture.controller.onTimeoutTick())
        assertEquals("non-screen-off events must keep the vault session", 0, fixture.vault.lockAllCount)
        assertTrue(
            "UI state must still be cleared on non-locking events",
            fixture.uiState.clearSelectionCount >= 5 && fixture.uiState.clearRestoreCount >= 5,
        )
        assertTrue(
            fixture.reasons.containsAll(
                listOf(
                    PhraseLockReason.PANEL_CLOSED,
                    PhraseLockReason.KEYBOARD_HIDDEN,
                    PhraseLockReason.FOCUS_LOST,
                    PhraseLockReason.INPUT_UNBOUND,
                    PhraseLockReason.APP_BACKGROUNDED,
                )
            )
        )

        val reasons = fixture.reasons.size
        fixture.controller.onScreenOff()
        fixture.controller.onDeviceLocked()
        fixture.controller.onServiceDestroyed()
        assertEquals(3, fixture.vault.lockAllCount)
        assertEquals(
            listOf(
                PhraseLockReason.SCREEN_OFF,
                PhraseLockReason.DEVICE_LOCKED,
                PhraseLockReason.SERVICE_DESTROYED,
            ),
            fixture.reasons.drop(reasons).takeLast(3),
        )
    }

    /** 直到熄屏模式：切应用/应用进后台不丢弃 vault 会话，但清理待填充与界面状态。 */
    @Test
    fun `until screen off keeps vault on app switch and background`() {
        val fixture = Fixture()
        fixture.autoLockTimeout = PhraseAutoLockTimeout.UNTIL_SCREEN_OFF
        val first = newTarget(packageName = "com.example.app")
        val second = newTarget(packageName = "com.other.app")
        fixture.current = first
        fixture.controller.onInputSessionStarted(first)
        fixture.current = first
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.PLAIN))

        fixture.current = second
        fixture.controller.onInputSessionStarted(second)
        assertEquals(0, fixture.vault.lockAllCount)
        assertTrue(fixture.reasons.contains(PhraseLockReason.APP_SWITCHED))
        assertNull("app switch still clears pending fill", fixture.controller.peekPendingFill())
        assertEquals(1, fixture.uiState.clearSelectionCount)
        assertEquals(1, fixture.uiState.clearRestoreCount)

        fixture.current = second
        assertNotNull(fixture.controller.offerFill(PhraseFillKind.PLAIN))
        fixture.controller.onAppBackgrounded()
        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(PhraseLockReason.APP_BACKGROUNDED, fixture.reasons.last())
        assertNull("background still clears pending fill", fixture.controller.peekPendingFill())
        assertEquals(2, fixture.uiState.clearSelectionCount)
        assertEquals(2, fixture.uiState.clearRestoreCount)
    }

    /** 直到熄屏模式：已跟踪组剩余 TTL 为正（无限）时 timeout tick 不锁定。 */
    @Test
    fun `until screen off timeout tick does not lock when ttl is unlimited`() {
        val fixture = Fixture()
        fixture.autoLockTimeout = PhraseAutoLockTimeout.UNTIL_SCREEN_OFF
        fixture.vault.remaining[7L] = Long.MAX_VALUE - 1_000L
        fixture.controller.onEncryptedGroupVisible(7L)
        assertFalse(fixture.controller.onTimeoutTick())
        assertEquals(0, fixture.vault.lockAllCount)
        assertEquals(1, fixture.vault.sweepCount)
    }

    /** 超时 tick 在有限模式下的锁定回归：已跟踪组过期时仍锁定并清理。 */
    @Test
    fun `timed mode timeout tick still locks expired tracked group`() {
        val fixture = Fixture()
        fixture.autoLockTimeout = PhraseAutoLockTimeout.ONE_MINUTE
        fixture.vault.remaining[7L] = 0L
        fixture.controller.onEncryptedGroupVisible(7L)
        assertTrue(fixture.controller.onTimeoutTick())
        assertEquals(1, fixture.vault.lockAllCount)
        assertEquals(PhraseLockReason.TIMEOUT, fixture.reasons.last())
    }

    /** 直到熄屏模式：UI 清理监听必须标记 vaultLocked=false；真正锁定才为 true。 */
    @Test
    fun `until screen off ui cleanup notifies vaultLocked false and screen off true`() {
        val fixture = Fixture()
        fixture.autoLockTimeout = PhraseAutoLockTimeout.UNTIL_SCREEN_OFF
        val first = newTarget(packageName = "com.example.app")
        fixture.current = first
        fixture.controller.onInputSessionStarted(first)
        fixture.current = first

        fixture.controller.onKeyboardHidden()
        fixture.controller.onInputSessionStarted(newTarget(packageName = "com.other.app"))
        fixture.controller.onAppBackgrounded()
        fixture.controller.onScreenOff()

        assertEquals(
            listOf(
                PhraseLockReason.KEYBOARD_HIDDEN to false,
                PhraseLockReason.APP_SWITCHED to false,
                PhraseLockReason.APP_BACKGROUNDED to false,
                PhraseLockReason.SCREEN_OFF to true,
            ),
            fixture.lockEvents,
        )
        assertEquals(1, fixture.vault.lockAllCount)
        assertTrue(
            "UI-only cleanup must drop pending unlock contexts",
            fixture.vault.cancelPendingCount >= 3,
        )
    }

    /** 直到熄屏模式：内部 Activity 流程/外部授权期间的 UI 清理不取消 pending 解锁上下文。 */
    @Test
    fun `until screen off ui cleanup preserves pending during activity flow`() {
        val fixture = Fixture()
        fixture.autoLockTimeout = PhraseAutoLockTimeout.UNTIL_SCREEN_OFF
        fixture.current = newTarget()
        fixture.uiState.activityFlowActive = true
        fixture.controller.onInternalActivityLaunched()
        fixture.controller.onKeyboardHidden()
        fixture.controller.onAppBackgrounded()
        assertEquals(0, fixture.vault.cancelPendingCount)
        assertEquals(0, fixture.vault.lockAllCount)

        fixture.controller.onRestoreCompleted()
        fixture.uiState.activityFlowActive = false
        fixture.uiState.restorePending = false
        fixture.controller.onKeyboardHidden()
        assertEquals(1, fixture.vault.cancelPendingCount)

        // 外部授权握手期间也保留 pending，避免后台事件取消外部授权需要的解锁上下文。
        fixture.externalAuthActive = true
        fixture.controller.onKeyboardHidden()
        assertEquals(1, fixture.vault.cancelPendingCount)
    }

    /** 强制清理外部桥秘密的判定只包含熄屏/设备锁屏/服务销毁。 */
    @Test
    fun `force clear secrets policy only matches forced lock reasons`() {
        assertTrue(PhraseSessionLockPolicy.shouldForceClearSecrets(PhraseLockReason.SCREEN_OFF))
        assertTrue(PhraseSessionLockPolicy.shouldForceClearSecrets(PhraseLockReason.DEVICE_LOCKED))
        assertTrue(PhraseSessionLockPolicy.shouldForceClearSecrets(PhraseLockReason.SERVICE_DESTROYED))
        listOf(
            PhraseLockReason.PANEL_CLOSED,
            PhraseLockReason.KEYBOARD_HIDDEN,
            PhraseLockReason.FOCUS_LOST,
            PhraseLockReason.INPUT_UNBOUND,
            PhraseLockReason.APP_SWITCHED,
            PhraseLockReason.APP_BACKGROUNDED,
            PhraseLockReason.TIMEOUT,
            null,
        ).forEach { reason ->
            assertFalse("must keep external auth on $reason", PhraseSessionLockPolicy.shouldForceClearSecrets(reason))
        }
    }

    /** UI 锁定态决策：保留会话的 UI 清理不得把已解锁加密分组显示为锁定页。 */
    @Test
    fun `ui lock state keeps unlocked encrypted group visible after ui-only cleanup`() {
        assertFalse(
            "UI-only cleanup with kept session must not lock the page",
            PhraseSessionLockPolicy.shouldMarkEncryptedGroupLocked(
                encrypted = true,
                sessionUnlocked = true,
                vaultWasLocked = false,
            ),
        )
        assertTrue(
            "locked vault session must render locked page",
            PhraseSessionLockPolicy.shouldMarkEncryptedGroupLocked(
                encrypted = true,
                sessionUnlocked = false,
                vaultWasLocked = false,
            ),
        )
        assertTrue(
            "controller-confirmed vault lock wins",
            PhraseSessionLockPolicy.shouldMarkEncryptedGroupLocked(
                encrypted = true,
                sessionUnlocked = true,
                vaultWasLocked = true,
            ),
        )
        assertFalse(
            "plain groups are never marked vault locked",
            PhraseSessionLockPolicy.shouldMarkEncryptedGroupLocked(
                encrypted = false,
                sessionUnlocked = false,
                vaultWasLocked = true,
            ),
        )
    }

    /** 策略纯函数：直到熄屏仅三个安全原因丢弃会话；其他模式全部丢弃；面板关闭开关在直到熄屏下失效。 */
    @Test
    fun `session lock policy maps reasons by auto lock mode`() {
        val until = PhraseAutoLockTimeout.UNTIL_SCREEN_OFF
        val timed = PhraseAutoLockTimeout.ONE_MINUTE
        listOf(
            PhraseLockReason.SCREEN_OFF,
            PhraseLockReason.DEVICE_LOCKED,
            PhraseLockReason.SERVICE_DESTROYED,
        ).forEach { reason ->
            assertTrue(PhraseSessionLockPolicy.shouldLockVault(until, reason))
        }
        listOf(
            PhraseLockReason.PANEL_CLOSED,
            PhraseLockReason.KEYBOARD_HIDDEN,
            PhraseLockReason.APP_BACKGROUNDED,
            PhraseLockReason.FOCUS_LOST,
            PhraseLockReason.INPUT_UNBOUND,
            PhraseLockReason.TIMEOUT,
            PhraseLockReason.ACTIVITY_TARGET_MISMATCH,
            PhraseLockReason.RESTORE_EXPIRED,
            PhraseLockReason.APP_SWITCHED,
            PhraseLockReason.SELF_APP_INPUT,
            PhraseLockReason.UNSUPPORTED_INPUT_TARGET,
        ).forEach { reason ->
            assertFalse("until-screen-off must not lock vault for $reason", PhraseSessionLockPolicy.shouldLockVault(until, reason))
            assertTrue("timed modes must keep locking for $reason", PhraseSessionLockPolicy.shouldLockVault(timed, reason))
        }
        assertFalse(PhraseSessionLockPolicy.effectiveLockOnPanelClose(true, until))
        assertTrue(PhraseSessionLockPolicy.effectiveLockOnPanelClose(true, timed))
        assertFalse(PhraseSessionLockPolicy.effectiveLockOnPanelClose(false, timed))
    }
}
