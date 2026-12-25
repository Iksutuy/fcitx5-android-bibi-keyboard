/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeSession
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeTrust

/**
 * 透明授权中转 Activity：把已验签的一次性授权入口转交给 Monica 的导出授权页，
 * 并把结果回传给 [MonicaSearchActivity]。
 *
 * 安全语义：
 * - 不从 Intent 读取 authToken；只读取 `MonicaBridgeSession.authorization()` 中已验签的授权描述符；
 * - 仅通过 [MonicaBridgeTrust.buildAuthIntent] 构造显式 ComponentName Intent，并再次校验包信任/
 *   授权页 exported/未过期；失败返回 [RESULT_INVALID_AUTH]，绝不启动隐式 Intent；
 * - 不加载布局、不展示任何界面、不读取/持有密码、不把 authToken 传给 [MonicaSearchActivity] 或日志；
 * - `FLAG_SECURE`、`excludeFromRecents=true`；系统恢复（`savedInstanceState != null`）直接取消，
 *   避免旧授权状态被重放；
 * - 系统返回键/用户取消 → `RESULT_CANCELED`；授权页 `RESULT_OK` → `RESULT_OK`（SearchActivity
 *   随后用一次性 authToken 兑换会话）；
 * - 熄屏/锁屏时立即 `MonicaBridgeSession.clearAll()` 并取消，防止授权页跨锁屏保留；
 * - 不申请权限、不导出；只使用平台 `registerReceiver` 监听系统保护广播 ACTION_SCREEN_OFF。
 */
class MonicaBridgeAuthHostActivity : AppCompatActivity() {

    companion object {
        /** 授权描述符/校验失败（非用户取消）；SearchActivity 应清除授权并提示。 */
        const val RESULT_INVALID_AUTH: Int = Activity.RESULT_FIRST_USER + 1
    }

    /** 是否已成功启动授权页；用于避免回调重复处理。 */
    private var launched: Boolean = false

    /** 是否已注册熄屏接收器。 */
    private var screenReceiverRegistered: Boolean = false

    /** 熄屏/锁屏监听：清除握手与一次性 authToken，并取消授权中转。 */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                clearAndCancel()
            }
        }
    }

    /** 授权页结果回调：只透传成功/取消，不携带任何 token。 */
    private val authLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!launched) return@registerForActivityResult
        launched = false
        setResult(if (result.resultCode == Activity.RESULT_OK) Activity.RESULT_OK else Activity.RESULT_CANCELED)
        finish()
    }

    /** 锁屏状态下恢复：清除授权状态并按取消结束。 */
    override fun onResume() {
        super.onResume()
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isKeyguardLocked == true) {
            clearAndCancel()
        }
    }

    /** 销毁时注销熄屏接收器。 */
    override fun onDestroy() {
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenReceiverRegistered = false
        }
        super.onDestroy()
    }

    /** 清除全部 Monica 临时状态并以取消结果结束（锁屏/熄屏）。 */
    private fun clearAndCancel() {
        MonicaBridgeSession.clearAll()
        if (!isFinishing) {
            setResult(Activity.RESULT_CANCELED)
            finish()
        }
    }

    /**
     * 拉起 Monica 授权页；不读取 Intent extras，也不在本 Activity 展示任何界面。
     *
     * @param savedInstanceState 非 null 表示系统恢复，直接取消以防旧授权状态重放。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        if (!screenReceiverRegistered) {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
            screenReceiverRegistered = true
        }
        if (savedInstanceState != null) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val authorization = MonicaBridgeSession.authorization()
        if (authorization == null) {
            setResult(RESULT_INVALID_AUTH)
            finish()
            return
        }
        lifecycleScope.launch {
            val intent = withContext(Dispatchers.IO) {
                MonicaBridgeTrust.buildAuthIntent(applicationContext, authorization, System.currentTimeMillis())
            }
            if (isFinishing || isDestroyed) return@launch
            if (intent == null) {
                setResult(RESULT_INVALID_AUTH)
                finish()
                return@launch
            }
            launched = true
            try {
                authLauncher.launch(intent)
            } catch (_: Exception) {
                launched = false
                setResult(RESULT_INVALID_AUTH)
                finish()
            }
        }
    }
}
