/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.common.handwriting.HandwritingBackend
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.phrase.PhraseEditorKey
import org.fcitx.fcitx5.android.input.wm.InputWindow

/**
 * IME 内手写窗口（`SimpleInputWindow`，不启动 Activity、不占用独立窗口）。
 *
 * 保留 InputView 的 KawaiiBar 工具栏与“更多”入口；窗口内容由 [HandwritingUi] 提供。每次 attach
 * 拥有自己的 `SupervisorJob`/Controller/Backend（通过 `PluginHandwritingBackend(appContext)` 创建，
 * 后端缺失/初始化失败时显示安装/启用提示而不崩溃）。`onDetached` 与服务 `onWindowHidden` 调用
 * 幂等的 [releaseForLifecycle]/[onWindowHidden] 释放协程/后端；同一窗口实例再次显示时
 * [onWindowShown] 重建会话。
 *
 * 提交通过 `service.commitHandwriting(text)`（带会话 token/敏感/连接/浮层守卫）；返回键盘/关闭
 * 手写分别由 [backToKeyboard]（临时切回，不改 enabled）与 [closeHandwriting]（置
 * enabled=false）处理。
 *
 * @param inputKey 打开时捕获的字段身份指纹；null fail-closed。
 * @param capabilityFlags 打开时的新鲜 CapabilityFlags。
 * @param sessionToken 打开时捕获的输入会话 token（用于提交守卫）。
 * @param backToKeyboard 返回键盘回调（临时切回，不改开关）。
 * @param closeHandwriting 关闭手写回调（持久化 enabled=false 并切回键盘）。
 * @param wifiOnly 当前是否仅 Wi-Fi 下载模型。
 * @param onWindowDetached 窗口 detach 回调（InputView 用于清理 activeHandwritingWindow 引用）。
 */
class HandwritingWindow(
    private val inputKey: PhraseEditorKey?,
    private val capabilityFlags: CapabilityFlags,
    val sessionToken: Long?,
    private val backToKeyboard: () -> Unit,
    private val closeHandwriting: () -> Unit,
    private val wifiOnly: () -> Boolean,
    private val onWindowDetached: (HandwritingWindow) -> Unit = { _ -> },
) : InputWindow.SimpleInputWindow<HandwritingWindow>() {

    /** IME 服务依赖。 */
    private val service: FcitxInputMethodService by manager.inputMethodService()

    /** 当前键盘主题。 */
    private val theme by manager.theme()

    /** 窗口 UI（onCreateView 时创建；隐藏/显示复用同一实例）。 */
    private var ui: HandwritingUi? = null

    /** 当前 attach 会话（协程作用域 + Controller + Backend）。 */
    private var session: Session? = null

    /** 插件后端是否不可用（本实例内不再重复创建）。 */
    private var backendUnavailable: Boolean = false

    /** UI 事件监听器：转发到当前会话 Controller。 */
    private val uiListener = object : HandwritingUi.Listener {
        override fun onStrokeStart(x: Float, y: Float, t: Long) {
            session?.controller?.onStrokeStart(x, y, t)
        }

        override fun onStrokeMove(x: Float, y: Float, t: Long) {
            session?.controller?.onStrokeMove(x, y, t)
        }

        override fun onStrokeEnd() {
            session?.controller?.onStrokeEnd()
        }

        override fun onStrokeCancel() {
            session?.controller?.onStrokeCancel()
        }

        override fun onCanvasSizeChanged(width: Int, height: Int) {
            session?.controller?.onCanvasSizeChanged(width.toFloat(), height.toFloat())
        }

        override fun strokes(): List<List<HandwritingInkPoint>> =
            session?.controller?.renderingStrokes() ?: emptyList()

        override fun onUndo() {
            session?.controller?.onUndo()
        }

        override fun onClear() {
            session?.controller?.onClear()
        }

        override fun onRecognizeNow() {
            session?.controller?.recognizeNow()
        }

        override fun onBackToKeyboard() {
            // 临时切回键盘：清理当前笔迹但保留 enabled 偏好。
            session?.controller?.onBack()
            backToKeyboard()
        }

        override fun onCloseHandwriting() {
            session?.controller?.onBack()
            closeHandwriting()
        }

        override fun onModelAction() {
            session?.controller?.onModelAction(wifiOnly())
        }

        override fun onModelCancel() {
            session?.controller?.onModelCancel()
        }

        override fun onWifiOnlyChanged(wifiOnly: Boolean) {
            AppPrefs.getInstance().handwriting.wifiOnly.setValue(wifiOnly)
        }

        override fun onCandidateSelected(candidate: HandwritingCandidate) {
            val controller = session?.controller ?: return
            val selected = controller.onCandidateSelected(candidate)
            if (!selected && controller.state.value is HandwritingState.Candidates) {
                ui?.showTransientError(R.string.handwriting_candidate_commit_failed)
            }
        }
    }

    override fun onCreateView(): View {
        val handwritingUi = HandwritingUi(context, theme)
        handwritingUi.listener = uiListener
        ui = handwritingUi
        return handwritingUi.root
    }

    override fun onAttached() {
        service.beginHandwritingSession(sessionToken)
        service.prepareHandwritingInputWindow()
        ensureSession()
    }

    override fun onDetached() {
        releaseForLifecycle()
        onWindowDetached(this)
    }

    /**
     * IME 窗口隐藏：释放当前会话（Controller/Backend/协程）并结束提交 token；窗口实例保留，
     * 供同会话 [onWindowShown] 重建。幂等。
     */
    fun onWindowHidden() {
        service.endHandwritingSession(sessionToken)
        releaseSession()
        backendUnavailable = false
        ui?.resetVisuals()
    }

    /**
     * IME 窗口重新显示：确保会话/后端已重建（仅当窗口仍属于当前有效会话时由 InputView 调用）。
     */
    fun onWindowShown() {
        service.beginHandwritingSession(sessionToken)
        ensureSession()
    }

    /** 生命周期释放（onDetached/InputView 替换/服务销毁等）：幂等。 */
    fun releaseForLifecycle() {
        service.endHandwritingSession(sessionToken)
        releaseSession()
        backendUnavailable = false
        ui?.resetVisuals()
    }

    /** 创建会话（若尚未创建且插件可用）。 */
    private fun ensureSession() {
        if (session != null || backendUnavailable) return
        if (inputKey == null || sessionToken == null) {
            backendUnavailable = true
            ui?.renderSensitiveUnavailable()
            return
        }
        if (HandwritingPrivacyPolicy.isSensitive(inputKey, capabilityFlags)) {
            ui?.renderSensitiveUnavailable()
            return
        }
        val appContext = context.applicationContext ?: context
        val backend: HandwritingBackend = try {
            PluginHandwritingBackend(appContext)
        } catch (t: Throwable) {
            backendUnavailable = true
            ui?.renderPluginUnavailable()
            return
        }
        val availabilityProbe = PackageManagerHandwritingPluginProbe(appContext)
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Main.immediate)
        val controller = HandwritingController(
            scope = scope,
            backend = backend,
            mode = AppPrefs.getInstance().handwriting.language.getValue().mode,
            pauseMs = HandwritingRecognitionPolicy.DEFAULT_PAUSE_MS,
            commit = { text -> service.commitHandwriting(text) },
            pluginAvailability = { availabilityProbe.current() },
        )
        controller.onEditorInfoChanged(inputKey, capabilityFlags)
        val canvas = ui?.canvas
        if (canvas != null && canvas.width > 0 && canvas.height > 0) {
            controller.onCanvasSizeChanged(canvas.width.toFloat(), canvas.height.toFloat())
        }
        val newSession = Session(scope, backend, controller)
        session = newSession
        newSession.renderJob = scope.launch {
            combine(controller.state, controller.modelState) { state, model -> state to model }
                .collect { (state, model) ->
                    ui?.render(
                        state = state,
                        modelState = model,
                        wifiOnly = wifiOnly(),
                        sensitive = controller.isSensitive,
                        pluginUnavailable = false,
                    )
                }
        }
    }

    /** 释放会话（幂等）：停止渲染收集、关闭 Controller 与 Backend、取消作用域。 */
    private fun releaseSession() {
        val current = session ?: return
        session = null
        ui?.listener = uiListener
        current.renderJob?.cancel()
        current.controller.onWindowHidden()
        current.controller.close()
        current.scope.cancel()
        runCatching { current.backend.close() }
        ui?.resetVisuals()
    }

    /**
     * 单次 attach 会话：独立协程作用域 + 后端 + 控制器。
     *
     * @property scope 协程作用域（SupervisorJob + Main.immediate）。
     * @property backend 插件手写后端。
     * @property controller 手写控制器。
     * @property renderJob 状态渲染协程。
     */
    private class Session(
        val scope: CoroutineScope,
        val backend: HandwritingBackend,
        val controller: HandwritingController,
    ) {
        /** 状态/模型渲染协程；release 时取消。 */
        var renderJob: Job? = null
    }
}
