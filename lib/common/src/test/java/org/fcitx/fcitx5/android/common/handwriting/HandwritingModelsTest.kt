/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure JVM tests for the shared handwriting models and backend contract.
 */
class HandwritingModelsTest {

    private fun point(x: Float = 1f, y: Float = 2f, t: Long = 0L) =
        HandwritingInkPoint(x, y, t)

    private fun stroke(vararg points: HandwritingInkPoint) =
        HandwritingStroke(points.toList())

    private fun ink(
        strokes: List<HandwritingStroke> = listOf(stroke(point())),
        width: Float = 100f,
        height: Float = 50f,
    ) = HandwritingInk(strokes, width, height)

    private inline fun assertRejects(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        fail("Expected IllegalArgumentException")
    }

    @Test
    fun `chinese simplified mode carries ml kit language tag`() {
        val mode = HandwritingMode.CHINESE_SIMPLIFIED
        assertEquals(0, mode.code)
        assertEquals("zh-Hani-CN", mode.languageTag)
        assertSame(mode, HandwritingMode.fromCode(0))
        assertSame(mode, HandwritingMode.ChineseSimplified)
        assertNull(HandwritingMode.fromCode(1))
        assertNull(HandwritingMode.fromCode(-1))
    }

    @Test
    fun `ink point accepts finite coordinates and non-negative timestamps`() {
        val p = HandwritingInkPoint(-1.5f, 2.5f, 0L)
        assertEquals(-1.5f, p.x)
        assertEquals(2.5f, p.y)
        assertEquals(0L, p.t)
        assertEquals(10L, HandwritingInkPoint(0f, 0f, 10L).t)
    }

    @Test
    fun `ink point rejects non-finite coordinates`() {
        assertRejects { HandwritingInkPoint(Float.NaN, 0f, 0L) }
        assertRejects { HandwritingInkPoint(0f, Float.NaN, 0L) }
        assertRejects { HandwritingInkPoint(Float.POSITIVE_INFINITY, 0f, 0L) }
        assertRejects { HandwritingInkPoint(0f, Float.NEGATIVE_INFINITY, 0L) }
    }

    @Test
    fun `ink point rejects negative timestamp`() {
        assertRejects { HandwritingInkPoint(0f, 0f, -1L) }
    }

    @Test
    fun `stroke rejects empty point list`() {
        assertRejects { HandwritingStroke(emptyList()) }
    }

    @Test
    fun `stroke keeps points and ink counts total points`() {
        val ink = ink(
            listOf(
                stroke(point(), point(t = 10L)),
                stroke(point(t = 20L)),
            )
        )
        assertEquals(2, ink.strokes.size)
        assertEquals(3, ink.pointCount)
        assertEquals(100f, ink.width)
        assertEquals(50f, ink.height)
    }

    @Test
    fun `ink rejects missing strokes and invalid writing area`() {
        assertRejects { HandwritingInk(emptyList(), 100f, 50f) }
        assertRejects { HandwritingInk(listOf(stroke(point())), 0f, 50f) }
        assertRejects { HandwritingInk(listOf(stroke(point())), -1f, 50f) }
        assertRejects { HandwritingInk(listOf(stroke(point())), 100f, 0f) }
        assertRejects { HandwritingInk(listOf(stroke(point())), 100f, Float.NaN) }
        assertRejects { HandwritingInk(listOf(stroke(point())), Float.POSITIVE_INFINITY, 50f) }
    }

    @Test
    fun `candidate rejects blank text`() {
        assertRejects { HandwritingCandidate("") }
        assertRejects { HandwritingCandidate("   ") }
        assertEquals("你好", HandwritingCandidate("你好").text)
    }

    @Test
    fun `candidate from raw texts drops blanks and duplicates preserving order`() {
        val mapped = HandwritingCandidate.fromRawTexts(
            listOf("你好", "  ", "世界", "你好", "", "你好世界")
        )
        assertEquals(listOf("你好", "世界", "你好世界"), mapped.map { it.text })
    }

    @Test
    fun `candidate from raw texts returns empty for empty input`() {
        assertTrue(HandwritingCandidate.fromRawTexts(emptyList()).isEmpty())
        assertTrue(HandwritingCandidate.fromRawTexts(listOf(" ", "\t")).isEmpty())
    }

    @Test
    fun `model state wire codes come from aidl protocol`() {
        assertEquals(IHandwritingRecognitionProvider.MODEL_STATE_READY, HandwritingModelState.READY.wireCode)
        assertEquals(IHandwritingRecognitionProvider.MODEL_STATE_NOT_DOWNLOADED, HandwritingModelState.NOT_DOWNLOADED.wireCode)
        assertEquals(IHandwritingRecognitionProvider.MODEL_STATE_DOWNLOADING, HandwritingModelState.DOWNLOADING.wireCode)
        assertEquals(IHandwritingRecognitionProvider.MODEL_STATE_FAILED, HandwritingModelState.FAILED.wireCode)
        assertEquals(IHandwritingRecognitionProvider.MODEL_STATE_UNSUPPORTED, HandwritingModelState.UNSUPPORTED.wireCode)
        assertEquals(IHandwritingRecognitionProvider.MODEL_STATE_GMS_UNAVAILABLE, HandwritingModelState.GMS_UNAVAILABLE.wireCode)
        HandwritingModelState.entries.forEach { state ->
            assertSame(state, HandwritingModelState.fromWireCode(state.wireCode))
        }
        assertNull(HandwritingModelState.fromWireCode(99))
    }

    @Test
    fun `only downloading model state is non-terminal`() {
        HandwritingModelState.entries.forEach { state ->
            assertEquals(state != HandwritingModelState.DOWNLOADING, state.isTerminal)
        }
    }

    @Test
    fun `error wire codes come from aidl protocol`() {
        assertEquals(IHandwritingRecognitionProvider.ERROR_DOWNLOAD_FAILED, HandwritingError.DOWNLOAD_FAILED.wireCode)
        assertEquals(IHandwritingRecognitionProvider.ERROR_RECOGNITION_FAILED, HandwritingError.RECOGNITION_FAILED.wireCode)
        assertEquals(IHandwritingRecognitionProvider.ERROR_CANCELLED, HandwritingError.CANCELLED.wireCode)
        assertEquals(IHandwritingRecognitionProvider.ERROR_DISPOSED, HandwritingError.DISPOSED.wireCode)
        assertEquals(IHandwritingRecognitionProvider.ERROR_PLUGIN_UNAVAILABLE, HandwritingError.PLUGIN_UNAVAILABLE.wireCode)
        assertEquals(IHandwritingRecognitionProvider.ERROR_UNSUPPORTED, HandwritingError.UNSUPPORTED.wireCode)
        HandwritingError.entries.forEach { error ->
            assertSame(error, HandwritingError.fromWireCode(error.wireCode))
        }
        assertNull(HandwritingError.fromWireCode(0))
        assertNull(HandwritingError.fromWireCode(99))
    }

    @Test
    fun `handwriting exception carries typed error message and cause`() {
        val cause = IllegalStateException("root")
        val exception = HandwritingException(HandwritingError.RECOGNITION_FAILED, "boom", cause)
        assertEquals(HandwritingError.RECOGNITION_FAILED, exception.error)
        assertEquals("boom", exception.message)
        assertSame(cause, exception.cause)

        val defaultMessage = HandwritingException(HandwritingError.CANCELLED)
        assertEquals("CANCELLED", defaultMessage.message)
        assertNull(defaultMessage.cause)
    }

    @Test
    fun `recognition request holds id ink and mode`() {
        val ink = ink()
        val request = HandwritingRecognitionRequest(7L, ink, HandwritingMode.CHINESE_SIMPLIFIED)
        assertEquals(7L, request.requestId)
        assertSame(ink, request.ink)
        assertEquals(HandwritingMode.CHINESE_SIMPLIFIED, request.mode)
    }

    @Test
    fun `fake backend implements the public contract`() = runBlocking {
        val backend: HandwritingBackend = FakeHandwritingBackend()
        assertEquals(HandwritingModelState.NOT_DOWNLOADED, backend.modelState.value)
        backend.refreshModelState(HandwritingMode.CHINESE_SIMPLIFIED)
        assertEquals(HandwritingModelState.READY, backend.modelState.value)
        backend.downloadModel(HandwritingMode.CHINESE_SIMPLIFIED, wifiOnly = true)
        val request = HandwritingRecognitionRequest(
            requestId = 1L,
            ink = ink(),
            mode = HandwritingMode.CHINESE_SIMPLIFIED,
        )
        val candidates = backend.recognize(request)
        assertEquals(listOf("测试"), candidates.map { it.text })
        assertSame(request, (backend as FakeHandwritingBackend).lastRequest)
        backend.close()
        assertTrue(backend.closed)
        assertNotNull(backend.modelState)
    }

    private class FakeHandwritingBackend : HandwritingBackend {
        private val _modelState = MutableStateFlow(HandwritingModelState.NOT_DOWNLOADED)
        override val modelState: StateFlow<HandwritingModelState> = _modelState
        var lastRequest: HandwritingRecognitionRequest? = null
        var closed = false
        private set

        override suspend fun refreshModelState(mode: HandwritingMode) {
            _modelState.value = HandwritingModelState.READY
        }

        override suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean) {
            _modelState.value = HandwritingModelState.READY
        }

        override suspend fun recognize(request: HandwritingRecognitionRequest): List<HandwritingCandidate> {
            lastRequest = request
            return listOf(HandwritingCandidate("测试"))
        }

        override fun close() {
            closed = true
        }
    }
}
