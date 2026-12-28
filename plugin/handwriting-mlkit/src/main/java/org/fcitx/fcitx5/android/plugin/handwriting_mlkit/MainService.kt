/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.plugin.handwriting_mlkit

import android.app.Service
import android.content.Context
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
 * Optional plugin service exposing ML Kit providers through the custom AIDL
 * contract.
 *
 * The service intentionally does not extend `FcitxPluginService`: the legacy
 * plugin service returns a Messenger binder, whereas the handwriting protocol
 * is a custom AIDL interface on its own action. `plugin.xml` therefore sets
 * `hasService=false` so the main app does not attempt the legacy Messenger
 * connection.
 *
 * Each client session token gets an isolated [ProviderSession] (backend queue,
 * recognizer, model state and close lifecycle). Callbacks for cancelled or
 * closed sessions are suppressed.
 */
class MainService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessions = HandwritingSessionRegistry<ProviderSession>(
        create = { ProviderSession(applicationContext) },
        dispose = { it.close() },
    )

    /**
     * Returns (creating lazily) the session for [token].
     *
     * @param token client session token, may be null/blank for malformed calls
     * @return session or null when the token is invalid or creation fails
     */
    private fun sessionFor(token: String?): ProviderSession? {
        if (token.isNullOrBlank()) return null
        return try {
            sessions.getOrCreate(token)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Returns an existing session without creating a new backend.
     *
     * @param token client session token
     * @return existing session or null
     */
    private fun existingSession(token: String?): ProviderSession? =
        sessions.get(token.orEmpty())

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
        try {
            callback?.onResult(requestId, candidates)
        } catch (e: Exception) {
            // Client binder died; nothing else to do.
        }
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
        try {
            callback?.onError(requestId, error.wireCode)
        } catch (e: Exception) {
            // Client binder died; nothing else to do.
        }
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
        try {
            callback?.onModelState(mode, state.wireCode)
        } catch (e: Exception) {
            // Client binder died; nothing else to do.
        }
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
        try {
            callback?.onError(mode, error.wireCode)
        } catch (e: Exception) {
            // Client binder died; nothing else to do.
        }
    }

    private val binder = object : IHandwritingRecognitionProvider.Stub() {
        override fun getProtocolVersion(): Int = HandwritingProtocol.PROTOCOL_VERSION

        override fun getProviderId(): String = HandwritingProtocol.PROVIDER_ID

        override fun getSupportedModes(): IntArray =
            HandwritingMode.entries.map { it.code }.toIntArray()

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
            val session = sessionFor(sessionToken)
            if (session == null) {
                safeRecognitionError(callback, requestId, HandwritingError.UNSUPPORTED)
                return
            }
            session.startRequest(requestId)
            val request = HandwritingRecognitionRequest(requestId, ink, modeValue)
            serviceScope.launch {
                val outcome: Result<Array<String>> = try {
                    Result.success(
                        session.backend.recognize(request).map { it.text }.toTypedArray()
                    )
                } catch (e: HandwritingException) {
                    Result.failure(e)
                } catch (e: CancellationException) {
                    Result.failure(
                        HandwritingException(
                            HandwritingError.CANCELLED,
                            "Handwriting recognition cancelled",
                            e,
                        )
                    )
                } catch (e: Exception) {
                    Result.failure(
                        HandwritingException(
                            HandwritingError.RECOGNITION_FAILED,
                            "Handwriting recognition failed",
                            e,
                        )
                    )
                }
                if (!session.takeRecognitionDelivery(requestId)) {
                    return@launch
                }
                outcome.fold(
                    onSuccess = { candidates ->
                        safeRecognitionResult(callback, requestId, candidates)
                    },
                    onFailure = { error ->
                        val code = (error as? HandwritingException)?.error
                            ?: HandwritingError.RECOGNITION_FAILED
                        safeRecognitionError(callback, requestId, code)
                    },
                )
            }
        }

        override fun cancelWait(requestId: Long, sessionToken: String?) {
            existingSession(sessionToken)?.cancelRequest(requestId)
        }

        override fun getModelState(mode: Int, sessionToken: String?): Int {
            val modeValue = HandwritingMode.fromCode(mode)
                ?: return HandwritingModelState.UNSUPPORTED.wireCode
            val session = sessionFor(sessionToken)
                ?: return HandwritingModelState.FAILED.wireCode
            return try {
                val refreshed = runBlocking {
                    withTimeoutOrNull(GET_MODEL_STATE_TIMEOUT_MS) {
                        session.backend.refreshModelState(modeValue)
                        true
                    }
                }
                if (refreshed == true) {
                    session.backend.modelState.value.wireCode
                } else {
                    // A timed-out query must not look like a healthy state.
                    HandwritingModelState.FAILED.wireCode
                }
            } catch (e: Exception) {
                HandwritingModelState.FAILED.wireCode
            }
        }

        override fun downloadModel(
            mode: Int,
            wifiOnly: Boolean,
            sessionToken: String?,
            callback: IHandwritingModelCallback?,
        ) {
            val modeValue = HandwritingMode.fromCode(mode)
            if (modeValue == null) {
                safeModelError(callback, mode, HandwritingError.UNSUPPORTED)
                return
            }
            val session = sessionFor(sessionToken)
            if (session == null) {
                safeModelError(callback, mode, HandwritingError.UNSUPPORTED)
                return
            }
            if (session.canSendModelCallback()) {
                safeModelState(callback, mode, HandwritingModelState.DOWNLOADING)
            }
            serviceScope.launch {
                val outcome: Result<Unit> = try {
                    session.backend.downloadModel(modeValue, wifiOnly)
                    Result.success(Unit)
                } catch (e: HandwritingException) {
                    Result.failure(e)
                } catch (e: CancellationException) {
                    Result.failure(
                        HandwritingException(
                            HandwritingError.CANCELLED,
                            "Handwriting model download cancelled",
                            e,
                        )
                    )
                } catch (e: Exception) {
                    Result.failure(
                        HandwritingException(
                            HandwritingError.DOWNLOAD_FAILED,
                            "Handwriting model download failed",
                            e,
                        )
                    )
                }
                if (!session.canSendModelCallback()) {
                    return@launch
                }
                outcome.fold(
                    onSuccess = {
                        // Success has exactly one terminal callback: READY.
                        safeModelState(callback, mode, HandwritingModelState.READY)
                    },
                    onFailure = { error ->
                        // Failure has no terminal state callback, only onError.
                        val code = (error as? HandwritingException)?.error
                            ?: HandwritingError.DOWNLOAD_FAILED
                        safeModelError(callback, mode, code)
                    },
                )
            }
        }

        override fun close(sessionToken: String?) {
            sessions.closeSession(sessionToken.orEmpty())
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        sessions.closeAll()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        sessions.closeAll()
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        /** Upper bound for the synchronous model-state query on a binder thread. */
        const val GET_MODEL_STATE_TIMEOUT_MS = 5_000L
    }
}

/**
 * State owned by one client session token: an isolated backend plus request
 * lifecycle tracking for callback suppression.
 *
 * @param context application context used by the ML Kit backend
 */
private class ProviderSession(context: Context) {
    private val tracker = HandwritingRequestTracker()
    val backend = MlKitHandwritingBackend(context)

    /**
     * Records a recognition request before work is launched.
     *
     * @param requestId request id scoped to this session
     */
    fun startRequest(requestId: Long) = tracker.start(requestId)

    /**
     * Cancels waiting for [requestId] and suppresses its late callback.
     *
     * @param requestId request id to cancel
     */
    fun cancelRequest(requestId: Long) {
        tracker.cancel(requestId)
        backend.cancelWait(requestId)
    }

    /**
     * Returns whether the recognition callback for [requestId] may be sent.
     *
     * @param requestId finished request id
     */
    fun takeRecognitionDelivery(requestId: Long): Boolean =
        tracker.takeRecognitionDelivery(requestId)

    /**
     * Returns whether model callbacks may still be sent for this session.
     */
    fun canSendModelCallback(): Boolean = tracker.acceptModelCallback()

    /** Closes the tracker first so no callback can escape, then the backend. */
    fun close() {
        tracker.close()
        backend.close()
    }
}
