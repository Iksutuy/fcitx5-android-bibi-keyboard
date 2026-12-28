/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.os.IBinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInk
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingProtocol
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest
import org.fcitx.fcitx5.android.common.handwriting.HandwritingStroke
import org.fcitx.fcitx5.android.common.handwriting.IHandwritingModelCallback
import org.fcitx.fcitx5.android.common.handwriting.IHandwritingRecognitionCallback
import org.fcitx.fcitx5.android.common.handwriting.IHandwritingRecognitionProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure JVM tests for [HandwritingProviderSession] using fake AIDL provider and
 * callback implementations (no Binder/Context needed).
 */
class HandwritingProviderSessionTest {

    private val mode = HandwritingMode.CHINESE_SIMPLIFIED

    private fun ink() = HandwritingInk(
        strokes = listOf(
            HandwritingStroke(
                listOf(
                    HandwritingInkPoint(1f, 2f, 0L),
                    HandwritingInkPoint(3f, 4f, 10L),
                )
            ),
            HandwritingStroke(
                listOf(HandwritingInkPoint(5f, 6f, 20L))
            ),
        ),
        width = 100f,
        height = 50f,
    )

    private fun request(
        id: Int,
        mode: HandwritingMode = this.mode,
    ) = HandwritingRecognitionRequest(id.toLong(), ink(), mode)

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
    fun `handshake rejects protocol version and provider id mismatch`() {
        val factory = TestCallbackFactory()
        val versionFailure = runCatching {
            HandwritingProviderSession.create(
                FakeProvider(protocolVersionValue = HandwritingProtocol.PROTOCOL_VERSION + 1),
                factory,
            )
        }.exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.UNSUPPORTED, versionFailure.error)

        val idFailure = runCatching {
            HandwritingProviderSession.create(FakeProvider(providerIdValue = "other"), factory)
        }.exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.UNSUPPORTED, idFailure.error)
    }

    @Test
    fun `handshake maps binder failure to plugin unavailable`() {
        val provider = FakeProvider().apply {
            protocolVersionFailure = IllegalStateException("binder dead")
        }
        val failure = runCatching {
            HandwritingProviderSession.create(provider, TestCallbackFactory())
        }.exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.PLUGIN_UNAVAILABLE, failure.error)
    }

    @Test
    fun `unsupported mode is rejected without calling aidl`() = runBlocking {
        val provider = FakeProvider(modes = intArrayOf(99))
        val session = HandwritingProviderSession.create(provider, TestCallbackFactory())

        assertFalse(session.isModeSupported(mode))
        assertEquals(HandwritingModelState.UNSUPPORTED, session.getModelState(mode))

        val recognizeFailure = assertHandwritingError { session.recognize(request(1)) }
        assertEquals(HandwritingError.UNSUPPORTED, recognizeFailure.error)
        val downloadFailure = assertHandwritingError { session.downloadModel(mode, false) {} }
        assertEquals(HandwritingError.UNSUPPORTED, downloadFailure.error)

        assertTrue(provider.recognizeCalls.isEmpty())
        assertTrue(provider.downloadCalls.isEmpty())
        assertTrue(provider.modelStateCalls.isEmpty())
        session.close()
    }

    @Test
    fun `getModelState maps wire codes and query failures`() {
        val provider = FakeProvider()
        val factory = TestCallbackFactory()
        var transportFailures = 0
        val session = HandwritingProviderSession.create(
            provider,
            factory,
            onTransportFailure = { transportFailures++ },
        )

        provider.lastModelStateCode = HandwritingModelState.READY.wireCode
        assertEquals(HandwritingModelState.READY, session.getModelState(mode))
        provider.lastModelStateCode = HandwritingModelState.NOT_DOWNLOADED.wireCode
        assertEquals(HandwritingModelState.NOT_DOWNLOADED, session.getModelState(mode))
        provider.lastModelStateCode = 99
        assertEquals(HandwritingModelState.FAILED, session.getModelState(mode))
        assertEquals(listOf(mode.code, mode.code, mode.code), provider.modelStateCalls)

        provider.getModelStateFailure = IllegalStateException("dead")
        val failure = runCatching { session.getModelState(mode) }.exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.PLUGIN_UNAVAILABLE, failure.error)
        assertEquals(1, transportFailures)
        assertTrue(runCatching { session.getModelState(mode) }.exceptionOrNull() is HandwritingException)
    }

    @Test
    fun `recognize flattens ink and returns callback candidates`() = runBlocking {
        val provider = FakeProvider()
        provider.onRecognize = { call ->
            call.callback?.onResult(call.requestId, arrayOf("你好", "您好"))
        }
        val factory = TestCallbackFactory()
        val session = HandwritingProviderSession.create(provider, factory)

        val candidates = session.recognize(request(5))

        assertEquals(listOf("你好", "您好"), candidates)
        val call = provider.recognizeCalls.single()
        assertEquals(5L, call.requestId)
        assertArrayEquals(floatArrayOf(1f, 3f, 5f), call.xs!!, 0f)
        assertArrayEquals(floatArrayOf(2f, 4f, 6f), call.ys!!, 0f)
        assertArrayEquals(longArrayOf(0L, 10L, 20L), call.ts!!)
        assertArrayEquals(intArrayOf(2, 3), call.strokeEnds!!)
        assertEquals(100f, call.width)
        assertEquals(50f, call.height)
        assertEquals(mode.code, call.mode)
        session.close()
    }

    @Test
    fun `recognize maps provider error codes and unknown codes`() = runBlocking {
        val provider = FakeProvider()
        val factory = TestCallbackFactory()
        val session = HandwritingProviderSession.create(provider, factory)

        provider.onRecognize = { call ->
            call.callback?.onError(call.requestId, HandwritingError.CANCELLED.wireCode)
        }
        val cancelled = assertHandwritingError { session.recognize(request(1)) }
        assertEquals(HandwritingError.CANCELLED, cancelled.error)

        provider.onRecognize = { call ->
            call.callback?.onError(call.requestId, HandwritingError.DOWNLOAD_FAILED.wireCode)
        }
        val downloadFailed = assertHandwritingError { session.recognize(request(2)) }
        assertEquals(HandwritingError.DOWNLOAD_FAILED, downloadFailed.error)

        provider.onRecognize = { call ->
            call.callback?.onError(call.requestId, 99)
        }
        val unknown = assertHandwritingError { session.recognize(request(3)) }
        assertEquals(HandwritingError.RECOGNITION_FAILED, unknown.error)
        session.close()
    }

    @Test
    fun `recognize binder failure maps to plugin unavailable and transport callback`() = runBlocking {
        val provider = FakeProvider().apply {
            recognizeFailure = IllegalStateException("dead binder")
        }
        var transportFailures = 0
        val session = HandwritingProviderSession.create(
            provider,
            TestCallbackFactory(),
            onTransportFailure = { transportFailures++ },
        )

        val failure = assertHandwritingError { session.recognize(request(1)) }

        assertEquals(HandwritingError.PLUGIN_UNAVAILABLE, failure.error)
        assertEquals(1, transportFailures)
        val afterFailure = assertHandwritingError { session.recognize(request(2)) }
        assertEquals(HandwritingError.DISPOSED, afterFailure.error)
    }

    @Test
    fun `cancelWait fails pending waiter and notifies provider`() = runBlocking {
        val provider = FakeProvider()
        provider.onRecognize = { /* keep pending */ }
        val factory = TestCallbackFactory()
        val session = HandwritingProviderSession.create(provider, factory)
        val outcome = CompletableDeferred<Result<List<String>>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome.complete(runCatching { session.recognize(request(3)) })
        }
        val callback = factory.lastRecognitionCallback!!

        session.cancelWait(3L)
        job.join()

        val failure = outcome.await().exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.CANCELLED, failure.error)
        assertEquals(
            listOf(3L to session.sessionToken),
            provider.cancelWaitCalls.map { it.requestId to it.sessionToken },
        )

        callback.onResult(3L, arrayOf("late"))
        session.close()
    }

    @Test
    fun `recognize cancellation removes pending and ignores late callback`() = runBlocking {
        val provider = FakeProvider()
        provider.onRecognize = { /* keep pending */ }
        val factory = TestCallbackFactory()
        val session = HandwritingProviderSession.create(provider, factory)
        val outcome = CompletableDeferred<Result<List<String>>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome.complete(runCatching { session.recognize(request(4)) })
        }
        val callback = factory.lastRecognitionCallback!!

        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(provider.cancelWaitCalls.isEmpty())
        callback.onResult(4L, arrayOf("late"))
        session.close()
    }

    @Test
    fun `close fails pending with disposed and closes provider once`() = runBlocking {
        val provider = FakeProvider()
        provider.onRecognize = { /* keep pending */ }
        val factory = TestCallbackFactory()
        val session = HandwritingProviderSession.create(provider, factory)
        val outcome = CompletableDeferred<Result<List<String>>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome.complete(runCatching { session.recognize(request(8)) })
        }
        val callback = factory.lastRecognitionCallback!!

        session.close()
        job.join()

        val failure = outcome.await().exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.DISPOSED, failure.error)
        assertEquals(1, provider.closeCalls)
        assertEquals(listOf(session.sessionToken), provider.closeTokens)

        callback.onResult(8L, arrayOf("late"))
        session.close()
        assertEquals(1, provider.closeCalls)

        val afterClose = assertHandwritingError { session.recognize(request(9)) }
        assertEquals(HandwritingError.DISPOSED, afterClose.error)
    }

    @Test
    fun `close fails pending download with disposed`() = runBlocking {
        val provider = FakeProvider()
        provider.onDownload = { _, _, _, _ -> /* keep pending */ }
        val session = HandwritingProviderSession.create(provider, TestCallbackFactory())
        val outcome = CompletableDeferred<Result<HandwritingModelState>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome.complete(
                runCatching { session.downloadModel(mode, wifiOnly = false) {} }
            )
        }

        session.close()
        job.join()

        val failure = outcome.await().exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.DISPOSED, failure.error)
        assertEquals(listOf(session.sessionToken), provider.closeTokens)
    }

    @Test
    fun `connection loss fails pending calls with plugin unavailable`() = runBlocking {
        val provider = FakeProvider()
        provider.onRecognize = { /* keep pending */ }
        val factory = TestCallbackFactory()
        val session = HandwritingProviderSession.create(provider, factory)
        val outcome = CompletableDeferred<Result<List<String>>>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome.complete(runCatching { session.recognize(request(6)) })
        }

        session.onConnectionLost()
        job.join()

        val failure = outcome.await().exceptionOrNull() as HandwritingException
        assertEquals(HandwritingError.PLUGIN_UNAVAILABLE, failure.error)
        assertEquals(0, provider.closeCalls)
    }

    @Test
    fun `download forwards wifiOnly and maps progress to terminal state`() = runBlocking {
        val provider = FakeProvider()
        provider.onDownload = { modeCode, _, _, callback ->
            callback?.onModelState(modeCode, HandwritingModelState.DOWNLOADING.wireCode)
            callback?.onModelState(modeCode, HandwritingModelState.READY.wireCode)
        }
        val session = HandwritingProviderSession.create(provider, TestCallbackFactory())
        val states = mutableListOf<HandwritingModelState>()

        val result = session.downloadModel(mode, wifiOnly = true) { states.add(it) }

        assertEquals(HandwritingModelState.READY, result)
        assertEquals(
            listOf(HandwritingModelState.DOWNLOADING, HandwritingModelState.READY),
            states,
        )
        assertEquals(
            listOf(Triple(mode.code, true, session.sessionToken)),
            provider.downloadCalls.map { Triple(it.mode, it.wifiOnly, it.sessionToken) },
        )
        session.close()
    }

    @Test
    fun `download maps provider error code`() = runBlocking {
        val provider = FakeProvider()
        provider.onDownload = { modeCode, _, _, callback ->
            callback?.onError(modeCode, HandwritingError.DOWNLOAD_FAILED.wireCode)
        }
        val session = HandwritingProviderSession.create(provider, TestCallbackFactory())

        val failure = assertHandwritingError { session.downloadModel(mode, wifiOnly = false) {} }

        assertEquals(HandwritingError.DOWNLOAD_FAILED, failure.error)
        session.close()
    }

    @Test
    fun `download binder failure maps to plugin unavailable`() = runBlocking {
        val provider = FakeProvider().apply {
            downloadFailure = IllegalStateException("dead binder")
        }
        var transportFailures = 0
        val session = HandwritingProviderSession.create(
            provider,
            TestCallbackFactory(),
            onTransportFailure = { transportFailures++ },
        )

        val failure = assertHandwritingError { session.downloadModel(mode, wifiOnly = false) {} }

        assertEquals(HandwritingError.PLUGIN_UNAVAILABLE, failure.error)
        assertEquals(1, transportFailures)
    }

    @Test
    fun `cancelled download ignores late callbacks and does not corrupt a later call`() = runBlocking {
        val provider = FakeProvider()
        val callbacks = mutableListOf<IHandwritingModelCallback>()
        provider.onDownload = { _, _, _, callback ->
            if (callback != null) callbacks.add(callback)
        }
        val session = HandwritingProviderSession.create(provider, TestCallbackFactory())

        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                session.downloadModel(mode, wifiOnly = false) {}
            } catch (e: CancellationException) {
                // expected cancellation from the test
            }
        }
        val firstCallback = callbacks.single()
        first.cancel()
        first.join()

        val secondOutcome = CompletableDeferred<Result<HandwritingModelState>>()
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            secondOutcome.complete(runCatching { session.downloadModel(mode, wifiOnly = false) {} })
        }
        val secondCallback = callbacks.last()

        firstCallback.onModelState(mode.code, HandwritingModelState.READY.wireCode)
        firstCallback.onError(mode.code, HandwritingError.DOWNLOAD_FAILED.wireCode)
        assertFalse(secondOutcome.isCompleted)

        secondCallback.onModelState(mode.code, HandwritingModelState.READY.wireCode)
        second.join()
        assertEquals(HandwritingModelState.READY, secondOutcome.await().getOrThrow())
        session.close()
    }

    @Test
    fun `download failure after progress sends only onError`() = runBlocking {
        val provider = FakeProvider()
        provider.onDownload = { modeCode, _, _, callback ->
            callback?.onModelState(modeCode, HandwritingModelState.DOWNLOADING.wireCode)
            callback?.onError(modeCode, HandwritingError.DOWNLOAD_FAILED.wireCode)
        }
        val session = HandwritingProviderSession.create(provider, TestCallbackFactory())
        val states = mutableListOf<HandwritingModelState>()

        val failure = assertHandwritingError {
            session.downloadModel(mode, wifiOnly = false) { states.add(it) }
        }

        assertEquals(HandwritingError.DOWNLOAD_FAILED, failure.error)
        assertEquals(listOf(HandwritingModelState.DOWNLOADING), states)
        session.close()
    }

    @Test
    fun `download non-ready terminal state is treated as failure`() = runBlocking {
        val provider = FakeProvider()
        provider.onDownload = { modeCode, _, _, callback ->
            callback?.onModelState(modeCode, HandwritingModelState.FAILED.wireCode)
        }
        val session = HandwritingProviderSession.create(provider, TestCallbackFactory())

        val failure = assertHandwritingError {
            session.downloadModel(mode, wifiOnly = false) {}
        }

        assertEquals(HandwritingError.DOWNLOAD_FAILED, failure.error)
        session.close()
    }

    @Test
    fun `download times out and ignores late callbacks`() = runBlocking {
        val provider = FakeProvider()
        val callbacks = mutableListOf<IHandwritingModelCallback?>()
        provider.onDownload = { _, _, _, callback -> callbacks.add(callback) }
        val session = HandwritingProviderSession.create(
            provider,
            TestCallbackFactory(),
            downloadTimeoutMs = 20L,
        )
        val states = mutableListOf<HandwritingModelState>()

        val failure = assertHandwritingError {
            session.downloadModel(mode, wifiOnly = false) { states.add(it) }
        }

        assertEquals(HandwritingError.DOWNLOAD_FAILED, failure.error)
        assertTrue(states.isEmpty())
        callbacks.single()?.onModelState(mode.code, HandwritingModelState.READY.wireCode)
        session.close()
    }

    @Test
    fun `recognize times out and cancels wait with session token`() = runBlocking {
        val provider = FakeProvider().apply { onRecognize = { /* keep pending */ } }
        val factory = TestCallbackFactory()
        val session = HandwritingProviderSession.create(
            provider,
            factory,
            recognizeTimeoutMs = 20L,
        )

        val failure = assertHandwritingError { session.recognize(request(12)) }

        assertEquals(HandwritingError.RECOGNITION_FAILED, failure.error)
        assertEquals(
            listOf(12L to session.sessionToken),
            provider.cancelWaitCalls.map { it.requestId to it.sessionToken },
        )
        factory.lastRecognitionCallback?.onResult(12L, arrayOf("late"))
        session.close()
    }

    @Test
    fun `session tokens are forwarded and unique per session`() = runBlocking {
        val provider = FakeProvider()
        provider.onRecognize = { call ->
            call.callback?.onResult(call.requestId, arrayOf("好"))
        }
        val first = HandwritingProviderSession.create(provider, TestCallbackFactory())
        val second = HandwritingProviderSession.create(provider, TestCallbackFactory())

        assertTrue(first.sessionToken.isNotBlank())
        assertTrue(second.sessionToken.isNotBlank())
        assertTrue(first.sessionToken != second.sessionToken)

        assertEquals(listOf("好"), first.recognize(request(5)))
        assertEquals(listOf("好"), second.recognize(request(5)))
        assertEquals(
            listOf(first.sessionToken, second.sessionToken),
            provider.recognizeCalls.map { it.sessionToken },
        )
        first.close()
        second.close()
        assertEquals(
            listOf(first.sessionToken, second.sessionToken),
            provider.closeTokens,
        )
    }

    private class TestCallbackFactory : HandwritingProviderCallbackFactory {
        var lastRecognitionCallback: IHandwritingRecognitionCallback? = null
        private set
        var lastModelCallback: IHandwritingModelCallback? = null
        private set

        override fun createRecognitionCallback(
            handleResult: (requestId: Long, candidates: List<String>) -> Unit,
            handleError: (requestId: Long, errorCode: Int) -> Unit,
        ): IHandwritingRecognitionCallback {
            val callback = object : IHandwritingRecognitionCallback {
                override fun asBinder(): IBinder = error("not used in JVM test")

                override fun onResult(requestId: Long, candidates: Array<out String>?) {
                    handleResult(requestId, candidates?.toList().orEmpty())
                }

                override fun onError(requestId: Long, errorCode: Int) {
                    handleError(requestId, errorCode)
                }
            }
            lastRecognitionCallback = callback
            return callback
        }

        override fun createModelCallback(
            handleState: (mode: Int, state: Int) -> Unit,
            handleError: (mode: Int, errorCode: Int) -> Unit,
        ): IHandwritingModelCallback {
            val callback = object : IHandwritingModelCallback {
                override fun asBinder(): IBinder = error("not used in JVM test")

                override fun onModelState(mode: Int, state: Int) {
                    handleState(mode, state)
                }

                override fun onError(mode: Int, errorCode: Int) {
                    handleError(mode, errorCode)
                }
            }
            lastModelCallback = callback
            return callback
        }
    }

    private class FakeProvider(
        var protocolVersionValue: Int = HandwritingProtocol.PROTOCOL_VERSION,
        var providerIdValue: String = HandwritingProtocol.PROVIDER_ID,
        var modes: IntArray = intArrayOf(HandwritingMode.CHINESE_SIMPLIFIED.code),
    ) : IHandwritingRecognitionProvider {
        var protocolVersionFailure: Exception? = null
        var recognizeFailure: Exception? = null
        var downloadFailure: Exception? = null
        var getModelStateFailure: Exception? = null
        var lastModelStateCode: Int = HandwritingModelState.READY.wireCode
        val recognizeCalls = mutableListOf<RecognizeCall>()
        val cancelWaitCalls = mutableListOf<CancelCall>()
        val downloadCalls = mutableListOf<DownloadCall>()
        val modelStateCalls = mutableListOf<Int>()
        val closeTokens = mutableListOf<String>()
        var closeCalls: Int = 0
        var onRecognize: ((RecognizeCall) -> Unit)? = null
        var onDownload: ((Int, Boolean, String, IHandwritingModelCallback?) -> Unit)? = null

        data class RecognizeCall(
            val requestId: Long,
            val sessionToken: String,
            val xs: FloatArray?,
            val ys: FloatArray?,
            val ts: LongArray?,
            val strokeEnds: IntArray?,
            val width: Float,
            val height: Float,
            val mode: Int,
            val callback: IHandwritingRecognitionCallback?,
        )

        data class CancelCall(val requestId: Long, val sessionToken: String)

        data class DownloadCall(
            val mode: Int,
            val wifiOnly: Boolean,
            val sessionToken: String,
        )

        override fun asBinder(): IBinder = error("not used in JVM test")

        override fun getProtocolVersion(): Int {
            protocolVersionFailure?.let { throw it }
            return protocolVersionValue
        }

        override fun getProviderId(): String = providerIdValue

        override fun getSupportedModes(): IntArray = modes

        override fun recognize(
            requestId: Long,
            sessionToken: String?,
            xs: FloatArray?,
            ys: FloatArray?,
            ts: LongArray?,
            strokeEnds: IntArray?,
            width: Float,
            height: Float,
            mode: Int,
            callback: IHandwritingRecognitionCallback?,
        ) {
            val call = RecognizeCall(
                requestId,
                sessionToken.orEmpty(),
                xs,
                ys,
                ts,
                strokeEnds,
                width,
                height,
                mode,
                callback,
            )
            recognizeCalls.add(call)
            recognizeFailure?.let { throw it }
            onRecognize?.invoke(call)
        }

        override fun cancelWait(requestId: Long, sessionToken: String?) {
            cancelWaitCalls.add(CancelCall(requestId, sessionToken.orEmpty()))
        }

        override fun getModelState(mode: Int, sessionToken: String?): Int {
            modelStateCalls.add(mode)
            getModelStateFailure?.let { throw it }
            return lastModelStateCode
        }

        override fun downloadModel(
            mode: Int,
            wifiOnly: Boolean,
            sessionToken: String?,
            callback: IHandwritingModelCallback?,
        ) {
            val token = sessionToken.orEmpty()
            downloadCalls.add(DownloadCall(mode, wifiOnly, token))
            downloadFailure?.let { throw it }
            onDownload?.invoke(mode, wifiOnly, token, callback)
        }

        override fun close(sessionToken: String?) {
            closeCalls++
            closeTokens.add(sessionToken.orEmpty())
        }
    }
}
