/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.plugin.handwriting_mlkit

import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingProtocol
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest
import org.fcitx.fcitx5.android.common.handwriting.HandwritingWireCodec
import org.fcitx.fcitx5.android.common.handwriting.IHandwritingModelCallback
import org.fcitx.fcitx5.android.common.handwriting.IHandwritingRecognitionCallback
import org.fcitx.fcitx5.android.common.handwriting.IHandwritingRecognitionProvider
import org.fcitx.fcitx5.android.handwriting.mlkit.MlKitHandwritingBackend

/**
 * Optional plugin service exposing [MlKitHandwritingBackend] through the
 * custom AIDL provider contract.
 *
 * This service intentionally does not extend `FcitxPluginService`: the legacy
 * plugin service returns a Messenger binder, whereas the handwriting provider
 * needs its own AIDL binder on the `${mainApplicationId}.plugin.HANDWRITING`
 * action protected by the signature-level PLUGIN permission.
 */
class MainService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val backendLock = Any()

    @Volatile
    private var backend: MlKitHandwritingBackend? = null

    /**
     * Returns the lazily created ML Kit backend.
     *
     * @return backend bound to the application context
     */
    private fun backend(): MlKitHandwritingBackend = synchronized(backendLock) {
        backend ?: MlKitHandwritingBackend(applicationContext).also { backend = it }
    }

    /**
     * Returns the backend only if it has already been created.
     *
     * @return existing backend or null
     */
    private fun backendIfCreated(): MlKitHandwritingBackend? = synchronized(backendLock) {
        backend
    }

    /** Closes and drops the current backend, if any. */
    private fun closeBackend() {
        val current = synchronized(backendLock) {
            val existing = backend
            backend = null
            existing
        }
        runCatching { current?.close() }
    }

    /**
     * Sends a recognition result to the client, ignoring a dead binder.
     *
     * @param callback client callback, may be null
     * @param requestId echoed request id
     * @param candidates candidate texts in rank order
     */
    private fun safeRecognitionResult(
        callback: IHandwritingRecognitionCallback?,
        requestId: Long,
        candidates: Array<String>,
    ) {
        runCatching { callback?.onResult(requestId, candidates) }
    }

    /**
     * Sends a recognition error to the client, ignoring a dead binder.
     *
     * @param callback client callback, may be null
     * @param requestId echoed request id
     * @param error mapped error
     */
    private fun safeRecognitionError(
        callback: IHandwritingRecognitionCallback?,
        requestId: Long,
        error: HandwritingError,
    ) {
        runCatching { callback?.onError(requestId, error.wireCode) }
    }

    /**
     * Sends a model state update to the client, ignoring a dead binder.
     *
     * @param callback client callback, may be null
     * @param mode echoed mode code
     * @param state mapped model state
     */
    private fun safeModelState(
        callback: IHandwritingModelCallback?,
        mode: Int,
        state: HandwritingModelState,
    ) {
        runCatching { callback?.onModelState(mode, state.wireCode) }
    }

    /**
     * Sends a model error to the client, ignoring a dead binder.
     *
     * @param callback client callback, may be null
     * @param mode echoed mode code
     * @param error mapped error
     */
    private fun safeModelError(
        callback: IHandwritingModelCallback?,
        mode: Int,
        error: HandwritingError,
    ) {
        runCatching { callback?.onError(mode, error.wireCode) }
    }

    private val binder = object : IHandwritingRecognitionProvider.Stub() {
        override fun getProtocolVersion(): Int = HandwritingProtocol.PROTOCOL_VERSION

        override fun getProviderId(): String = HandwritingProtocol.PROVIDER_ID

        override fun getSupportedModes(): IntArray =
            HandwritingMode.entries.map { it.code }.toIntArray()

        override fun recognize(
            requestId: Long,
            xs: FloatArray?,
            ys: FloatArray?,
            ts: LongArray?,
            strokeEnds: IntArray?,
            width: Float,
            height: Float,
            mode: Int,
            callback: IHandwritingRecognitionCallback?,
        ) {
            val modeValue = HandwritingMode.fromCode(mode)
            if (modeValue == null) {
                safeRecognitionError(callback, requestId, HandwritingError.UNSUPPORTED)
                return
            }
            val ink = try {
                HandwritingWireCodec.decode(xs, ys, ts, strokeEnds, width, height)
            } catch (e: IllegalArgumentException) {
                safeRecognitionError(callback, requestId, HandwritingError.RECOGNITION_FAILED)
                return
            }
            val request = HandwritingRecognitionRequest(requestId, ink, modeValue)
            serviceScope.launch {
                try {
                    val candidates = backend().recognize(request)
                    safeRecognitionResult(
                        callback,
                        requestId,
                        candidates.map { it.text }.toTypedArray()
                    )
                } catch (e: HandwritingException) {
                    safeRecognitionError(callback, requestId, e.error)
                } catch (e: CancellationException) {
                    safeRecognitionError(callback, requestId, HandwritingError.CANCELLED)
                } catch (e: Throwable) {
                    safeRecognitionError(callback, requestId, HandwritingError.RECOGNITION_FAILED)
                }
            }
        }

        override fun cancelWait(requestId: Long) {
            backendIfCreated()?.cancelWait(requestId)
        }

        override fun getModelState(mode: Int): Int {
            val modeValue = HandwritingMode.fromCode(mode)
                ?: return HandwritingModelState.UNSUPPORTED.wireCode
            val current = backend()
            return try {
                runBlocking {
                    withTimeoutOrNull(GET_MODEL_STATE_TIMEOUT_MS) {
                        current.refreshModelState(modeValue)
                    }
                }
                current.modelState.value.wireCode
            } catch (e: Throwable) {
                HandwritingModelState.FAILED.wireCode
            }
        }

        override fun downloadModel(
            mode: Int,
            wifiOnly: Boolean,
            callback: IHandwritingModelCallback?,
        ) {
            val modeValue = HandwritingMode.fromCode(mode)
            if (modeValue == null) {
                safeModelState(callback, mode, HandwritingModelState.UNSUPPORTED)
                safeModelError(callback, mode, HandwritingError.UNSUPPORTED)
                return
            }
            safeModelState(callback, mode, HandwritingModelState.DOWNLOADING)
            serviceScope.launch {
                val current = backend()
                try {
                    current.downloadModel(modeValue, wifiOnly)
                    safeModelState(callback, mode, current.modelState.value)
                } catch (e: HandwritingException) {
                    safeModelState(callback, mode, current.modelState.value)
                    safeModelError(callback, mode, e.error)
                } catch (e: Throwable) {
                    safeModelState(callback, mode, HandwritingModelState.FAILED)
                    safeModelError(callback, mode, HandwritingError.DOWNLOAD_FAILED)
                }
            }
        }

        override fun close() {
            closeBackend()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        closeBackend()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        closeBackend()
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        /** Upper bound for the synchronous model-state query on a binder thread. */
        const val GET_MODEL_STATE_TIMEOUT_MS = 5_000L
    }
}
