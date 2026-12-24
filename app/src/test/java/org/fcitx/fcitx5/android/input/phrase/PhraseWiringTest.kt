/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 常用语面板与工具栏接线的静态回归测试（纯 JVM，不引入 Robolectric）。
 *
 * 断言计划要求的按钮顺序与真实点击接线、`commitPhrase` 的最小真实实现、
 * 常用语面板不触碰剪贴板数据路径，以及所有 `phrase*` 字符串在默认与简体中文资源中都有定义。
 * 真机面板高度/窄屏布局仍由手工验收清单覆盖。
 */
class PhraseWiringTest {

    /** 从测试工作目录（通常为 app 模块）向上查找仓库根目录下的文件。 */
    private fun repoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("Cannot locate $relativePath from ${System.getProperty("user.dir")}")
    }

    /** 读取仓库内 UTF-8 文本文件。 */
    private fun repoText(relativePath: String): String = repoFile(relativePath).readText(Charsets.UTF_8)

    /** 工具栏 `ButtonsBarUi` 按 clipboardButton -> phraseButton -> moreButton 的顺序声明按钮。 */
    @Test
    fun `phrase button is declared between clipboard and more`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/bar/ui/idle/ButtonsBarUi.kt"
        )
        val clipboardIndex = source.indexOf("val clipboardButton")
        val phraseIndex = source.indexOf("val phraseButton")
        val moreIndex = source.indexOf("val moreButton")
        assertTrue("clipboardButton declaration missing", clipboardIndex >= 0)
        assertTrue("phraseButton declaration missing", phraseIndex >= 0)
        assertTrue("moreButton declaration missing", moreIndex >= 0)
        assertTrue("phraseButton must come after clipboardButton", clipboardIndex < phraseIndex)
        assertTrue("phraseButton must come before moreButton", phraseIndex < moreIndex)

        val phraseBlock = source.substring(phraseIndex, moreIndex)
        assertTrue(
            "phraseButton must use the dedicated icon",
            phraseBlock.contains("R.drawable.ic_phrase_24")
        )
        assertTrue(
            "phraseButton must have the phrases content description",
            phraseBlock.contains("R.string.phrases")
        )
    }

    /** `KawaiiBarComponent` 在剪贴板监听之后、more 之前把 phraseButton 接到 PhraseWindow。 */
    @Test
    fun `phrase button click attaches PhraseWindow between clipboard and more`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/bar/KawaiiBarComponent.kt"
        )
        val clipboardIndex = source.indexOf("clipboardButton.setOnClickListener")
        val phraseIndex = source.indexOf("phraseButton.setOnClickListener")
        val moreIndex = source.indexOf("moreButton.setOnClickListener")
        assertTrue("clipboardButton listener missing", clipboardIndex >= 0)
        assertTrue("phraseButton listener missing", phraseIndex >= 0)
        assertTrue("moreButton listener missing", moreIndex >= 0)
        assertTrue("phrase click must be after clipboard click", clipboardIndex < phraseIndex)
        assertTrue("phrase click must be before more click", phraseIndex < moreIndex)

        val phraseListener = source.substring(phraseIndex, moreIndex)
        assertTrue(
            "phrase click must attach PhraseWindow",
            phraseListener.contains("windowManager.attachWindow(PhraseWindow())")
        )
    }

    /** `FcitxInputMethodService.commitPhrase` 检查输入连接后复用 `commitText`，不重复实现提交逻辑。 */
    @Test
    fun `commitPhrase returns false without input connection and delegates to commitText`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        val start = source.indexOf("fun commitPhrase(text: String): Boolean")
        assertTrue("commitPhrase declaration missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("commitPhrase body not found", end > start)
        val body = source.substring(start, end)
        assertTrue("commitPhrase must check currentInputConnection", body.contains("currentInputConnection == null"))
        assertTrue("commitPhrase must return false when disconnected", body.contains("return false"))
        assertTrue("commitPhrase must delegate to commitText", body.contains("commitText(text)"))
        assertTrue("commitPhrase must report success", body.contains("return true"))
    }

    /** 常用语面板不写剪贴板，也不依赖剪贴板数据层。 */
    @Test
    fun `phrase panel does not touch clipboard data path`() {
        val windowSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        assertFalse("phrase panel must not use ClipboardManager", windowSource.contains("ClipboardManager"))
        assertFalse("phrase panel must not write ClipData", windowSource.contains("ClipData"))
        assertFalse("phrase panel must not use setPrimaryClip", windowSource.contains("setPrimaryClip"))
    }

    /** 所有引用的 phrase* 字符串在 values 与 values-zh-rCN 中都有定义。 */
    @Test
    fun `all phrase string references exist in both locales`() {
        val sourcePaths = listOf(
            "app/src/main/java/org/fcitx/fcitx5/android/input/bar/ui/idle/ButtonsBarUi.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUi.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseAdapter.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseEntryUi.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseGroupTabs.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInstructionUi.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhrasePanelState.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhrasePanelReducer.kt",
        )
        val keys = sourcePaths
            .flatMap { path ->
                Regex("""R\.string\.([A-Za-z0-9_]+)""")
                    .findAll(repoText(path))
                    .map { it.groupValues[1] }
                    .toList()
            }
            .filter { it.startsWith("phrase") }
            .toSet()
        assertTrue("expected at least one phrase string reference", keys.isNotEmpty())

        val defaultXml = repoText("app/src/main/res/values/strings.xml")
        val zhXml = repoText("app/src/main/res/values-zh-rCN/strings.xml")
        keys.forEach { key ->
            val pattern = Regex("<string\\s+name=\"$key\"")
            assertTrue("missing $key in values/strings.xml", pattern.containsMatchIn(defaultXml))
            assertTrue("missing $key in values-zh-rCN/strings.xml", pattern.containsMatchIn(zhXml))
            assertFalse(
                "empty $key in values/strings.xml",
                Regex("<string\\s+name=\"$key\"\\s*/>").containsMatchIn(defaultXml)
            )
        }
    }
}
