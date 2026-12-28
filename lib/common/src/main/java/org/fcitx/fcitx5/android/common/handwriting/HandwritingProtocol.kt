/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting

/**
 * Protocol metadata shared by the main app client and the provider plugin.
 *
 * Version/id/action tokens are re-exported from [IHandwritingRecognitionProvider]
 * (the AIDL interface) so there is a single source of truth.
 */
object HandwritingProtocol {
    /** Wire protocol version supported by this implementation. */
    val PROTOCOL_VERSION: Int = IHandwritingRecognitionProvider.PROTOCOL_VERSION

    /** Logical provider id expected during the handshake. */
    val PROVIDER_ID: String = IHandwritingRecognitionProvider.PROVIDER_ID

    /** Suffix appended to the main application id for the service action. */
    val SERVICE_ACTION_SUFFIX: String = IHandwritingRecognitionProvider.SERVICE_ACTION_SUFFIX

    /**
     * Package prefix of the optional provider plugin. Debug builds append
     * `.debug` through the plugin applicationIdSuffix.
     */
    const val PLUGIN_PACKAGE_PREFIX: String = "org.fcitx.fcitx5.android.plugin.handwriting_mlkit"

    /**
     * Builds the provider service action for [applicationId].
     *
     * @param applicationId main app application id (with `.debug` in debug builds)
     * @return action string placed on the plugin service intent-filter
     */
    fun serviceAction(applicationId: String): String = applicationId + SERVICE_ACTION_SUFFIX

    /**
     * Builds the signature-protected plugin permission name for [applicationId].
     *
     * @param applicationId main app application id (with `.debug` in debug builds)
     * @return permission expected on the provider service
     */
    fun pluginPermission(applicationId: String): String = "$applicationId.permission.PLUGIN"
}
