/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState

/**
 * 手写识别触发的纯 JVM 策略。
 *
 * 集中管理 debounce 默认值与边界、以及“何时允许真正调用后端 recognize”的判定；Controller 与
 * 单测共用，避免把隐私/模型判断散落在 UI 或 Android 代码中。
 */
object HandwritingRecognitionPolicy {
    /** 抬手后自动识别的默认空闲 debounce（毫秒）；Task 0 可调，初值 600ms。 */
    const val DEFAULT_PAUSE_MS = 600L

    /** 允许的最小 pause（毫秒）。 */
    const val MIN_PAUSE_MS = 0L

    /** 允许的最大 pause（毫秒），避免异常配置导致长时间不识别。 */
    const val MAX_PAUSE_MS = 5_000L

    /**
     * 规范化 pauseMs。
     *
     * @param pauseMs 期望的 debounce 毫秒数。
     * @return 限制在 [[MIN_PAUSE_MS], [MAX_PAUSE_MS]] 内的值。
     */
    fun normalizePauseMs(pauseMs: Long): Long = pauseMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS)

    /**
     * 是否允许发起一次真实识别。
     *
     * 必须同时满足：存在笔迹、当前不是敏感输入、模型已就绪。模型未就绪时绝不调用 recognizer。
     *
     * @param hasInk 是否存在笔迹。
     * @param sensitive 当前输入框是否密码/敏感。
     * @param modelState 当前模型状态。
     * @return 允许识别返回 true。
     */
    fun canRecognize(
        hasInk: Boolean,
        sensitive: Boolean,
        modelState: HandwritingModelState,
    ): Boolean = hasInk && !sensitive && modelState == HandwritingModelState.READY

    /**
     * 抬手后是否应安排自动识别。
     *
     * 模型是否就绪不在此时判定（由真正出队前再次校验），避免下载完成前丢弃笔迹。
     *
     * @param hasInk 是否存在笔迹。
     * @param sensitive 是否敏感输入。
     * @return 应安排 debounce 返回 true。
     */
    fun shouldScheduleAutoRecognition(hasInk: Boolean, sensitive: Boolean): Boolean =
        hasInk && !sensitive
}
