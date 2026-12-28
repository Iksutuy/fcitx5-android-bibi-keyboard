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
 * 手写窗口/UI/InputView/Service 接线的静态回归测试（纯 JVM，不验证运行时 IME 生命周期）。
 *
 * 覆盖：HandwritingWindow 为 SimpleInputWindow、每次 attach 独立 SupervisorJob/Controller/
 * Backend、PluginHandwritingBackend(appContext)、onDetached/onWindowHidden 幂等 release、
 * onWindowShown 重建；打开清组合态/关闭常用语浮层；提交走 service.commitHandwriting；无
 * Activity/Intent/黑色背景/ML Kit；InputView 路由 ShowHandwriting/ShowKeyboard/Clear；
 * Service commitHandwriting 守卫、onStartInputView 重算 flags、token 清理、物理键盘/敏感强制
 * 键盘；双语字符串、图标与 AppPrefs 键存在。
 *
 * 局限：源码扫描不能替代 Robolectric/androidTest 与真机验收；窗口 attach/detach、提交守卫、
 * 更多菜单开关、隐藏恢复等运行时行为需云端 CI 与设备验收确认。
 */
class HandwritingWindowWiringTest {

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

    private val windowPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingWindow.kt"
    private val uiPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingUi.kt"
    private val candidatePath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingCandidateBar.kt"
    private val inputViewPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt"
    private val servicePath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"

    @Test
    fun `window owns per attach backend and coroutine scope`() {
        val source = source(windowPath)
        assertTrue(source.contains("InputWindow.SimpleInputWindow<HandwritingWindow>"))
        assertTrue(source.contains("SupervisorJob()"))
        assertTrue(source.contains("PluginHandwritingBackend(appContext)"))
        assertTrue(source.contains("HandwritingController("))
        assertTrue(source.contains("override fun onAttached()"))
        assertTrue(source.contains("override fun onDetached()"))
        assertTrue(source.contains("fun onWindowHidden()"))
        assertTrue(source.contains("fun onWindowShown()"))
        assertTrue(source.contains("fun releaseForLifecycle()"))
        assertTrue(source.contains("service.beginHandwritingSession"))
        assertTrue(source.contains("service.endHandwritingSession"))
        assertTrue(source.contains("service.prepareHandwritingInputWindow()"))
        assertTrue(source.contains("service.commitHandwriting(text)"))
        assertFalse("No Activity launches from IME window", source.contains("startActivity"))
        assertFalse("No Intent", source.contains("Intent("))
        assertFalse("No Activity import", source.contains("import android.app.Activity"))
    }

    @Test
    fun `window ui remains themed in-ime and exposes primary actions`() {
        val ui = source(uiPath)
        assertTrue(ui.contains("theme.keyTextColor"))
        assertTrue(ui.contains("theme.keyboardColor"))
        assertTrue(ui.contains("theme.keyBackgroundColor"))
        assertTrue(ui.contains("theme.clipboardEntryColor"))
        assertTrue(source(candidatePath).contains("theme.candidateTextColor"))
        assertTrue(ui.contains("ScrollView(ctx)"))
        assertTrue(ui.contains("R.string.handwriting_recognize"))
        assertTrue(ui.contains("R.string.back_to_keyboard"))
        assertTrue(ui.contains("R.string.handwriting_close"))
        assertTrue(ui.contains("R.string.handwriting_model_download"))
        assertTrue(ui.contains("R.string.handwriting_model_retry"))
        assertTrue(ui.contains("R.string.handwriting_sensitive_unavailable"))
        assertTrue(ui.contains("R.string.handwriting_plugin_or_gms_unavailable"))
        assertFalse("No black full screen background", ui.contains("Color.BLACK"))
        assertFalse("No Activity", ui.contains("startActivity"))
        assertTrue(source(candidatePath).contains("HorizontalScrollView"))
    }

    @Test
    fun `inputView routes handwriting by pure router and cleans lifecycle`() {
        val source = source(inputViewPath)
        assertTrue(source.contains("HandwritingWindowRouter"))
        assertTrue(source.contains("HandwritingWindowRoute.ShowHandwriting"))
        assertTrue(source.contains("HandwritingWindowRoute.ShowKeyboard"))
        assertTrue(source.contains("HandwritingWindowRoute.Clear"))
        assertTrue(source.contains("HandwritingPrivacyPolicy.isSensitive"))
        assertTrue(source.contains("service.currentInputSessionToken()"))
        assertTrue(source.contains("PhraseAddOverlayInput.isActive()"))
        assertTrue(source.contains("activeHandwritingWindow"))
        assertTrue(source.contains("onHandwritingWindowHidden"))
        assertTrue(source.contains("onHandwritingWindowShown"))
        assertTrue(source.contains("onHandwritingFinishInput"))
        assertTrue(source.contains("releaseHandwritingForLifecycle"))
        assertTrue(source.contains("cleanupHandwritingForViewLifecycle(this)"))
        assertTrue(source.contains("windowManager.attachWindow(window)"))
        assertTrue(source.contains("windowManager.attachWindow(KeyboardWindow)"))
        assertTrue(source.contains("isHandwritingWindowActive"))
        assertTrue(source.contains("backToKeyboardFromHandwriting"))
    }

    @Test
    fun `service exposes guarded commit and fresh flags lifecycle`() {
        val source = source(servicePath)
        assertTrue(source.contains("fun commitHandwriting(text: String): Boolean"))
        assertTrue(source.contains("HandwritingCommitPolicy.canCommit"))
        assertTrue(source.contains("currentInputSessionToken"))
        assertTrue(source.contains("currentInputConnection != null"))
        assertTrue(source.contains("PhraseAddOverlayInput.isActive()"))
        assertTrue(source.contains("HandwritingPrivacyPolicy.isSensitive(info, flags)"))
        assertTrue(source.contains("capabilityFlags = CapabilityFlags.fromEditorInfo(info)"))
        assertTrue(source.contains("prepareHandwritingInputWindow"))
        assertTrue(source.contains("clearPhraseAddOverlayForLifecycle"))
        assertTrue(source.contains("onHandwritingWindowHidden"))
        assertTrue(source.contains("onHandwritingWindowShown"))
        assertTrue(source.contains("onHandwritingFinishInput"))
        assertTrue(source.contains("cleanupHandwritingForViewLifecycle"))
        assertTrue(source.contains("onHandwritingInputSuppressed"))
        assertTrue(source.contains("KEYCODE_BACK"))
        assertTrue(source.contains("currentInputAllowsHandwriting"))
        assertTrue(source.contains("rerouteHandwritingWindow"))
        assertTrue(source.contains("setHandwritingEnabled"))
    }

    @Test
    fun `resources are bilingual and entry icons exist`() {
        val defaultStrings = source("app/src/main/res/values/strings.xml")
        val zhStrings = source("app/src/main/res/values-zh-rCN/strings.xml")
        val twStrings = source("app/src/main/res/values-zh-rTW/strings.xml")
        val keys = listOf(
            "handwriting",
            "handwriting_close",
            "handwriting_recognize",
            "handwriting_canvas_description",
            "handwriting_candidate_bar_description",
            "handwriting_hint",
            "handwriting_recognizing",
            "handwriting_recognition_failed",
            "handwriting_candidate_commit_failed",
            "handwriting_model_not_downloaded",
            "handwriting_model_downloading",
            "handwriting_model_download",
            "handwriting_model_download_wifi_only",
            "handwriting_model_failed",
            "handwriting_model_retry",
            "handwriting_model_unsupported",
            "handwriting_plugin_or_gms_unavailable",
            "handwriting_sensitive_unavailable",
            "handwriting_language",
            "handwriting_language_chinese_simplified",
        )
        for (key in keys) {
            assertTrue("missing default string $key", defaultStrings.contains("name=\"$key\""))
            assertTrue("missing zh string $key", zhStrings.contains("name=\"$key\""))
            assertTrue("missing tw string $key", twStrings.contains("name=\"$key\""))
        }
        assertTrue(repoFile("app/src/main/res/drawable/ic_baseline_handwriting_24.xml").isFile)
        assertTrue(repoFile("app/src/main/res/drawable/ic_baseline_close_24.xml").isFile)
    }

    @Test
    fun `app module does not add ml kit dependency`() {
        val gradle = source("app/build.gradle.kts")
        assertFalse(gradle.contains("mlkit"))
        assertFalse(gradle.contains("handwriting-mlkit"))
        val manifest = source("app/src/main/AndroidManifest.xml")
        assertFalse(manifest.contains("mlkit"))
    }

    @Test
    fun `app prefs store only configuration and default off`() {
        val prefs = source("app/src/main/java/org/fcitx/fcitx5/android/data/prefs/AppPrefs.kt")
        assertTrue(prefs.contains("inner class Handwriting"))
        assertTrue(prefs.contains("\"handwriting_enabled\", false"))
        assertTrue(prefs.contains("\"handwriting_wifi_only\""))
        assertTrue(prefs.contains("HandwritingLanguage.ChineseSimplified"))
        assertFalse(prefs.contains("handwriting_ink"))
        assertFalse(prefs.contains("handwriting_stroke"))
    }
}
