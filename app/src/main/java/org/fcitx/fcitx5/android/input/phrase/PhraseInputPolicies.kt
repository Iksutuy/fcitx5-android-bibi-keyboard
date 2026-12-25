/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * `InputView.startInput` 的常用语面板恢复策略（纯 JVM，可单测）。
 *
 * Task 0 的真机焦点恢复 spike 尚未通过（无设备环境）；在 spike 通过前
 * [PHRASE_INPUT_VIEW_RESTORE_ENABLED] 必须保持 `false`。此时 `InputView` 始终按原逻辑回到
 * `KeyboardWindow`，不自动挂载 `PhraseWindow`：
 * - 面板内直接点击条目的目标绑定填充、手动打开面板仍可用；
 * - Activity 返回后的 restore/搜索结果选中条目**不会自动恢复面板**；它们可能随返回后的锁定/
 *   过期/TTL 被清理，若仍保留则需用户手动打开面板才会消费（搜索选中条目的确认/自动填充语义
 *   以实际保留与手动打开路径为准）。
 *
 * spike 通过后**不能只改常量**：必须同时完成真机焦点恢复验收，并在 flag=true 下验证 Activity
 * 返回时旧窗口 `onDetached` 仍受恢复保护、新窗口 `onAttached` 成功 `consumeRestore()` 并消费
 * 搜索结果/确认；相关 controller 顺序测试见 `PhraseSessionControllerTest`。
 */
object PhraseInputViewRestorePolicy {

    /**
     * 是否允许 `InputView.startInput` 在 Activity 返回后自动恢复 `PhraseWindow`。
     *
     * 默认 `false`：Task 0 真机焦点恢复 spike 未通过前不得启用；失败回退为仅键盘窗口并保留
     * 目标绑定提交。启用前需完成真机 spike 与 flag=true 恢复顺序/窗口 detach-attach 验收，
     * 不是仅修改本常量。
     */
    const val PHRASE_INPUT_VIEW_RESTORE_ENABLED: Boolean = false

    /**
     * 决定是否恢复常用语面板。
     *
     * @param restorePending 是否存在 Task 4 待恢复请求。
     * @param pendingHostTarget 启动内部 Activity 前记录的宿主输入目标。
     * @param currentTarget 当前活跃输入目标。
     * @param enabled 功能开关；生产由 `PhraseSessionController` 传默认常量（false），测试可显式
     * 传 `true`（或给控制器注入 `restoreWindowEnabled = true`）验证匹配与启用后的恢复顺序。
     * @return 仅当开关开启、有恢复请求、原宿主目标与当前目标包名+字段指纹一致且当前可填充时返回 true。
     */
    fun shouldRestore(
        restorePending: Boolean,
        pendingHostTarget: PhraseTarget?,
        currentTarget: PhraseTarget?,
        enabled: Boolean = PHRASE_INPUT_VIEW_RESTORE_ENABLED,
    ): Boolean {
        if (!enabled) return false
        if (!restorePending) return false
        val pending = pendingHostTarget ?: return false
        val current = currentTarget ?: return false
        if (!current.isFillable) return false
        return PhraseTargetVerifier.isSameHostField(pending, current)
    }
}

/**
 * 键盘/IME 窗口隐藏时的处理动作。
 *
 * 供 IME 服务根据 `KeyguardManager.isDeviceLocked` 决定是走“设备锁定”还是“键盘隐藏”事件；
 * 纯 JVM 可单测，避免把 Keyguard 读取与锁定决策混在 Android 生命周期回调里。
 */
enum class PhraseKeyboardHideAction {
    /** 设备已锁屏：无条件执行设备锁定清理。 */
    LOCK_DEVICE,

    /** 正常键盘隐藏/内部 Activity 启动导致隐藏：交给会话控制器按 Activity 流程/TTL 判断。 */
    KEYBOARD_HIDDEN,
}

/**
 * 键盘隐藏事件的纯决策策略（无状态、线程安全、纯 JVM 可测）。
 */
object PhraseKeyboardHidePolicy {
    /**
     * 根据设备锁屏状态决定键盘隐藏动作。
     *
     * @param deviceLocked `KeyguardManager.isDeviceLocked` 的读取结果。
     * @return 锁屏返回 [PhraseKeyboardHideAction.LOCK_DEVICE]，否则
     * [PhraseKeyboardHideAction.KEYBOARD_HIDDEN]。
     */
    fun decide(deviceLocked: Boolean): PhraseKeyboardHideAction =
        if (deviceLocked) {
            PhraseKeyboardHideAction.LOCK_DEVICE
        } else {
            PhraseKeyboardHideAction.KEYBOARD_HIDDEN
        }
}

/**
 * 本应用 Activity 前后台可见性跟踪器（纯 JVM，可单测）。
 *
 * 统计本应用进程内处于 started 状态的 Activity 数量；最后一个 Activity 停止且不是正常
 * finish、不是配置变更、也不是 `PhraseUnlockActivity` 时，返回 `true` 表示应用进入后台，
 * 应锁定加密会话。`PhraseUnlockActivity` 停止被排除，避免 BiometricPrompt/设备凭据界面或
 * “去系统设置”流程取消 pending 解锁 handle。
 *
 * 线程：应在主线程调用（`Application.ActivityLifecycleCallbacks` 回调线程）。
 */
class PhraseAppVisibilityTracker {

    /** 当前 started 的本应用 Activity 数量；不会小于 0。 */
    private var startedActivities: Int = 0

    /** 记录本应用 Activity 进入 started 状态。 */
    fun onActivityStarted() {
        startedActivities += 1
    }

    /**
     * 记录本应用 Activity 停止，并判断是否应视为应用进入后台。
     *
     * @param isFinishing `Activity.isFinishing`。
     * @param isChangingConfigurations `Activity.isChangingConfigurations`。
     * @param isUnlockActivity 停止的 Activity 是否为 `PhraseUnlockActivity`。
     * @return 本应用已无 started Activity 且非 finish/配置变更/解锁页时返回 true。
     */
    fun onActivityStopped(
        isFinishing: Boolean,
        isChangingConfigurations: Boolean,
        isUnlockActivity: Boolean,
    ): Boolean {
        if (startedActivities > 0) startedActivities -= 1
        return startedActivities == 0 &&
            !isFinishing &&
            !isChangingConfigurations &&
            !isUnlockActivity
    }
}
