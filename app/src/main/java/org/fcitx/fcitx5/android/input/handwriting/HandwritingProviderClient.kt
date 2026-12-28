/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.fcitx.fcitx5.android.BuildConfig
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
import java.util.UUID

/**
 * Internal transport contract used by [PluginHandwritingBackend].
 *
 * The production implementation is [HandwritingProviderClient] (AIDL over a
 * bound plugin service); JVM tests substitute a fake gateway.
 */
internal interface HandwritingProviderGateway : AutoCloseable {
    /** Queries and returns the provider's current model state. */
    suspend fun getModelState(mode: HandwritingMode): HandwritingModelState

    /** Starts a model download and reports progress/terminal state via [onState]. */
    suspend fun downloadModel(
        mode: HandwritingMode,
        wifiOnly: Boolean,
        onState: (HandwritingModelState) -> Unit,
    ): HandwritingModelState

    /** Sends one recognition request and returns raw candidate texts. */
    suspend fun recognize(request: HandwritingRecognitionRequest): List<String>

    /** Asks the provider to stop waiting for [requestId]. */
    fun cancelWait(requestId: Long)

    /** Releases the connection/provider resources. */
    override fun close()
}

/**
 * Creates AIDL callback objects; isolated so session logic can be tested with
 * fake callbacks without Android Binder.
 */
internal interface HandwritingProviderCallbackFactory {
    /**
     * Creates the callback passed to [IHandwritingRecognitionProvider.recognize].
     *
     * @param handleResult invoked with request id and candidate texts
     * @param handleError invoked with request id and wire error code
     */
    fun createRecognitionCallback(
        handleResult: (requestId: Long, candidates: List<String>) -> Unit,
        handleError: (requestId: Long, errorCode: Int) -> Unit,
    ): IHandwritingRecognitionCallback

    /**
     * Creates the callback passed to [IHandwritingRecognitionProvider.downloadModel].
     *
     * @param handleState invoked with mode code and model state wire code
     * @param handleError invoked with mode code and wire error code
     */
    fun createModelCallback(
        handleState: (mode: Int, state: Int) -> Unit,
        handleError: (mode: Int, errorCode: Int) -> Unit,
    ): IHandwritingModelCallback
}

/**
 * AIDL session bound to one provider binder.
 *
 * Performs the protocol handshake, maps AIDL callbacks to suspensions, keeps
 * request/download correlation state, and fails pending calls on close or
 * binder loss. It contains no Android framework calls beyond the AIDL
 * interfaces, so it is unit-testable with fake AIDL/providers.
 */
internal class HandwritingProviderSession private constructor(
    private val provider: IHandwritingRecognitionProvider,
    private val callbackFactory: HandwritingProviderCallbackFactory,
    private val supportedModes: Set<HandwritingMode>,
    private val onTransportFailure: () -> Unit,
    internal val sessionToken: String,
    private val recognizeTimeoutMs: Long,
    private val downloadTimeoutMs: Long,
) {
    companion object {
        /** Default wait for one recognition callback before failing the call. */
        const val DEFAULT_RECOGNIZE_TIMEOUT_MS = 15_000L

        /** Default wait for a model download callback before failing the call. */
        const val DEFAULT_DOWNLOAD_TIMEOUT_MS = 600_000L

        /**
         * Performs the protocol handshake and creates a session.
         *
         * @param provider bound AIDL provider proxy
         * @param callbackFactory factory for callback objects
         * @param onTransportFailure invoked when a binder call fails
         * @param recognizeTimeoutMs callback wait timeout for recognition
         * @param downloadTimeoutMs callback wait timeout for model downloads
         * @return ready-to-use session
         * @throws HandwritingException PLUGIN_UNAVAILABLE on binder failure,
         *   UNSUPPORTED on protocol version/provider id mismatch
         */
        fun create(
            provider: IHandwritingRecognitionProvider,
            callbackFactory: HandwritingProviderCallbackFactory,
            onTransportFailure: () -> Unit = {},
            recognizeTimeoutMs: Long = DEFAULT_RECOGNIZE_TIMEOUT_MS,
            downloadTimeoutMs: Long = DEFAULT_DOWNLOAD_TIMEOUT_MS,
        ): HandwritingProviderSession {
            val version = try {
                provider.getProtocolVersion()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw HandwritingException(
                    HandwritingError.PLUGIN_UNAVAILABLE,
                    "Cannot read handwriting provider protocol version",
                    e,
                )
            }
            if (version != HandwritingProtocol.PROTOCOL_VERSION) {
                throw HandwritingException(
                    HandwritingError.UNSUPPORTED,
                    "Unsupported handwriting provider protocol version",
                )
            }
            val providerId = try {
                provider.getProviderId()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw HandwritingException(
                    HandwritingError.PLUGIN_UNAVAILABLE,
                    "Cannot read handwriting provider id",
                    e,
                )
            }
            if (providerId != HandwritingProtocol.PROVIDER_ID) {
                throw HandwritingException(
                    HandwritingError.UNSUPPORTED,
                    "Unexpected handwriting provider id",
                )
            }
            val modes = try {
                provider.getSupportedModes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw HandwritingException(
                    HandwritingError.PLUGIN_UNAVAILABLE,
                    "Cannot read handwriting provider modes",
                    e,
                )
            }
            val supported = (modes ?: IntArray(0))
                .toList()
                .mapNotNull { HandwritingMode.fromCode(it) }
                .toSet()
            return HandwritingProviderSession(
                provider = provider,
                callbackFactory = callbackFactory,
                supportedModes = supported,
                onTransportFailure = onTransportFailure,
                sessionToken = UUID.randomUUID().toString(),
                recognizeTimeoutMs = recognizeTimeoutMs,
                downloadTimeoutMs = downloadTimeoutMs,
            )
        }
    }

    private class PendingCall<T>(val token: Any, val deferred: CompletableDeferred<T>)

    private val lock = Any()
    private var closed = false
    private val pendingRecognition = mutableMapOf<Long, PendingCall<List<String>>>()
    private val pendingDownloads = mutableMapOf<HandwritingMode, PendingCall<HandwritingModelState>>()

    /**
     * Returns whether the provider advertised [mode] during the handshake.
     *
     * @param mode mode to check
     */
    fun isModeSupported(mode: HandwritingMode): Boolean = mode in supportedModes

    /**
     * Queries the provider for the current model state of [mode].
     *
     * @param mode recognition mode
     * @return mapped model state; unsupported mode returns UNSUPPORTED
     * @throws HandwritingException DISPOSED, PLUGIN_UNAVAILABLE
     */
    fun getModelState(mode: HandwritingMode): HandwritingModelState {
        ensureOpen()
        if (!isModeSupported(mode)) return HandwritingModelState.UNSUPPORTED
        val code = try {
            provider.getModelState(mode.code, sessionToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw transportFailure("Cannot query handwriting model state", e)
        }
        return HandwritingModelState.fromWireCode(code) ?: HandwritingModelState.FAILED
    }

    /**
     * Sends one recognition request and waits for its callback.
     *
     * Cancellation removes local correlation; the caller/backend is expected
     * to invoke [cancelWait] to tell the provider to discard the request.
     *
     * @param request request id, ink and mode
     * @return raw candidate texts in rank order
     * @throws HandwritingException UNSUPPORTED, DISPOSED, CANCELLED,
     *   PLUGIN_UNAVAILABLE or a provider-reported error
     */
    suspend fun recognize(request: HandwritingRecognitionRequest): List<String> {
        ensureOpen()
        if (!isModeSupported(request.mode)) {
            throw HandwritingException(HandwritingError.UNSUPPORTED, "Unsupported handwriting mode")
        }
        val wire = HandwritingWireCodec.encode(request.ink)
        val requestId = request.requestId
        val token = Any()
        val deferred = CompletableDeferred<List<String>>()
        val call = PendingCall(token, deferred)
        synchronized(lock) {
            if (closed) {
                throw HandwritingException(HandwritingError.DISPOSED, "Handwriting provider session is closed")
            }
            pendingRecognition.put(requestId, call)?.deferred?.completeExceptionally(
                HandwritingException(HandwritingError.CANCELLED, "Recognition request superseded")
            )
        }
        val callback = callbackFactory.createRecognitionCallback(
            handleResult = { id, candidates ->
                val pending = removeRecognitionIfCurrent(id, token)
                pending?.complete(candidates)
            },
            handleError = { id, code ->
                val pending = removeRecognitionIfCurrent(id, token)
                pending?.completeExceptionally(
                    HandwritingException(
                        HandwritingError.fromWireCode(code) ?: HandwritingError.RECOGNITION_FAILED,
                        "Handwriting provider recognition failed",
                    )
                )
            },
        )
        try {
            provider.recognize(
                requestId,
                sessionToken,
                wire.xs,
                wire.ys,
                wire.ts,
                wire.strokeEnds,
                request.ink.width,
                request.ink.height,
                request.mode.code,
                callback,
            )
        } catch (e: CancellationException) {
            removeRecognitionIfCurrent(requestId, token)
            throw e
        } catch (e: Exception) {
            throw transportFailure("Handwriting provider unavailable", e)
        }
        val result = try {
            withTimeoutOrNull(recognizeTimeoutMs) { deferred.await() }
        } catch (e: CancellationException) {
            removeRecognitionIfCurrent(requestId, token)
            throw e
        }
        if (result == null) {
            removeRecognitionIfCurrent(requestId, token)
            try {
                provider.cancelWait(requestId, sessionToken)
            } catch (e: Exception) {
                // Best effort; the local waiter has already been completed.
            }
            throw HandwritingException(
                HandwritingError.RECOGNITION_FAILED,
                "Handwriting recognition timed out",
            )
        }
        return result
    }

    /**
     * Stops waiting for [requestId], completes any local waiter with CANCELLED
     * and asks the provider to discard the request. Best effort: never throws.
     *
     * @param requestId request id to cancel
     */
    fun cancelWait(requestId: Long) {
        val pending = synchronized(lock) { pendingRecognition.remove(requestId) }
        pending?.deferred?.completeExceptionally(
            HandwritingException(HandwritingError.CANCELLED, "Recognition wait cancelled")
        )
        if (synchronized(lock) { closed }) return
        try {
            provider.cancelWait(requestId, sessionToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onConnectionLost(HandwritingError.PLUGIN_UNAVAILABLE)
            onTransportFailure()
        }
    }

    /**
     * Requests a model download and waits for a terminal state.
     *
     * @param mode mode to download
     * @param wifiOnly Wi-Fi-only download flag forwarded to the provider
     * @param onState invoked for progress and terminal states
     * @return terminal model state
     * @throws HandwritingException UNSUPPORTED, DISPOSED, PLUGIN_UNAVAILABLE or
     *   a provider-reported download error
     */
    suspend fun downloadModel(
        mode: HandwritingMode,
        wifiOnly: Boolean,
        onState: (HandwritingModelState) -> Unit,
    ): HandwritingModelState {
        ensureOpen()
        if (!isModeSupported(mode)) {
            throw HandwritingException(HandwritingError.UNSUPPORTED, "Unsupported handwriting mode")
        }
        val token = Any()
        val deferred = CompletableDeferred<HandwritingModelState>()
        val call = PendingCall(token, deferred)
        synchronized(lock) {
            if (closed) {
                throw HandwritingException(HandwritingError.DISPOSED, "Handwriting provider session is closed")
            }
            pendingDownloads.put(mode, call)?.deferred?.completeExceptionally(
                HandwritingException(HandwritingError.CANCELLED, "Model download wait superseded")
            )
        }
        val callback = callbackFactory.createModelCallback(
            handleState = { callbackMode, stateCode ->
                if (callbackMode == mode.code && isCurrentDownload(mode, token)) {
                    val state = HandwritingModelState.fromWireCode(stateCode)
                        ?: HandwritingModelState.FAILED
                    onState(state)
                    when {
                        state == HandwritingModelState.READY -> {
                            removeDownloadIfCurrent(mode, token)?.complete(HandwritingModelState.READY)
                        }
                        state.isTerminal -> {
                            // Provider contract is onError-only for failures; treat
                            // a non-READY terminal state defensively as an error.
                            val error = if (state == HandwritingModelState.UNSUPPORTED) {
                                HandwritingError.UNSUPPORTED
                            } else {
                                HandwritingError.DOWNLOAD_FAILED
                            }
                            removeDownloadIfCurrent(mode, token)?.completeExceptionally(
                                HandwritingException(
                                    error,
                                    "Handwriting provider model download failed",
                                )
                            )
                        }
                    }
                }
            },
            handleError = { callbackMode, errorCode ->
                if (callbackMode == mode.code) {
                    removeDownloadIfCurrent(mode, token)?.completeExceptionally(
                        HandwritingException(
                            HandwritingError.fromWireCode(errorCode) ?: HandwritingError.DOWNLOAD_FAILED,
                            "Handwriting provider model download failed",
                        )
                    )
                }
            },
        )
        try {
            provider.downloadModel(mode.code, wifiOnly, sessionToken, callback)
        } catch (e: CancellationException) {
            removeDownloadIfCurrent(mode, token)
            throw e
        } catch (e: Exception) {
            throw transportFailure("Handwriting provider unavailable", e)
        }
        val finalState = try {
            withTimeoutOrNull(downloadTimeoutMs) { deferred.await() }
        } catch (e: CancellationException) {
            removeDownloadIfCurrent(mode, token)
            throw e
        }
        if (finalState == null) {
            removeDownloadIfCurrent(mode, token)
            throw HandwritingException(
                HandwritingError.DOWNLOAD_FAILED,
                "Handwriting model download timed out",
            )
        }
        return finalState
    }

    /**
     * Closes the session, failing pending calls with DISPOSED and closing the
     * provider. Idempotent; never throws.
     */
    fun close() {
        val (recognition, downloads) = synchronized(lock) {
            if (closed) return
            closed = true
            val r = pendingRecognition.values.map { it.deferred }
            pendingRecognition.clear()
            val d = pendingDownloads.values.map { it.deferred }
            pendingDownloads.clear()
            r to d
        }
        val failure = HandwritingException(HandwritingError.DISPOSED, "Handwriting provider session closed")
        recognition.forEach { it.completeExceptionally(failure) }
        downloads.forEach { it.completeExceptionally(failure) }
        try {
            provider.close(sessionToken)
        } catch (e: Exception) {
            // Best effort; the local session is already closed.
        }
    }

    /**
     * Marks the session unusable after binder loss and fails pending calls.
     *
     * @param error error mapped to pending waiters
     */
    fun onConnectionLost(error: HandwritingError = HandwritingError.PLUGIN_UNAVAILABLE) {
        val (recognition, downloads) = synchronized(lock) {
            if (closed) return
            closed = true
            val r = pendingRecognition.values.map { it.deferred }
            pendingRecognition.clear()
            val d = pendingDownloads.values.map { it.deferred }
            pendingDownloads.clear()
            r to d
        }
        val failure = HandwritingException(error, "Handwriting provider connection lost")
        recognition.forEach { it.completeExceptionally(failure) }
        downloads.forEach { it.completeExceptionally(failure) }
    }

    /**
     * Removes the pending recognition call for [requestId] only when it still
     * belongs to [token], ignoring late callbacks from superseded calls.
     *
     * @param requestId request id echoed by the callback
     * @param token identity of the callback's own call
     * @return deferred to complete, or null when stale/absent
     */
    private fun removeRecognitionIfCurrent(
        requestId: Long,
        token: Any,
    ): CompletableDeferred<List<String>>? = synchronized(lock) {
        val current = pendingRecognition[requestId]
        if (current != null && current.token === token) {
            pendingRecognition.remove(requestId)
            current.deferred
        } else {
            null
        }
    }

    /**
     * Returns whether [mode]'s active download still belongs to [token].
     *
     * @param mode mode of the callback
     * @param token identity of the callback's own call
     */
    private fun isCurrentDownload(mode: HandwritingMode, token: Any): Boolean = synchronized(lock) {
        pendingDownloads[mode]?.token === token
    }

    /**
     * Removes the pending download for [mode] only when it still belongs to
     * [token], ignoring late callbacks from cancelled/superseded calls.
     *
     * @param mode mode of the callback
     * @param token identity of the callback's own call
     * @return deferred to complete, or null when stale/absent
     */
    private fun removeDownloadIfCurrent(
        mode: HandwritingMode,
        token: Any,
    ): CompletableDeferred<HandwritingModelState>? = synchronized(lock) {
        val current = pendingDownloads[mode]
        if (current != null && current.token === token) {
            pendingDownloads.remove(mode)
            current.deferred
        } else {
            null
        }
    }

    /** Throws DISPOSED if the session has been closed. */
    private fun ensureOpen() {
        if (synchronized(lock) { closed }) {
            throw HandwritingException(HandwritingError.DISPOSED, "Handwriting provider session is closed")
        }
    }

    /**
     * Builds a PLUGIN_UNAVAILABLE failure, fails pending calls and notifies
     * the client that the binder is unusable.
     *
     * @param message diagnostic message without user input
     * @param cause binder failure
     * @return exception to throw to the caller
     */
    private fun transportFailure(message: String, cause: Throwable): HandwritingException {
        val failure = HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, message, cause)
        onConnectionLost(HandwritingError.PLUGIN_UNAVAILABLE)
        onTransportFailure()
        return failure
    }
}

/** Production AIDL callback objects backed by Binder stubs. */
private object AidlHandwritingCallbackFactory : HandwritingProviderCallbackFactory {
    override fun createRecognitionCallback(
        handleResult: (requestId: Long, candidates: List<String>) -> Unit,
        handleError: (requestId: Long, errorCode: Int) -> Unit,
    ): IHandwritingRecognitionCallback = object : IHandwritingRecognitionCallback.Stub() {
        override fun onResult(requestId: Long, candidates: Array<out String>?) {
            handleResult(requestId, candidates?.toList().orEmpty())
        }

        override fun onError(requestId: Long, errorCode: Int) {
            handleError(requestId, errorCode)
        }
    }

    override fun createModelCallback(
        handleState: (mode: Int, state: Int) -> Unit,
        handleError: (mode: Int, errorCode: Int) -> Unit,
    ): IHandwritingModelCallback = object : IHandwritingModelCallback.Stub() {
        override fun onModelState(mode: Int, state: Int) {
            handleState(mode, state)
        }

        override fun onError(mode: Int, errorCode: Int) {
            handleError(mode, errorCode)
        }
    }
}

/**
 * Discovers, binds and talks to the optional `plugin:handwriting-mlkit`
 * provider service using the custom AIDL action and signature permission.
 *
 * Discovery requires the app's `<queries>` entry for
 * `${applicationId}.plugin.HANDWRITING` and accepts only the exact release or
 * debug provider package signed with the main app's certificate, exported,
 * and protected by the signature-level PLUGIN permission. Binding is lazy;
 * binder death or a transport failure invalidates the session so the next
 * call rebinds.
 *
 * @param context context used for PackageManager and bindService
 * @param applicationId main app id (with `.debug` suffix in debug builds)
 * @param ioDispatcher dispatcher for binding/AIDL transactions
 */
internal class HandwritingProviderClient(
    private val context: Context,
    private val applicationId: String = BuildConfig.APPLICATION_ID,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HandwritingProviderGateway {

    private val connectMutex = Mutex()
    private val lock = Any()
    private var closed = false
    private var bound: BoundConnection? = null

    private class BoundConnection(
        val session: HandwritingProviderSession,
        val connection: ServiceConnection,
        val binder: IBinder,
        val deathRecipient: IBinder.DeathRecipient,
    )

    override suspend fun getModelState(mode: HandwritingMode): HandwritingModelState =
        withSession { session -> session.getModelState(mode) }

    override suspend fun downloadModel(
        mode: HandwritingMode,
        wifiOnly: Boolean,
        onState: (HandwritingModelState) -> Unit,
    ): HandwritingModelState = withSession { session ->
        session.downloadModel(mode, wifiOnly, onState)
    }

    override suspend fun recognize(request: HandwritingRecognitionRequest): List<String> =
        withSession { session -> session.recognize(request) }

    override fun cancelWait(requestId: Long) {
        val active = synchronized(lock) { bound?.session } ?: return
        active.cancelWait(requestId)
    }

    override fun close() {
        val current = synchronized(lock) {
            if (closed) return
            closed = true
            val existing = bound
            bound = null
            existing
        }
        if (current != null) {
            runCatching { current.session.close() }
            release(current)
        }
    }

    /**
     * Runs [block] on [ioDispatcher] against an active session, invalidating
     * the connection when the provider reports PLUGIN_UNAVAILABLE.
     *
     * @param block suspending operation with the session
     */
    private suspend fun <T> withSession(block: suspend (HandwritingProviderSession) -> T): T =
        withContext(ioDispatcher) {
            val active = ensureSession()
            try {
                block(active)
            } catch (e: HandwritingException) {
                if (e.error == HandwritingError.PLUGIN_UNAVAILABLE) {
                    invalidate(active)
                }
                throw e
            }
        }

    /**
     * Returns the current session, lazily binding/rebinding the provider.
     *
     * @throws HandwritingException PLUGIN_UNAVAILABLE, UNSUPPORTED, DISPOSED
     */
    private suspend fun ensureSession(): HandwritingProviderSession {
        val existing = synchronized(lock) { bound?.session }
        if (existing != null) return existing
        return connectMutex.withLock {
            val second = synchronized(lock) {
                if (closed) {
                    throw HandwritingException(HandwritingError.DISPOSED, "Handwriting provider client is closed")
                }
                bound?.session
            }
            if (second != null) second else connect()
        }
    }

    /**
     * Discovers and binds the provider service, links binder death and
     * performs the protocol handshake.
     *
     * @return new session registered as the active binding
     * @throws HandwritingException PLUGIN_UNAVAILABLE, UNSUPPORTED, DISPOSED
     */
    private suspend fun connect(): HandwritingProviderSession {
        val serviceInfo = findProviderService()
        val intent = Intent(HandwritingProtocol.serviceAction(applicationId)).setComponent(
            ComponentName(serviceInfo.packageName, serviceInfo.name)
        )
        val connected = CompletableDeferred<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) {
                    connected.completeExceptionally(
                        HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Provider returned null binder")
                    )
                } else {
                    connected.complete(service)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                handleConnectionLost()
            }

            override fun onBindingDied(name: ComponentName?) {
                handleConnectionLost()
            }

            override fun onNullBinding(name: ComponentName?) {
                connected.completeExceptionally(
                    HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Provider returned null binding")
                )
            }
        }
        val boundService = try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: SecurityException) {
            throw HandwritingException(
                HandwritingError.UNSUPPORTED,
                "Handwriting provider rejected the binding permission",
                e,
            )
        }
        if (!boundService) {
            throw HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Cannot bind handwriting provider")
        }
        val binder = try {
            withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() }
        } catch (e: CancellationException) {
            runCatching { context.unbindService(connection) }
            throw e
        } catch (e: Exception) {
            runCatching { context.unbindService(connection) }
            throw if (e is HandwritingException) {
                e
            } else {
                HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Cannot connect handwriting provider", e)
            }
        }
        if (binder == null) {
            runCatching { context.unbindService(connection) }
            throw HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Timed out binding handwriting provider")
        }
        val provider = try {
            val iface = IHandwritingRecognitionProvider.Stub.asInterface(binder)
            if (iface == null) {
                throw HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Provider binder is null")
            }
            iface
        } catch (e: HandwritingException) {
            runCatching { context.unbindService(connection) }
            throw e
        } catch (e: Exception) {
            runCatching { context.unbindService(connection) }
            throw HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Invalid provider binder", e)
        }
        val recipient = IBinder.DeathRecipient { handleConnectionLost() }
        try {
            binder.linkToDeath(recipient, 0)
        } catch (e: Exception) {
            runCatching { context.unbindService(connection) }
            throw HandwritingException(HandwritingError.PLUGIN_UNAVAILABLE, "Provider binder already dead", e)
        }
        val session = try {
            HandwritingProviderSession.create(
                provider = provider,
                callbackFactory = AidlHandwritingCallbackFactory,
                onTransportFailure = { handleConnectionLost() },
            )
        } catch (e: Exception) {
            runCatching { binder.unlinkToDeath(recipient, 0) }
            runCatching { context.unbindService(connection) }
            throw if (e is HandwritingException) {
                e
            } else {
                HandwritingException(HandwritingError.UNSUPPORTED, "Provider handshake failed", e)
            }
        }
        val newConnection = BoundConnection(session, connection, binder, recipient)
        val accepted = synchronized(lock) {
            if (closed) {
                false
            } else {
                bound = newConnection
                true
            }
        }
        if (!accepted) {
            runCatching { session.close() }
            release(newConnection)
            throw HandwritingException(HandwritingError.DISPOSED, "Handwriting provider client is closed")
        }
        return session
    }

    /**
     * Resolves the provider service via PackageManager, requiring the exact
     * release/debug plugin package, same signing certificate, exported service
     * and signature-level PLUGIN permission (see [HandwritingProviderPolicy]).
     *
     * @return trusted provider service info
     * @throws HandwritingException PLUGIN_UNAVAILABLE when no service exists,
     *   UNSUPPORTED when a service exists but is not trusted
     */
    @Suppress("DEPRECATION")
    private fun findProviderService(): ServiceInfo {
        val packageManager = context.packageManager
        val action = HandwritingProtocol.serviceAction(applicationId)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(
                Intent(action),
                PackageManager.ResolveInfoFlags.of(0)
            )
        } else {
            packageManager.queryIntentServices(Intent(action), 0)
        }
        val services = resolved.mapNotNull { info -> info.serviceInfo }
        if (services.isEmpty()) {
            throw HandwritingException(
                HandwritingError.PLUGIN_UNAVAILABLE,
                "Handwriting provider plugin is not installed"
            )
        }
        val trusted = services.firstOrNull { info ->
            HandwritingProviderPolicy.isTrusted(
                candidate = HandwritingProviderServiceCandidate(
                    packageName = info.packageName.orEmpty(),
                    serviceName = info.name.orEmpty(),
                    exported = info.exported,
                    permission = info.permission,
                ),
                applicationId = applicationId,
                isSameSignature = ::isSameSignature,
            )
        }
        if (trusted == null) {
            throw HandwritingException(
                HandwritingError.UNSUPPORTED,
                "Handwriting provider service is incompatible"
            )
        }
        return trusted
    }

    /**
     * Compares the provider package's signing certificate with the main app's
     * certificate. Prefix collisions or re-signed lookalike packages fail this
     * check.
     *
     * @param packageName candidate provider package id
     * @return true only for an exact signature match
     */
    @Suppress("DEPRECATION")
    private fun isSameSignature(packageName: String): Boolean {
        return try {
            context.packageManager.checkSignatures(packageName, context.packageName) ==
                PackageManager.SIGNATURE_MATCH
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Handles binder death/disconnect: detaches the binding, fails pending
     * calls and releases the service connection.
     */
    private fun handleConnectionLost() {
        val lost = synchronized(lock) {
            val current = bound
            bound = null
            current
        } ?: return
        lost.session.onConnectionLost(HandwritingError.PLUGIN_UNAVAILABLE)
        release(lost)
    }

    /**
     * Invalidates the connection only if it still refers to [expected].
     *
     * @param expected session that reported a transport failure
     */
    private fun invalidate(expected: HandwritingProviderSession) {
        val lost = synchronized(lock) {
            val current = bound
            if (current != null && current.session === expected) {
                bound = null
                current
            } else {
                null
            }
        } ?: return
        lost.session.onConnectionLost(HandwritingError.PLUGIN_UNAVAILABLE)
        release(lost)
    }

    /**
     * Unlinks binder death and unbinds the service, ignoring cleanup errors.
     *
     * @param boundConnection connection to release
     */
    private fun release(boundConnection: BoundConnection) {
        runCatching { boundConnection.binder.unlinkToDeath(boundConnection.deathRecipient, 0) }
        runCatching { context.unbindService(boundConnection.connection) }
    }

    private companion object {
        /** Maximum time to wait for bindService's onServiceConnected callback. */
        const val CONNECT_TIMEOUT_MS = 5_000L
    }
}
