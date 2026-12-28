/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.handwriting.mlkit

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.fcitx.fcitx5.android.common.handwriting.HandwritingBackend
import org.fcitx.fcitx5.android.common.handwriting.HandwritingCandidate
import org.fcitx.fcitx5.android.common.handwriting.HandwritingError
import org.fcitx.fcitx5.android.common.handwriting.HandwritingException
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState
import org.fcitx.fcitx5.android.common.handwriting.HandwritingRecognitionRequest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [HandwritingBackend] backed by ML Kit Digital Ink and Google Play Services.
 *
 * Recognition is serialized through a single worker coroutine on a dedicated
 * single-thread dispatcher. A newer request supersedes older pending requests
 * and marks the in-flight request as stale: its caller stops waiting with
 * [HandwritingError.CANCELLED] and its late result is discarded before being
 * delivered. Native recognition in flight is never aborted and [close] defers
 * closing the engine until it finishes. Use the `Context` constructor in
 * production; the engine constructor is internal for JVM tests.
 */
class MlKitHandwritingBackend private constructor(
    private val engine: HandwritingMlKitEngine,
    private val resources: WorkerResources,
) : HandwritingBackend {

    /** Creates a backend using the real ML Kit engine and a single worker thread. */
    constructor(context: Context) : this(
        engine = MlKitHandwritingEngine(context.applicationContext),
        resources = createWorkerResources(),
    )

    /** Creates a backend around a fake engine/worker dispatcher for JVM tests. */
    internal constructor(engine: HandwritingMlKitEngine, workerDispatcher: CoroutineDispatcher) : this(
        engine = engine,
        resources = WorkerResources(workerDispatcher),
    )

    private val _modelState = MutableStateFlow(HandwritingModelState.NOT_DOWNLOADED)
    override val modelState: StateFlow<HandwritingModelState> = _modelState.asStateFlow()

    private val lock = Any()
    private val downloadMutex = Mutex()
    private val queue = ArrayDeque<QueueEntry>()
    private var inFlight: QueueEntry? = null
    private var workerToken: Any? = null
    private var closed = false
    private var resourcesDisposed = false
    private var latestGeneration = 0L
    private var nextGeneration = 0L
    private var downloadInProgress = false
    private var downloadAbort: CompletableDeferred<Unit>? = null
    private val engineClosed = AtomicBoolean(false)

    /**
     * Refreshes [modelState] for [mode].
     *
     * GMS unavailability, unsupported modes and query failures are mapped into
     * [modelState]; this method never throws for them.
     *
     * @param mode mode whose model state should be refreshed
     */
    override suspend fun refreshModelState(mode: HandwritingMode) {
        if (synchronized(lock) { closed }) return
        val state = try {
            queryModelState(mode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            HandwritingModelState.FAILED
        }
        synchronized(lock) {
            if (!closed) {
                _modelState.value = if (downloadInProgress) {
                    HandwritingModelState.DOWNLOADING
                } else {
                    state
                }
            }
        }
    }

    /**
     * Downloads the model for [mode], updating [modelState] from DOWNLOADING to
     * READY/FAILED/GMS_UNAVAILABLE/UNSUPPORTED.
     *
     * An in-flight download fails immediately with DISPOSED when [close] is
     * called; the underlying ML Kit task may finish later, but its result is
     * discarded.
     *
     * @param mode recognition mode
     * @param wifiOnly ask Play Services to wait for Wi-Fi
     * @throws HandwritingException with DOWNLOAD_FAILED, UNSUPPORTED or DISPOSED
     */
    override suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean) {
        checkOpen()
        downloadMutex.withLock {
            checkOpen()
            val supported = try {
                engine.isModeSupported(mode)
            } catch (e: Exception) {
                updateModelState(HandwritingModelState.FAILED)
                throw HandwritingException(HandwritingError.DOWNLOAD_FAILED, "Cannot resolve handwriting model", e)
            }
            if (!supported) {
                updateModelState(HandwritingModelState.UNSUPPORTED)
                throw HandwritingException(HandwritingError.UNSUPPORTED, "Unsupported handwriting mode")
            }
            val gmsAvailable = try {
                engine.isGmsAvailable()
            } catch (e: Exception) {
                false
            }
            if (!gmsAvailable) {
                updateModelState(HandwritingModelState.GMS_UNAVAILABLE)
                throw HandwritingException(HandwritingError.GMS_UNAVAILABLE, "Google Play Services unavailable")
            }
            val downloaded = try {
                engine.isModelDownloaded(mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateModelState(HandwritingModelState.FAILED)
                throw HandwritingException(HandwritingError.DOWNLOAD_FAILED, "Cannot query handwriting model", e)
            }
            if (downloaded) {
                updateModelState(HandwritingModelState.READY)
                return
            }
            val abort = CompletableDeferred<Unit>()
            val proceed = synchronized(lock) {
                if (closed) {
                    false
                } else {
                    downloadInProgress = true
                    downloadAbort = abort
                    _modelState.value = HandwritingModelState.DOWNLOADING
                    true
                }
            }
            if (!proceed) {
                throw HandwritingException(HandwritingError.DISPOSED, "Handwriting backend is closed")
            }
            val outcome = CompletableDeferred<Result<Unit>>()
            var downloadJob: Job? = null
            try {
                downloadJob = resources.scope.launch {
                    val result: Result<Unit> = try {
                        Result.success(engine.downloadModel(mode, wifiOnly))
                    } catch (e: CancellationException) {
                        Result.failure(e)
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    outcome.complete(result)
                }
                val result = select<Result<Unit>> {
                    outcome.onAwait { it }
                    abort.onAwait {
                        throw HandwritingException(HandwritingError.DISPOSED, "Handwriting backend is closed")
                    }
                }
                result.getOrThrow()
                updateModelState(HandwritingModelState.READY)
            } catch (e: CancellationException) {
                updateModelState(HandwritingModelState.NOT_DOWNLOADED)
                throw e
            } catch (e: HandwritingException) {
                if (e.error == HandwritingError.DISPOSED) {
                    throw e
                }
                updateModelState(HandwritingModelState.FAILED)
                throw HandwritingException(
                    HandwritingError.DOWNLOAD_FAILED,
                    "Handwriting model download failed",
                    e,
                )
            } catch (e: Exception) {
                updateModelState(HandwritingModelState.FAILED)
                throw HandwritingException(
                    HandwritingError.DOWNLOAD_FAILED,
                    "Handwriting model download failed",
                    e,
                )
            } finally {
                downloadJob?.cancel()
                synchronized(lock) {
                    downloadInProgress = false
                    if (downloadAbort === abort) downloadAbort = null
                }
                disposeResourcesIfIdle()
            }
        }
    }

    /**
     * Recognizes [request] on the serialized worker queue.
     *
     * @param request request id, ink and mode
     * @return ranked, non-blank candidates
     * @throws HandwritingException with DISPOSED, CANCELLED, UNSUPPORTED,
     *   RECOGNITION_FAILED or DOWNLOAD_FAILED
     */
    override suspend fun recognize(request: HandwritingRecognitionRequest): List<HandwritingCandidate> {
        val entry = synchronized(lock) {
            if (closed) {
                throw HandwritingException(HandwritingError.DISPOSED, "Handwriting backend is closed")
            }
            val generation = ++nextGeneration
            latestGeneration = generation
            val pending = queue.toList()
            queue.clear()
            for (stale in pending) {
                cancelEntryLocked(stale, HandwritingError.CANCELLED, "Superseded by a newer request")
            }
            inFlight?.let { active ->
                cancelEntryLocked(active, HandwritingError.CANCELLED, "Superseded by a newer request")
            }
            val newEntry = QueueEntry(request, generation)
            queue.addLast(newEntry)
            if (workerToken == null) {
                val token = Any()
                workerToken = token
                resources.scope.launch { runWorker(token) }
            }
            newEntry
        }
        return try {
            entry.result.await()
        } catch (e: CancellationException) {
            cancelWait(request.requestId)
            throw e
        }
    }

    /**
     * Stops waiting for [requestId] and discards its late result.
     *
     * @param requestId request id previously passed to [recognize]
     */
    fun cancelWait(requestId: Long) {
        synchronized(lock) {
            val remaining = ArrayDeque<QueueEntry>()
            while (queue.isNotEmpty()) {
                val entry = queue.removeFirst()
                if (entry.request.requestId == requestId) {
                    cancelEntryLocked(entry, HandwritingError.CANCELLED, "Recognition wait cancelled")
                } else {
                    remaining.addLast(entry)
                }
            }
            queue.addAll(remaining)
            inFlight?.let { active ->
                if (active.request.requestId == requestId) {
                    cancelEntryLocked(active, HandwritingError.CANCELLED, "Recognition wait cancelled")
                }
            }
        }
    }

    /**
     * Closes the backend.
     *
     * Pending recognition requests fail with DISPOSED; in-flight recognition is
     * allowed to finish before the ML Kit engine is closed. An in-flight model
     * download fails immediately with DISPOSED, and all later state updates and
     * callbacks are suppressed. Idempotent; the engine is closed exactly once.
     */
    override fun close() {
        val abort = synchronized(lock) {
            if (closed) return
            closed = true
            val pending = queue.toList()
            queue.clear()
            for (entry in pending) {
                cancelEntryLocked(entry, HandwritingError.DISPOSED, "Handwriting backend closed")
            }
            inFlight?.let { active ->
                cancelEntryLocked(active, HandwritingError.DISPOSED, "Handwriting backend closed")
            }
            downloadAbort.also { downloadAbort = null }
        }
        abort?.complete(Unit)
        disposeResourcesIfIdle()
    }

    /**
     * Releases worker resources and closes the ML Kit engine exactly once when
     * the backend is closed and no worker, recognition or download is active.
     */
    private fun disposeResourcesIfIdle() {
        val shouldDispose = synchronized(lock) {
            if (closed && !resourcesDisposed && inFlight == null && workerToken == null && !downloadInProgress) {
                resourcesDisposed = true
                true
            } else {
                false
            }
        }
        if (shouldDispose) {
            resources.close()
            if (engineClosed.compareAndSet(false, true)) {
                try {
                    engine.close()
                } catch (e: Exception) {
                    // Recognizer cleanup must not crash provider shutdown.
                }
            }
        }
    }

    /** Throws DISPOSED when the backend has been closed. */
    private fun checkOpen() {
        if (synchronized(lock) { closed }) {
            throw HandwritingException(HandwritingError.DISPOSED, "Handwriting backend is closed")
        }
    }

    /**
     * Maps model-query failures into a model state, preserving DOWNLOADING
     * while a download is active.
     *
     * @param mode mode to query
     * @return resolved model state
     */
    private suspend fun queryModelState(mode: HandwritingMode): HandwritingModelState {
        val supported = try {
            engine.isModeSupported(mode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return HandwritingModelState.FAILED
        }
        if (!supported) return HandwritingModelState.UNSUPPORTED
        val gmsAvailable = try {
            engine.isGmsAvailable()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return HandwritingModelState.GMS_UNAVAILABLE
        }
        if (!gmsAvailable) return HandwritingModelState.GMS_UNAVAILABLE
        if (synchronized(lock) { downloadInProgress }) return HandwritingModelState.DOWNLOADING
        return try {
            if (engine.isModelDownloaded(mode)) {
                HandwritingModelState.READY
            } else {
                HandwritingModelState.NOT_DOWNLOADED
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            HandwritingModelState.FAILED
        }
    }

    /**
     * Updates [modelState] unless the backend is closed.
     *
     * @param state new model state
     */
    private fun updateModelState(state: HandwritingModelState) {
        synchronized(lock) {
            if (!closed) {
                _modelState.value = state
            }
        }
    }

    /**
     * Ensures the model is ready before invoking the recognizer; refreshes the
     * state when it is stale.
     *
     * @param mode recognition mode
     * @return true when the model state is READY
     */
    private suspend fun ensureModelReady(mode: HandwritingMode): Boolean {
        if (_modelState.value == HandwritingModelState.READY) return true
        val state = queryModelState(mode)
        synchronized(lock) {
            if (!closed && !downloadInProgress) {
                _modelState.value = state
            }
        }
        return state == HandwritingModelState.READY
    }

    /**
     * Processes one dequeued request on the serialized worker.
     *
     * @param entry dequeued queue entry
     */
    private suspend fun processEntry(entry: QueueEntry) {
        val shouldSkip = synchronized(lock) {
            closed || entry.cancelled || entry.generation != latestGeneration || entry.result.isCompleted
        }
        if (shouldSkip) {
            discardEntry(entry)
            return
        }
        try {
            if (!ensureModelReady(entry.request.mode)) {
                throw HandwritingException(HandwritingError.RECOGNITION_FAILED, "Handwriting model is not ready")
            }
            val texts = engine.recognize(entry.request.ink, entry.request.mode)
            val candidates = HandwritingCandidate.fromRawTexts(texts)
            val deliver = synchronized(lock) {
                !closed && !entry.cancelled && entry.generation == latestGeneration && !entry.result.isCompleted
            }
            if (deliver) {
                entry.result.complete(candidates)
            } else {
                discardEntry(entry)
            }
        } catch (e: CancellationException) {
            entry.result.completeExceptionally(
                HandwritingException(HandwritingError.CANCELLED, "Handwriting recognition cancelled", e)
            )
            throw e
        } catch (e: HandwritingException) {
            deliverFailure(entry, e)
        } catch (e: Exception) {
            deliverFailure(
                entry,
                HandwritingException(HandwritingError.RECOGNITION_FAILED, "Handwriting recognition failed", e),
            )
        }
    }

    /**
     * Discards a skipped/stale entry without running the engine.
     *
     * @param entry entry whose caller must not receive a result
     */
    private fun discardEntry(entry: QueueEntry) {
        synchronized(lock) {
            if (!entry.result.isCompleted) {
                entry.cancelled = true
                val error = if (closed) HandwritingError.DISPOSED else HandwritingError.CANCELLED
                entry.result.completeExceptionally(
                    HandwritingException(error, "Recognition result discarded")
                )
            } else {
                entry.cancelled = true
            }
        }
    }

    /**
     * Delivers a failure to [entry] unless it was cancelled, superseded or the
     * backend closed.
     *
     * @param entry request entry
     * @param failure failure to deliver
     */
    private fun deliverFailure(entry: QueueEntry, failure: HandwritingException) {
        val delivered = synchronized(lock) {
            if (closed || entry.cancelled || entry.generation != latestGeneration || entry.result.isCompleted) {
                false
            } else {
                entry.result.completeExceptionally(failure)
                true
            }
        }
        if (!delivered) discardEntry(entry)
    }

    /**
     * Marks a pending entry as cancelled and completes its caller immediately.
     *
     * @param entry entry to cancel
     * @param error DISPOSED for close, CANCELLED for supersede/cancelWait
     * @param message diagnostic message without user input
     */
    private fun cancelEntryLocked(entry: QueueEntry, error: HandwritingError, message: String) {
        entry.cancelled = true
        if (!entry.result.isCompleted) {
            entry.result.completeExceptionally(HandwritingException(error, message))
        }
    }

    /**
     * Single worker loop: dequeues one request at a time, drops stale entries
     * before touching the engine, and disposes resources when closed.
     *
     * @param token identity of this worker, used to clear [workerToken] safely
     */
    private suspend fun runWorker(token: Any) {
        try {
            while (true) {
                val entry = synchronized(lock) {
                    if (closed || queue.isEmpty()) {
                        if (workerToken === token) workerToken = null
                        null
                    } else {
                        queue.removeFirst().also { inFlight = it }
                    }
                } ?: break
                try {
                    processEntry(entry)
                } finally {
                    synchronized(lock) {
                        if (inFlight === entry) inFlight = null
                    }
                }
            }
        } finally {
            synchronized(lock) {
                if (workerToken === token) workerToken = null
            }
            disposeResourcesIfIdle()
        }
    }

    private class QueueEntry(
        val request: HandwritingRecognitionRequest,
        val generation: Long,
    ) {
        val result = CompletableDeferred<List<HandwritingCandidate>>()
        var cancelled = false
    }
}

/**
 * Owns the worker coroutine scope and, for production, its single-thread
 * executor. Test instances do not own an executor and never shut down the
 * test dispatcher.
 */
private class WorkerResources(
    val dispatcher: CoroutineDispatcher,
    private val executor: ExecutorService? = null,
) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Cancels the worker scope and shuts down the owned executor, if any. */
    fun close() {
        scope.cancel()
        executor?.shutdown()
    }
}

/**
 * Creates the production single-thread worker and its backing executor.
 *
 * @return resources owning a daemon single-thread executor
 */
private fun createWorkerResources(): WorkerResources {
    val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "handwriting-mlkit").apply { isDaemon = true }
    }
    return WorkerResources(executor.asCoroutineDispatcher(), executor)
}
