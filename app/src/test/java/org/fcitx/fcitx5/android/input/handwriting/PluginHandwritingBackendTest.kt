/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInk
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest
import org.fcitx.fcitx5.android.common.handwriting.HandwritingStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure JVM tests for [PluginHandwritingBackend] using a fake provider gateway:
 * state mapping, no-plugin/incompatible mapping, download progress, candidate
 * mapping, cancellation and close semantics.
 */
class PluginHandwritingBackendTest {

    private val mode = HandwritingMode.CHINESE_SIMPLIFIED

    private fun ink() = HandwritingInk(
        strokes = listOf(
            HandwritingStroke(listOf(HandwritingInkPoint(1f, 2f, 0L)))
        ),
        width = 100f,
        height = 50f,
    )

    private fun request(id: Int) = HandwritingRecognitionRequest(id.toLong(), ink(), mode)

    private suspend fun assertHandwritingError(block: suspend () -> Unit): HandwritingException {
        try {
            block()
        } catch (e: HandwritingException) {
            return e
        }
        fail("Expected HandwritingException")
        throw AssertionError("unreachable")
    }

    @Test
    fun `refresh updates state from gateway`() = runBlocking {
        val gateway = FakeGateway()
        val backend = PluginHandwritingBackend(gateway)

        gateway.modelStateResult = HandwritingModelState.READY
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.READY, backend.modelState.value)

        gateway.modelStateResult = HandwritingModelState.GMS_UNAVAILABLE
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.GMS_UNAVAILABLE, backend.modelState.value)

        backend.close()
    }

    @Test
    fun `refresh maps missing plugin and unsupported to unsupported without throwing`() = runBlocking {
        val gateway = FakeGateway()
        val backend = PluginHandwritingBackend(gateway)

        gateway.modelStateFailure = HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE)
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)

        gateway.modelStateFailure = HandwritingException(HandwritingError.UNSUPPORTED)
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)

        gateway.modelStateFailure = IllegalStateException("unexpected")
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.FAILED, backend.modelState.value)

        backend.close()
    }

    @Test
    fun `download mirrors progress and returns on ready`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val gateway = FakeGateway()
        gateway.downloadProgress = listOf(HandwritingModelState.DOWNLOADING)
        gateway.downloadGate = gate
        gateway.downloadResult = HandwritingModelState.READY
        val backend = PluginHandwritingBackend(gateway)

        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            backend.downloadModel(mode, wifiOnly = true)
        }
        assertEquals(HandwritingModelState.DOWNLOADING, backend.modelState.value)
        assertEquals(listOf(mode to true), gateway.downloadCalls)

        gate.complete(Unit)
        job.join()
        assertEquals(HandwritingModelState.READY, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `download maps missing plugin to plugin unavailable and unsupported state`() = runBlocking {
        val gateway = FakeGateway().apply {
            downloadFailure = HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE)
        }
        val backend = PluginHandwritingBackend(gateway)

        val failure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }

        assertEquals(HandwritingError.PLUGIN_UNAVAILABLE, failure.error)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `download failure maps to failed state and download failed`() = runBlocking {
        val gateway = FakeGateway().apply {
            downloadFailure = IllegalStateException("provider died")
        }
        val backend = PluginHandwritingBackend(gateway)

        val failure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }

        assertEquals(HandwritingError.DOWNLOAD_FAILED, failure.error)
        assertEquals(HandwritingModelState.FAILED, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `download terminal gms unavailable keeps state and throws gms unavailable`() = runBlocking {
        val gateway = FakeGateway().apply {
            downloadResult = HandwritingModelState.GMS_UNAVAILABLE
        }
        val backend = PluginHandwritingBackend(gateway)

        val failure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }

        assertEquals(HandwritingError.GMS_UNAVAILABLE, failure.error)
        assertEquals(HandwritingModelState.GMS_UNAVAILABLE, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `download terminal unsupported maps to unsupported error`() = runBlocking {
        val gateway = FakeGateway().apply {
            downloadResult = HandwritingModelState.UNSUPPORTED
        }
        val backend = PluginHandwritingBackend(gateway)

        val failure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }

        assertEquals(HandwritingError.UNSUPPORTED, failure.error)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `recognize forwards request and maps raw candidates`() = runBlocking {
        val gateway = FakeGateway().apply {
            recognizeResult = listOf("你好", "  ", "你好", "世界")
        }
        val backend = PluginHandwritingBackend(gateway)
        val request = request(11)

        val candidates = backend.recognize(request)

        assertEquals(listOf("你好", "世界"), candidates.map { it.text })
        assertSame(request, gateway.lastRecognizeRequests.single())
        backend.close()
    }

    @Test
    fun `recognize maps missing plugin and unsupported`() = runBlocking {
        val gateway = FakeGateway().apply {
            recognizeFailure = HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE)
        }
        val backend = PluginHandwritingBackend(gateway)

        val missing = assertHandwritingError { backend.recognize(request(1)) }
        assertEquals(HandwritingError.PLUGIN_UNAVAILABLE, missing.error)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)

        gateway.recognizeFailure = HandwritingException(HandwritingError.UNSUPPORTED)
        val unsupported = assertHandwritingError { backend.recognize(request(2)) }
        assertEquals(HandwritingError.UNSUPPORTED, unsupported.error)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `recognize keeps model state for recognition failures`() = runBlocking {
        val gateway = FakeGateway().apply {
            modelStateResult = HandwritingModelState.READY
            recognizeFailure = HandwritingException(HandwritingError.RECOGNITION_FAILED)
        }
        val backend = PluginHandwritingBackend(gateway)
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.READY, backend.modelState.value)

        val failure = assertHandwritingError { backend.recognize(request(1)) }

        assertEquals(HandwritingError.RECOGNITION_FAILED, failure.error)
        assertEquals(HandwritingModelState.READY, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `recognize cancellation asks gateway to cancel wait`() = runBlocking {
        val gateway = FakeGateway()
        gateway.recognizeGate = CompletableDeferred()
        val backend = PluginHandwritingBackend(gateway)
        val outcome = CompletableDeferred<Result<List<HandwritingCandidate>>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome.complete(runCatching { backend.recognize(request(21)) })
        }

        job.cancel()
        job.join()

        assertEquals(listOf(21L), gateway.cancelWaitCalls)
        assertTrue(outcome.await().exceptionOrNull() is CancellationException)
        backend.close()
    }

    @Test
    fun `close disposes gateway once and rejects new work`() = runBlocking {
        val gateway = FakeGateway().apply {
            closeFailure = IllegalStateException("close failed")
        }
        val backend = PluginHandwritingBackend(gateway)

        backend.close()
        assertEquals(1, gateway.closeCalls)
        backend.close()
        assertEquals(1, gateway.closeCalls)

        val recognizeFailure = assertHandwritingError { backend.recognize(request(1)) }
        assertEquals(HandwritingError.DISPOSED, recognizeFailure.error)
        val downloadFailure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }
        assertEquals(HandwritingError.DISPOSED, downloadFailure.error)

        gateway.modelStateResult = HandwritingModelState.READY
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.NOT_DOWNLOADED, backend.modelState.value)
    }

    private class FakeGateway : HandwritingProviderGateway {
        var modelStateResult: HandwritingModelState = HandwritingModelState.NOT_DOWNLOADED
        var modelStateFailure: Throwable? = null
        var downloadResult: HandwritingModelState = HandwritingModelState.READY
        var downloadFailure: Throwable? = null
        var downloadProgress: List<HandwritingModelState> = emptyList()
        var recognizeResult: List<String> = listOf("默认候选")
        var recognizeFailure: Throwable? = null
        var recognizeGate: CompletableDeferred<Unit>? = null
        var downloadGate: CompletableDeferred<Unit>? = null
        var closeFailure: Throwable? = null
        val lastRecognizeRequests = mutableListOf<HandwritingRecognitionRequest>()
        val cancelWaitCalls = mutableListOf<Long>()
        val downloadCalls = mutableListOf<Pair<HandwritingMode, Boolean>>()
        var closeCalls: Int = 0

        override suspend fun getModelState(mode: HandwritingMode): HandwritingModelState {
            modelStateFailure?.let { throw it }
            return modelStateResult
        }

        override suspend fun downloadModel(
            mode: HandwritingMode,
            wifiOnly: Boolean,
            onState: (HandwritingModelState) -> Unit,
        ): HandwritingModelState {
            downloadCalls.add(mode to wifiOnly)
            downloadProgress.forEach(onState)
            downloadGate?.await()
            downloadFailure?.let { throw it }
            return downloadResult
        }

        override suspend fun recognize(request: HandwritingRecognitionRequest): List<String> {
            lastRecognizeRequests.add(request)
            recognizeGate?.await()
            recognizeFailure?.let { throw it }
            return recognizeResult
        }

        override fun cancelWait(requestId: Long) {
            cancelWaitCalls.add(requestId)
        }

        override fun close() {
            closeCalls++
            closeFailure?.let { throw it }
        }
    }
}
