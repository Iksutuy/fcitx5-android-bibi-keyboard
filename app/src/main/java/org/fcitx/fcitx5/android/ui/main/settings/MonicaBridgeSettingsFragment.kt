/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeClient
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeError
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeException
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeHex
import org.fcitx.fcitx5.android.data.monica.MonicaBridgePairingStore
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeSession
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeSettings
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeTrust
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeTrustState
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.phrase.MonicaBridgeMessages
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import java.text.DateFormat
import java.util.Date

/**
 * Monica 密码桥设置页：本地信任/身份/配对/临时会话状态、开关、连接检测与引导。
 *
 * - 不自动绑定服务或查询；只有用户点击“检测连接”才创建独立客户端执行 `probe()`；
 * - 不读取/展示密码、token 或签名；只展示证书/身份指纹、配对时间、会话到期时间与稳定状态；
 * - release 构建未配置 pin 时明确显示未配置提示（fail-closed）；
 * - 解除配对仅清除本地配对记录与临时状态，并提示还需在 Monica 设置中移除；
 * - 关闭开关会清除进程内全部 Monica token/pending secret（防止残留填充），但不自动解除配对。
 */
class MonicaBridgeSettingsFragment : PaddingPreferenceFragment() {

    companion object {
        /** 开关偏好 key。 */
        private const val KEY_ENABLED = "monica_bridge_enabled"

        /** 检测连接偏好 key。 */
        private const val KEY_TEST_CONNECTION = "monica_bridge_test_connection"

        /** 安装状态偏好 key。 */
        private const val KEY_INSTALLED = "monica_bridge_status_installed"

        /** 信任状态偏好 key。 */
        private const val KEY_TRUST = "monica_bridge_status_trust"

        /** 期望 pin 偏好 key。 */
        private const val KEY_EXPECTED_PIN = "monica_bridge_status_expected_pin"

        /** 本应用身份偏好 key。 */
        private const val KEY_OWN_IDENTITY = "monica_bridge_status_own_identity"

        /** 已安装证书偏好 key。 */
        private const val KEY_INSTALLED_PIN = "monica_bridge_status_installed_pin"

        /** 配对状态偏好 key。 */
        private const val KEY_PAIRING = "monica_bridge_status_pairing"

        /** 会话状态偏好 key。 */
        private const val KEY_SESSION = "monica_bridge_status_session"

        /** 使用说明偏好 key。 */
        private const val KEY_GUIDE = "monica_bridge_guide"

        /** 打开 Monica 偏好 key。 */
        private const val KEY_OPEN_MONICA = "monica_bridge_open_monica"

        /** 解除配对偏好 key。 */
        private const val KEY_UNPAIR = "monica_bridge_unpair"
    }

    /** 当前是否正在执行连接检测；防止重复点击。 */
    private var testJob: Job? = null

    /**
     * 状态快照（在 IO 读取，主线程渲染）。
     *
     * @property state 当前信任状态。
     * @property ownPackageName 本应用包名（用于展示身份）。
     * @property ownFingerprint 本应用证书指纹（冒号大写；不展示 token）。
     * @property hasPairing 是否存在任何本地配对记录。
     * @property serverFingerprint 已记录的服务端身份公钥指纹（合法小写十六进制）。
     * @property pairedAtMs 配对时间（epoch 毫秒）。
     * @property sessionExpiresAtMs 当前临时会话到期时间。
     * @property authorizationExpiresAtMs 当前待兑换授权 token 到期时间。
     */
    private data class StatusSnapshot(
        val state: MonicaBridgeTrustState,
        val ownPackageName: String?,
        val ownFingerprint: String?,
        val hasPairing: Boolean,
        val serverFingerprint: String?,
        val pairedAtMs: Long?,
        val sessionExpiresAtMs: Long?,
        val authorizationExpiresAtMs: Long?,
    )

    /**
     * 创建设置页：连接（开关/检测）、状态与引导三个分区。
     *
     * @param savedInstanceState 不恢复敏感状态。
     * @param rootKey Preference 根 key（未使用）。
     */
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addCategory(R.string.monica_bridge_section_connection) {
                val switch = SwitchPreferenceCompat(context).apply {
                    key = KEY_ENABLED
                    isPersistent = false
                    isChecked = MonicaBridgeSettings.isEnabled(context)
                    setTitle(R.string.monica_bridge_enabled_title)
                    setSummary(R.string.monica_bridge_enabled_summary)
                    setOnPreferenceChangeListener { _, newValue ->
                        val enabled = newValue as? Boolean ?: return@setOnPreferenceChangeListener false
                        MonicaBridgeSettings.setEnabled(requireContext(), enabled)
                        if (!enabled) {
                            MonicaBridgeSession.clearAll()
                        }
                        refreshStatus()
                        true
                    }
                }
                addPreference(switch)
                addPreference(
                    R.string.monica_bridge_test_connection_title,
                    R.string.monica_bridge_test_connection_summary,
                ) {
                    testConnection()
                }
            }
            addCategory(R.string.monica_bridge_section_status) {
                addStatusPreference(KEY_INSTALLED, R.string.monica_bridge_status_installed_title)
                addStatusPreference(KEY_TRUST, R.string.monica_bridge_status_trust_title)
                addStatusPreference(KEY_EXPECTED_PIN, R.string.monica_bridge_status_expected_pin_title)
                addStatusPreference(KEY_OWN_IDENTITY, R.string.monica_bridge_status_own_identity_title)
                addStatusPreference(KEY_INSTALLED_PIN, R.string.monica_bridge_status_installed_pin_title)
                addStatusPreference(KEY_PAIRING, R.string.monica_bridge_status_pairing_title)
                addStatusPreference(KEY_SESSION, R.string.monica_bridge_status_session_title)
            }
            addCategory(R.string.monica_bridge_section_guides) {
                addPreference(
                    R.string.monica_bridge_guide_title,
                    R.string.monica_bridge_guide_summary,
                ) { showGuideDialog() }
                addPreference(
                    R.string.monica_bridge_open_monica_title,
                    R.string.monica_bridge_open_monica_summary,
                ) { openMonica() }
                addPreference(
                    R.string.monica_bridge_unpair_title,
                    R.string.monica_bridge_unpair_summary,
                ) { confirmUnpair() }
            }
        }
    }

    /** 每次回到前台刷新状态（信任/配对/会话可能已被其他页面改变）。 */
    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    /** 视图销毁时取消连接检测协程。 */
    override fun onDestroyView() {
        testJob?.cancel()
        testJob = null
        super.onDestroyView()
    }

    /** 在状态分区添加非可点击的只读状态项。 */
    private fun PreferenceCategory.addStatusPreference(key: String, @StringRes title: Int) {
        addPreference(
            Preference(context).apply {
                this.key = key
                isSelectable = false
                isSingleLineTitle = false
                setTitle(title)
                setSummary(R.string.monica_bridge_status_unknown)
            }
        )
    }

    /** 异步读取本地状态并刷新偏好摘要；不执行绑定/网络操作。 */
    private fun refreshStatus() {
        val appContext = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val state = MonicaBridgeTrust.inspect(appContext)
                val own = MonicaBridgeTrust.readOwnCallerIdentity(appContext)
                val pairingStore = MonicaBridgePairingStore.from(appContext)
                val session = MonicaBridgeSession.session()
                val auth = MonicaBridgeSession.authorization()
                StatusSnapshot(
                    state = state,
                    ownPackageName = own?.packageName,
                    ownFingerprint = own?.let { MonicaBridgeHex.formatSha256(it.certificateSha256) },
                    hasPairing = pairingStore.hasPairing(),
                    serverFingerprint = pairingStore.serverFingerprintHex(),
                    pairedAtMs = pairingStore.pairedAtMs(),
                    sessionExpiresAtMs = session?.expiresAtMs,
                    authorizationExpiresAtMs = auth?.expiresAtMs,
                )
            }
            if (!isAdded || view == null) return@launch
            renderStatus(snapshot)
        }
    }

    /** 将快照渲染到各偏好项（所有文案来自资源）。 */
    private fun renderStatus(snapshot: StatusSnapshot) {
        val ctx = context ?: return
        val state = snapshot.state
        findPreference<Preference>(KEY_INSTALLED)?.summary = installedSummary(ctx, state)
        findPreference<Preference>(KEY_TRUST)?.let { pref ->
            val trustText = ctx.getString(MonicaBridgeMessages.trustStatusRes(state))
            val buildMode = ctx.getString(
                if (state.debugBuild) {
                    R.string.monica_bridge_status_debug_build
                } else {
                    R.string.monica_bridge_status_release_build
                }
            )
            pref.summary = ctx.getString(R.string.monica_bridge_status_multiline, trustText, buildMode)
        }
        findPreference<Preference>(KEY_EXPECTED_PIN)?.summary =
            state.expectedSignerFingerprint ?: ctx.getString(R.string.monica_bridge_status_pin_missing)
        findPreference<Preference>(KEY_OWN_IDENTITY)?.summary =
            if (snapshot.ownPackageName != null && snapshot.ownFingerprint != null) {
                ctx.getString(
                    R.string.monica_bridge_status_multiline,
                    snapshot.ownPackageName,
                    snapshot.ownFingerprint,
                )
            } else {
                ctx.getString(R.string.monica_bridge_status_unknown)
            }
        findPreference<Preference>(KEY_INSTALLED_PIN)?.summary =
            state.installedSignerFingerprint ?: ctx.getString(R.string.monica_bridge_status_unknown)
        findPreference<Preference>(KEY_PAIRING)?.summary = pairingSummary(ctx, snapshot)
        findPreference<Preference>(KEY_SESSION)?.summary = sessionSummary(ctx, snapshot)
    }

    /** 生成安装状态摘要（含官方版无桥提示）。 */
    private fun installedSummary(ctx: Context, state: MonicaBridgeTrustState): String = when {
        !state.packageInstalled -> ctx.getString(R.string.monica_bridge_status_not_installed)
        state.error == MonicaBridgeError.OFFICIAL_WITHOUT_BRIDGE ->
            ctx.getString(R.string.monica_bridge_status_official_without_bridge)
        state.error == MonicaBridgeError.SERVICE_UNTRUSTED ->
            ctx.getString(R.string.monica_bridge_status_service_untrusted)
        state.error == MonicaBridgeError.SIGNER_MISMATCH ->
            ctx.getString(R.string.monica_bridge_status_signer_mismatch)
        state.trusted -> ctx.getString(R.string.monica_bridge_status_trusted)
        else -> ctx.getString(R.string.monica_bridge_status_unknown)
    }

    /** 生成配对状态摘要；损坏记录明确提示解除后重连。 */
    private fun pairingSummary(ctx: Context, snapshot: StatusSnapshot): String = when {
        !snapshot.hasPairing -> ctx.getString(R.string.monica_bridge_status_not_paired)
        snapshot.serverFingerprint == null -> ctx.getString(R.string.monica_bridge_status_pairing_corrupt)
        else -> {
            val formattedFingerprint = MonicaBridgeHex.formatSha256(
                requireNotNull(MonicaBridgeHex.parseSha256(snapshot.serverFingerprint))
            )
            val time = snapshot.pairedAtMs?.let {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
            } ?: ctx.getString(R.string.monica_bridge_status_unknown)
            ctx.getString(
                R.string.monica_bridge_status_multiline,
                formattedFingerprint,
                ctx.getString(R.string.monica_bridge_status_paired, time),
            )
        }
    }

    /** 生成临时会话/待授权状态摘要。 */
    private fun sessionSummary(ctx: Context, snapshot: StatusSnapshot): String = when {
        snapshot.sessionExpiresAtMs != null -> ctx.getString(
            R.string.monica_bridge_status_session_active,
            formatTime(snapshot.sessionExpiresAtMs),
        )
        snapshot.authorizationExpiresAtMs != null -> ctx.getString(
            R.string.monica_bridge_status_auth_pending,
            formatTime(snapshot.authorizationExpiresAtMs),
        )
        else -> ctx.getString(R.string.monica_bridge_status_session_none)
    }

    /** 格式化本地时间（仅显示到期时间，不包含敏感数据）。 */
    private fun formatTime(epochMs: Long): String =
        DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(epochMs))

    /** 用户显式点击“检测连接”：在后台执行 probe，不申请授权、不搜索。 */
    private fun testConnection() {
        if (testJob?.isActive == true) return
        val pref = findPreference<Preference>(KEY_TEST_CONNECTION) ?: return
        val appContext = requireContext().applicationContext
        val client = MonicaBridgeClient.create(appContext)
        pref.isEnabled = false
        pref.summary = getString(R.string.monica_bridge_testing)
        testJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { client.probe() }
                if (!isAdded) return@launch
                pref.summary = getString(R.string.monica_bridge_test_success, info.protocolVersion)
            } catch (e: CancellationException) {
                throw e
            } catch (e: MonicaBridgeException) {
                if (isAdded) {
                    pref.summary = MonicaBridgeMessages.errorText(requireContext(), e.error)
                }
            } catch (_: Throwable) {
                if (isAdded) {
                    pref.summary = getString(R.string.monica_error_unknown)
                }
            } finally {
                client.close()
                if (isAdded && view != null) {
                    pref.isEnabled = true
                    refreshStatus()
                }
            }
        }
    }

    /** 显示使用准备与隐私说明对话框（全部文案资源化）。 */
    private fun showGuideDialog() {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.monica_bridge_guide_dialog_title)
            .setMessage(R.string.monica_bridge_guide_dialog_message)
            .setPositiveButton(R.string.monica_bridge_close, null)
            .show()
    }

    /** 打开 Monica 主页/设置；未安装或启动失败时给出资源化提示。 */
    private fun openMonica() {
        val ctx = context ?: return
        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(MonicaBridgeTrust.MONICA_PACKAGE)
        if (launchIntent == null) {
            Toast.makeText(ctx, R.string.monica_error_not_installed, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(launchIntent)
        } catch (_: Exception) {
            Toast.makeText(ctx, R.string.monica_error_not_installed, Toast.LENGTH_SHORT).show()
        }
    }

    /** 确认解除本地配对：仅清本地记录与临时状态；提示还需在 Monica 侧移除。 */
    private fun confirmUnpair() {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.monica_bridge_unpair_confirm_title)
            .setMessage(R.string.monica_bridge_unpair_confirm_message)
            .setNegativeButton(R.string.monica_bridge_cancel, null)
            .setPositiveButton(R.string.monica_bridge_unpair_confirm_action) { _, _ ->
                val appContext = requireContext().applicationContext
                MonicaBridgePairingStore.from(appContext).clearAll()
                MonicaBridgeSession.clearAll()
                refreshStatus()
                Toast.makeText(appContext, R.string.monica_bridge_unpair_done, Toast.LENGTH_LONG).show()
            }
            .show()
    }
}
