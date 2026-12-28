/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.handwriting.mlkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInk
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest
import org.fcitx.fcitx5.android.common.handwriting.HandwritingStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure JVM tests for [MlKitHandwritingBackend]: GMS/model state mapping,
 * download progress/cancellation, serial queue, stale request dropping,
 * cancellation and close semantics, using a fake ML Kit engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MlKitHandwritingBackendTest {

    private val mode = HandwritingMode.CHINESE_SIMPLIFIED

    private fun ink() = HandwritingInk(
        strokes = listOf(
            HandwritingStroke(
                listOf(
                    HandwritingInkPoint(1f, 2f, 0L),
                    HandwritingInkPoint(3f, 4f, 10L),
                )
            )
        ),
        width = 100f,
        height = 50f,
    )

    private fun request(id: Int) = HandwritingRecognitionRequest(id.toLong(), ink(), mode)

    private fun newBackend(engine: FakeEngine, scheduler: TestCoroutineScheduler) =
        MlKitHandwritingBackend(engine, StandardTestDispatcher(scheduler))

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
    fun `refresh maps ready not downloaded unsupported gms and query failure`() = runTest {
        val engine = FakeEngine()
        val backend = newBackend(engine, testScheduler)

        engine.modelDownloaded = true
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.READY, backend.modelState.value)

        engine.modelDownloaded = false
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.NOT_DOWNLOADED, backend.modelState.value)

        engine.gmsAvailable = false
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.GMS_UNAVAILABLE, backend.modelState.value)

        engine.gmsAvailable = true
        engine.modeSupported = false
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)

        engine.modeSupported = true
        engine.queryFailure = IllegalStateException("query failed")
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.FAILED, backend.modelState.value)

        backend.close()
        assertEquals(1, engine.closeCalls)
    }

    @Test
    fun `download forwards wifiOnly and transitions downloading to ready`() = runTest {
        val engine = FakeEngine()
        val gate = CompletableDeferred<Unit>()
        engine.downloadGates.addLast(gate)
        val backend = newBackend(engine, testScheduler)

        val job = async { backend.downloadModel(mode, wifiOnly = true) }
        advanceUntilIdle()
        assertEquals(HandwritingModelState.DOWNLOADING, backend.modelState.value)
        assertEquals(listOf(mode to true), engine.downloadRequests)

        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.DOWNLOADING, backend.modelState.value)

        gate.complete(Unit)
        advanceUntilIdle()
        job.await()
        assertEquals(HandwritingModelState.READY, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `download returns immediately when model is already downloaded`() = runTest {
        val engine = FakeEngine().apply { modelDownloaded = true }
        val backend = newBackend(engine, testScheduler)

        backend.downloadModel(mode, wifiOnly = false)

        assertEquals(HandwritingModelState.READY, backend.modelState.value)
        assertTrue(engine.downloadRequests.isEmpty())
        backend.close()
    }

    @Test
    fun `download with unavailable gms reports state and throws gms unavailable`() = runTest {
        val engine = FakeEngine().apply { gmsAvailable = false }
        val backend = newBackend(engine, testScheduler)

        val failure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = true) }

        assertEquals(HandwritingError.GMS_UNAVAILABLE, failure.error)
        assertEquals(HandwritingModelState.GMS_UNAVAILABLE, backend.modelState.value)
        assertTrue(engine.downloadRequests.isEmpty())
        backend.close()
    }

    @Test
    fun `download for unsupported mode reports unsupported`() = runTest {
        val engine = FakeEngine().apply { modeSupported = false }
        val backend = newBackend(engine, testScheduler)

        val failure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }

        assertEquals(HandwritingError.UNSUPPORTED, failure.error)
        assertEquals(HandwritingModelState.UNSUPPORTED, backend.modelState.value)
        assertTrue(engine.downloadRequests.isEmpty())
        backend.close()
    }

    @Test
    fun `download failure reports failed state and download failed error`() = runTest {
        val engine = FakeEngine().apply { downloadFailure = IllegalStateException("network") }
        val backend = newBackend(engine, testScheduler)

        val failure = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }

        assertEquals(HandwritingError.DOWNLOAD_FAILED, failure.error)
        assertEquals(HandwritingModelState.FAILED, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `close fails in-flight download with disposed and closes engine once`() = runTest {
        val engine = FakeEngine()
        val gate = CompletableDeferred<Unit>()
        engine.downloadGates.addLast(gate)
        val backend = newBackend(engine, testScheduler)

        val job = async { runCatching { backend.downloadModel(mode, wifiOnly = false) } }
        advanceUntilIdle()
        assertEquals(HandwritingModelState.DOWNLOADING, backend.modelState.value)
        assertEquals(1, engine.downloadRequests.size)

        backend.close()
        advanceUntilIdle()
        val outcome = job.await()
        assertTrue(outcome.isFailure)
        assertEquals(
            HandwritingError.DISPOSED,
            (outcome.exceptionOrNull() as HandwritingException).error
        )
        assertEquals(1, engine.closeCalls)
        backend.close()
        assertEquals(1, engine.closeCalls)
    }

    @Test
    fun `cancelling download stops waiting and resets state to not downloaded`() = runTest {
        val engine = FakeEngine()
        val gate = CompletableDeferred<Unit>()
        engine.downloadGates.addLast(gate)
        val backend = newBackend(engine, testScheduler)

        val job = launch { backend.downloadModel(mode, wifiOnly = false) }
        advanceUntilIdle()
        assertEquals(HandwritingModelState.DOWNLOADING, backend.modelState.value)

        job.cancel()
        advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertTrue(backend.modelState.value == HandwritingModelState.NOT_DOWNLOADED)
        backend.close()
    }

    @Test
    fun `recognize returns mapped non-blank candidates`() = runTest {
        val engine = FakeEngine().apply {
            modelDownloaded = true
            recognizeResults.addLast(listOf("你 好", "你好", "   ", "你好", "世界"))
        }
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)

        val candidates = backend.recognize(request(1))

        assertEquals(listOf("你 好", "你好", "世界"), candidates.map { it.text })
        assertEquals(1, engine.maxActiveRecognitions)
        assertEquals(listOf(ink()), engine.recognizeRequests)
        backend.close()
    }

    @Test
    fun `recognize before model is ready fails without calling recognizer`() = runTest {
        val engine = FakeEngine().apply { modelDownloaded = false }
        val backend = newBackend(engine, testScheduler)

        val failure = assertHandwritingError { backend.recognize(request(1)) }

        assertEquals(HandwritingError.RECOGNITION_FAILED, failure.error)
        assertTrue(engine.recognizeRequests.isEmpty())
        assertEquals(HandwritingModelState.NOT_DOWNLOADED, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `recognize with unavailable gms keeps gms state and fails`() = runTest {
        val engine = FakeEngine().apply { gmsAvailable = false }
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.GMS_UNAVAILABLE, backend.modelState.value)

        val failure = assertHandwritingError { backend.recognize(request(1)) }

        assertEquals(HandwritingError.RECOGNITION_FAILED, failure.error)
        assertTrue(engine.recognizeRequests.isEmpty())
        assertEquals(HandwritingModelState.GMS_UNAVAILABLE, backend.modelState.value)
        backend.close()
    }

    @Test
    fun `recognize engine failure maps to recognition failed`() = runTest {
        val engine = FakeEngine().apply {
            modelDownloaded = true
            recognizeFailure = IllegalStateException("mlkit")
        }
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)

        val failure = assertHandwritingError { backend.recognize(request(1)) }

        assertEquals(HandwritingError.RECOGNITION_FAILED, failure.error)
        backend.close()
    }

    @Test
    fun `newer request supersedes in-flight result while keeping one in-flight call`() = runTest {
        val engine = FakeEngine().apply { modelDownloaded = true }
        val gate = CompletableDeferred<Unit>()
        engine.recognizeGates.addLast(gate)
        engine.recognizeResults.addLast(listOf("第一"))
        engine.recognizeResults.addLast(listOf("第二"))
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)

        val first = async { runCatching { backend.recognize(request(1)) } }
        advanceUntilIdle()
        assertEquals(1, engine.recognizeRequests.size)

        val second = async { backend.recognize(request(2)) }
        advanceUntilIdle()
        val firstOutcome = first.await()
        assertTrue(firstOutcome.isFailure)
        assertEquals(
            HandwritingError.CANCELLED,
            (firstOutcome.exceptionOrNull() as HandwritingException).error
        )
        assertEquals(1, engine.recognizeRequests.size)

        gate.complete(Unit)
        advanceUntilIdle()
        val secondCandidates = second.await()
        assertEquals(listOf("第二"), secondCandidates.map { it.text })
        assertEquals(2, engine.recognizeRequests.size)
        assertEquals(1, engine.maxActiveRecognitions)
        backend.close()
    }

    @Test
    fun `stale queued request is dropped before dequeue`() = runTest {
        val engine = FakeEngine().apply { modelDownloaded = true }
        val gate = CompletableDeferred<Unit>()
        engine.recognizeGates.addLast(gate)
        engine.recognizeResults.addLast(listOf("第一"))
        engine.recognizeResults.addLast(listOf("第三"))
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)

        val first = async { runCatching { backend.recognize(request(1)) } }
        advanceUntilIdle()
        val second = async { runCatching { backend.recognize(request(2)) } }
        advanceUntilIdle()
        val third = async { backend.recognize(request(3)) }
        advanceUntilIdle()

        val firstOutcome = first.await()
        val secondOutcome = second.await()
        assertEquals(
            HandwritingError.CANCELLED,
            (firstOutcome.exceptionOrNull() as HandwritingException).error
        )
        assertEquals(
            HandwritingError.CANCELLED,
            (secondOutcome.exceptionOrNull() as HandwritingException).error
        )
        assertEquals(1, engine.recognizeRequests.size)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("第三"), third.await().map { it.text })
        assertEquals(2, engine.recognizeRequests.size)
        assertEquals(1, engine.maxActiveRecognitions)
        backend.close()
    }

    @Test
    fun `cancelling caller cancels wait and discards late result`() = runTest {
        val engine = FakeEngine().apply { modelDownloaded = true }
        val gate = CompletableDeferred<Unit>()
        engine.recognizeGates.addLast(gate)
        engine.recognizeResults.addLast(listOf("迟到"))
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)

        val job = launch { backend.recognize(request(1)) }
        advanceUntilIdle()
        assertEquals(1, engine.recognizeRequests.size)

        job.cancel()
        advanceUntilIdle()
        assertTrue(job.isCancelled)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, engine.recognizeRequests.size)
        backend.close()
    }

    @Test
    fun `cancelWait fails the waiter with cancelled and discards late result`() = runTest {
        val engine = FakeEngine().apply { modelDownloaded = true }
        val gate = CompletableDeferred<Unit>()
        engine.recognizeGates.addLast(gate)
        engine.recognizeResults.addLast(listOf("迟到"))
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)

        val first = async { runCatching { backend.recognize(request(7)) } }
        advanceUntilIdle()
        backend.cancelWait(7L)
        advanceUntilIdle()
        val outcome = first.await()
        assertEquals(
            HandwritingError.CANCELLED,
            (outcome.exceptionOrNull() as HandwritingException).error
        )

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, engine.recognizeRequests.size)
        backend.close()
    }

    @Test
    fun `close defers engine close until in-flight recognition finishes`() = runTest {
        val engine = FakeEngine().apply { modelDownloaded = true }
        val gate = CompletableDeferred<Unit>()
        engine.recognizeGates.addLast(gate)
        engine.recognizeResults.addLast(listOf("迟到"))
        val backend = newBackend(engine, testScheduler)
        backend.refreshModelState(mode)

        val first = async { runCatching { backend.recognize(request(1)) } }
        advanceUntilIdle()
        assertEquals(1, engine.recognizeRequests.size)

        backend.close()
        assertEquals(0, engine.closeCalls)
        advanceUntilIdle()
        val outcome = first.await()
        assertTrue(outcome.isFailure)
        assertEquals(
            HandwritingError.DISPOSED,
            (outcome.exceptionOrNull() as HandwritingException).error
        )

        val rejected = assertHandwritingError { backend.recognize(request(2)) }
        assertEquals(HandwritingError.DISPOSED, rejected.error)
        val rejectedDownload = assertHandwritingError { backend.downloadModel(mode, wifiOnly = false) }
        assertEquals(HandwritingError.DISPOSED, rejectedDownload.error)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, engine.closeCalls)
        backend.close()
        assertEquals(1, engine.closeCalls)
    }

    @Test
    fun `close without in-flight work closes engine immediately and is idempotent`() = runTest {
        val engine = FakeEngine()
        val backend = newBackend(engine, testScheduler)

        backend.close()
        assertEquals(1, engine.closeCalls)

        backend.close()
        assertEquals(1, engine.closeCalls)

        val failure = assertHandwritingError { backend.recognize(request(1)) }
        assertEquals(HandwritingError.DISPOSED, failure.error)

        backend.refreshModelState(mode)
        assertEquals(HandwritingModelState.NOT_DOWNLOADED, backend.modelState.value)
    }

    private class FakeEngine : HandwritingMlKitEngine {
        var gmsAvailable: Boolean = true
        var modeSupported: Boolean = true
        var modelDownloaded: Boolean = false
        var downloadFailure: Throwable? = null
        var queryFailure: Throwable? = null
        var recognizeFailure: Throwable? = null
        val downloadRequests = mutableListOf<Pair<HandwritingMode, Boolean>>()
        val recognizeRequests = mutableListOf<HandwritingInk>()
        val downloadGates = ArrayDeque<CompletableDeferred<Unit>>()
        val recognizeGates = ArrayDeque<CompletableDeferred<Unit>>()
        val recognizeResults = ArrayDeque<List<String>>()
        var activeRecognitions: Int = 0
        var maxActiveRecognitions: Int = 0
        var closeCalls: Int = 0

        override fun isGmsAvailable(): Boolean = gmsAvailable

        override fun isModeSupported(mode: HandwritingMode): Boolean = modeSupported

        override suspend fun isModelDownloaded(mode: HandwritingMode): Boolean {
            queryFailure?.let { throw it }
            return modelDownloaded
        }

        override suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean) {
            downloadRequests.add(mode to wifiOnly)
            downloadGates.removeFirstOrNull()?.await()
            downloadFailure?.let { throw it }
            modelDownloaded = true
        }

        override suspend fun recognize(ink: HandwritingInk, mode: HandwritingMode): List<String> {
            recognizeRequests.add(ink)
            activeRecognitions++
            maxActiveRecognitions = maxOf(maxActiveRecognitions, activeRecognitions)
            try {
                recognizeGates.removeFirstOrNull()?.await()
                recognizeFailure?.let { throw it }
                return recognizeResults.removeFirstOrNull() ?: listOf("默认候选")
            } finally {
                activeRecognitions--
            }
        }

        override fun close() {
            closeCalls++
        }
    }
}
