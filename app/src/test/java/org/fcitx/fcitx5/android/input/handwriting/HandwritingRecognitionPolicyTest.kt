/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 识别策略的纯 JVM 测试：默认 pause、边界规范化、仅在有笔迹/非敏感/模型 READY 时允许识别。
 */
class HandwritingRecognitionPolicyTest {

    @Test
    fun `default pause and bounds match task zero initial value`() {
        assertEquals(600L, HandwritingRecognitionPolicy.DEFAULT_PAUSE_MS)
        assertEquals(0L, HandwritingRecognitionPolicy.normalizePauseMs(-100L))
        assertEquals(600L, HandwritingRecognitionPolicy.normalizePauseMs(600L))
        assertEquals(HandwritingRecognitionPolicy.MAX_PAUSE_MS, HandwritingRecognitionPolicy.normalizePauseMs(999_999L))
    }

    @Test
    fun `can recognize only with ink non sensitive and ready model`() {
        assertTrue(
            HandwritingRecognitionPolicy.canRecognize(
                hasInk = true,
                sensitive = false,
                modelState = HandwritingModelState.READY,
            )
        )
        assertFalse(
            HandwritingRecognitionPolicy.canRecognize(
                hasInk = false,
                sensitive = false,
                modelState = HandwritingModelState.READY,
            )
        )
        assertFalse(
            HandwritingRecognitionPolicy.canRecognize(
                hasInk = true,
                sensitive = true,
                modelState = HandwritingModelState.READY,
            )
        )
        HandwritingModelState.entries
            .filter { it != HandwritingModelState.READY }
            .forEach { state ->
                assertFalse(
                    "must not recognize when model=$state",
                    HandwritingRecognitionPolicy.canRecognize(
                        hasInk = true,
                        sensitive = false,
                        modelState = state,
                    ),
                )
            }
    }

    @Test
    fun `auto recognition is scheduled without waiting for model readiness`() {
        assertTrue(HandwritingRecognitionPolicy.shouldScheduleAutoRecognition(hasInk = true, sensitive = false))
        assertFalse(HandwritingRecognitionPolicy.shouldScheduleAutoRecognition(hasInk = false, sensitive = false))
        assertFalse(HandwritingRecognitionPolicy.shouldScheduleAutoRecognition(hasInk = true, sensitive = true))
    }
}
