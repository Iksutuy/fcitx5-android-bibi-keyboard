/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting;

import org.fcitx.fcitx5.android.common.handwriting.IHandwritingModelCallback;
import org.fcitx.fcitx5.android.common.handwriting.IHandwritingRecognitionCallback;

/**
 * Versioned handwriting provider contract implemented by the optional
 * plugin:handwriting-mlkit APK. All numeric/token constants in this interface
 * are the single source of truth for the wire protocol; Kotlin models mirror
 * them in HandwritingProtocol, HandwritingModelState and HandwritingError.
 */
interface IHandwritingRecognitionProvider {
    /** Bump on incompatible protocol changes. */
    const int PROTOCOL_VERSION = 1;

    /** Logical provider id checked during the client handshake. */
    const String PROVIDER_ID = "handwriting-mlkit";

    /** Suffix appended to the main application id to build the service action. */
    const String SERVICE_ACTION_SUFFIX = ".plugin.HANDWRITING";

    /** Error wire codes (mirrored by HandwritingError). */
    const int ERROR_DOWNLOAD_FAILED = 1;
    const int ERROR_RECOGNITION_FAILED = 2;
    const int ERROR_CANCELLED = 3;
    const int ERROR_DISPOSED = 4;
    const int ERROR_PLUGIN_UNAVAILABLE = 5;
    const int ERROR_UNSUPPORTED = 6;

    /** Model state wire codes (mirrored by HandwritingModelState). */
    const int MODEL_STATE_READY = 0;
    const int MODEL_STATE_NOT_DOWNLOADED = 1;
    const int MODEL_STATE_DOWNLOADING = 2;
    const int MODEL_STATE_FAILED = 3;
    const int MODEL_STATE_UNSUPPORTED = 4;
    const int MODEL_STATE_GMS_UNAVAILABLE = 5;

    /** Returns PROTOCOL_VERSION of the running provider. */
    int getProtocolVersion();

    /** Returns PROVIDER_ID of the running provider. */
    String getProviderId();

    /** Returns supported HandwritingMode codes. */
    int[] getSupportedModes();

    /**
     * Enqueues one recognition request.
     *
     * xs/ys/ts hold all points flattened in stroke order. strokeEnds holds
     * strictly increasing exclusive end indices into the point arrays; the
     * last entry equals xs.length. width/height describe the writing area in
     * the same coordinate space as xs/ys. mode is a HandwritingMode code.
     * The provider invokes callback exactly once unless the request is
     * cancelled or the provider is closed; callbacks after cancelWait/close
     * are discarded.
     */
    void recognize(long requestId, in float[] xs, in float[] ys, in long[] ts, in int[] strokeEnds, float width, float height, int mode, IHandwritingRecognitionCallback callback);

    /**
     * Stops waiting for requestId and discards any late result. Native
     * recognition already in flight cannot be aborted.
     */
    void cancelWait(long requestId);

    /** Returns the current HandwritingModelState wire code for mode. */
    int getModelState(int mode);

    /**
     * Requests a model download for mode. The callback receives progress
     * (DOWNLOADING) and a terminal state, or an error code.
     */
    void downloadModel(int mode, boolean wifiOnly, IHandwritingModelCallback callback);

    /** Releases provider resources; idempotent. */
    void close();
}
