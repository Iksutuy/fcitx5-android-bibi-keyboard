/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.common.handwriting.HandwritingProtocol

/**
 * Metadata of one discovered service advertising the handwriting provider
 * action, narrowed to the fields used for trust checks.
 *
 * @property packageName declaring package of the service
 * @property serviceName service class name
 * @property exported whether the service is exported
 * @property permission service-level binding permission, if any
 */
internal data class HandwritingProviderServiceCandidate(
    val packageName: String,
    val serviceName: String,
    val exported: Boolean,
    val permission: String?,
)

/**
 * Pure trust policy for selecting the optional handwriting provider.
 *
 * The signature-level PLUGIN permission on the service only authenticates the
 * main app to the service; it does not prove the provider package is ours.
 * Selection therefore requires all of:
 * - package name exactly equals [HandwritingProtocol.pluginPackage] (release
 *   package, or `.debug` variant for debug main apps);
 * - service is exported;
 * - service requires the main app's signature-level PLUGIN permission;
 * - the package is signed with the same certificate as the main app.
 *
 * This rejects prefix-collision packages and re-signed lookalikes even when
 * they declare the matching action, permission and service shape.
 */
internal object HandwritingProviderPolicy {
    /**
     * Returns whether [candidate] is the trusted provider for [applicationId].
     *
     * @param candidate discovered service metadata
     * @param applicationId main app application id
     * @param isSameSignature returns true when the package is signed with the
     *   same certificate as the main app
     * @return true when the candidate must be trusted
     */
    fun isTrusted(
        candidate: HandwritingProviderServiceCandidate,
        applicationId: String,
        isSameSignature: (String) -> Boolean,
    ): Boolean {
        val expectedPackage = HandwritingProtocol.pluginPackage(applicationId)
        val expectedPermission = HandwritingProtocol.pluginPermission(applicationId)
        if (candidate.packageName != expectedPackage) return false
        if (!candidate.exported) return false
        if (candidate.permission != expectedPermission) return false
        return isSameSignature(candidate.packageName)
    }
}
