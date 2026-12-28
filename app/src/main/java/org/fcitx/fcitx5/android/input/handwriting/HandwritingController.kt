/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.common.handwriting.HandwritingBackend
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInk
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.input.phrase.PhraseEditorKey

/**
 * 手写识别控制器（纯 JVM，不依赖 Android UI/ML Kit 类型）。
 *
 * 状态机见 [HandwritingState]；负责：
 * - 抬手后空闲 debounce（默认 600ms，可注入）自动识别与显式 [recognizeNow]；
 * - 单飞串行：所有真实 `backend.recognize` 由一个协程 worker 从 conflated Channel 顺序取出，
 *   同一时刻最多一个真实识别在途；在途期间新请求只保留最新（旧排队请求被覆盖），旧结果按
 *   requestId/generation 丢弃；
 * - 候选提交回调（由窗口注入 `service.commitHandwriting(text)`），提交成功清空笔迹/候选，
 *   失败保留笔迹/候选；
 * - 错误保留笔迹；撤销/清空/`ACTION_CANCEL`/隐藏/销毁清理并作废在途结果；
 * - 模型 `StateFlow` 观察、下载、失败重试与未就绪时不调用 recognizer；
 * - 隐私策略：敏感字段立即清空并拒绝落笔/识别。
 *
 * 线程：公开方法在主线程调用；worker 运行在注入的 [scope] 调度器上（应用内为主线程，
 * 测试中为 `runTest` 调度器），通过不可变快照与 `@Volatile` 代次字段通信。
 *
 * @param scope 生命周期所属协程作用域（窗口每次 attach 创建并 release 时取消）。
 * @param backend 手写后端（插件 AIDL 客户端或测试 fake）。
 * @param mode 识别语言/模式；首期中文简体。
 * @param pauseMs 抬手后自动识别 debounce 毫秒数（默认 600，Task 0 可调）。
 * @param clock 单调时钟（毫秒），用于记录活动时间，便于测试注入。
 * @param commit 候选提交回调；返回 true 表示已成功写入宿主输入连接。
 * @param pluginAvailability 插件 provider 可用性探测（纯 JVM 注入；默认 UNKNOWN 由后端错误兜底）。
 */
class HandwritingController(
    private val scope: CoroutineScope,
    private val backend: HandwritingBackend,
    val mode: HandwritingMode = HandwritingMode.ChineseSimplified,
    pauseMs: Long = HandwritingRecognitionPolicy.DEFAULT_PAUSE_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val commit: (String) -> Boolean = { false },
    private val pluginAvailability: () -> HandwritingPluginAvailability = {
        HandwritingPluginAvailability.UNKNOWN
    },
) {
    /** 规范化后的 debounce 毫秒数。 */
    private val pauseMs: Long = HandwritingRecognitionPolicy.normalizePauseMs(pauseMs)

    /** 笔迹缓冲（唯一数据源；Canvas 通过 [renderingStrokes] 读取）。 */
    private val buffer = HandwritingInkBuffer()

    /** 内部可变状态。 */
    private val _state = MutableStateFlow<HandwritingState>(HandwritingState.Idle)

    /** 对外状态流。 */
    val state: StateFlow<HandwritingState> = _state.asStateFlow()

    /** 后端模型状态流（UI 直接观察以显示下载进度/错误/插件提示）。 */
    val modelState: StateFlow<HandwritingModelState>
        get() = backend.modelState

    /** 当前是否敏感字段（敏感时拒绝一切落笔/识别/提交）。 */
    @Volatile
    var isSensitive: Boolean = false
        private set

    /** 当前是否已销毁（不再接受输入/请求）。 */
    @Volatile
    private var closed: Boolean = false

    /** 最近一次探测到的插件 provider 可用性。 */
    @Volatile
    private var pluginState: HandwritingPluginAvailability = HandwritingPluginAvailability.UNKNOWN

    /** 识别请求递增 id。 */
    private var requestCounter: Long = 0L

    /** 最新请求 id；只有等于它的结果允许进入 Candidates。 */
    @Volatile
    private var latestRequestId: Long = 0L

    /** 笔迹代次；任何笔迹变更/清理都会递增，旧代次结果丢弃。 */
    @Volatile
    private var generation: Long = 0L

    /** 最近一次活动时间（clock 毫秒）。 */
    @Volatile
    var lastActivityAt: Long = clock()
        private set

    /** 待处理的识别请求队列（conflated：只保留最新一条）。 */
    private val requestQueue = Channel<RecognitionJob>(Channel.CONFLATED)

    /** debounce 任务。 */
    private var debounceJob: Job? = null

    /** 模型刷新任务。 */
    private var refreshJob: Job? = null

    /** 模型下载任务。 */
    private var downloadJob: Job? = null

    /** 模型状态收集任务。 */
    private val modelJob: Job = scope.launch {
        backend.modelState.collect { handleModelState(it) }
    }

    /** 单飞串行识别 worker。 */
    private val workerJob: Job = scope.launch {
        workerLoop()
    }

    init {
        val availability = updatePluginAvailability()
        if (!applyUnavailableState(availability)) {
            refreshModelState()
        }
    }

    /**
     * 开始落笔。
     *
     * @param x 起点 x（像素）。
     * @param y 起点 y（像素）。
     * @param t 事件时间（毫秒）。
     */
    fun onStrokeStart(x: Float, y: Float, t: Long) {
        if (closed || isSensitive || isPluginUnavailable()) return
        cancelDebounce()
        if (!buffer.beginStroke(x, y, t)) return
        generation += 1L
        lastActivityAt = clock()
        _state.value = HandwritingState.Drawing
    }

    /**
     * 追加笔迹点。
     *
     * @param x 点 x（像素）。
     * @param y 点 y（像素）。
     * @param t 事件时间（毫秒）。
     */
    fun onStrokeMove(x: Float, y: Float, t: Long) {
        if (closed || isSensitive || isPluginUnavailable()) return
        if (buffer.addPoint(x, y, t)) {
            generation += 1L
            lastActivityAt = clock()
            if (_state.value !is HandwritingState.Drawing) {
                _state.value = HandwritingState.Drawing
            }
        }
    }

    /** 抬手结束当前 stroke；有笔迹时安排 debounce 自动识别。 */
    fun onStrokeEnd() {
        if (closed) return
        if (isSensitive || isPluginUnavailable()) {
            buffer.cancelStroke()
            return
        }
        cancelDebounce()
        val ended = buffer.endStroke()
        generation += 1L
        lastActivityAt = clock()
        if (!ended || !buffer.hasInk) {
            _state.value = HandwritingState.Idle
            return
        }
        _state.value = HandwritingState.Drawing
        if (HandwritingRecognitionPolicy.shouldScheduleAutoRecognition(
                hasInk = buffer.hasInk,
                sensitive = isSensitive,
            )
        ) {
            scheduleDebounce()
        }
    }

    /** 手势被取消（ACTION_CANCEL）：丢弃进行中的 stroke、作废旧请求，不触发识别。 */
    fun onStrokeCancel() {
        cancelDebounce()
        if (buffer.cancelStroke()) {
            generation += 1L
            lastActivityAt = clock()
        }
        invalidateRequests()
        _state.value = clearedState()
    }

    /** 撤销最后一次笔迹并作废在途结果。 */
    fun onUndo() {
        if (closed || isSensitive || isPluginUnavailable()) return
        cancelDebounce()
        if (buffer.undo()) {
            generation += 1L
            lastActivityAt = clock()
        }
        invalidateRequests()
        _state.value = clearedState()
    }

    /** 清空全部笔迹/候选并作废在途结果。 */
    fun onClear() {
        cancelDebounce()
        buffer.clear()
        generation += 1L
        lastActivityAt = clock()
        invalidateRequests()
        _state.value = clearedState()
    }

    /** 显式识别按钮：取消防抖并立即排队识别（有笔迹时）。 */
    fun recognizeNow() {
        if (closed || isSensitive || isPluginUnavailable()) return
        cancelDebounce()
        recognizeIfPossible()
    }

    /** 返回键盘/关闭手写：清空笔迹、候选并取消等待。 */
    fun onBack() {
        cancelDebounce()
        buffer.clear()
        generation += 1L
        lastActivityAt = clock()
        invalidateRequests()
        _state.value = clearedState()
    }

    /**
     * 提交选中的候选。
     *
     * 仅在 [HandwritingState.Candidates] 且候选属于当前结果时调用注入的 commit 回调；成功则清空
     * 笔迹/候选回到 Idle，失败保留笔迹/候选。
     *
     * @param candidate 用户选中的候选。
     * @return 提交成功返回 true。
     */
    fun onCandidateSelected(candidate: HandwritingCandidate): Boolean {
        if (closed || isSensitive) return false
        val current = _state.value
        if (current !is HandwritingState.Candidates) return false
        if (candidate !in current.candidates) return false
        if (candidate.text.isBlank()) return false
        val accepted = try {
            commit(candidate.text)
        } catch (t: Throwable) {
            false
        }
        if (!accepted) return false
        cancelDebounce()
        buffer.clear()
        generation += 1L
        lastActivityAt = clock()
        invalidateRequests()
        _state.value = clearedState()
        return true
    }

    /**
     * 按索引提交候选。
     *
     * @param index 候选下标。
     * @return 提交成功返回 true。
     */
    fun onCandidateSelected(index: Int): Boolean {
        val current = _state.value
        if (current !is HandwritingState.Candidates) return false
        val candidate = current.candidates.getOrNull(index) ?: return false
        return onCandidateSelected(candidate)
    }

    /**
     * 输入框 EditorInfo/能力位变化：敏感字段立即清空笔迹、候选并拒绝后续输入。
     *
     * @param editorKey 当前字段身份指纹；null fail-closed。
     * @param capFlags 新鲜 CapabilityFlags。
     */
    fun onEditorInfoChanged(editorKey: PhraseEditorKey?, capFlags: CapabilityFlags) {
        val nowSensitive = HandwritingPrivacyPolicy.isSensitive(editorKey, capFlags)
        isSensitive = nowSensitive
        if (nowSensitive) {
            cancelDebounce()
            buffer.clear()
            generation += 1L
            lastActivityAt = clock()
            invalidateRequests()
            _state.value = clearedState()
        } else {
            val availability = updatePluginAvailability()
            applyUnavailableState(availability)
        }
    }

    /**
     * 请求下载手写模型。
     *
     * @param wifiOnly 是否仅 Wi-Fi 下载。
     */
    fun onModelRequested(wifiOnly: Boolean = true) {
        if (closed || isSensitive) return
        val availability = updatePluginAvailability()
        if (applyUnavailableState(availability)) return
        if (isPluginErrorState()) return
        val current = _state.value
        if (current is HandwritingState.Error && current.error == HandwritingError.DOWNLOAD_FAILED) {
            _state.value = HandwritingState.ModelRequired(backend.modelState.value)
        }
        downloadJob?.cancel()
        downloadJob = scope.launch {
            try {
                backend.downloadModel(mode, wifiOnly)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: HandwritingException) {
                if (!closed && !isSensitive) {
                    val model = backend.modelState.value
                    if (e.error == HandwritingError.DOWNLOAD_FAILED &&
                        (model == HandwritingModelState.GMS_UNAVAILABLE ||
                            model == HandwritingModelState.UNSUPPORTED)
                    ) {
                        // GMS 不可用/模式不支持不是普通网络失败：回到模型状态卡片并禁用重试，避免失败循环。
                        _state.value = HandwritingState.ModelRequired(model)
                    } else {
                        handleBackendError(e.error, recognition = false)
                    }
                }
            } catch (t: Throwable) {
                if (!closed && !isSensitive) {
                    _state.value = HandwritingState.Error(HandwritingError.DOWNLOAD_FAILED)
                }
            }
        }
    }

    /**
     * 模型卡片主操作：未下载/失败→下载，UNSUPPORTED/GMS_UNAVAILABLE→刷新状态。
     *
     * @param wifiOnly 是否仅 Wi-Fi 下载。
     */
    fun onModelRetry(wifiOnly: Boolean = true) {
        if (closed || isSensitive) return
        val availability = updatePluginAvailability()
        if (applyUnavailableState(availability)) return
        if (isPluginErrorState()) return
        val state = _state.value
        if (state is HandwritingState.Error && state.error == HandwritingError.DOWNLOAD_FAILED) {
            onModelRequested(wifiOnly)
            return
        }
        when (backend.modelState.value) {
            HandwritingModelState.NOT_DOWNLOADED,
            HandwritingModelState.FAILED -> onModelRequested(wifiOnly)
            HandwritingModelState.UNSUPPORTED,
            HandwritingModelState.GMS_UNAVAILABLE -> refreshModelState()
            HandwritingModelState.DOWNLOADING,
            HandwritingModelState.READY -> Unit
        }
    }

    /** 模型卡片操作别名（由 UI 直接调用）。 */
    fun onModelAction(wifiOnly: Boolean = true) = onModelRetry(wifiOnly)

    /**
     * 取消正在等待的模型下载：停止当前协程等待并回到模型未下载状态；底层下载 Task 是否可中止
     * 由插件后端负责（`PluginHandwritingBackend` 在取消时将 DOWNLOADING 复位为 NOT_DOWNLOADED）。
     */
    fun onModelCancel() {
        if (closed) return
        downloadJob?.cancel()
        downloadJob = null
        if (!isSensitive && _state.value !is HandwritingState.Error) {
            _state.value = HandwritingState.ModelRequired(backend.modelState.value)
        }
    }

    /** IME 窗口隐藏：清空笔迹/候选并作废在途结果（保留 worker 供同实例 onWindowShown 复用）。 */
    fun onWindowHidden() {
        if (closed) return
        cancelDebounce()
        buffer.clear()
        generation += 1L
        lastActivityAt = clock()
        invalidateRequests()
        _state.value = clearedState()
    }

    /** IME 窗口重新显示：重新探测插件可用性并刷新模型状态。 */
    fun onWindowShown() {
        if (closed) return
        val availability = updatePluginAvailability()
        if (applyUnavailableState(availability)) return
        if (isPluginErrorState()) {
            _state.value = HandwritingState.Idle
        }
        refreshModelState()
        if (!isSensitive) {
            val model = backend.modelState.value
            if (model != HandwritingModelState.READY && _state.value is HandwritingState.Idle) {
                _state.value = HandwritingState.ModelRequired(model)
            }
        }
    }

    /**
     * 画布尺寸变化（像素）：写入快照的 WritingArea 宽高。
     *
     * @param width 画布宽（像素）。
     * @param height 画布高（像素）。
     */
    fun onCanvasSizeChanged(width: Float, height: Float) {
        buffer.updateCanvasSize(width, height)
    }

    /**
     * 返回当前可绘制 stroke 列表（供 Canvas）。
     *
     * @return 只读 stroke 点列表。
     */
    fun renderingStrokes(): List<List<HandwritingInkPoint>> = buffer.renderingStrokes()

    /** 当前是否有笔迹。 */
    fun hasInk(): Boolean = buffer.hasInk

    /** 当前不可变笔迹快照（测试/调试用）。 */
    fun inkSnapshot(): HandwritingInk? = buffer.snapshot()

    /**
     * 销毁控制器：取消所有协程、清空状态并拒绝后续调用。不负责 `backend.close()`（由窗口释放）。
     */
    fun close() {
        if (closed) return
        closed = true
        cancelDebounce()
        downloadJob?.cancel()
        refreshJob?.cancel()
        modelJob.cancel()
        workerJob.cancel()
        requestQueue.close()
        buffer.clear()
        generation += 1L
        invalidateRequests()
        _state.value = HandwritingState.Idle
    }

    /** 安排抬手后的自动识别。 */
    private fun scheduleDebounce() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(pauseMs)
            debounceJob = null
            recognizeIfPossible()
        }
    }

    /** 取消当前 debounce 任务。 */
    private fun cancelDebounce() {
        debounceJob?.cancel()
        debounceJob = null
    }

    /** 检查模型/笔迹/隐私后把请求放入单飞队列。 */
    private fun recognizeIfPossible() {
        if (closed || isSensitive || isPluginUnavailable()) return
        if (!buffer.hasInk) {
            _state.value = HandwritingState.Idle
            return
        }
        val model = backend.modelState.value
        if (!HandwritingRecognitionPolicy.canRecognize(
                hasInk = true,
                sensitive = isSensitive,
                modelState = model,
            )
        ) {
            _state.value = HandwritingState.ModelRequired(model)
            return
        }
        val ink = buffer.snapshot() ?: return
        val requestId = ++requestCounter
        latestRequestId = requestId
        val requestGeneration = generation
        lastActivityAt = clock()
        _state.value = HandwritingState.Recognizing
        val result = requestQueue.trySend(RecognitionJob(requestId, ink, requestGeneration))
        if (result.isFailure) {
            _state.value = HandwritingState.Error(HandwritingError.DISPOSED)
        }
    }

    /**
     * 串行消费识别队列：每次只调用一次 `backend.recognize`；过期请求在调用后端前直接丢弃，
     * 过期结果在返回后丢弃。
     */
    private suspend fun workerLoop() {
        for (job in requestQueue) {
            if (!isCurrent(job)) continue
            val model = backend.modelState.value
            if (!HandwritingRecognitionPolicy.canRecognize(
                    hasInk = job.ink.strokes.isNotEmpty(),
                    sensitive = isSensitive,
                    modelState = model,
                )
            ) {
                if (!closed && !isSensitive && isCurrent(job) && model != HandwritingModelState.READY) {
                    _state.value = HandwritingState.ModelRequired(model)
                }
                continue
            }
            val result = try {
                backend.recognize(
                    HandwritingRecognitionRequest(
                        requestId = job.requestId,
                        ink = job.ink,
                        mode = mode,
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: HandwritingException) {
                if (isCurrent(job)) {
                    handleBackendError(e.error, recognition = true)
                }
                continue
            } catch (t: Throwable) {
                if (isCurrent(job)) {
                    _state.value = HandwritingState.Error(HandwritingError.RECOGNITION_FAILED)
                }
                continue
            }
            if (isCurrent(job)) {
                val candidates = result.filter { it.text.isNotBlank() }
                _state.value = if (candidates.isEmpty()) {
                    HandwritingState.Error(HandwritingError.RECOGNITION_FAILED)
                } else {
                    HandwritingState.Candidates(candidates)
                }
            }
        }
    }

    /** 请求是否仍是最新且与当前笔迹代次/隐私状态一致。 */
    private fun isCurrent(job: RecognitionJob): Boolean =
        !closed &&
            !isSensitive &&
            !isPluginUnavailable() &&
            job.requestId == latestRequestId &&
            job.generation == generation

    /** 使所有已排队/在途请求失效（递增代次与请求 id）。 */
    private fun invalidateRequests() {
        generation += 1L
        latestRequestId = ++requestCounter
    }

    /** 处理模型状态流变化：未就绪时给出 ModelRequired，就绪后恢复 Idle（保留笔迹）。 */
    private fun handleModelState(state: HandwritingModelState) {
        if (closed || isSensitive || isPluginUnavailable() || isPluginErrorState()) return
        val current = _state.value
        when {
            state == HandwritingModelState.READY -> {
                if (current is HandwritingState.ModelRequired ||
                    (current is HandwritingState.Error && current.error == HandwritingError.DOWNLOAD_FAILED)
                ) {
                    _state.value = HandwritingState.Idle
                }
            }
            current is HandwritingState.Idle -> {
                _state.value = HandwritingState.ModelRequired(state)
            }
            current is HandwritingState.ModelRequired -> {
                _state.value = HandwritingState.ModelRequired(state)
            }
            else -> Unit
        }
    }

    /** 发起一次模型状态刷新（忽略异常，保留后端当前 StateFlow 值）。 */
    private fun refreshModelState() {
        if (closed || isPluginUnavailable()) return
        refreshJob?.cancel()
        refreshJob = scope.launch {
            try {
                backend.refreshModelState(mode)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // 模型状态由 backend.modelState 暴露；刷新失败不覆盖现有状态/笔迹。
            }
        }
    }

    /** 重新探测插件可用性；异常按 UNKNOWN 处理，由后端错误兜底。 */
    private fun updatePluginAvailability(): HandwritingPluginAvailability {
        val next = try {
            pluginAvailability()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            HandwritingPluginAvailability.UNKNOWN
        }
        // UNKNOWN 不能覆盖后端已明确报告的 PLUGIN_UNAVAILABLE/UNSUPPORTED；等探测明确恢复。
        pluginState = if (next == HandwritingPluginAvailability.UNKNOWN && isPluginUnavailable()) {
            pluginState
        } else {
            next
        }
        return pluginState
    }

    /** 插件是否明确不可用（未安装或不兼容）。 */
    private fun isPluginUnavailable(): Boolean =
        pluginState == HandwritingPluginAvailability.MISSING ||
            pluginState == HandwritingPluginAvailability.INCOMPATIBLE

    /** 当前状态是否为插件不可用/不支持错误。 */
    private fun isPluginErrorState(): Boolean {
        val current = _state.value
        return current is HandwritingState.Error &&
            (current.error == HandwritingError.PLUGIN_UNAVAILABLE ||
                current.error == HandwritingError.UNSUPPORTED)
    }

    /** 清理/取消后应回到的状态：插件不可用时保留明确提示而不是吞成 Idle。 */
    private fun clearedState(): HandwritingState = when (pluginState) {
        HandwritingPluginAvailability.MISSING ->
            HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE)
        HandwritingPluginAvailability.INCOMPATIBLE ->
            HandwritingState.Error(HandwritingError.UNSUPPORTED)
        HandwritingPluginAvailability.AVAILABLE,
        HandwritingPluginAvailability.UNKNOWN -> HandwritingState.Idle
    }

    /** 将插件可用性探测结果映射为不可用状态；可用/未知返回 false。 */
    private fun applyUnavailableState(availability: HandwritingPluginAvailability): Boolean {
        val error = when (availability) {
            HandwritingPluginAvailability.MISSING -> HandwritingError.PLUGIN_UNAVAILABLE
            HandwritingPluginAvailability.INCOMPATIBLE -> HandwritingError.UNSUPPORTED
            HandwritingPluginAvailability.AVAILABLE,
            HandwritingPluginAvailability.UNKNOWN -> return false
        }
        cancelDebounce()
        buffer.clear()
        generation += 1L
        invalidateRequests()
        if (!isSensitive) {
            _state.value = HandwritingState.Error(error)
        }
        return true
    }

    /**
     * 将后端抛出的类型化错误映射为控制器状态（PLUGIN_UNAVAILABLE/UNSUPPORTED/DOWNLOAD_FAILED/
     * RECOGNITION_FAILED）；不记录笔迹/候选内容。
     */
    private fun handleBackendError(error: HandwritingError, recognition: Boolean) {
        if (closed || isSensitive) return
        when (error) {
            HandwritingError.PLUGIN_UNAVAILABLE -> {
                pluginState = HandwritingPluginAvailability.MISSING
                _state.value = HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE)
            }
            HandwritingError.UNSUPPORTED -> {
                pluginState = HandwritingPluginAvailability.INCOMPATIBLE
                _state.value = HandwritingState.Error(HandwritingError.UNSUPPORTED)
            }
            HandwritingError.GMS_UNAVAILABLE -> {
                _state.value = HandwritingState.Error(HandwritingError.GMS_UNAVAILABLE)
            }
            HandwritingError.DOWNLOAD_FAILED,
            HandwritingError.CANCELLED,
            HandwritingError.DISPOSED -> {
                _state.value = HandwritingState.Error(
                    if (recognition) HandwritingError.RECOGNITION_FAILED
                    else HandwritingError.DOWNLOAD_FAILED
                )
            }
            HandwritingError.RECOGNITION_FAILED -> {
                _state.value = HandwritingState.Error(HandwritingError.RECOGNITION_FAILED)
            }
        }
    }

    /**
     * 单次识别任务快照。
     *
     * @property requestId 请求 id（用于丢弃迟到结果）。
     * @property ink 不可变笔迹快照。
     * @property generation 入队时的笔迹代次。
     */
    private data class RecognitionJob(
        val requestId: Long,
        val ink: HandwritingInk,
        val generation: Long,
    )
}
