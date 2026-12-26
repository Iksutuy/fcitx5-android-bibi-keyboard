/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class VersionsTest {
    /** 三段版本与 ABI 后缀映射到新的单调 versionCode 公式。 */
    @Test
    fun versionCodeFollowsReleaseAndAbi() {
        assertEquals(4_002_002, Versions.calculateVersionCode("0.4.2", "arm64-v8a"))
        assertEquals(4_002_001, Versions.calculateVersionCode("0.4.2", "armeabi-v7a"))
        assertEquals(4_003_002, Versions.calculateVersionCode("0.4.3", "arm64-v8a"))
        assertEquals(5_000_002, Versions.calculateVersionCode("0.5.0", "arm64-v8a"))
        assertEquals(100_000_002, Versions.calculateVersionCode("1.0.0", "arm64-v8a"))
    }

    /** 同一 X.Y.Z 下的四段微版本具有不同且递增的 versionCode。 */
    @Test
    fun versionCodeDistinguishesMicroReleases() {
        assertEquals(401_200, Versions.versionCode("0.4.12"))
        assertEquals(401_201, Versions.versionCode("0.4.12.1"))
        assertEquals(401_202, Versions.versionCode("0.4.12.2"))
        assertEquals(401_300, Versions.versionCode("0.4.13"))
        assertEquals(4_012_002, Versions.calculateVersionCode("0.4.12", "arm64-v8a"))
        assertEquals(4_012_012, Versions.calculateVersionCode("0.4.12.1", "arm64-v8a"))
        assertEquals(4_012_022, Versions.calculateVersionCode("0.4.12.2", "arm64-v8a"))
        assertEquals(4_013_002, Versions.calculateVersionCode("0.4.13", "arm64-v8a"))
    }

    /** 新公式对旧三段版本严格大于旧 versionCode（0.4.12 旧值 103012）。 */
    @Test
    fun versionCodeExceedsLegacyThreeSegmentCodes() {
        val legacyCodes = mapOf(
            "0.1.3" to 100_003,
            "0.4.12" to 103_012,
            "0.4.13" to 103_013,
            "0.5.0" to 104_000,
            "1.0.0" to 1_000_000,
        )
        legacyCodes.forEach { (version, legacy) ->
            assertTrue(
                Versions.versionCode(version) > legacy,
                "$version must exceed legacy versionCode $legacy",
            )
            assertTrue(
                Versions.calculateVersionCode(version, "arm64-v8a") > legacy * 10 + 2,
                "$version arm64 must exceed the legacy ABI-suffixed code",
            )
        }
    }

    /** 版本推进（含微版本、补丁、次版本、主版本）时 versionCode 严格递增。 */
    @Test
    fun versionCodeIncreasesAcrossReleases() {
        val releases = listOf(
            "0.4.1", "0.4.2", "0.4.12", "0.4.12.1", "0.4.12.2",
            "0.4.13", "0.5.0", "0.10.0", "1.0.0",
        )
        val codes = releases.map { Versions.calculateVersionCode(it, "arm64-v8a") }
        assertTrue(codes.zipWithNext().all { (a, b) -> b > a }, codes.toString())
    }

    /** 非语义版本名回退到 baseVersionName；git-describe 后缀仍解析出三段版本。 */
    @Test
    fun versionCodeFallsBackForNonSemverBuildName() {
        assertEquals(
            Versions.calculateVersionCode("0.1.3", "arm64-v8a"),
            Versions.calculateVersionCode("git-describe-fallback", "arm64-v8a"),
        )
        assertEquals(1_003_002, Versions.calculateVersionCode("0.1.3", "arm64-v8a"))
        assertEquals(4_002_002, Versions.calculateVersionCode("v0.4.2-3-gabcdef", "arm64-v8a"))
    }

    /** 超出分段范围或 Int 上限时显式失败，避免静默碰撞/溢出。 */
    @Test
    fun versionCodeRejectsOutOfRangeSegments() {
        assertFailsWith<IllegalArgumentException> { Versions.versionCode("0.4.12.100") }
        assertFailsWith<IllegalArgumentException> { Versions.versionCode("0.4.1000.0") }
        assertFailsWith<IllegalArgumentException> { Versions.versionCode("0.100.0.0") }
        assertFailsWith<IllegalArgumentException> {
            Versions.calculateVersionCode("21.99.999.99", "arm64-v8a")
        }
    }
}
