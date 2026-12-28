/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.fcitx.fcitx5.android.common.handwriting.HandwritingBackend
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest

/**
 * [HandwritingBackend] that delegates to the optional
 * `plugin:handwriting-mlkit` APK over the versioned AIDL provider.
 *
 * The main app carries no ML Kit dependency and no network permission; when
 * the plugin is missing or incompatible:
 * - [refreshModelState] maps the failure to
 *   [HandwritingModelState.UNSUPPORTED] in [modelState] without throwing;
 * - [recognize] and [downloadModel] throw
 *   [HandwritingException] with [HandwritingError.PLUGIN_UNAVAILABLE] or
 *   [HandwritingError.UNSUPPORTED].
 *
 * @param context context used to discover and bind the plugin service
 */
class PluginHandwritingBackend internal constructor(
    private val gateway: HandwritingProviderGateway,
) : HandwritingBackend {

    /** Creates a backend that binds the provider plugin on first use. */
    constructor(context: Context) : this(HandwritingProviderClient(context))

    private val _modelState = MutableStateFlow(HandwritingModelState.NOT_DOWNLOADED)
    override val modelState: StateFlow<HandwritingModelState> = _modelState.asStateFlow()

    @Volatile
    private var closed = false

    /**
     * Refreshes [modelState] via the provider.
     *
     * Missing plugin/incompatible plugin/query failures are reflected as
     * [HandwritingModelState.UNSUPPORTED] or [HandwritingModelState.FAILED]
     * and never throw; only cancellation is rethrown.
     *
     * @param mode mode whose model state should be refreshed
     */
    override suspend fun refreshModelState(mode: HandwritingMode) {
        if (closed) return
        val state = try {
            gateway.getModelState(mode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HandwritingException) {
            mapModelFailureState(e.error)
        } catch (e: Exception) {
            HandwritingModelState.FAILED
        }
        if (!closed) {
            _modelState.value = state
        }
    }

    /**
     * Downloads the model through the provider and mirrors progress into
     * [modelState].
     *
     * @param mode mode to download
     * @param wifiOnly Wi-Fi-only download flag
     * @throws HandwritingException PLUGIN_UNAVAILABLE, UNSUPPORTED,
     *   DOWNLOAD_FAILED or DISPOSED
     */
    override suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean) {
        checkOpen()
        val finalState = try {
            gateway.downloadModel(mode, wifiOnly) { state ->
                if (!closed) {
                    _modelState.value = state
                }
            }
        } catch (e: CancellationException) {
            if (!closed && _modelState.value == HandwritingModelState.DOWNLOADING) {
                _modelState.value = HandwritingModelState.NOT_DOWNLOADED
            }
            throw e
        } catch (e: HandwritingException) {
            updateFailureState(e.error)
            throw e
        } catch (e: Exception) {
            if (!closed) {
                _modelState.value = HandwritingModelState.FAILED
            }
            throw HandwritingException(
                HandwritingError.DOWNLOAD_FAILED,
                "Handwriting model download failed",
                e,
            )
        }
        if (!closed) {
            _modelState.value = finalState
        }
        when (finalState) {
            HandwritingModelState.READY -> return
            HandwritingModelState.UNSUPPORTED -> throw HandwritingException(
                HandwritingError.UNSUPPORTED,
                "Handwriting mode is unsupported",
            )
            HandwritingModelState.GMS_UNAVAILABLE -> throw HandwritingException(
                HandwritingError.GMS_UNAVAILABLE,
                "Google Play Services unavailable",
            )
            else -> throw HandwritingException(
                HandwritingError.DOWNLOAD_FAILED,
                "Handwriting model download failed",
            )
        }
    }

    /**
     * Recognizes [request] through the provider.
     *
     * Cancellation stops waiting and asks the provider to discard the request;
     * late callback results are ignored by the session.
     *
     * @param request request id, ink and mode
     * @return ranked, non-blank candidates
     * @throws HandwritingException PLUGIN_UNAVAILABLE, UNSUPPORTED,
     *   RECOGNITION_FAILED, CANCELLED, DISPOSED or a provider error
     */
    override suspend fun recognize(request: HandwritingRecognitionRequest): List<HandwritingCandidate> {
        checkOpen()
        val texts = try {
            gateway.recognize(request)
        } catch (e: CancellationException) {
            gateway.cancelWait(request.requestId)
            throw e
        } catch (e: HandwritingException) {
            if (e.error == HandwritingError.PLUGIN_UNAVAILABLE || e.error == HandwritingError.UNSUPPORTED) {
                updateModelState(HandwritingModelState.UNSUPPORTED)
            }
            throw e
        } catch (e: Exception) {
            throw HandwritingException(
                HandwritingError.RECOGNITION_FAILED,
                "Handwriting recognition failed",
                e,
            )
        }
        return HandwritingCandidate.fromRawTexts(texts)
    }

    /** Releases the provider connection; idempotent, pending calls fail with DISPOSED. */
    override fun close() {
        if (closed) return
        closed = true
        runCatching { gateway.close() }
    }

    /** Throws DISPOSED when the backend has been closed. */
    private fun checkOpen() {
        if (closed) {
            throw HandwritingException(HandwritingError.DISPOSED, "Handwriting backend is closed")
        }
    }

    /**
     * Maps a provider error to the model state shown on refresh failures.
     *
     * @param error provider error
     * @return UNSUPPORTED for missing/incompatible provider, FAILED otherwise
     */
    private fun mapModelFailureState(error: HandwritingError): HandwritingModelState = when (error) {
        HandwritingError.UNSUPPORTED, HandwritingError.PLUGIN_UNAVAILABLE -> HandwritingModelState.UNSUPPORTED
        else -> HandwritingModelState.FAILED
    }

    /**
     * Updates [modelState] after a failed download/recognition without
     * clobbering GMS/unsupported states.
     *
     * @param error provider error responsible for the failure
     */
    private fun updateFailureState(error: HandwritingError) {
        if (closed) return
        val current = _modelState.value
        _modelState.value = when {
            error == HandwritingError.GMS_UNAVAILABLE -> HandwritingModelState.GMS_UNAVAILABLE
            error == HandwritingError.UNSUPPORTED || error == HandwritingError.PLUGIN_UNAVAILABLE ->
                HandwritingModelState.UNSUPPORTED
            current == HandwritingModelState.GMS_UNAVAILABLE -> HandwritingModelState.GMS_UNAVAILABLE
            current == HandwritingModelState.UNSUPPORTED -> HandwritingModelState.UNSUPPORTED
            else -> HandwritingModelState.FAILED
        }
    }

    /**
     * Updates [modelState] unless the backend has been closed.
     *
     * @param state new model state
     */
    private fun updateModelState(state: HandwritingModelState) {
        if (!closed) {
            _modelState.value = state
        }
    }
}
