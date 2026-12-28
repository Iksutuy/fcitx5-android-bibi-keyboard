/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting

import kotlinx.coroutines.flow.StateFlow

/**
 * Recognition mode supported by the handwriting provider protocol.
 *
 * The numeric [code] is part of the AIDL wire protocol and must stay stable.
 * Codes 1 and 2 are reserved for future modes (English/Japanese); only
 * [CHINESE_SIMPLIFIED] is implemented and advertised by the current provider.
 *
 * @property code stable integer identifier exchanged over AIDL
 * @property languageTag BCP-47 language tag understood by ML Kit Digital Ink
 */
enum class HandwritingMode(val code: Int, val languageTag: String) {
    CHINESE_SIMPLIFIED(0, "zh-Hani-CN");

    companion object {
        /**
         * Compatibility alias for UI callers using PascalCase naming; identical
         * to [CHINESE_SIMPLIFIED].
         */
        val ChineseSimplified: HandwritingMode get() = CHINESE_SIMPLIFIED

        /**
         * Resolves a wire mode [code].
         *
         * @return the matching mode, or `null` when [code] is unknown/unsupported
         */
        fun fromCode(code: Int): HandwritingMode? = entries.firstOrNull { it.code == code }
    }
}

/**
 * One sampled ink point in the coordinate space of the writing area.
 *
 * @property x horizontal coordinate; must be finite
 * @property y vertical coordinate; must be finite
 * @property t timestamp in milliseconds relative to the first point of the same
 *   recognition session; must be non-negative
 * @throws IllegalArgumentException when a coordinate is not finite or [t] is negative
 */
data class HandwritingInkPoint(val x: Float, val y: Float, val t: Long) {
    init {
        require(x.isFinite() && y.isFinite()) { "Ink point coordinates must be finite" }
        require(t >= 0L) { "Ink point timestamp must be non-negative" }
    }
}

/**
 * One continuous stroke made of ordered sample points.
 *
 * @property points non-empty list of sampled points
 * @throws IllegalArgumentException when [points] is empty
 */
data class HandwritingStroke(val points: List<HandwritingInkPoint>) {
    init {
        require(points.isNotEmpty()) { "Handwriting stroke must contain at least one point" }
    }
}

/**
 * A complete handwriting input session: all strokes plus the writing area.
 *
 * @property strokes non-empty ordered strokes
 * @property width writing area width in the same coordinate space as the points
 * @property height writing area height in the same coordinate space as the points
 * @throws IllegalArgumentException when strokes or dimensions are invalid
 */
data class HandwritingInk(
    val strokes: List<HandwritingStroke>,
    val width: Float,
    val height: Float,
) {
    init {
        require(strokes.isNotEmpty()) { "Handwriting ink must contain at least one stroke" }
        require(width.isFinite() && width > 0f) {
            "Handwriting writing-area width must be finite and positive"
        }
        require(height.isFinite() && height > 0f) {
            "Handwriting writing-area height must be finite and positive"
        }
    }

    /** Total number of sample points across all strokes. */
    val pointCount: Int get() = strokes.sumOf { it.points.size }
}

/**
 * One recognition candidate.
 *
 * @property text non-blank candidate text
 * @throws IllegalArgumentException when [text] is blank
 */
data class HandwritingCandidate(val text: String) {
    init {
        require(text.isNotBlank()) { "Handwriting candidate text must not be blank" }
    }

    companion object {
        /**
         * Converts raw candidate texts into [HandwritingCandidate]s, dropping blank
         * entries and duplicates while preserving rank order.
         *
         * @param texts candidate texts as returned by a backend/provider
         * @return immutable list of valid candidates in the original order
         */
        fun fromRawTexts(texts: Iterable<String>): List<HandwritingCandidate> {
            val result = ArrayList<HandwritingCandidate>()
            val seen = HashSet<String>()
            for (text in texts) {
                if (text.isBlank()) continue
                if (!seen.add(text)) continue
                result.add(HandwritingCandidate(text))
            }
            return result
        }
    }
}

/**
 * State of the recognition model for the current mode.
 *
 * Wire codes come from [IHandwritingRecognitionProvider] so the AIDL protocol
 * remains the single source of truth.
 *
 * @property wireCode code exchanged over AIDL
 */
enum class HandwritingModelState(val wireCode: Int) {
    READY(IHandwritingRecognitionProvider.MODEL_STATE_READY),
    NOT_DOWNLOADED(IHandwritingRecognitionProvider.MODEL_STATE_NOT_DOWNLOADED),
    DOWNLOADING(IHandwritingRecognitionProvider.MODEL_STATE_DOWNLOADING),
    FAILED(IHandwritingRecognitionProvider.MODEL_STATE_FAILED),
    UNSUPPORTED(IHandwritingRecognitionProvider.MODEL_STATE_UNSUPPORTED),
    GMS_UNAVAILABLE(IHandwritingRecognitionProvider.MODEL_STATE_GMS_UNAVAILABLE);

    /** Whether this state is terminal (anything except [DOWNLOADING]). */
    val isTerminal: Boolean get() = this != DOWNLOADING

    companion object {
        /**
         * Resolves a wire state code.
         *
         * @return matching state, or `null` for an unknown code
         */
        fun fromWireCode(code: Int): HandwritingModelState? =
            entries.firstOrNull { it.wireCode == code }
    }
}

/**
 * Typed error codes shared by backends, AIDL callbacks and the UI.
 *
 * Wire codes come from [IHandwritingRecognitionProvider].
 *
 * @property wireCode code exchanged over AIDL
 */
enum class HandwritingError(val wireCode: Int) {
    DOWNLOAD_FAILED(IHandwritingRecognitionProvider.ERROR_DOWNLOAD_FAILED),
    RECOGNITION_FAILED(IHandwritingRecognitionProvider.ERROR_RECOGNITION_FAILED),
    CANCELLED(IHandwritingRecognitionProvider.ERROR_CANCELLED),
    DISPOSED(IHandwritingRecognitionProvider.ERROR_DISPOSED),
    PLUGIN_UNAVAILABLE(IHandwritingRecognitionProvider.ERROR_PLUGIN_UNAVAILABLE),
    UNSUPPORTED(IHandwritingRecognitionProvider.ERROR_UNSUPPORTED),
    GMS_UNAVAILABLE(IHandwritingRecognitionProvider.ERROR_GMS_UNAVAILABLE);

    companion object {
        /**
         * Resolves a wire error code.
         *
         * @return matching error, or `null` for an unknown code
         */
        fun fromWireCode(code: Int): HandwritingError? =
            entries.firstOrNull { it.wireCode == code }
    }
}

/**
 * Typed failure thrown by [HandwritingBackend] implementations.
 *
 * Messages must never contain ink points or candidate text.
 *
 * @property error protocol/domain error code
 * @property message optional diagnostic message without user input
 * @property cause underlying failure, if any
 */
class HandwritingException(
    val error: HandwritingError,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message ?: error.name, cause)

/**
 * A recognition request identified by [requestId].
 *
 * The id is echoed by provider callbacks and used for cancellation and for
 * dropping stale queued requests. Callers should use monotonically increasing
 * ids within one backend session; a newer request supersedes older pending
 * ones in provider queues.
 *
 * @property requestId caller/protocol correlation id
 * @property ink ink strokes and writing area
 * @property mode recognition mode
 */
data class HandwritingRecognitionRequest(
    val requestId: Long,
    val ink: HandwritingInk,
    val mode: HandwritingMode,
)

/**
 * UI-facing handwriting backend contract; implementations must not expose
 * ML Kit or plugin-specific types.
 *
 * Cancellation only stops waiting and discards late results; it never aborts
 * native recognition in flight.
 */
interface HandwritingBackend {
    /** Latest known model state for the current mode. */
    val modelState: StateFlow<HandwritingModelState>

    /**
     * Refreshes [modelState] for [mode].
     *
     * Provider availability problems (missing plugin, unsupported mode,
     * unavailable GMS, query failure) are reflected in [modelState] and do not
     * throw. Cancellation is rethrown as `CancellationException`.
     *
     * @param mode mode whose model state should be refreshed
     */
    suspend fun refreshModelState(mode: HandwritingMode)

    /**
     * Downloads the model for [mode], updating [modelState] while it runs.
     *
     * @param mode mode whose model should be downloaded
     * @param wifiOnly ask the provider to download only over Wi-Fi
     * @throws HandwritingException on failure; [HandwritingError.PLUGIN_UNAVAILABLE]
     *   or [HandwritingError.UNSUPPORTED] when the provider is missing/incompatible,
     *   otherwise [HandwritingError.DOWNLOAD_FAILED]
     */
    suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean)

    /**
     * Recognizes [request].
     *
     * @param request request id, ink and mode
     * @return ranked, non-blank candidates
     * @throws HandwritingException on failure; cancellation only stops waiting
     */
    suspend fun recognize(request: HandwritingRecognitionRequest): List<HandwritingCandidate>

    /**
     * Releases resources; idempotent. Pending recognition requests and any
     * in-flight model download fail with [HandwritingError.DISPOSED], and
     * callbacks/model-state updates after close are suppressed.
     */
    fun close()
}
