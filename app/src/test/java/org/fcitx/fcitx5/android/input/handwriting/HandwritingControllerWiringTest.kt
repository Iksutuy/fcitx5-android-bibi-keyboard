/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Controller/状态机/策略接线的静态回归测试（纯 JVM）。
 *
 * 验证 Controller 不依赖 Android UI/SharedPreferences/日志/Activity，只通过 `HandwritingBackend`
 * 接口调用后端；状态机覆盖 Idle/Drawing/Recognizing/Candidates/Error/ModelRequired；识别队列
 * 为 conflated 单飞 worker；隐私/路由为纯 JVM 对象；模型 StateFlow/下载/重试方法齐全。
 */
class HandwritingControllerWiringTest {

    private fun repoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("Cannot locate $relativePath from ${System.getProperty("user.dir")}")
    }

    private fun source(relativePath: String): String = repoFile(relativePath).readText()

    private val dir = "app/src/main/java/org/fcitx/fcitx5/android/input/handwriting"

    @Test
    fun `controller is pure jvm and backend only`() {
        val source = source("$dir/HandwritingController.kt")
        assertFalse("Controller must not import android", source.contains("import android."))
        assertFalse("Controller must not use Android UI", source.contains("android.view"))
        assertFalse("Controller must not persist", source.contains("SharedPreferences"))
        assertFalse("Controller must not log ink", source.contains("Timber."))
        assertFalse("Controller must not log ink", source.contains("Log."))
        assertFalse("Controller must not launch Activity", source.contains("startActivity"))
        assertFalse("Controller must not import Activity", source.contains("import android.app.Activity"))
        assertTrue(source.contains("HandwritingPluginAvailability"))
        assertTrue(source.contains("pluginAvailability"))
        assertTrue(source.contains("HandwritingException"))
        assertTrue(source.contains("HandwritingError.PLUGIN_UNAVAILABLE"))
        assertTrue(source.contains("HandwritingError.UNSUPPORTED"))
        assertTrue(source.contains("fun onModelCancel()"))
        assertFalse(source.contains("mlkit"))
        assertTrue(source.contains("HandwritingBackend"))
        assertTrue(source.contains("Channel.CONFLATED"))
        assertTrue(source.contains("workerLoop"))
        assertTrue(source.contains("backend.recognize("))
        assertTrue(source.contains("backend.refreshModelState(mode)"))
        assertTrue(source.contains("backend.downloadModel(mode, wifiOnly)"))
        assertTrue(source.contains("latestRequestId"))
        assertTrue(source.contains("generation"))
    }

    @Test
    fun `state machine covers required states`() {
        val state = source("$dir/HandwritingState.kt")
        listOf(
            "data object Idle",
            "data object Drawing",
            "data object Recognizing",
            "data class Candidates",
            "data class Error",
            "data class ModelRequired",
        ).forEach { assertTrue("missing $it", state.contains(it)) }
    }

    @Test
    fun `privacy and router are pure jvm and use required signals`() {
        val privacy = source("$dir/HandwritingPrivacyPolicy.kt")
        assertTrue(privacy.contains("isPasswordOrSensitive"))
        assertTrue(privacy.contains("CapabilityFlag.Password"))
        assertTrue(privacy.contains("CapabilityFlag.Sensitive"))
        assertTrue(privacy.contains("HandwritingCommitPolicy"))
        assertFalse(privacy.contains("hasAny"))
        val router = source("$dir/HandwritingWindowRouter.kt")
        assertTrue(router.contains("HandwritingWindowRoute.ShowHandwriting"))
        assertTrue(router.contains("HandwritingWindowRoute.ShowKeyboard"))
        assertTrue(router.contains("HandwritingWindowRoute.Clear"))
        assertTrue(router.contains("editorInfoKnown"))
        assertTrue(router.contains("inputSessionToken"))
        assertTrue(router.contains("physicalKeyboard"))
        assertTrue(router.contains("phraseOverlayActive"))
        assertFalse(router.contains("import android."))
    }

    @Test
    fun `controller exposes required lifecycle methods`() {
        val source = source("$dir/HandwritingController.kt")
        listOf(
            "fun onStrokeStart(",
            "fun onStrokeMove(",
            "fun onStrokeEnd(",
            "fun onStrokeCancel(",
            "fun onUndo()",
            "fun onClear()",
            "fun recognizeNow()",
            "fun onCandidateSelected(",
            "fun onBack()",
            "fun onEditorInfoChanged(",
            "fun onModelRequested(",
            "fun onModelRetry(",
            "fun onWindowHidden()",
            "fun onWindowShown()",
            "fun close()",
        ).forEach { assertTrue("missing $it", source.contains(it)) }
    }

    @Test
    fun `capability flags adds number pin and shares password source`() {
        val flags = source("app/src/main/java/org/fcitx/fcitx5/android/core/CapabilityFlag.kt")
        assertTrue(flags.contains("fun isPasswordInputType(inputType: Int)"))
        assertTrue(flags.contains("TYPE_NUMBER_VARIATION_PASSWORD"))
        val target = source(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseTarget.kt",
        )
        assertTrue(target.contains("get() = CapabilityFlags.isPasswordInputType(inputType)"))
    }
}
