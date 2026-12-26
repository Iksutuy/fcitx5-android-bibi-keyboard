/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

import org.gradle.api.JavaVersion

object Versions {

    val java = JavaVersion.VERSION_11
    const val compileSdk = 36
    const val minSdk = 23
    const val targetSdk = 36

    const val defaultCMake = "3.31.6"
    const val defaultNDK = "28.0.13004108"
    const val defaultBuildTools = "36.1.0"

    // Fallback used only when no semantic version is available.
    const val baseVersionName = "0.1.3"

    val supportedABIs = setOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
    const val fallbackABI = "arm64-v8a"

    private val semver = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:\.(\d+))?(?:$|[.-])""")

    // 分段上限：保证每一段都能编码进 base versionCode，且 base * 10 + abi 不溢出 Int。
    private const val MAX_MINOR = 99
    private const val MAX_PATCH = 999
    private const val MAX_MICRO = 99
    private const val MAX_BASE_VERSION_CODE = Int.MAX_VALUE / 10

    /**
     * 单调递增的 Android versionCode（不含 ABI 后缀）。
     *
     * 与 `scripts/auto_release.py::version_code` 保持一致：
     * `major * 10_000_000 + minor * 100_000 + patch * 100 + micro`。
     * 支持三段 `X.Y.Z`（micro=0）与四段 `X.Y.Z.M` 微版本，例如
     * 0.4.12 -> 401200、0.4.12.1 -> 401201、0.4.13 -> 401300、
     * 0.5.0 -> 500000、1.0.0 -> 10000000。新公式对所有已发布三段版本
     * 都大于旧公式（例如 0.4.12 旧值 103012），且同一 X.Y.Z 下的微版本
     * 可以区分。每段超出编码范围时抛出 [IllegalArgumentException]，避免
     * 静默碰撞。
     *
     * @param versionName 版本名（可带 v 前缀与 git-describe 后缀）。
     * @return 基础 versionCode（未附加 ABI）。
     */
    fun versionCode(versionName: String): Int {
        val match = semver.find(versionName.trim()) ?: return versionCode(baseVersionName)
        val major = match.groupValues[1].toInt()
        val minor = match.groupValues[2].toInt()
        val patch = match.groupValues[3].toInt()
        val micro = match.groupValues[4].toIntOrNull() ?: 0
        require(minor <= MAX_MINOR && patch <= MAX_PATCH && micro <= MAX_MICRO) {
            "version segments out of range for versionCode: $versionName"
        }
        val code = major.toLong() * 10_000_000L +
            minor.toLong() * 100_000L +
            patch.toLong() * 100L +
            micro
        require(code <= MAX_BASE_VERSION_CODE) {
            "versionCode base out of range for $versionName: $code"
        }
        return code.toInt()
    }

    /**
     * 计算带 ABI 后缀的最终 Android versionCode。
     *
     * 结果等于 [versionCode] 的基础值乘 10 加上 ABI id（armeabi-v7a=1、
     * arm64-v8a=2、x86=3、x86_64=4，未知 ABI 为 0），并对 Int 溢出做
     * 显式保护。
     *
     * @param versionName 版本名（三或四段语义版本）。
     * @param abi ABI 名称。
     * @return 最终 versionCode。
     */
    fun calculateVersionCode(versionName: String, abi: String = fallbackABI): Int {
        val abiId = when (abi) {
            "armeabi-v7a" -> 1
            "arm64-v8a" -> 2
            "x86" -> 3
            "x86_64" -> 4
            else -> 0
        }
        val code = versionCode(versionName).toLong() * 10 + abiId
        require(code <= Int.MAX_VALUE) {
            "versionCode out of range for $versionName ($abi): $code"
        }
        return code.toInt()
    }
}
