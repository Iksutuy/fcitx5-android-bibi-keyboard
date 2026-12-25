/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseAuthDecision
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseAuthMode
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseUnlockPrepare
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultManager
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultPolicy
import org.fcitx.fcitx5.android.databinding.ActivityPhraseUnlockBinding
import javax.crypto.Cipher

/**
 * 加密分组解锁页：透明主题、`FragmentActivity` + `BiometricPrompt` + `CryptoObject`。
 *
 * 流程：检查锁屏/设备能力 → `PhraseVaultManager.prepareUnlock(groupId)` → 按
 * [PhraseVaultPolicy.authenticationStrategy] 选择认证器（API 30+ 强生物识别或设备凭据；
 * API 23–29 仅强生物识别）→ `BiometricPrompt` 认证绑定 Keystore Cipher 的
 * `CryptoObject` → 成功调用 `completeUnlock(groupId, handle, cipher)` → 写入
 * [PhraseUiController] 待恢复分组并结束；失败/取消/密钥失效/无硬件只展示资源化错误与可操作
 * 按钮，绝不降级为明文或跳过认证。
 *
 * 安全边界：
 * - `FLAG_SECURE`、`exported=false`、`excludeFromRecents=true`，不设置 `showWhenLocked`；
 * - 不保存/不打印 handle、Cipher、DEK、标题或内容；`onDestroy` 清理一次性状态；
 * - 认证失败/取消不降级，不自动重建失效密钥；
 * - 启动前登记待恢复请求；`PhraseWindow.onDetached` 在 Activity 流程或待恢复请求存在时跳过
 *   `cancelUnlock()/lockAll()`，避免取消 pending handle 或清掉刚解锁的会话；
 * - 屏幕关闭、用户离开、锁屏时取消 pending handle 并结束；认证进行中若系统凭据/生物识别界面
 *   导致 Activity 暂停，则保留 handle 由 BiometricPrompt 回调决定结果。
 *
 * 生命周期状态：`FragmentActivity` 是 `BiometricPrompt` 的硬性要求（1.1.0 的构造函数接收
 * `FragmentActivity`，不能使用普通 `ComponentActivity`）；不设置 `noHistory`，避免返回时丢失
 * 结果/恢复语义。
 */
class PhraseUnlockActivity : FragmentActivity() {

    /** 视图绑定；在 [onCreate] 中初始化。 */
    private lateinit var binding: ActivityPhraseUnlockBinding

    /** 进程级常用语加密管理器；使用 applicationContext 与 IME/其他 Activity 共用同一实例。 */
    private val vaultManager: PhraseVaultManager by lazy {
        PhraseVaultManager.getInstance(applicationContext)
    }

    /** 目标加密分组 id；非法时为 [PhraseActivityContract.NO_ID]。 */
    private var groupId: Long = PhraseActivityContract.NO_ID

    /** 启动来源，用于返回后写入待恢复请求。 */
    private var source: PhraseActivitySource = PhraseActivitySource.UNLOCK

    /** 当前 pending handle；只存在于内存，成功/失败/取消后清空。 */
    private var pendingHandle: String? = null

    /** 与 pending handle 绑定的 Cipher；只存在于内存，不传入 Intent/日志。 */
    private var pendingCipher: Cipher? = null

    /** 当前 BiometricPrompt 实例；每次认证重新创建。 */
    private var biometricPrompt: BiometricPrompt? = null

    /** 是否有认证提示正在进行（用于区分系统提示导致的 onStop 与用户离开）。 */
    private var authenticationInFlight: Boolean = false

    /** 是否已交付结果并结束；用于忽略取消提示后迟到的回调。 */
    private var resultDelivered: Boolean = false

    /** 是否以解锁成功结束；仅成功时保留编辑页临时草稿供其取回，其余路径清理。 */
    private var resultOk: Boolean = false

    /** 是否因跳转系统设置暂时离开，避免 onStop/onUserLeaveHint 直接结束页面。 */
    private var leavingForSettings: Boolean = false

    /** 是否已登记 Activity 流程计数（与 onDestroy 成对）。 */
    private var flowRegistered: Boolean = false

    /** 屏幕关闭接收器是否已注册。 */
    private var screenReceiverRegistered: Boolean = false

    /** 当前展示的错误类别；用于用户离开时把同一错误写回控制器。 */
    private var currentErrorMessage: PhraseUnlockMessage? = null

    /** 当前展示错误对应的数据层错误码；用于用户离开时把同一错误写回控制器。 */
    private var currentErrorForReport: PhraseVaultError? = null

    /** 是否抑制 BiometricPrompt 回调（主动取消提示/销毁时）。 */
    private var suppressCallbacks: Boolean = false

    /** 系统锁屏服务。 */
    private val keyguardManager: KeyguardManager? by lazy {
        getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    }

    /** `BiometricPrompt.AuthenticationCallback` 是抽象类，只能用匿名对象实现。 */
    private val authenticationCallback = object : BiometricPrompt.AuthenticationCallback() {
        /** 认证成功：校验 Cipher 一致后调用 `completeUnlock`。 */
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            handleAuthenticationSucceeded(result)
        }

        /** 认证出错：映射错误码；取消直接结束，其他错误展示可操作错误面板。 */
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            handleAuthenticationError(errorCode)
        }

        /** 单次认证尝试失败（仍可继续重试）：不清空会话、不降级、不结束；由系统提示重试。 */
        override fun onAuthenticationFailed() {
            // BiometricPrompt 会继续显示重试提示；pending handle 仍有效，最终结果以 Error/Succeeded 为准。
        }
    }

    /** 系统屏幕关闭接收器：锁屏/息屏立即取消 pending 并结束，避免后台保留一次性授权。 */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                cancelForLeaving()
            }
        }
    }

    /**
     * 创建页面：设置 `FLAG_SECURE`、解析只含 id 的 Intent、绑定按钮并开始解锁流程。
     *
     * @param savedInstanceState 不用于恢复任何敏感输入；本页不保存明文/密钥。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityPhraseUnlockBinding.inflate(layoutInflater)
        setContentView(binding.root)
        groupId = PhraseActivityContract.parseGroupId(intent) ?: PhraseActivityContract.NO_ID
        source = PhraseActivityContract.parseSource(intent)
        if (groupId <= 0L) {
            resultDelivered = true
            finish()
            return
        }
        PhraseUiController.beginActivityFlow()
        flowRegistered = true

        binding.root.setOnClickListener { onBackgroundClicked() }
        binding.unlockPanel.setOnClickListener { /* 消费面板内点击，避免触发背景取消 */ }
        binding.retryButton.setOnClickListener { startUnlock() }
        binding.closeButton.setOnClickListener { finishFromErrorPanel() }
        binding.settingsButton.setOnClickListener { openSecuritySettings() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackPressed()
            }
        })

        registerScreenOffReceiver()
        startUnlock()
    }

    /** 恢复到前台：允许后续正常 onStop 清理；若仍处于锁屏则保持锁定并结束。 */
    override fun onResume() {
        super.onResume()
        leavingForSettings = false
        val message = currentErrorMessage
        if (::binding.isInitialized && message != null &&
            binding.unlockPanel.visibility == View.VISIBLE &&
            binding.errorText.text.isEmpty()
        ) {
            binding.errorText.text = getString(PhraseUnlockMessages.stringRes(message))
        }
    }

    /**
     * 进入前台时再次检查锁屏；锁屏状态下不发起认证，保留设备锁屏错误面板。
     *
     * 不立即 finish，避免“设备已锁屏”提示在用户解锁设备后已消失；错误同时写入
     * [PhraseUiController]（带 UI 消息）供面板展示。
     */
    override fun onStart() {
        super.onStart()
        if (!resultDelivered && keyguardManager?.isKeyguardLocked == true) {
            if (binding.unlockPanel.visibility == View.VISIBLE &&
                currentErrorMessage == PhraseUnlockMessages.deviceLockedMessage()
            ) {
                return
            }
            showDeviceLockedPanel()
        }
    }

    /**
     * 页面不可见：无错误面板时清空错误文案；未在认证中、无错误面板且不是跳转系统设置时
     * 取消 pending 并结束（保留锁屏/错误提示面板，等待用户返回处理）。
     *
     * 认证进行中可能因系统生物识别/设备凭据界面而触发 onStop，此时保留 pending handle，
     * 由回调处理结果；用户主动离开由 [onUserLeaveHint] 处理，锁屏由屏幕关闭接收器处理。
     */
    override fun onStop() {
        super.onStop()
        val panelVisible = ::binding.isInitialized && binding.unlockPanel.visibility == View.VISIBLE
        if (!leavingForSettings && ::binding.isInitialized && !panelVisible) {
            binding.errorText.text = ""
        }
        // 错误面板可见时保留（设备锁屏/系统界面短暂 stop 后回来仍可看到提示）；用户主动离开由
        // onUserLeaveHint 处理，锁屏由屏幕关闭接收器处理。
        if (!authenticationInFlight && !resultDelivered && !leavingForSettings && !panelVisible) {
            cancelPending()
            finishWithRestore(
                reportError = currentErrorForReport != null,
                error = currentErrorForReport ?: PhraseVaultError.CANCELLED,
                message = currentErrorMessage,
            )
        }
    }

    /**
     * 用户按 Home/切换应用离开：取消 pending 并结束，避免页面在后台保留待认证状态。
     *
     * 跳转系统设置时不结束，以便用户返回后重试。
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (leavingForSettings || resultDelivered) return
        cancelForLeaving()
    }

    /** 销毁时清理接收器、一次性 handle/Cipher、临时草稿（非成功路径）与流程计数；不持久化密钥/明文。 */
    override fun onDestroy() {
        suppressCallbacks = true
        if (screenReceiverRegistered) {
            unregisterReceiver(screenOffReceiver)
            screenReceiverRegistered = false
        }
        if (!resultOk) {
            PhraseEditDraftHolder.clear()
        }
        if (!resultDelivered) {
            cancelPending(cancelPrompt = false)
        }
        pendingHandle = null
        pendingCipher = null
        biometricPrompt = null
        currentErrorMessage = null
        currentErrorForReport = null
        if (::binding.isInitialized) {
            binding.errorText.text = ""
        }
        if (flowRegistered) {
            PhraseUiController.endActivityFlow()
            flowRegistered = false
        }
        super.onDestroy()
    }

    /**
     * 开始一次解锁：先检查锁屏与设备认证能力，再 `prepareUnlock` 并拉起认证。
     *
     * 若已经处于解锁会话（`AlreadyUnlocked`），直接成功返回；若设备能力不满足，写入错误并展示
     * 可操作面板（重试/系统设置/关闭），不降级。
     */
    private fun startUnlock() {
        if (isFinishing || isDestroyed || authenticationInFlight || resultDelivered) return
        if (groupId <= 0L) return
        suppressCallbacks = false
        authenticationInFlight = false
        pendingHandle = null
        pendingCipher = null
        biometricPrompt = null
        currentErrorMessage = null
        currentErrorForReport = null
        binding.unlockPanel.visibility = View.GONE
        binding.errorText.text = ""
        PhraseUiController.clearUnlockError()

        if (keyguardManager?.isKeyguardLocked == true) {
            showDeviceLockedPanel()
            return
        }

        val decision = resolveAuthenticationDecision()
        when (decision) {
            is PhraseAuthDecision.Unavailable -> {
                reportAndShowError(decision.reason)
                return
            }
            is PhraseAuthDecision.Authenticate -> {
                lifecycleScope.launch {
                    try {
                        val prepared = withContext(Dispatchers.IO) { vaultManager.prepareUnlock(groupId) }
                        if (resultDelivered || isFinishing || isDestroyed) {
                            if (prepared is PhraseUnlockPrepare.Authenticate) {
                                vaultManager.cancelUnlock(prepared.handle)
                            }
                            return@launch
                        }
                        if (keyguardManager?.isKeyguardLocked == true) {
                            // prepare 期间设备锁屏：取消一次性 handle，保留锁屏错误面板。
                            if (prepared is PhraseUnlockPrepare.Authenticate) {
                                vaultManager.cancelUnlock(prepared.handle)
                            }
                            showDeviceLockedPanel()
                            return@launch
                        }
                        when (prepared) {
                            is PhraseUnlockPrepare.AlreadyUnlocked -> completeSuccess()
                            is PhraseUnlockPrepare.Authenticate -> {
                                pendingHandle = prepared.handle
                                pendingCipher = prepared.cipher
                                showBiometricPrompt(prepared.cipher, decision.mode)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        onUnlockFailure(e)
                    }
                }
            }
        }
    }

    /**
     * 按 API 与设备能力计算认证策略。
     *
     * API 30+ 允许强生物识别或设备凭据；API 23–29 仅强生物识别（无设备凭据降级）。
     *
     * @return 政策决策；不可用时保持锁定并展示原因。
     */
    private fun resolveAuthenticationDecision(): PhraseAuthDecision {
        val strongBiometricAvailable = try {
            BiometricManager.from(this)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: RuntimeException) {
            false
        }
        val secureLockScreenAvailable = keyguardManager?.isDeviceSecure == true
        return PhraseVaultPolicy.authenticationStrategy(
            apiLevel = Build.VERSION.SDK_INT,
            strongBiometricAvailable = strongBiometricAvailable,
            secureLockScreenAvailable = secureLockScreenAvailable,
        )
    }

    /**
     * 创建并拉起 `BiometricPrompt`，把 Keystore Cipher 放入 `CryptoObject`。
     *
     * @param cipher `prepareUnlock` 返回的待认证 Cipher。
     * @param mode 认证器组合（仅强生物识别或生物识别+设备凭据）。
     */
    private fun showBiometricPrompt(cipher: Cipher, mode: PhraseAuthMode) {
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            authenticationCallback,
        )
        biometricPrompt = prompt
        val infoBuilder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.phrase_unlock_title))
            .setSubtitle(getString(R.string.phrase_unlock_subtitle))
        when (mode) {
            PhraseAuthMode.BIOMETRIC_STRONG -> {
                infoBuilder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                infoBuilder.setNegativeButtonText(getString(R.string.phrase_cancel))
            }
            PhraseAuthMode.BIOMETRIC_STRONG_OR_DEVICE_CREDENTIAL -> {
                infoBuilder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            }
        }
        suppressCallbacks = false
        authenticationInFlight = true
        prompt.authenticate(infoBuilder.build(), BiometricPrompt.CryptoObject(cipher))
    }

    /**
     * 认证成功回调：校验 Cipher/handle 一致后在 IO 线程完成 `completeUnlock`。
     *
     * @param result BiometricPrompt 认证结果（携带 CryptoObject）。
     */
    private fun handleAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
        authenticationInFlight = false
        if (suppressCallbacks || resultDelivered || isFinishing || isDestroyed) return
        val cipher = result.cryptoObject?.cipher
        val handle = pendingHandle
        if (cipher == null || handle == null || cipher !== pendingCipher) {
            cancelPending(cancelPrompt = false)
            reportAndShowError(PhraseVaultError.HANDLE_INVALID)
            return
        }
        if (keyguardManager?.isKeyguardLocked == true) {
            cancelPending(cancelPrompt = false)
            showDeviceLockedPanel()
            return
        }
        lifecycleScope.launch {
            try {
                if (resultDelivered || isFinishing || isDestroyed) {
                    vaultManager.cancelUnlock(handle)
                    return@launch
                }
                val outcome = withContext(Dispatchers.IO) {
                    vaultManager.completeUnlock(groupId, handle, cipher)
                }
                pendingHandle = null
                pendingCipher = null
                if (resultDelivered || isFinishing || isDestroyed) {
                    // 认证完成后页面已被关闭/锁屏：不保留会话。
                    vaultManager.lock(groupId)
                    return@launch
                }
                outcome.fold(
                    onSuccess = { completeSuccess() },
                    onFailure = { onUnlockFailure(it) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingHandle = null
                pendingCipher = null
                onUnlockFailure(e)
            }
        }
    }

    /**
     * 认证错误回调：把 `BiometricPrompt.ERROR_*` 映射为稳定错误码。
     *
     * 取消立即结束并写回取消错误；其余错误写入控制器并展示可操作错误面板。绝不降级或跳过认证。
     *
     * @param errorCode BiometricPrompt 错误码。
     */
    private fun handleAuthenticationError(errorCode: Int) {
        authenticationInFlight = false
        if (suppressCallbacks || resultDelivered || isFinishing || isDestroyed) return
        val error = PhraseVaultPolicy.mapBiometricError(errorCode)
        val handle = pendingHandle
        pendingHandle = null
        pendingCipher = null
        handle?.let { vaultManager.cancelUnlock(it) }
        if (error == PhraseVaultError.CANCELLED) {
            finishWithRestore(reportError = true, error = error)
        } else {
            reportAndShowError(error)
        }
    }

    /**
     * 解锁链路异常（prepare/complete 抛出的异常）映射并展示。
     *
     * @param error 底层异常；只使用错误码，不读取/展示 message。
     */
    private fun onUnlockFailure(error: Throwable) {
        val vaultError = PhraseVaultPolicy.mapUnlockFailure(error)
        pendingHandle = null
        pendingCipher = null
        authenticationInFlight = false
        if (vaultError == PhraseVaultError.CANCELLED) {
            finishWithRestore(reportError = true, error = vaultError)
        } else {
            reportAndShowError(vaultError)
        }
    }

    /**
     * 写入解锁错误并展示错误面板；错误面板按错误类型提供重试/系统设置/关闭，不自动结束。
     *
     * 不可恢复错误（密钥失效/状态不一致/密钥不可用/API 不支持/设备凭据需 API 30+）不显示“重试”，
     * 仅允许关闭；设备锁屏保留面板并在用户解锁设备后可重试。
     *
     * @param error 稳定错误码。
     * @param message 界面级消息；默认由 [PhraseUnlockMessages.fromVaultError] 映射。
     */
    private fun reportAndShowError(
        error: PhraseVaultError,
        message: PhraseUnlockMessage = PhraseUnlockMessages.fromVaultError(error),
    ) {
        currentErrorMessage = message
        currentErrorForReport = error
        PhraseUiController.reportUnlockError(groupId, error, message)
        showErrorPanel(message)
    }

    /**
     * 展示错误面板并按消息类别控制按钮可见性。
     *
     * @param message 界面级消息。
     */
    private fun showErrorPanel(message: PhraseUnlockMessage) {
        binding.unlockPanel.visibility = View.VISIBLE
        binding.errorText.text = getString(PhraseUnlockMessages.stringRes(message))
        binding.settingsButton.visibility =
            if (PhraseUnlockMessages.canOpenSecuritySettings(message)) View.VISIBLE else View.GONE
        binding.retryButton.visibility =
            if (PhraseUnlockMessages.canRetry(message)) View.VISIBLE else View.GONE
        binding.closeButton.visibility = View.VISIBLE
    }

    /**
     * 设备锁屏：取消 pending/提示，保留“设备已锁屏”错误面板并写入控制器带 UI 消息的错误。
     *
     * 不立即 finish，避免提示在用户解锁设备前被清空；用户解锁后可点重试或关闭。
     */
    private fun showDeviceLockedPanel() {
        if (resultDelivered) return
        cancelPending()
        reportAndShowError(
            error = PhraseVaultError.CANCELLED,
            message = PhraseUnlockMessages.deviceLockedMessage(),
        )
    }

    /** 错误面板“关闭”：结束页面并恢复面板到该分组（错误与 UI 消息已写入控制器）。 */
    private fun finishFromErrorPanel() {
        finishWithRestore(
            reportError = currentErrorForReport != null,
            error = currentErrorForReport ?: PhraseVaultError.CANCELLED,
            message = currentErrorMessage,
        )
    }

    /** 点击透明背景：视为用户取消，写回取消错误并结束。 */
    private fun onBackgroundClicked() {
        if (resultDelivered) return
        submitCancel()
    }

    /** 系统返回：提示仍进行时取消 pending，写回取消/当前错误并结束。 */
    private fun handleBackPressed() {
        if (resultDelivered) {
            finish()
            return
        }
        submitCancel()
    }

    /**
     * 用户主动取消：取消 pending 提示与 handle，写回错误并请求恢复面板。
     *
     * 若当前已展示具体错误，保留该错误而不是覆盖为 CANCELLED。
     */
    private fun submitCancel() {
        val cancelError = currentErrorForReport ?: PhraseVaultError.CANCELLED
        suppressCallbacks = true
        authenticationInFlight = false
        val prompt = biometricPrompt
        biometricPrompt = null
        cancelPending(cancelPrompt = false)
        prompt?.cancelAuthentication()
        resultDelivered = true
        PhraseEditDraftHolder.clear()
        PhraseUiController.reportUnlockError(groupId, cancelError, currentErrorMessage)
        PhraseUiController.selectGroup(groupId)
        PhraseUiController.requestRestore(groupId, source)
        setResult(RESULT_CANCELED)
        if (::binding.isInitialized) binding.errorText.text = ""
        finish()
    }

    /**
     * 屏幕关闭/用户离开时的通用取消：保留当前错误（若有），否则写回 CANCELLED。
     */
    private fun cancelForLeaving() {
        if (resultDelivered) return
        val error = currentErrorForReport ?: PhraseVaultError.CANCELLED
        val message = if (keyguardManager?.isKeyguardLocked == true) {
            PhraseUnlockMessages.deviceLockedMessage()
        } else {
            currentErrorMessage
        }
        suppressCallbacks = true
        authenticationInFlight = false
        val prompt = biometricPrompt
        biometricPrompt = null
        cancelPending(cancelPrompt = false)
        prompt?.cancelAuthentication()
        PhraseEditDraftHolder.clear()
        finishWithRestore(reportError = true, error = error, message = message)
    }

    /**
     * 解锁成功：清空错误、写入待恢复/选中分组并返回 RESULT_OK。
     *
     * 不把 DEK、Cipher 或任何明文写入 Intent/结果；Activity 结果只用于同一栈内部。
     */
    private fun completeSuccess() {
        if (resultDelivered) return
        resultDelivered = true
        resultOk = true
        authenticationInFlight = false
        pendingHandle = null
        pendingCipher = null
        biometricPrompt = null
        PhraseUiController.clearUnlockError()
        PhraseUiController.selectGroup(groupId)
        PhraseUiController.requestRestore(groupId, source)
        setResult(RESULT_OK)
        if (::binding.isInitialized) binding.errorText.text = ""
        finish()
    }

    /**
     * 结束页面并恢复面板选中分组。
     *
     * @param reportError 是否把 [error] 写入 [PhraseUiController] 供面板展示。
     * @param error 数据层错误码；[reportError] 为 true 时非空。
     * @param message 同时写入控制器的 UI 消息（例如设备锁屏），不改变数据层错误码。
     */
    private fun finishWithRestore(
        reportError: Boolean,
        error: PhraseVaultError?,
        message: PhraseUnlockMessage? = null,
    ) {
        if (resultDelivered) return
        resultDelivered = true
        if (message != null) {
            currentErrorMessage = message
        }
        if (reportError && error != null) {
            PhraseUiController.reportUnlockError(groupId, error, message ?: currentErrorMessage)
        }
        PhraseUiController.selectGroup(groupId)
        PhraseUiController.requestRestore(groupId, source)
        PhraseEditDraftHolder.clear()
        cancelPending(cancelPrompt = true)
        setResult(RESULT_CANCELED)
        if (::binding.isInitialized) binding.errorText.text = ""
        finish()
    }

    /**
     * 释放一次性 pending handle/Cipher 并可选取消提示。
     *
     * @param cancelPrompt true 时主动取消 BiometricPrompt（先抑制回调，避免重复结束）。
     */
    private fun cancelPending(cancelPrompt: Boolean = true) {
        val handle = pendingHandle
        pendingHandle = null
        pendingCipher = null
        handle?.let { vaultManager.cancelUnlock(it) }
        if (cancelPrompt && authenticationInFlight) {
            suppressCallbacks = true
            authenticationInFlight = false
            biometricPrompt?.cancelAuthentication()
        }
        biometricPrompt = null
    }

    /** 注册屏幕关闭接收器（系统保护广播、非导出）；在 onDestroy 注销。 */
    private fun registerScreenOffReceiver() {
        if (screenReceiverRegistered) return
        // 使用平台 registerReceiver（与 FcitxApplication 一致）：Manifest 移除了
        // 动态接收器权限，ContextCompat 的不导出接收器分支在 API 23–32 会因缺少该权限而失败；
        // ACTION_SCREEN_OFF 为系统保护广播。
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        screenReceiverRegistered = true
    }

    /**
     * 打开系统安全/生物识别设置；仅在错误可由系统设置修复时显示该按钮。
     *
     * 跳转期间不结束页面，返回后可点“重试”。
     */
    private fun openSecuritySettings() {
        leavingForSettings = true
        val message = currentErrorMessage
        val action = if (message == PhraseUnlockMessage.NO_BIOMETRICS &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        ) {
            Settings.ACTION_BIOMETRIC_ENROLL
        } else {
            Settings.ACTION_SECURITY_SETTINGS
        }
        val started = try {
            startActivity(Intent(action))
            true
        } catch (e: RuntimeException) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
                true
            } catch (e2: RuntimeException) {
                false
            }
        }
        if (!started) {
            // 两个入口都不可用：恢复标志，保留错误面板与重试/关闭按钮。
            leavingForSettings = false
            binding.errorText.text = getString(R.string.phrase_unlock_error_internal)
        }
    }
}
