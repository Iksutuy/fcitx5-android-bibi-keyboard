/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.fcitx.fcitx5.android.common.handwriting.HandwritingProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 插件声明级可用性策略的纯 JVM 测试（不依赖 PackageManager）。
 *
 * 覆盖 release/debug 插件包名配对、前缀碰撞/错误包名拒绝、未导出/错误 permission 拒绝；对应
 * C1 无插件路径里“插件未安装/不兼容”与可用性的区分依据。
 */
class HandwritingPluginAvailabilityTest {

    private val releaseApp = "org.fcitx.fcitx5.android"
    private val debugApp = "$releaseApp.debug"

    @Test
    fun `release app pairs with base plugin package`() {
        assertEquals(
            HandwritingProtocol.PLUGIN_PACKAGE_PREFIX,
            expectedHandwritingPluginPackage(releaseApp),
        )
        assertTrue(
            isHandwritingPluginDeclarationTrusted(
                packageName = HandwritingProtocol.PLUGIN_PACKAGE_PREFIX,
                exported = true,
                permission = HandwritingProtocol.pluginPermission(releaseApp),
                applicationId = releaseApp,
            )
        )
    }

    @Test
    fun `debug app pairs with debug plugin package only`() {
        val debugPlugin = "${HandwritingProtocol.PLUGIN_PACKAGE_PREFIX}.debug"
        assertEquals(debugPlugin, expectedHandwritingPluginPackage(debugApp))
        assertTrue(
            isHandwritingPluginDeclarationTrusted(
                packageName = debugPlugin,
                exported = true,
                permission = HandwritingProtocol.pluginPermission(debugApp),
                applicationId = debugApp,
            )
        )
        assertFalse(
            isHandwritingPluginDeclarationTrusted(
                packageName = HandwritingProtocol.PLUGIN_PACKAGE_PREFIX,
                exported = true,
                permission = HandwritingProtocol.pluginPermission(debugApp),
                applicationId = debugApp,
            )
        )
    }

    @Test
    fun `prefix collision wrong permission and non exported service are rejected`() {
        val permission = HandwritingProtocol.pluginPermission(releaseApp)
        assertFalse(
            isHandwritingPluginDeclarationTrusted(
                packageName = "${HandwritingProtocol.PLUGIN_PACKAGE_PREFIX}.evil",
                exported = true,
                permission = permission,
                applicationId = releaseApp,
            )
        )
        assertFalse(
            isHandwritingPluginDeclarationTrusted(
                packageName = HandwritingProtocol.PLUGIN_PACKAGE_PREFIX,
                exported = false,
                permission = permission,
                applicationId = releaseApp,
            )
        )
        assertFalse(
            isHandwritingPluginDeclarationTrusted(
                packageName = HandwritingProtocol.PLUGIN_PACKAGE_PREFIX,
                exported = true,
                permission = "com.example.OTHER_PERMISSION",
                applicationId = releaseApp,
            )
        )
        assertFalse(
            isHandwritingPluginDeclarationTrusted(
                packageName = HandwritingProtocol.PLUGIN_PACKAGE_PREFIX,
                exported = true,
                permission = null,
                applicationId = releaseApp,
            )
        )
    }
}
