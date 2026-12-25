/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 输入侧纯 JVM 决策策略行为测试（不依赖 Robolectric/Android 运行时）。
 *
 * 覆盖评审要求抽出的三类行为：
 * - `InputView` 是否自动恢复 `PhraseWindow`（Task 0 spike 前 feature flag 必须为 false）；
 * - IME 服务在键盘隐藏时走“设备锁定”还是“键盘隐藏”；
 * - 本应用 Activity 全部停止时是否判定进入后台。
 */
class PhraseInputPolicyTest {

    private fun newKey(
        fieldId: Int = 42,
        password: Boolean = true,
        hint: String? = "password",
    ): PhraseEditorKey = PhraseEditorKey.from(
        inputType = if (password) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT
        },
        fieldId = fieldId,
        imeOptions = 0,
        hintText = hint,
    )

    private fun newTarget(
        packageName: String = "com.example.app",
        editorKey: PhraseEditorKey = newKey(),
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

    // ---- InputView 恢复策略 ----

    /** Task 0 真机焦点恢复 spike 未通过前，默认 feature flag 必须为 false。 */
    @Test
    fun `input view restore feature flag is disabled by default`() {
        assertFalse(PhraseInputViewRestorePolicy.PHRASE_INPUT_VIEW_RESTORE_ENABLED)
    }

    /** feature flag=false 时即使 restore/目标完全匹配，也必须回退键盘（不自动恢复）。 */
    @Test
    fun `input view does not restore when feature flag is disabled`() {
        val pending = newTarget()
        val current = newTarget(connectionToken = 9L, inputSessionId = 2L)
        assertFalse(
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = true,
                pendingHostTarget = pending,
                currentTarget = current,
            )
        )
    }

    /** 显式开启（仅策略测试）时，只有 restore 存在且包名+字段指纹匹配才恢复。 */
    @Test
    fun `input view restores only with enabled flag and matching host field`() {
        val pending = newTarget()
        val current = newTarget(connectionToken = 9L, inputSessionId = 2L)
        assertTrue(
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = true,
                pendingHostTarget = pending,
                currentTarget = current,
                enabled = true,
            )
        )
        assertFalse(
            "no restore request must not restore",
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = false,
                pendingHostTarget = pending,
                currentTarget = current,
                enabled = true,
            )
        )
        assertFalse(
            "different package must not restore",
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = true,
                pendingHostTarget = pending,
                currentTarget = newTarget(packageName = "com.other.app"),
                enabled = true,
            )
        )
        assertFalse(
            "different field must not restore",
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = true,
                pendingHostTarget = pending,
                currentTarget = newTarget(editorKey = newKey(fieldId = 99)),
                enabled = true,
            )
        )
        assertFalse(
            "own app target must not restore",
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = true,
                pendingHostTarget = pending,
                currentTarget = newTarget(isOwnApp = true),
                enabled = true,
            )
        )
        assertFalse(
            "missing pending target must not restore",
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = true,
                pendingHostTarget = null,
                currentTarget = current,
                enabled = true,
            )
        )
        assertFalse(
            "missing current target must not restore",
            PhraseInputViewRestorePolicy.shouldRestore(
                restorePending = true,
                pendingHostTarget = pending,
                currentTarget = null,
                enabled = true,
            )
        )
    }

    // ---- 键盘隐藏/锁屏决策 ----

    /** 设备已锁屏时键盘隐藏走无条件设备锁定；否则走普通键盘隐藏路径。 */
    @Test
    fun `keyboard hide policy maps keyguard state to action`() {
        assertEquals(
            PhraseKeyboardHideAction.LOCK_DEVICE,
            PhraseKeyboardHidePolicy.decide(deviceLocked = true),
        )
        assertEquals(
            PhraseKeyboardHideAction.KEYBOARD_HIDDEN,
            PhraseKeyboardHidePolicy.decide(deviceLocked = false),
        )
    }

    // ---- 应用前后台可见性决策 ----

    /** 仅最后一个本应用 Activity 正常停止（非 finish/配置变更/解锁页）时才判定进入后台。 */
    @Test
    fun `app visibility tracker signals background only after last normal activity stops`() {
        val tracker = PhraseAppVisibilityTracker()
        tracker.onActivityStarted()
        tracker.onActivityStarted()
        assertFalse(
            "one remaining started activity is not background",
            tracker.onActivityStopped(isFinishing = false, isChangingConfigurations = false, isUnlockActivity = false),
        )
        assertTrue(
            "last started activity stopped normally means background",
            tracker.onActivityStopped(isFinishing = false, isChangingConfigurations = false, isUnlockActivity = false),
        )
    }

    /** 正常 finish 返回宿主、配置变更、解锁页停止都不应误判应用进入后台。 */
    @Test
    fun `app visibility tracker excludes finishing config change and unlock activity`() {
        val finishing = PhraseAppVisibilityTracker().apply { onActivityStarted() }
        assertFalse(
            finishing.onActivityStopped(isFinishing = true, isChangingConfigurations = false, isUnlockActivity = false)
        )

        val configChange = PhraseAppVisibilityTracker().apply { onActivityStarted() }
        assertFalse(
            configChange.onActivityStopped(isFinishing = false, isChangingConfigurations = true, isUnlockActivity = false)
        )

        val unlockActivity = PhraseAppVisibilityTracker().apply { onActivityStarted() }
        assertFalse(
            unlockActivity.onActivityStopped(isFinishing = false, isChangingConfigurations = false, isUnlockActivity = true)
        )
    }
}
