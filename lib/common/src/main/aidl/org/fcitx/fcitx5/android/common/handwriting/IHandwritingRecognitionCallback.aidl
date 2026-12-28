/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting;

/** Callback for one recognize() request. */
interface IHandwritingRecognitionCallback {
    /** Returns candidate texts in rank order. */
    void onResult(long requestId, in String[] candidates);

    /** Returns a HandwritingError wire code; no onResult follows. */
    void onError(long requestId, int errorCode);
}
