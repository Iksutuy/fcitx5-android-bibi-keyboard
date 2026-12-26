/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.ui.phrase.PhraseActivityContract
import org.fcitx.fcitx5.android.ui.phrase.PhraseActivitySource
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.setup

/**
 * Fcitx 设置中的独立“常用语解锁”页面。
 *
 * 由 [ManagedPreferenceFragment] 自动渲染 [AppPrefs.phrase] 中的持久化项：
 * - 解锁后自动锁定（30 秒/1 分钟/5 分钟/15 分钟，默认 1 分钟，写入 `PhraseVault` 动态 TTL）；
 * - 关闭常用语面板后立即锁定（默认开启，写入 `PhraseWindow.onDetached`/`PhraseSessionController`）。
 *
 * 另在 [onPreferenceUiCreated] 追加两个非持久化项：
 * - “管理备用密码”：真实启动 `PhraseManageActivity`（在管理页选择加密分组后设置/修改备用密码）；
 * - “锁屏或切换应用时立即锁定”：仅展示为固定开启（不可关闭），对应会话控制器强制锁定路径。
 */
class PhraseUnlockSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().phrase) {

    /**
     * 追加安全分类：管理备用密码入口与固定锁定提示。
     *
     * @param screen [ManagedPreferenceFragment] 已填充 [AppPrefs.phrase] 项的设置屏。
     */
    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        screen.addCategory(R.string.phrase_unlock_security_section) {
            addPreference(
                title = R.string.phrase_manage_password_title,
                summary = R.string.phrase_manage_password_summary,
                icon = R.drawable.ic_baseline_lock_24,
                onClick = {
                    startActivity(
                        PhraseActivityContract.manageIntent(
                            requireContext(),
                            PhraseActivitySource.MANAGE,
                        )
                    )
                },
            )
            addPreference(
                Preference(context).apply {
                    setup(
                        title = context.getString(R.string.phrase_fixed_lock_title),
                        summary = context.getString(R.string.phrase_fixed_lock_summary),
                        icon = R.drawable.ic_baseline_lock_24,
                    )
                    // 固定安全行为：会话控制器在锁屏/切应用/后台/服务销毁时无条件锁定，不提供开关。
                    isSelectable = false
                }
            )
        }
    }
}
