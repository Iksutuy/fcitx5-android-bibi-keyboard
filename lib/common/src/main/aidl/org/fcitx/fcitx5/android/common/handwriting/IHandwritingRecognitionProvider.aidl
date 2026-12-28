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
 *
 * Every stateful call carries a client-generated `sessionToken`; the provider
 * isolates request queues, cancellation, downloads and close per token. A
 * client must use one non-empty token per session and call close(token) when
 * done. Request ids are scoped to their session.
 */
interface IHandwritingRecognitionProvider {
    /** Bump on incompatible protocol changes (v2 added sessionToken). */
    const int PROTOCOL_VERSION = 2;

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
    const int ERROR_GMS_UNAVAILABLE = 7;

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
     * cancelled or the provider/session is closed; callbacks after
     * cancelWait/close (and late results after a newer request) are suppressed.
     */
    void recognize(long requestId, String sessionToken, in float[] xs, in float[] ys, in long[] ts, in int[] strokeEnds, float width, float height, int mode, IHandwritingRecognitionCallback callback);

    /**
     * Stops waiting for requestId in sessionToken and suppresses its late
     * callback. Native recognition already in flight cannot be aborted.
     */
    void cancelWait(long requestId, String sessionToken);

    /**
     * Returns the current HandwritingModelState wire code for mode in
     * sessionToken. An unknown/blank token is reported as FAILED (or
     * UNSUPPORTED for an unknown mode).
     */
    int getModelState(int mode, String sessionToken);

    /**
     * Requests a model download for mode in sessionToken. The callback
     * receives progress (DOWNLOADING) and, on success, exactly one READY
     * terminal state. On failure it receives only onError; no terminal state
     * follows a failure. No callback follows close(token).
     */
    void downloadModel(int mode, boolean wifiOnly, String sessionToken, IHandwritingModelCallback callback);

    /** Closes the session identified by sessionToken; idempotent. */
    void close(String sessionToken);
}
