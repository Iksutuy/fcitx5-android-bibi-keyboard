/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.app.Activity
import android.app.Application
import android.os.Bundle
import org.fcitx.fcitx5.android.ui.phrase.PhraseUnlockActivity

/**
 * 本应用 Activity 前后台观察者：仅在本应用所有 Activity 停止且不是正常 finish/配置变更时回调。
 *
 * 用途：从常用语解锁/编辑/搜索/管理 Activity 按 Home 或切到其他应用时，IME 不会收到新的键盘
 * 隐藏/焦点丢失事件（键盘早在 Activity 启动时就已隐藏）；通过 `Application.registerActivityLifecycleCallbacks`
 * 观察本应用 Activity 栈，最后一个 Activity 停止且未 finish 即视为应用进入后台，由
 * [PhraseSessionController.onAppBackgrounded] 按当前自动锁定模式处理：其他超时模式立即锁定
 * 加密会话并清理明文；选择“直到熄屏”时只清理界面/待填充状态并通知界面清空明文，不丢弃已解锁
 * 会话（仅熄屏/锁屏、服务销毁、显式锁定与安全事件锁定）。正常 finish 返回宿主
 * 或 Activity 间跳转不会触发，避免误锁解锁流程。
 *
 * 线程：全部回调在主线程执行；必须在主线程注册/反注册。后台判定委托给纯 JVM
 * [PhraseAppVisibilityTracker]，只计数本应用进程内的 Activity（外部宿主 Activity 不会回调本进程
 * 观察者）。
 *
 * @param onAppBackgrounded 本应用进入后台时的回调；必须快速且不得阻塞主线程。
 */
class PhraseAppBackgroundObserver(
    private val onAppBackgrounded: () -> Unit,
) : Application.ActivityLifecycleCallbacks {

    /** 纯 JVM 可见性/后台状态跟踪器；决策逻辑抽到 [PhraseAppVisibilityTracker] 以便单测。 */
    private val visibilityTracker = PhraseAppVisibilityTracker()

    /** Activity 创建回调；本观察者不需要处理。 */
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    /** 记录本应用 Activity 进入 started 状态。 */
    override fun onActivityStarted(activity: Activity) {
        visibilityTracker.onActivityStarted()
    }

    /** Activity resume 回调；本观察者不需要处理。 */
    override fun onActivityResumed(activity: Activity) = Unit

    /** Activity pause 回调；本观察者不需要处理。 */
    override fun onActivityPaused(activity: Activity) = Unit

    /**
     * 记录 Activity 停止；若本应用已无 started Activity，且不是 finish/配置变更，则回调后台事件。
     *
     * `PhraseUnlockActivity` 停止时不触发后台锁定：系统 BiometricPrompt/设备凭据界面可能使其短暂
     * 停止，且“去系统设置”流程会主动离开页面；此时必须保留 pending 解锁 handle 供认证/重试，
     * 不能把会话清掉。若用户在解锁成功后直接按 Home，解锁会话仍受当前自动锁定模式约束：
     * 其他超时模式按 TTL 与超时 tick 锁定；默认“直到熄屏”模式保留会话直到熄屏/锁屏、服务销毁、
     * 显式锁定或安全事件。
     *
     * @param activity 正在停止的 Activity。
     */
    override fun onActivityStopped(activity: Activity) {
        val backgrounded = visibilityTracker.onActivityStopped(
            isFinishing = activity.isFinishing,
            isChangingConfigurations = activity.isChangingConfigurations,
            isUnlockActivity = activity is PhraseUnlockActivity,
        )
        if (backgrounded) {
            onAppBackgrounded()
        }
    }

    /** 保存实例状态回调；本观察者不需要处理。 */
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    /** Activity 销毁回调；本观察者不需要处理。 */
    override fun onActivityDestroyed(activity: Activity) = Unit
}
