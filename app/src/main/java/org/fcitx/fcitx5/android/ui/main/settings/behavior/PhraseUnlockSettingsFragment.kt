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
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.phrase.PhraseAutoLockTimeout
import org.fcitx.fcitx5.android.data.phrase.PhraseUnlockPrefsKeys
import org.fcitx.fcitx5.android.ui.phrase.PhraseActivityContract
import org.fcitx.fcitx5.android.ui.phrase.PhraseActivitySource
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.setup

/**
 * Fcitx 设置中的独立“常用语解锁”页面。
 *
 * 由 [ManagedPreferenceFragment] 自动渲染 [AppPrefs.phrase] 中的持久化项：
 * - 解锁后自动锁定（直到熄屏（默认）/30 秒/1 分钟/5 分钟/15 分钟，写入 `PhraseVault` 动态 TTL
 *   与 `PhraseSessionController` 事件策略）；
 * - 关闭常用语面板后立即锁定（默认开启，写入 `PhraseWindow.onDetached`/`PhraseSessionController`；
 *   选择“直到熄屏”时禁用并忽略）。
 *
 * 另在 [onPreferenceUiCreated] 追加两个非持久化项：
 * - “管理备用密码”：真实启动 `PhraseManageActivity`（在管理页选择加密分组后设置/修改备用密码）；
 * - “锁屏或熄屏时立即锁定”：仅展示为固定开启（不可关闭），摘要按当前自动锁定模式动态说明：
 *   “直到熄屏”模式仅熄屏/锁屏、服务销毁、显式锁定与安全事件锁定，其他超时模式还包含切换应用、
 *   面板关闭与 TTL 到期。
 */
class PhraseUnlockSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().phrase) {

    /** 固定安全提示项引用；用于随自动锁定模式动态更新摘要。 */
    private var fixedLockPreference: Preference? = null

    /** 自动锁定模式变化时刷新固定安全提示摘要。 */
    private val fixedLockChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (key == PhraseUnlockPrefsKeys.AUTO_LOCK_TIMEOUT) {
            updateFixedLockSummary()
        }
    }

    /**
     * 追加安全分类：管理备用密码入口与固定锁定提示（摘要按当前模式动态生成）。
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
            val fixedLock = Preference(context).apply {
                setup(
                    title = context.getString(R.string.phrase_fixed_lock_title),
                    summary = context.getString(R.string.phrase_fixed_lock_summary),
                    icon = R.drawable.ic_baseline_lock_24,
                )
                // 固定安全行为：熄屏/锁屏与服务销毁等始终由会话控制器无条件锁定，不提供开关。
                isSelectable = false
            }
            fixedLockPreference = fixedLock
            addPreference(fixedLock)
            updateFixedLockSummary()
        }
    }

    /** 进入设置页时注册模式变化监听并同步摘要。 */
    override fun onStart() {
        super.onStart()
        AppPrefs.getInstance().phrase.registerOnChangeListener(fixedLockChangeListener)
        updateFixedLockSummary()
    }

    /** 离开设置页时反注册模式变化监听。 */
    override fun onStop() {
        AppPrefs.getInstance().phrase.unregisterOnChangeListener(fixedLockChangeListener)
        super.onStop()
    }

    /** 按当前自动锁定模式刷新固定安全提示摘要（直到熄屏 / 其他超时模式）。 */
    private fun updateFixedLockSummary() {
        val preference = fixedLockPreference ?: return
        val summaryRes = if (AppPrefs.getInstance().phrase.autoLockTimeout.getValue() ==
            PhraseAutoLockTimeout.UNTIL_SCREEN_OFF
        ) {
            R.string.phrase_fixed_lock_summary
        } else {
            R.string.phrase_fixed_lock_summary_timed
        }
        preference.summary = context?.getString(summaryRes)
    }
}
