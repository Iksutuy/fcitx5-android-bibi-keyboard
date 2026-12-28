/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HandwritingStatusResolver] 纯 JVM 行为测试。
 *
 * 重点：无插件/不支持/GMS 不可用时只显示安装/启用插件与 Google Play 服务提示，且不提供下载/重试
 * 操作（避免失败循环）；下载中提供取消入口；未下载/失败提供下载/重试与仅 Wi-Fi 说明。
 */
class HandwritingStatusResolverTest {

    private fun resolve(
        state: HandwritingState = HandwritingState.Idle,
        modelState: HandwritingModelState = HandwritingModelState.READY,
        wifiOnly: Boolean = false,
        hasInk: Boolean = false,
        sensitive: Boolean = false,
        pluginUnavailable: Boolean = false,
    ) = HandwritingStatusResolver.resolve(
        state = state,
        modelState = modelState,
        wifiOnly = wifiOnly,
        hasInk = hasInk,
        sensitive = sensitive,
        pluginUnavailable = pluginUnavailable,
    )

    @Test
    fun `plugin unavailable error shows install prompt with no download or retry action`() {
        val spec = resolve(
            state = HandwritingState.Error(HandwritingError.PLUGIN_UNAVAILABLE),
            modelState = HandwritingModelState.NOT_DOWNLOADED,
        )
        assertEquals(R.string.handwriting_plugin_or_gms_unavailable, spec!!.textRes)
        assertNull(spec.actionRes)
        assertTrue(spec.error)
    }

    @Test
    fun `plugin unavailable flag shows install prompt with no action`() {
        val spec = resolve(pluginUnavailable = true)
        assertEquals(R.string.handwriting_plugin_or_gms_unavailable, spec!!.textRes)
        assertNull(spec.actionRes)
        assertTrue(spec.error)
    }

    @Test
    fun `unsupported error and model state show plugin or device prompt with no retry loop`() {
        val errorSpec = resolve(
            state = HandwritingState.Error(HandwritingError.UNSUPPORTED),
            modelState = HandwritingModelState.NOT_DOWNLOADED,
        )
        assertEquals(R.string.handwriting_unsupported_or_plugin, errorSpec!!.textRes)
        assertNull(errorSpec.actionRes)

        val modelSpec = resolve(modelState = HandwritingModelState.UNSUPPORTED)
        assertEquals(R.string.handwriting_unsupported_or_plugin, modelSpec!!.textRes)
        assertNull(modelSpec.actionRes)
        assertTrue(modelSpec.error)
    }

    @Test
    fun `gms unavailable shows gms prompt without action`() {
        val spec = resolve(modelState = HandwritingModelState.GMS_UNAVAILABLE)
        assertEquals(R.string.handwriting_gms_unavailable, spec!!.textRes)
        assertNull(spec.actionRes)
        assertTrue(spec.error)
    }

    @Test
    fun `not downloaded and failed offer download or retry with wifi only detail`() {
        val notDownloaded = resolve(
            modelState = HandwritingModelState.NOT_DOWNLOADED,
            wifiOnly = true,
        )
        assertEquals(R.string.handwriting_model_not_downloaded, notDownloaded!!.textRes)
        assertEquals(R.string.handwriting_model_download_wifi_only, notDownloaded.detailRes)
        assertEquals(R.string.handwriting_model_download, notDownloaded.actionRes)

        val failed = resolve(
            state = HandwritingState.ModelRequired(HandwritingModelState.FAILED),
            modelState = HandwritingModelState.FAILED,
            wifiOnly = false,
        )
        assertEquals(R.string.handwriting_model_failed, failed!!.textRes)
        assertEquals(R.string.handwriting_model_retry, failed.actionRes)
        assertNull(failed.detailRes)
    }

    @Test
    fun `downloading offers cancel action`() {
        val spec = resolve(modelState = HandwritingModelState.DOWNLOADING)
        assertEquals(R.string.handwriting_model_downloading, spec!!.textRes)
        assertEquals(R.string.handwriting_model_cancel, spec.actionRes)
        assertTrue(spec.actionIsCancel)
    }

    @Test
    fun `download failed with gms or unsupported model does not offer retry`() {
        val gms = resolve(
            state = HandwritingState.Error(HandwritingError.DOWNLOAD_FAILED),
            modelState = HandwritingModelState.GMS_UNAVAILABLE,
        )
        assertEquals(R.string.handwriting_gms_unavailable, gms!!.textRes)
        assertNull(gms.actionRes)
        val unsupported = resolve(
            state = HandwritingState.Error(HandwritingError.DOWNLOAD_FAILED),
            modelState = HandwritingModelState.UNSUPPORTED,
        )
        assertEquals(R.string.handwriting_unsupported_or_plugin, unsupported!!.textRes)
        assertNull(unsupported.actionRes)
    }

    @Test
    fun `sensitive field shows sensitive prompt and has no action`() {
        val spec = resolve(sensitive = true)
        assertEquals(R.string.handwriting_sensitive_unavailable, spec!!.textRes)
        assertNull(spec.actionRes)
        assertTrue(spec.error)
    }

    @Test
    fun `hint recognizing candidates and failure states`() {
        assertEquals(R.string.handwriting_hint, resolve()!!.textRes)
        assertNull(resolve(hasInk = true))
        assertEquals(
            R.string.handwriting_recognizing,
            resolve(state = HandwritingState.Recognizing)!!.textRes,
        )
        assertNull(
            resolve(state = HandwritingState.Candidates(listOf(HandwritingCandidate("好"))))
        )
        val failed = resolve(state = HandwritingState.Error(HandwritingError.RECOGNITION_FAILED))!!
        assertEquals(R.string.handwriting_recognition_failed, failed.textRes)
        assertFalse(failed.actionIsCancel)
    }
}
