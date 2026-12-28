/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.handwriting.mlkit

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.google.mlkit.vision.digitalink.recognition.RecognitionContext
import com.google.mlkit.vision.digitalink.recognition.WritingArea
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInk
import org.fcitx.fcitx5.android.common.handwriting.HandwritingMode
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Internal seam isolating ML Kit Digital Ink and Google Play Services from the
 * serialized backend. All types in this contract are plain Kotlin models so
 * the backend can be tested on the JVM with a fake engine.
 */
internal interface HandwritingMlKitEngine {
    /** True when Google Play Services required by ML Kit is available. */
    fun isGmsAvailable(): Boolean

    /** True when [mode] maps to an ML Kit Digital Ink recognition model. */
    fun isModeSupported(mode: HandwritingMode): Boolean

    /** Queries whether the model for [mode] is already downloaded locally. */
    suspend fun isModelDownloaded(mode: HandwritingMode): Boolean

    /** Downloads the model for [mode]; throws when the download fails. */
    suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean)

    /** Recognizes [ink] for [mode] and returns candidate texts in rank order. */
    suspend fun recognize(ink: HandwritingInk, mode: HandwritingMode): List<String>

    /** Releases recognizer clients; called at most once by the backend. */
    fun close()
}

/**
 * Real ML Kit Digital Ink implementation of [HandwritingMlKitEngine].
 *
 * ML Kit types are confined to this class; only the plugin APK packages it.
 *
 * @param context any context; the application context is retained
 */
internal class MlKitHandwritingEngine(context: Context) : HandwritingMlKitEngine {
    private val appContext = context.applicationContext
    private val recognizers = mutableMapOf<HandwritingMode, DigitalInkRecognizer>()
    private val recognizerLock = Any()

    @Volatile
    private var closed = false

    override fun isGmsAvailable(): Boolean {
        val status = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appContext)
        return status == ConnectionResult.SUCCESS
    }

    override fun isModeSupported(mode: HandwritingMode): Boolean = modelIdentifier(mode) != null

    override suspend fun isModelDownloaded(mode: HandwritingMode): Boolean {
        val model = model(mode)
            ?: throw IllegalStateException("Unsupported handwriting mode: ${mode.name}")
        return RemoteModelManager.getInstance().isModelDownloaded(model).awaitResult()
    }

    override suspend fun downloadModel(mode: HandwritingMode, wifiOnly: Boolean) {
        val model = model(mode)
            ?: throw IllegalStateException("Unsupported handwriting mode: ${mode.name}")
        val conditions = DownloadConditions.Builder().apply {
            if (wifiOnly) requireWifi()
        }.build()
        RemoteModelManager.getInstance().download(model, conditions).awaitCompletion()
    }

    override suspend fun recognize(ink: HandwritingInk, mode: HandwritingMode): List<String> {
        val recognizer = recognizer(mode)
        val recognitionContext = RecognitionContext.builder()
            .setWritingArea(WritingArea(ink.width, ink.height))
            .build()
        val result = recognizer.recognize(ink.toMlKitInk(), recognitionContext).awaitResult()
        return result.candidates.map { it.text }
    }

    override fun close() {
        val toClose = synchronized(recognizerLock) {
            if (closed) return
            closed = true
            val clients = recognizers.values.toList()
            recognizers.clear()
            clients
        }
        toClose.forEach { client -> runCatching { client.close() } }
    }

    /**
     * Resolves the ML Kit model identifier for [mode].
     *
     * @return identifier, or null when the language tag is malformed/unknown
     */
    private fun modelIdentifier(mode: HandwritingMode): DigitalInkRecognitionModelIdentifier? {
        return try {
            DigitalInkRecognitionModelIdentifier.fromLanguageTag(mode.languageTag)
        } catch (e: MlKitException) {
            null
        }
    }

    /**
     * Builds the ML Kit model for [mode].
     *
     * @return model, or null when [mode] is not supported
     */
    private fun model(mode: HandwritingMode): DigitalInkRecognitionModel? {
        val identifier = modelIdentifier(mode) ?: return null
        return DigitalInkRecognitionModel.builder(identifier).build()
    }

    /**
     * Returns a cached recognizer for [mode], creating it on first use.
     *
     * @throws IllegalStateException when the engine is closed or mode is unsupported
     */
    private fun recognizer(mode: HandwritingMode): DigitalInkRecognizer {
        synchronized(recognizerLock) {
            check(!closed) { "Handwriting engine is closed" }
            return recognizers.getOrPut(mode) {
                val model = model(mode)
                    ?: throw IllegalStateException("Unsupported handwriting mode: ${mode.name}")
                DigitalInkRecognition.getClient(
                    DigitalInkRecognizerOptions.builder(model).build()
                )
            }
        }
    }

    /**
     * Converts the shared ink model into ML Kit's Ink structure.
     *
     * @receiver ink model with validated strokes and timestamps
     * @return ML Kit Ink with one stroke per input stroke
     */
    private fun HandwritingInk.toMlKitInk(): Ink {
        val builder = Ink.builder()
        for (stroke in strokes) {
            val strokeBuilder = Ink.Stroke.builder()
            for (point in stroke.points) {
                strokeBuilder.addPoint(Ink.Point.create(point.x, point.y, point.t))
            }
            builder.addStroke(strokeBuilder.build())
        }
        return builder.build()
    }

    /**
     * Awaits a Google Task with a non-null result.
     *
     * Cancellation only stops waiting; the underlying Task keeps running.
     *
     * @return successful task result
     * @throws Exception task failure
     */
    private suspend fun <T : Any> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            deliverTaskResult(task, continuation) { task.result }
        }
    }

    /**
     * Awaits a Google Task without a result value.
     *
     * Cancellation only stops waiting; the underlying Task keeps running.
     *
     * @throws Exception task failure
     */
    private suspend fun Task<Void>.awaitCompletion(): Unit {
        suspendCancellableCoroutine<Unit> { continuation ->
            addOnCompleteListener { task ->
                deliverTaskResult(task, continuation) { Unit }
            }
        }
    }

    /**
     * Resumes [continuation] from a completed [Task] unless it was cancelled.
     *
     * @param task completed task
     * @param continuation waiting coroutine continuation
     * @param result extracts the value on success
     */
    private inline fun <T> deliverTaskResult(
        task: Task<*>,
        continuation: CancellableContinuation<T>,
        result: () -> T,
    ) {
        if (!continuation.isActive) return
        if (task.isSuccessful) {
            runCatching { result() }
                .onSuccess { continuation.resume(it) }
                .onFailure { continuation.resumeWithException(it) }
        } else {
            continuation.resumeWithException(
                task.exception ?: IllegalStateException("ML Kit task failed")
            )
        }
    }
}
