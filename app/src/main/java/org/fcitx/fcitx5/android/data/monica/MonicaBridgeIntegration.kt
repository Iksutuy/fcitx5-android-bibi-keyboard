/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import android.content.Context

/**
 * Monica 密码桥的本地开关存储（独立 SharedPreferences，不放 token/密码/配对材料）。
 *
 * 默认关闭；只在用户于设置页显式开启后，搜索页才可能展示 Monica 来源。开关本身不触发绑定或
 * 查询；文件 `monica_bridge_settings` 在备份规则中排除。
 */
object MonicaBridgeSettings {

    /** 开关偏好文件名（备份规则按 `monica_bridge_settings.xml` 排除）。 */
    const val PREFS_NAME: String = "monica_bridge_settings"

    /** 开关键。 */
    private const val KEY_ENABLED = "enabled"

    /**
     * 读取开关状态；默认关闭。
     *
     * @param context 任意 Context（内部使用 applicationContext）。
     * @return 用户是否启用 Monica 密码桥。
     */
    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    /**
     * 写入开关状态；不触发任何网络/绑定/查询。
     *
     * @param context 任意 Context。
     * @param enabled 是否启用。
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** 获取独立偏好文件。 */
    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

/**
 * Monica 来源可用性门禁。
 *
 * 仅做本地预检（开关 + 包名/证书 pin/服务组件归属），**不自动绑定服务、不发起查询**；协议版本与
 * capability 在用户进入搜索页/点击检测时才验证。任何不满足都隐藏来源，绝不显示假列表。
 */
object MonicaBridgeIntegration {

    /**
     * 判断是否允许在常用语搜索页显示 Monica 来源入口。
     *
     * @param context 任意 Context。
     * @return 开关开启且本地信任校验通过时返回 true。
     */
    fun isSourceAvailable(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        if (!MonicaBridgeSettings.isEnabled(appContext)) return false
        return MonicaBridgeTrust.inspect(appContext).trusted
    }
}
