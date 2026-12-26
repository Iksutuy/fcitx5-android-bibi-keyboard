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
 * 默认 1 分钟与 [PhraseVaultPolicy.SESSION_TIMEOUT_MS] 保持一致；设置改动后由
 * `PhraseVault` 通过 provider 动态读取，对当前会话（按 lastActivity 重新计算）与新会话立即生效。
 *
 * @property timeoutMs 解锁会话的自动锁定时长（毫秒，必须为正数）。
 * @property stringRes 下拉项显示文案（双语资源）。
 */
enum class PhraseAutoLockTimeout(
    val timeoutMs: Long,
    override val stringRes: Int,
) : ManagedPreferenceEnum {
    /** 30 秒。 */
    THIRTY_SECONDS(30_000L, R.string.phrase_auto_lock_30s),

    /** 1 分钟（默认）。 */
    ONE_MINUTE(60_000L, R.string.phrase_auto_lock_1m),

    /** 5 分钟。 */
    FIVE_MINUTES(5 * 60_000L, R.string.phrase_auto_lock_5m),

    /** 15 分钟。 */
    FIFTEEN_MINUTES(15 * 60_000L, R.string.phrase_auto_lock_15m);

    companion object {
        /** 默认自动锁定时间：1 分钟，与加密会话默认 TTL 一致。 */
        val DEFAULT: PhraseAutoLockTimeout = ONE_MINUTE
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

    /** 关闭常用语面板后是否立即锁定加密会话（默认开启）。 */
    const val LOCK_ON_PANEL_CLOSE = "phrase_lock_on_panel_close"
}
