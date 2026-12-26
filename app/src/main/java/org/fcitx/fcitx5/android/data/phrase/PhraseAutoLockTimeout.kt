/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultPolicy

/**
 * 常用语解锁后的自动锁定时间选项（设置页下拉项与 [PhraseVaultPolicy] 会话 TTL 的单一来源）。
 *
 * [UNTIL_SCREEN_OFF] 为默认选项：解锁会话不按时间过期，关闭面板/键盘、切换应用或应用进后台
 * 都不会锁定，只在熄屏/设备锁屏、IME 服务销毁、显式锁定（如 `PhraseVaultManager.lockAll()`）与
 * 其他安全事件时锁定；`timeoutMs` 取 [PhraseVaultPolicy.NO_TIMEOUT_MS] 表示无限（不按时间过期）。
 * 其余选项（30 秒/1 分钟/5 分钟/15 分钟）保持按 TTL 自动锁定并在面板关闭/切换应用时锁定的原有行为。
 *
 * 设置改动后由 `PhraseVault`、`PhraseSessionController` 与 `PhraseWindow` 通过 provider 动态读取，
 * 对当前会话（按 lastActivity/事件策略重新计算）与新会话立即生效。
 *
 * 安全残余：选择“直到熄屏”后，设备未熄屏期间解锁会话会一直保留在内存中；他人在设备已解锁
 * 状态下可直接访问加密分组内容。该模式由用户显式选择（或默认接受），不改变其他超时模式的
 * 安全默认；详见 `docs/research/2026-12-26-inpanel-unlock-settings-acceptance.md`。
 *
 * @property timeoutMs 解锁会话的自动锁定时长（毫秒，必须为正数）；[PhraseVaultPolicy.NO_TIMEOUT_MS]
 *   表示无限（仅事件锁定，不按时间到期）。
 * @property stringRes 下拉项显示文案（双语资源）。
 */
enum class PhraseAutoLockTimeout(
    val timeoutMs: Long,
    override val stringRes: Int,
) : ManagedPreferenceEnum {
    /** 直到熄屏（默认）：不按时间过期，仅熄屏/锁屏、服务销毁、显式锁定与安全事件锁定。 */
    UNTIL_SCREEN_OFF(PhraseVaultPolicy.NO_TIMEOUT_MS, R.string.phrase_auto_lock_until_screen_off),

    /** 30 秒。 */
    THIRTY_SECONDS(30_000L, R.string.phrase_auto_lock_30s),

    /** 1 分钟。 */
    ONE_MINUTE(60_000L, R.string.phrase_auto_lock_1m),

    /** 5 分钟。 */
    FIVE_MINUTES(5 * 60_000L, R.string.phrase_auto_lock_5m),

    /** 15 分钟。 */
    FIFTEEN_MINUTES(15 * 60_000L, R.string.phrase_auto_lock_15m);

    /** 是否为“直到熄屏”模式（不按时间过期，关闭面板/切换应用/进后台不锁定）。 */
    val isUntilScreenOff: Boolean
        get() = timeoutMs >= PhraseVaultPolicy.NO_TIMEOUT_MS

    companion object {
        /**
         * 默认自动锁定时间：直到熄屏（用户要求“解锁一次直到熄屏才锁上”）。
         *
         * 与 [PhraseVaultPolicy.SESSION_TIMEOUT_MS]（60 秒）不再相等；后者仅作为未读取设置时的
         * 兜底默认 TTL，不改变本默认。其他超时选项仍可手动选择并保持各自行为。
         */
        val DEFAULT: PhraseAutoLockTimeout = UNTIL_SCREEN_OFF
    }
}

/**
 * 常用语解锁相关偏好键常量。
 *
 * 只包含非敏感配置（时长与开关）；备用密码、DEK 与盐等秘密绝不写入 SharedPreferences。
 */
object PhraseUnlockPrefsKeys {
    /** 解锁后自动锁定时间（[PhraseAutoLockTimeout] 枚举名）。 */
    const val AUTO_LOCK_TIMEOUT = "phrase_auto_lock_timeout"

    /** 关闭常用语面板后是否立即锁定加密会话（默认开启；选择“直到熄屏”时被禁用/忽略）。 */
    const val LOCK_ON_PANEL_CLOSE = "phrase_lock_on_panel_close"
}
