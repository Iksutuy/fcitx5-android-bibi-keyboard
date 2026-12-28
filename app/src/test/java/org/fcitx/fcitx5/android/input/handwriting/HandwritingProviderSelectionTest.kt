/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.common.handwriting.HandwritingProtocol
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the provider trust policy: exact package matching for
 * release/debug and rejection of prefix-collision or re-signed providers.
 */
class HandwritingProviderSelectionTest {

    private val releaseAppId = "org.fcitx.fcitx5.android"
    private val debugAppId = "org.fcitx.fcitx5.android.debug"
    private val releasePackage = HandwritingProtocol.pluginPackage(releaseAppId)
    private val debugPackage = HandwritingProtocol.pluginPackage(debugAppId)

    private fun candidate(
        packageName: String,
        exported: Boolean = true,
        permission: String? = HandwritingProtocol.pluginPermission(releaseAppId),
    ) = HandwritingProviderServiceCandidate(
        packageName = packageName,
        serviceName = "$packageName.MainService",
        exported = exported,
        permission = permission,
    )

    @Test
    fun `release build accepts only exact signed exported package`() {
        assertTrue(
            HandwritingProviderPolicy.isTrusted(
                candidate(releasePackage),
                releaseAppId,
                isSameSignature = { true },
            )
        )
        assertFalse(
            HandwritingProviderPolicy.isTrusted(
                candidate(releasePackage),
                releaseAppId,
                isSameSignature = { false },
            )
        )
        assertFalse(
            HandwritingProviderPolicy.isTrusted(
                candidate(releasePackage, exported = false),
                releaseAppId,
                isSameSignature = { true },
            )
        )
        assertFalse(
            HandwritingProviderPolicy.isTrusted(
                candidate(releasePackage, permission = "org.fcitx.fcitx5.android.permission.OTHER"),
                releaseAppId,
                isSameSignature = { true },
            )
        )
    }

    @Test
    fun `prefix collision package is rejected even with matching signature`() {
        val forgedPackage = "$releasePackage.evil"
        assertFalse(
            HandwritingProviderPolicy.isTrusted(
                candidate(
                    packageName = forgedPackage,
                    permission = HandwritingProtocol.pluginPermission(releaseAppId),
                ),
                releaseAppId,
                isSameSignature = { true },
            )
        )
        assertFalse(
            HandwritingProviderPolicy.isTrusted(
                candidate(packageName = "${releasePackage}2"),
                releaseAppId,
                isSameSignature = { true },
            )
        )
    }

    @Test
    fun `debug build accepts only the debug variant package`() {
        assertFalse(
            HandwritingProviderPolicy.isTrusted(
                candidate(
                    packageName = releasePackage,
                    permission = HandwritingProtocol.pluginPermission(debugAppId),
                ),
                debugAppId,
                isSameSignature = { true },
            )
        )
        assertTrue(
            HandwritingProviderPolicy.isTrusted(
                candidate(
                    packageName = debugPackage,
                    permission = HandwritingProtocol.pluginPermission(debugAppId),
                ),
                debugAppId,
                isSameSignature = { true },
            )
        )
    }

    @Test
    fun `release build rejects the debug package`() {
        assertFalse(
            HandwritingProviderPolicy.isTrusted(
                candidate(
                    packageName = debugPackage,
                    permission = HandwritingProtocol.pluginPermission(releaseAppId),
                ),
                releaseAppId,
                isSameSignature = { true },
            )
        )
    }
}
