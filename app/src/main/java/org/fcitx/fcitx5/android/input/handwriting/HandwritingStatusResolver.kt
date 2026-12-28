/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState

/**
 * 模型/错误卡片展示规格（纯 JVM 数据，便于行为测试）。
 *
 * @property textRes 主提示字符串资源。
 * @property detailRes 可选次提示（如仅 Wi-Fi 下载说明）。
 * @property actionRes 主操作按钮文案；`null` 表示不显示操作，避免不可用状态下的下载/重试循环。
 * @property actionIsCancel 主操作是否为“取消下载”（下载中）。
 * @property error 是否使用错误色。
 */
data class HandwritingStatusSpec(
    val textRes: Int,
    val detailRes: Int? = null,
    val actionRes: Int? = null,
    val actionIsCancel: Boolean = false,
    val error: Boolean = false,
)

/**
 * 手写窗口模型/错误卡片状态解析（纯 JVM；无 Android View 依赖）。
 *
 * 关键语义：
 * - `PLUGIN_UNAVAILABLE`/`UNSUPPORTED`/`GMS_UNAVAILABLE` 不提供下载/重试操作，避免无插件或
 *   不支持设备时陷入下载失败循环；
 * - 下载中提供“取消下载”操作；
 * - 未下载/下载失败提供下载/重试操作，并在 `wifiOnly` 时显示仅 Wi-Fi 说明。
 */
object HandwritingStatusResolver {

    /**
     * 解析当前应展示的状态卡片。
     *
     * @param state Controller 状态。
     * @param modelState 后端模型状态。
     * @param wifiOnly 当前是否仅 Wi-Fi 下载。
     * @param hasInk Canvas/缓冲中是否已有笔迹。
     * @param sensitive 当前字段是否敏感/不可用手写（fail-closed）。
     * @param pluginUnavailable 插件可用性探测是否明确不可用（窗口级兜底）。
     * @return 展示规格；返回 `null` 表示隐藏状态卡片。
     */
    fun resolve(
        state: HandwritingState,
        modelState: HandwritingModelState,
        wifiOnly: Boolean,
        hasInk: Boolean,
        sensitive: Boolean,
        pluginUnavailable: Boolean = false,
    ): HandwritingStatusSpec? {
        if (sensitive) {
            return HandwritingStatusSpec(
                textRes = R.string.handwriting_sensitive_unavailable,
                error = true,
            )
        }
        if (pluginUnavailable) {
            return HandwritingStatusSpec(
                textRes = R.string.handwriting_plugin_or_gms_unavailable,
                error = true,
            )
        }
        if (state is HandwritingState.Error) {
            when (state.error) {
                HandwritingError.PLUGIN_UNAVAILABLE -> return HandwritingStatusSpec(
                    textRes = R.string.handwriting_plugin_or_gms_unavailable,
                    error = true,
                )
                HandwritingError.UNSUPPORTED -> return HandwritingStatusSpec(
                    textRes = R.string.handwriting_unsupported_or_plugin,
                    error = true,
                )
                HandwritingError.GMS_UNAVAILABLE -> return HandwritingStatusSpec(
                    textRes = R.string.handwriting_plugin_or_gms_unavailable,
                    error = true,
                )
                HandwritingError.DOWNLOAD_FAILED -> {
                    // GMS/模式不支持优先于通用下载失败，禁用下载/重试避免失败循环。
                    if (modelState == HandwritingModelState.GMS_UNAVAILABLE ||
                        modelState == HandwritingModelState.UNSUPPORTED
                    ) {
                        return modelStatusSpec(modelState, wifiOnly)
                    }
                    return HandwritingStatusSpec(
                        textRes = R.string.handwriting_model_failed,
                        detailRes = wifiOnly.takeIf { it }?.let {
                            R.string.handwriting_model_download_wifi_only
                        },
                        actionRes = R.string.handwriting_model_retry,
                        error = true,
                    )
                }
                HandwritingError.RECOGNITION_FAILED -> return HandwritingStatusSpec(
                    textRes = R.string.handwriting_recognition_failed,
                    error = true,
                )
                HandwritingError.CANCELLED,
                HandwritingError.DISPOSED -> Unit
            }
        }
        if (modelState != HandwritingModelState.READY) {
            return modelStatusSpec(modelState, wifiOnly)
        }
        if (state is HandwritingState.Recognizing) {
            return HandwritingStatusSpec(textRes = R.string.handwriting_recognizing)
        }
        if (state is HandwritingState.Candidates) {
            return null
        }
        if (state is HandwritingState.ModelRequired) {
            return modelStatusSpec(modelState, wifiOnly)
        }
        if (state is HandwritingState.Idle && !hasInk) {
            return HandwritingStatusSpec(textRes = R.string.handwriting_hint)
        }
        return null
    }

    /** 模型状态对应的卡片；READY 返回 null。 */
    private fun modelStatusSpec(
        modelState: HandwritingModelState,
        wifiOnly: Boolean,
    ): HandwritingStatusSpec? = when (modelState) {
        HandwritingModelState.READY -> null
        HandwritingModelState.NOT_DOWNLOADED -> HandwritingStatusSpec(
            textRes = R.string.handwriting_model_not_downloaded,
            detailRes = wifiOnly.takeIf { it }?.let {
                R.string.handwriting_model_download_wifi_only
            },
            actionRes = R.string.handwriting_model_download,
        )
        HandwritingModelState.DOWNLOADING -> HandwritingStatusSpec(
            textRes = R.string.handwriting_model_downloading,
            actionRes = R.string.handwriting_model_cancel,
            actionIsCancel = true,
        )
        HandwritingModelState.FAILED -> HandwritingStatusSpec(
            textRes = R.string.handwriting_model_failed,
            detailRes = wifiOnly.takeIf { it }?.let {
                R.string.handwriting_model_download_wifi_only
            },
            actionRes = R.string.handwriting_model_retry,
            error = true,
        )
        HandwritingModelState.UNSUPPORTED -> HandwritingStatusSpec(
            textRes = R.string.handwriting_unsupported_or_plugin,
            error = true,
        )
        HandwritingModelState.GMS_UNAVAILABLE -> HandwritingStatusSpec(
            textRes = R.string.handwriting_gms_unavailable,
            error = true,
        )
    }
}
