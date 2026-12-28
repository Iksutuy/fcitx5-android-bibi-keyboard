/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState

/**
 * 手写输入状态机（纯 JVM，不依赖 Android/ML Kit 类型）。
 *
 * - [Idle]：有/无笔迹但空闲（初始/清理/提交后）；
 * - [Drawing]：正在书写或抬手后等待 debounce；
 * - [Recognizing]：已有请求排队或识别在途；
 * - [Candidates]：识别成功并展示候选；
 * - [Error]：识别/下载失败（保留笔迹以便重试或继续书写）；
 * - [ModelRequired]：模型未就绪（未下载/下载中/失败/不支持/GMS 不可用），不调用 recognizer。
 */
sealed interface HandwritingState {
    /** 空闲。 */
    data object Idle : HandwritingState

    /** 书写中（或已抬手等待 debounce 自动识别）。 */
    data object Drawing : HandwritingState

    /** 识别中（请求排队或后端在途）。 */
    data object Recognizing : HandwritingState

    /**
     * 候选结果。
     *
     * @property candidates 候选列表（非空，保持后端返回顺序）。
     */
    data class Candidates(val candidates: List<HandwritingCandidate>) : HandwritingState

    /**
     * 错误状态；不自动清空笔迹，窗口保留笔迹供重试/继续书写。
     *
     * @property error 错误类别。
     */
    data class Error(val error: HandwritingError) : HandwritingState

    /**
     * 模型未就绪，需要下载/重试/提示插件或 GMS 不可用。
     *
     * @property modelState 当前模型状态（非 READY）。
     */
    data class ModelRequired(val modelState: HandwritingModelState) : HandwritingState
}
