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
 * 工具栏“更多”菜单手写开关的静态接线测试（纯 JVM）。
 *
 * 覆盖：StatusAreaEntry 新增 Handwriting 类型与 toggleable/active；StatusAreaEntryUi 渲染真实
 * Switch；StatusAreaWindow 点击持久化 enabled、敏感/未知 EditorInfo 强制键盘并提示、
 * 刷新开关 active、不启动 Activity；不通过 `moreButton` 以外新增入口。
 *
 * 局限：真实点击、Switch 渲染、窗口切换与持久化恢复需 Robolectric/androidTest 与真机验收。
 */
class HandwritingStatusAreaWiringTest {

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

    private val statusDir = "app/src/main/java/org/fcitx/fcitx5/android/input/status"

    @Test
    fun `status entry exposes handwriting toggle type`() {
        val entry = source("$statusDir/StatusAreaEntry.kt")
        assertTrue(entry.contains("Handwriting,"))
        assertTrue(entry.contains("val toggleable: Boolean = false"))
        assertTrue(entry.contains("active: Boolean = false"))
    }

    @Test
    fun `status entry ui renders a real switch`() {
        val ui = source("$statusDir/StatusAreaEntryUi.kt")
        assertTrue(ui.contains("import android.widget.Switch"))
        assertTrue(ui.contains("val toggleSwitch = Switch(ctx)"))
        assertTrue(ui.contains("entry.toggleable"))
        assertTrue(ui.contains("toggleSwitch.isChecked = entry.active"))
        assertTrue(ui.contains("isClickable = false"))
        assertTrue(ui.contains("isFocusable = false"))
        assertTrue(ui.contains("thumbTintList"))
        assertTrue(ui.contains("trackTintList"))
        assertTrue(ui.contains("centerOn(bkg)"))
    }

    @Test
    fun `status window toggles persisted enabled and reroutes without activity`() {
        val window = source("$statusDir/StatusAreaWindow.kt")
        assertTrue(window.contains("R.string.handwriting"))
        assertTrue(window.contains("R.drawable.ic_baseline_handwriting_24"))
        assertTrue(window.contains("Handwriting,"))
        assertTrue(window.contains("active = handwritingPrefs.enabled.getValue()"))
        assertTrue(window.contains("toggleable = true"))
        assertTrue(window.contains("handwritingPrefs.enabled.setValue(enabled)"))
        assertTrue(window.contains("service.currentInputAllowsHandwriting()"))
        assertTrue(window.contains("R.string.handwriting_sensitive_unavailable"))
        assertTrue(window.contains("service.rerouteHandwritingWindow()"))
        assertTrue(window.contains("updateEntries()"))
        assertFalse(window.contains("startActivity"))
    }

    @Test
    fun `more remains the only toolbar entry and window preserves bar`() {
        val bar = source("app/src/main/java/org/fcitx/fcitx5/android/input/bar/KawaiiBarComponent.kt")
        assertTrue(bar.contains("moreButton.setOnClickListener"))
        assertTrue(bar.contains("windowManager.attachWindow(StatusAreaWindow())"))
        val window = source(
            "app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingWindow.kt",
        )
        assertTrue(window.contains("InputWindow.SimpleInputWindow"))
    }
}
