/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting;

/** Callback for one downloadModel() request. */
interface IHandwritingModelCallback {
    /** Reports a progress (DOWNLOADING) or terminal model state wire code for mode. */
    void onModelState(int mode, int state);

    /** Reports a HandwritingError wire code for mode; no terminal state follows. */
    void onError(int mode, int errorCode);
}
