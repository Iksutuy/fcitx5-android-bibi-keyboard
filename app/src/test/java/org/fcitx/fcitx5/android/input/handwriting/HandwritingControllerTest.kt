/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.text.InputType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.fcitx.fcitx5.android.common.handwriting.HandwritingBackend
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.input.phrase.PhraseEditorKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手写 Controller 的纯 JVM 行为测试（`runTest` + fake backend，不依赖 Android UI/ML Kit）。
 *
 * 覆盖：不落笔不识别、抬手 debounce 边界、多字多 stroke 合并一个请求、显式识别、连续书写取消旧
 * 等待、单飞串行（同一时刻最多一个真实 recognize）、新请求排队/旧请求结果丢弃、迟到结果丢弃、
 * 候选提交成功/失败、错误保留笔迹、撤销/清空/隐藏/销毁、敏感字段清理、模型未下载/下载/失败/重试。
 *
 * 测试作用域说明：Controller 的 modelJob/workerJob/refreshJob/下载任务都在注入 scope 上运行。
 * 不能直接传 `TestScope.backgroundScope`：它带 `BackgroundWork` 标记，`advanceUntilIdle()` 在只剩
 * backgroundScope 协程时会停止推进，导致 debounce/worker/刷新/下载任务全部不执行；这里用共享同一
 * `testScheduler` 且不带 `BackgroundWork` 的前台 scope（Job 挂在 backgroundScope 下，测试结束自动取消）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HandwritingControllerTest {

    private fun passwordKey(): PhraseEditorKey = PhraseEditorKey.from(
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        fieldId = 1,
        imeOptions = 0,
        hintText = null,
    )

    private fun plainKey(): PhraseEditorKey = PhraseEditorKey.from(
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
        fieldId = 1,
        imeOptions = 0,
        hintText = null,
    )

    /**
     * 创建共享测试 virtual time 的前台 [CoroutineScope]：不带 BackgroundWork 标记，
     * `advanceUntilIdle()` 会正常推进 Controller 的 debounce/worker/model/refresh/download 任务；
     * Job 作为 `backgroundScope` 的子 Job，测试结束时随 backgroundScope 一起取消。
     */
    private fun controllerTestScope(scope: TestScope): CoroutineScope {
        val parentJob = scope.backgroundScope.coroutineContext[Job]
        return CoroutineScope(
            SupervisorJob(parentJob) + StandardTestDispatcher(scope.testScheduler),
        )
    }

    private fun newController(
        scope: TestScope,
        backend: HandwritingBackend,
        pauseMs: Long = 600L,
        commit: (String) -> Boolean = { false },
        pluginAvailability: () -> HandwritingPluginAvailability = {
            HandwritingPluginAvailability.UNKNOWN
        },
    ): HandwritingController = HandwritingController(
        scope = controllerTestScope(scope),
        backend = backend,
        mode = HandwritingMode.ChineseSimplified,
        pauseMs = pauseMs,
        clock = { 0L },
        commit = commit,
        pluginAvailability = pluginAvailability,
    )

    private fun HandwritingController.drawStroke(
        x: Float = 0f,
        y: Float = 0f,
        t: Long = 0L,
        dx: Float = 10f,
        dt: Long = 20L,
    ) {
        onStrokeStart(x, y, t)
        onStrokeMove(x + dx, y, t + dt)
        onStrokeEnd()
    }

    @Test
    fun `no ink recognizeNow does not call backend`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.recognizeNow()
        advanceUntilIdle()

        assertTrue(backend.requests.isEmpty())
        assertEquals(HandwritingState.Idle, controller.state.value)
    }

    @Test
    fun `stroke end debounces then recognizes once`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke()

        advanceTimeBy(599L)
        runCurrent()
        assertTrue(backend.requests.isEmpty())
        assertEquals(HandwritingState.Drawing, controller.state.value)

        advanceTimeBy(1L)
        advanceUntilIdle()
        assertEquals(1, backend.requests.size)
        assertEquals(HandwritingState.Candidates(listOf(HandwritingCandidate("好"))), controller.state.value)
    }

    @Test
    fun `multiple strokes and characters form one ink request`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke(0f, 0f, 0L)
        controller.drawStroke(40f, 0f, 100L)
        advanceTimeBy(600L)
        advanceUntilIdle()

        assertEquals(1, backend.requests.size)
        val request = backend.requests.single()
        assertEquals(2, request.ink.strokes.size)
        assertEquals(HandwritingMode.ChineseSimplified, request.mode)
        assertTrue(request.requestId > 0L)
    }

    @Test
    fun `recognizeNow cancels debounce and runs immediately`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke()
        controller.recognizeNow()
        advanceUntilIdle()
        assertEquals(1, backend.requests.size)

        advanceTimeBy(600L)
        advanceUntilIdle()
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `continuous writing cancels previous debounce and merges strokes`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke(0f, 0f, 0L)
        advanceTimeBy(300L)
        controller.onStrokeStart(40f, 0f, 400L)
        advanceTimeBy(400L)
        runCurrent()
        assertTrue(backend.requests.isEmpty())

        controller.onStrokeMove(50f, 0f, 420L)
        controller.onStrokeEnd()
        advanceTimeBy(600L)
        advanceUntilIdle()

        assertEquals(1, backend.requests.size)
        assertEquals(2, backend.requests.single().ink.strokes.size)
    }

    @Test
    fun `in flight recognition serializes and drops stale result then runs newest`() = runTest {
        val backend = FakeHandwritingBackend()
        val firstGate = CompletableDeferred<List<HandwritingCandidate>>()
        var calls = 0
        backend.recognizeHandler = {
            if (calls++ == 0) {
                firstGate.await()
            } else {
                listOf(HandwritingCandidate("二"))
            }
        }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke(0f, 0f, 0L)
        controller.recognizeNow()
        runCurrent()
        assertEquals(1, backend.requests.size)
        assertEquals(HandwritingState.Recognizing, controller.state.value)

        // 旧请求未完成时继续书写并立即识别：新请求排队，不并发调用后端
        controller.drawStroke(60f, 0f, 1000L)
        controller.recognizeNow()
        runCurrent()
        assertEquals(1, backend.requests.size)
        assertEquals(1, backend.maxConcurrentRecognize)

        firstGate.complete(listOf(HandwritingCandidate("旧")))
        advanceUntilIdle()

        assertEquals(2, backend.requests.size)
        assertEquals(1, backend.maxConcurrentRecognize)
        assertEquals(
            HandwritingState.Candidates(listOf(HandwritingCandidate("二"))),
            controller.state.value,
        )
    }

    @Test
    fun `late result after clear is discarded`() = runTest {
        val backend = FakeHandwritingBackend()
        val gate = CompletableDeferred<List<HandwritingCandidate>>()
        backend.recognizeHandler = { gate.await() }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke()
        controller.recognizeNow()
        runCurrent()
        assertEquals(1, backend.requests.size)

        controller.onClear()
        assertEquals(HandwritingState.Idle, controller.state.value)
        gate.complete(listOf(HandwritingCandidate("迟到")))
        advanceUntilIdle()

        assertEquals(HandwritingState.Idle, controller.state.value)
        assertFalse(controller.hasInk())
    }

    @Test
    fun `recognition failure retains ink and allows retry`() = runTest {
        val backend = FakeHandwritingBackend()
        backend.recognizeHandler = { throw IllegalStateException("boom") }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke()
        controller.recognizeNow()
        advanceUntilIdle()

        assertEquals(
            HandwritingState.Error(HandwritingError.RECOGNITION_FAILED),
            controller.state.value,
        )
        assertTrue(controller.hasInk())
        assertTrue(controller.renderingStrokes().isNotEmpty())

        backend.recognizeHandler = { listOf(HandwritingCandidate("好")) }
        controller.recognizeNow()
        advanceUntilIdle()
        assertEquals(
            HandwritingState.Candidates(listOf(HandwritingCandidate("好"))),
            controller.state.value,
        )
    }

    @Test
    fun `undo removes last stroke and clear removes all ink`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke(0f, 0f, 0L)
        controller.drawStroke(40f, 0f, 100L)
        assertEquals(2, controller.renderingStrokes().size)

        controller.onUndo()
        assertEquals(1, controller.renderingStrokes().size)
        assertEquals(HandwritingState.Idle, controller.state.value)
        controller.onUndo()
        assertTrue(controller.renderingStrokes().isEmpty())
        controller.onUndo()
        assertTrue(controller.renderingStrokes().isEmpty())

        controller.drawStroke()
        controller.onClear()
        assertFalse(controller.hasInk())
        advanceTimeBy(600L)
        advanceUntilIdle()
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `window hidden clears ink and drops late result`() = runTest {
        val backend = FakeHandwritingBackend()
        val gate = CompletableDeferred<List<HandwritingCandidate>>()
        backend.recognizeHandler = { gate.await() }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke()
        controller.recognizeNow()
        runCurrent()
        controller.onWindowHidden()
        assertEquals(HandwritingState.Idle, controller.state.value)
        assertFalse(controller.hasInk())

        gate.complete(listOf(HandwritingCandidate("迟到")))
        advanceUntilIdle()
        assertEquals(HandwritingState.Idle, controller.state.value)
        assertFalse(controller.hasInk())

        val refreshBefore = backend.refreshModes.size
        controller.onWindowShown()
        advanceUntilIdle()
        assertTrue(backend.refreshModes.size >= refreshBefore)
    }

    @Test
    fun `close cancels jobs and ignores further calls`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()
        controller.drawStroke()
        controller.close()
        controller.recognizeNow()
        advanceTimeBy(600L)
        advanceUntilIdle()

        assertTrue(backend.requests.isEmpty())
        assertEquals(HandwritingState.Idle, controller.state.value)
        assertFalse(controller.hasInk())
    }

    @Test
    fun `sensitive editor info clears ink and rejects strokes`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke()
        assertTrue(controller.hasInk())
        controller.onEditorInfoChanged(passwordKey(), CapabilityFlags.DefaultFlags)
        advanceUntilIdle()

        assertTrue(controller.isSensitive)
        assertFalse(controller.hasInk())
        assertEquals(HandwritingState.Idle, controller.state.value)

        controller.drawStroke()
        controller.recognizeNow()
        advanceTimeBy(600L)
        advanceUntilIdle()
        assertFalse(controller.hasInk())
        assertTrue(backend.requests.isEmpty())

        // 旧 flags（Password）同样拒绝，即使 EditorInfo 字段本身是普通文本
        controller.onEditorInfoChanged(plainKey(), CapabilityFlags(CapabilityFlag.Password))
        assertTrue(controller.isSensitive)

        // 回到非敏感字段后可继续书写
        controller.onEditorInfoChanged(plainKey(), CapabilityFlags.DefaultFlags)
        assertFalse(controller.isSensitive)
        controller.drawStroke()
        assertTrue(controller.hasInk())
    }

    @Test
    fun `model not ready blocks recognizer and reports required state`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        val controller = newController(this, backend)
        advanceUntilIdle()
        assertEquals(
            HandwritingState.ModelRequired(HandwritingModelState.NOT_DOWNLOADED),
            controller.state.value,
        )

        controller.drawStroke()
        advanceTimeBy(600L)
        advanceUntilIdle()
        assertTrue(backend.requests.isEmpty())
        assertEquals(
            HandwritingState.ModelRequired(HandwritingModelState.NOT_DOWNLOADED),
            controller.state.value,
        )
        assertTrue(controller.hasInk())

        controller.onModelRequested(wifiOnly = true)
        advanceUntilIdle()
        assertEquals(1, backend.downloads.size)
        assertEquals(HandwritingMode.ChineseSimplified to true, backend.downloads.single())

        backend.setModelState(HandwritingModelState.READY)
        advanceUntilIdle()
        assertEquals(HandwritingState.Idle, controller.state.value)
        controller.recognizeNow()
        advanceUntilIdle()
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `download failure maps to error and retry downloads again`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        backend.downloadHandler = { _, _ -> throw IllegalStateException("network") }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.onModelRequested(wifiOnly = false)
        advanceUntilIdle()
        assertEquals(
            HandwritingState.Error(HandwritingError.DOWNLOAD_FAILED),
            controller.state.value,
        )
        assertEquals(1, backend.downloads.size)
        assertEquals(HandwritingMode.ChineseSimplified to false, backend.downloads.single())

        backend.downloadHandler = { _, _ -> Unit }
        controller.onModelRetry(wifiOnly = true)
        advanceUntilIdle()
        assertEquals(2, backend.downloads.size)
        assertEquals(HandwritingMode.ChineseSimplified to true, backend.downloads[1])

        backend.setModelState(HandwritingModelState.READY)
        advanceUntilIdle()
        assertEquals(HandwritingState.Idle, controller.state.value)
    }

    @Test
    fun `unsupported model retries by refreshing state`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.UNSUPPORTED)
        val controller = newController(this, backend)
        advanceUntilIdle()
        val refreshesBefore = backend.refreshModes.size

        controller.onModelRetry(wifiOnly = true)
        advanceUntilIdle()

        assertTrue(backend.downloads.isEmpty())
        assertEquals(refreshesBefore + 1, backend.refreshModes.size)
        assertEquals(
            HandwritingState.ModelRequired(HandwritingModelState.UNSUPPORTED),
            controller.state.value,
        )
    }

    @Test
    fun `candidate selection commits then clears ink`() = runTest {
        val backend = FakeHandwritingBackend()
        val committed = mutableListOf<String>()
        var accept = true
        val controller = newController(this, backend, commit = { text ->
            committed += text
            accept
        })
        advanceUntilIdle()

        controller.drawStroke()
        controller.recognizeNow()
        advanceUntilIdle()
        assertEquals(
            HandwritingState.Candidates(listOf(HandwritingCandidate("好"))),
            controller.state.value,
        )

        assertTrue(controller.onCandidateSelected(HandwritingCandidate("好")))
        assertEquals(listOf("好"), committed)
        assertEquals(HandwritingState.Idle, controller.state.value)
        assertFalse(controller.hasInk())
        // 不在候选列表中或状态不对时拒绝
        assertFalse(controller.onCandidateSelected(HandwritingCandidate("好")))
    }

    @Test
    fun `failed commit keeps candidates and ink`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend, commit = { false })
        advanceUntilIdle()

        controller.drawStroke()
        controller.recognizeNow()
        advanceUntilIdle()
        val before = controller.state.value
        assertTrue(before is HandwritingState.Candidates)

        assertFalse(controller.onCandidateSelected(HandwritingCandidate("好")))
        assertEquals(before, controller.state.value)
        assertTrue(controller.hasInk())
    }

    @Test
    fun `cancel gesture discards active stroke and does not recognize`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke(0f, 0f, 0L)
        controller.onStrokeStart(40f, 0f, 1000L)
        controller.onStrokeMove(50f, 0f, 1020L)
        controller.onStrokeCancel()
        advanceTimeBy(600L)
        advanceUntilIdle()

        assertEquals(1, controller.renderingStrokes().size)
        assertEquals(HandwritingState.Idle, controller.state.value)
        assertTrue(backend.requests.isEmpty())
    }

    @Test
    fun `back clears ink and cancels pending recognition`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend)
        advanceUntilIdle()
        controller.drawStroke()
        controller.onBack()
        advanceTimeBy(600L)
        advanceUntilIdle()
        assertFalse(controller.hasInk())
        assertTrue(backend.requests.isEmpty())
        assertEquals(HandwritingState.Idle, controller.state.value)
    }

    @Test
    fun `custom pause configures debounce window`() = runTest {
        val backend = FakeHandwritingBackend()
        val controller = newController(this, backend, pauseMs = 300L)
        advanceUntilIdle()
        controller.drawStroke()
        advanceTimeBy(299L)
        runCurrent()
        assertTrue(backend.requests.isEmpty())
        advanceTimeBy(1L)
        advanceUntilIdle()
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `missing plugin shows plugin unavailable without calling backend and blocks retries`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        val controller = newController(
            this,
            backend,
            pluginAvailability = { HandwritingPluginAvailability.MISSING },
        )
        advanceUntilIdle()

        assertEquals(
            HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE),
            controller.state.value,
        )
        assertTrue(backend.refreshModes.isEmpty())
        controller.drawStroke()
        assertFalse(controller.hasInk())
        controller.onModelRequested(wifiOnly = false)
        controller.onModelRetry(wifiOnly = false)
        controller.onModelAction(wifiOnly = false)
        advanceUntilIdle()
        assertTrue(backend.downloads.isEmpty())
        assertTrue(backend.requests.isEmpty())
        assertEquals(
            HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE),
            controller.state.value,
        )
    }

    @Test
    fun `incompatible plugin maps to unsupported and blocks downloads`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        val controller = newController(
            this,
            backend,
            pluginAvailability = { HandwritingPluginAvailability.INCOMPATIBLE },
        )
        advanceUntilIdle()

        assertEquals(
            HandwritingState.Error(HandwritingError.UNSUPPORTED),
            controller.state.value,
        )
        assertTrue(backend.refreshModes.isEmpty())
        controller.onModelRequested(wifiOnly = false)
        advanceUntilIdle()
        assertTrue(backend.downloads.isEmpty())
    }

    @Test
    fun `plugin unavailable download exception maps to plugin error and disables retry loop`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        backend.downloadHandler = { _, _ ->
            throw HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE)
        }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.onModelRequested(wifiOnly = false)
        advanceUntilIdle()
        assertEquals(1, backend.downloads.size)
        assertEquals(
            HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE),
            controller.state.value,
        )

        controller.onModelRetry(wifiOnly = false)
        controller.onModelRequested(wifiOnly = false)
        advanceUntilIdle()
        assertEquals(1, backend.downloads.size)
        assertEquals(
            HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE),
            controller.state.value,
        )
    }

    @Test
    fun `unsupported download exception maps to unsupported without retry`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        backend.downloadHandler = { _, _ ->
            throw HandwritingException(HandwritingError.UNSUPPORTED)
        }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.onModelRequested(wifiOnly = false)
        advanceUntilIdle()
        assertEquals(
            HandwritingState.Error(HandwritingError.UNSUPPORTED),
            controller.state.value,
        )
        controller.onModelRetry(wifiOnly = false)
        advanceUntilIdle()
        assertEquals(1, backend.downloads.size)
    }

    @Test
    fun `plugin unavailable recognition exception retains ink and reports plugin error`() = runTest {
        val backend = FakeHandwritingBackend()
        backend.recognizeHandler = {
            throw HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE)
        }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.drawStroke()
        controller.recognizeNow()
        advanceUntilIdle()

        assertEquals(1, backend.requests.size)
        assertEquals(
            HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE),
            controller.state.value,
        )
        assertTrue(controller.hasInk())
    }

    @Test
    fun `gms unavailable download failure returns to gms state without retry loop`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        backend.downloadHandler = { _, _ ->
            backend.setModelState(HandwritingModelState.GMS_UNAVAILABLE)
            throw HandwritingException(HandwritingError.DOWNLOAD_FAILED)
        }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.onModelRequested(wifiOnly = true)
        advanceUntilIdle()
        assertEquals(1, backend.downloads.size)
        assertEquals(
            HandwritingState.ModelRequired(HandwritingModelState.GMS_UNAVAILABLE),
            controller.state.value,
        )
    }

    @Test
    fun `cancelling download resets waiting state and allows retry`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.NOT_DOWNLOADED)
        val gate = CompletableDeferred<Unit>()
        backend.downloadHandler = { _, _ ->
            backend.setModelState(HandwritingModelState.DOWNLOADING)
            gate.await()
        }
        val controller = newController(this, backend)
        advanceUntilIdle()

        controller.onModelRequested(wifiOnly = true)
        runCurrent()
        assertEquals(
            HandwritingState.ModelRequired(HandwritingModelState.DOWNLOADING),
            controller.state.value,
        )

        controller.onModelCancel()
        advanceUntilIdle()
        assertEquals(1, backend.downloads.size)
        assertEquals(
            HandwritingState.ModelRequired(HandwritingModelState.NOT_DOWNLOADED),
            controller.state.value,
        )

        backend.downloadHandler = { _, _ -> backend.setModelState(HandwritingModelState.READY) }
        controller.onModelRequested(wifiOnly = true)
        advanceUntilIdle()
        assertEquals(2, backend.downloads.size)
        assertEquals(HandwritingState.Idle, controller.state.value)
    }

    @Test
    fun `plugin becomes available on window show recovers from plugin error`() = runTest {
        val backend = FakeHandwritingBackend(HandwritingModelState.READY)
        var availability = HandwritingPluginAvailability.MISSING
        val controller = newController(
            this,
            backend,
            pluginAvailability = { availability },
        )
        advanceUntilIdle()
        assertEquals(
            HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE),
            controller.state.value,
        )

        availability = HandwritingPluginAvailability.AVAILABLE
        controller.onWindowShown()
        advanceUntilIdle()
        assertEquals(HandwritingState.Idle, controller.state.value)
        assertTrue(backend.refreshModes.isNotEmpty())
    }
}

/**
 * 测试用 fake 手写后端（纯 JVM）：记录请求/下载/刷新调用，支持挂起/抛错以测试串行与迟到结果。
 *
 * @param initialState 初始模型状态。
 */
private class FakeHandwritingBackend(
    initialState: HandwritingModelState = HandwritingModelState.READY,
) : HandwritingBackend {
    private val _modelState = MutableStateFlow(initialState)
    override val modelState: StateFlow<HandwritingModelState> = _modelState.asStateFlow()

    /** refreshModelState 调用记录。 */
    val refreshModes = mutableListOf<HandwritingMode>()

    /** downloadModel 调用记录（mode + wifiOnly）。 */
    val downloads = mutableListOf<Pair<HandwritingMode, Boolean>>()

    /** recognize 请求记录。 */
    val requests = mutableListOf<HandwritingRecognitionRequest>()

    /** 当前在途 recognize 数。 */
    var activeRecognize = 0

    /** 观测到的最大并发 recognize 数。 */
    var maxConcurrentRecognize = 0

    /** close 是否被调用。 */
    var closed = false

    /** refresh 行为。 */
    var refreshHandler: suspend (HandwritingMode) -> Unit = { _ -> }

    /** download 行为。 */
    var downloadHandler: suspend (HandwritingMode, Boolean) -> Unit = { _, _ -> }

    /** recognize 行为。 */
    var recognizeHandler: suspend (HandwritingRecognitionRequest) -> List<HandwritingCandidate> = {
        listOf(HandwritingCandidate("好"))
    }

    /** 更新模型状态并触发 StateFlow。 */
    fun setModelState(state: HandwritingModelState) {
        _modelState.value = state
    }

    override suspend fun refreshModelState(mode: HandwritingMode) {
        refreshModes += mode
        refreshHandler(mode)
    }

    override suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean) {
        downloads += mode to wifiOnly
        try {
            downloadHandler(mode, wifiOnly)
        } catch (ce: CancellationException) {
            if (_modelState.value == HandwritingModelState.DOWNLOADING) {
                _modelState.value = HandwritingModelState.NOT_DOWNLOADED
            }
            throw ce
        }
    }

    override suspend fun recognize(request: HandwritingRecognitionRequest): List<HandwritingCandidate> {
        activeRecognize += 1
        maxConcurrentRecognize = maxOf(maxConcurrentRecognize, activeRecognize)
        requests += request
        return try {
            recognizeHandler(request)
        } finally {
            activeRecognize -= 1
        }
    }

    override fun close() {
        closed = true
    }
}
