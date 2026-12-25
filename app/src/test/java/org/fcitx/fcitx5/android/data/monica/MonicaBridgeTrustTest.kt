/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.MonicaBridgeContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `MonicaBridgeTrust` 的纯 JVM 信任策略测试。
 *
 * 覆盖：debug 固定调试证书、release 缺失 pin fail-closed、正确/错误签名、空/多签名者、官方
 * Monica 无桥服务、服务未导出/归属不符、API 28+ 与 API 23–27 的签名读取回退选择，以及授权入口
 * 描述符校验。不访问 Android PackageManager/Keystore；设备读取路径由云端编译与真机验收覆盖。
 */
class MonicaBridgeTrustTest {

    /** 调试证书 pin 解析出的 32 字节摘要；用于构造测试 facts。 */
    private val debugPin: ByteArray = requireNotNull(
        MonicaBridgeHex.parseSha256(MonicaBridgeTrustConfig.DEBUG_CERT_SHA256)
    )

    /** 构造测试用已安装包事实；默认单签名者且服务导出、归属正确。 */
    private fun facts(
        signers: List<ByteArray> = listOf(debugPin.copyOf()),
        packageName: String = TEST_SERVER_PACKAGE,
        servicePresent: Boolean = true,
        serviceExported: Boolean = true,
        servicePackageName: String? = TEST_SERVER_PACKAGE,
    ): InstalledMonicaFacts = InstalledMonicaFacts(
        packageName = packageName,
        signerSha256 = signers,
        servicePresent = servicePresent,
        serviceExported = serviceExported,
        servicePackageName = servicePackageName,
    )

    /** debug 构建只信任已知调试证书，且忽略 release pin。 */
    private fun debugPolicy(releasePin: String? = null): MonicaBridgeTrustPolicy =
        MonicaBridgeTrustPolicy(MonicaBridgeTrustConfig(debug = true, releasePin = releasePin))

    /** release 构建信任策略；传入 null 表示未配置 pin。 */
    private fun releasePolicy(pin: String?): MonicaBridgeTrustPolicy =
        MonicaBridgeTrustPolicy(MonicaBridgeTrustConfig(debug = false, releasePin = pin))

    @Test
    fun `debug build trusts known debug certificate`() {
        val state = debugPolicy().evaluate(facts())
        assertTrue(state.trusted)
        assertNull(state.error)
        assertTrue(state.debugBuild)
        assertTrue(state.pinConfigured)
        assertEquals(TEST_SERVER_PACKAGE, state.packageName)
        assertTrue(debugPin.contentEquals(state.expectedSignerSha256))
        assertTrue(debugPin.contentEquals(state.installedSignerSha256))
    }

    @Test
    fun `debug build ignores configured release pin`() {
        val otherPin = MonicaBridgeHex.toLowerHex(ByteArray(32) { 0x11 })
        val policy = debugPolicy(releasePin = otherPin)
        val state = policy.evaluate(facts())
        assertTrue(state.trusted)
        assertTrue(debugPin.contentEquals(state.expectedSignerSha256))
    }

    @Test
    fun `debug build rejects signer different from debug certificate`() {
        val other = ByteArray(32) { 0x22 }
        val state = debugPolicy().evaluate(facts(signers = listOf(other)))
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.SIGNER_MISMATCH, state.error)
        assertEquals(1, state.installedSignerCount)
        assertTrue(other.contentEquals(state.installedSignerSha256))
    }

    @Test
    fun `release build without pin fails closed`() {
        for (pin in listOf(null, "", "   ")) {
            val state = releasePolicy(pin).evaluate(facts())
            assertFalse(state.trusted)
            assertEquals(MonicaBridgeError.PIN_NOT_CONFIGURED, state.error)
            assertFalse(state.pinConfigured)
            assertTrue(state.debugBuild.not())
            assertNull(state.expectedSignerSha256)
        }
    }

    @Test
    fun `release build with malformed pin fails closed`() {
        val state = releasePolicy("not-a-sha256").evaluate(facts())
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.PIN_NOT_CONFIGURED, state.error)
        assertFalse(state.pinConfigured)
    }

    @Test
    fun `release build with configured pin trusts matching signer`() {
        val pin = MonicaBridgeHex.formatSha256(ByteArray(32) { 0x33 })
        val state = releasePolicy(pin).evaluate(facts(signers = listOf(ByteArray(32) { 0x33 })))
        assertTrue(state.trusted)
        assertNull(state.error)
        assertTrue(state.pinConfigured)
        assertFalse(state.debugBuild)
    }

    @Test
    fun `release build rejects non matching signer`() {
        val pin = MonicaBridgeHex.formatSha256(ByteArray(32) { 0x33 })
        val state = releasePolicy(pin).evaluate(facts(signers = listOf(ByteArray(32) { 0x44 })))
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.SIGNER_MISMATCH, state.error)
    }

    @Test
    fun `missing package reports not installed`() {
        val state = debugPolicy().evaluate(null)
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.NOT_INSTALLED, state.error)
        assertFalse(state.packageInstalled)
        assertTrue(state.pinConfigured)
    }

    @Test
    fun `package name mismatch is treated as not installed`() {
        val state = debugPolicy().evaluate(facts(packageName = "com.example.other"))
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.NOT_INSTALLED, state.error)
    }

    @Test
    fun `official monica without bridge service is reported`() {
        val state = debugPolicy().evaluate(facts(servicePresent = false, servicePackageName = null))
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.OFFICIAL_WITHOUT_BRIDGE, state.error)
        assertTrue(state.packageInstalled)
        assertFalse(state.bridgeServicePresent)
    }

    @Test
    fun `non exported service is rejected`() {
        val state = debugPolicy().evaluate(facts(serviceExported = false))
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.SERVICE_UNTRUSTED, state.error)
        assertTrue(state.bridgeServicePresent)
        assertFalse(state.bridgeServiceExported)
    }

    @Test
    fun `service owned by another package is rejected`() {
        val state = debugPolicy().evaluate(facts(servicePackageName = "com.example.other"))
        assertFalse(state.trusted)
        assertEquals(MonicaBridgeError.SERVICE_UNTRUSTED, state.error)
        assertFalse(state.serviceOwnedByPackage)
    }

    @Test
    fun `empty or multiple signers are rejected`() {
        val empty = debugPolicy().evaluate(facts(signers = emptyList()))
        assertFalse(empty.trusted)
        assertEquals(MonicaBridgeError.SIGNER_MISMATCH, empty.error)
        assertEquals(0, empty.installedSignerCount)

        val multiple = debugPolicy().evaluate(facts(signers = listOf(debugPin.copyOf(), debugPin.copyOf())))
        assertFalse(multiple.trusted)
        assertEquals(MonicaBridgeError.SIGNER_MISMATCH, multiple.error)
        assertEquals(2, multiple.installedSignerCount)
    }

    @Test
    fun `api 28 and above selects signing certificates`() {
        for (api in listOf(28, 29, 30, 33, 36)) {
            assertEquals(SignerApi.SIGNING_CERTIFICATES, signerApiFor(api))
        }
    }

    @Test
    fun `api 23 to 27 falls back to legacy signatures`() {
        for (api in listOf(23, 24, 25, 26, 27)) {
            assertEquals(SignerApi.SIGNATURES, signerApiFor(api))
        }
    }

    @Test
    fun `signer digest selection follows api boundary`() {
        val modern = listOf(ByteArray(32) { 0x55 })
        val legacy = listOf(ByteArray(32) { 0x66 })
        assertTrue(legacy.single().contentEquals(selectSignerDigests(27, modern, legacy)?.single()))
        assertTrue(modern.single().contentEquals(selectSignerDigests(28, modern, legacy)?.single()))
    }

    @Test
    fun `expected service identity is fixed to monica bridge service`() {
        assertEquals(TEST_SERVER_PACKAGE, MonicaBridgeTrust.MONICA_PACKAGE)
        assertEquals(MonicaBridgeTrust.SERVICE_CLASS, "takagi.ru.monica.imebridge.MonicaImeBridgeService")
        assertEquals("takagi.ru.monica.imebridge.MonicaImeBridgeService", MonicaBridgeTrust.SERVICE_CLASS)
    }

    @Test
    fun `auth intent descriptor must match frozen action package and class`() {
        val packageName = TEST_SERVER_PACKAGE
        val className = MonicaBridgeContract.AUTH_ACTIVITY_CLASS
        assertTrue(
            MonicaBridgeAuthIntentPolicy.isValid(
                MonicaBridgeContract.ACTION_AUTHORIZE,
                packageName,
                className,
                packageName,
            )
        )
        assertFalse(
            MonicaBridgeAuthIntentPolicy.isValid(
                "dev.monicabridge.api.action.OTHER",
                packageName,
                className,
                packageName,
            )
        )
        assertFalse(
            MonicaBridgeAuthIntentPolicy.isValid(
                MonicaBridgeContract.ACTION_AUTHORIZE,
                "com.example.other",
                className,
                packageName,
            )
        )
        assertFalse(
            MonicaBridgeAuthIntentPolicy.isValid(
                MonicaBridgeContract.ACTION_AUTHORIZE,
                packageName,
                "com.example.other.AuthActivity",
                packageName,
            )
        )
        assertFalse(
            MonicaBridgeAuthIntentPolicy.isValid(
                MonicaBridgeContract.ACTION_AUTHORIZE,
                packageName,
                className,
                "com.example.other",
            )
        )
    }

    @Test
    fun `sha256 parsing accepts colon and uppercase forms`() {
        val parsed = MonicaBridgeHex.parseSha256(
            "b9:5c:b7:ff:a8:90:d7:7b:9a:18:84:9f:30:08:cc:da:" +
                "5c:7d:76:e7:31:95:1c:4f:a4:9d:00:3d:f7:1d:3d:09"
        )
        assertNotNull(parsed)
        assertEquals(32, parsed!!.size)
        assertEquals(
            "B9:5C:B7:FF:A8:90:D7:7B:9A:18:84:9F:30:08:CC:DA:" +
                "5C:7D:76:E7:31:95:1C:4F:A4:9D:00:3D:F7:1D:3D:09",
            MonicaBridgeHex.formatSha256(requireNotNull(parsed))
        )
        assertNull(MonicaBridgeHex.parseSha256("zz"))
    }
}
