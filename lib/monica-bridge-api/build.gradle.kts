/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
plugins {
    id("org.fcitx.fcitx5.android.lib-convention")
}

android {
    namespace = "dev.monicabridge.api"

    buildFeatures {
        // 协议契约由 AIDL parcelable 生成 Java 类，Kotlin canonicalizer 依赖这些生成类；
        // 必须在本独立 library 模块启用 AIDL，不能只把 .aidl 加入 app sourceSet。
        aidl = true
    }

    sourceSets {
        getByName("main") {
            // 唯一来源为固定 commit 的 git submodule（libs/monica-bridge-api），不复制/修改协议仓库。
            kotlin.srcDir("$rootDir/libs/monica-bridge-api/src/main/java")
            aidl.srcDir("$rootDir/libs/monica-bridge-api/src/main/aidl")
        }
    }
}
