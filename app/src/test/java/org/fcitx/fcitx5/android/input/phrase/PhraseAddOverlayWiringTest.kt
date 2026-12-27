/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.phrase.PhraseDialogStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * IME 内新增常用语浮层的静态接线回归测试（纯 JVM，不引入 Robolectric）。
 *
 * 覆盖：
 * 1. `PhraseWindow` 的 `+` 只打开 IME 内浮层（不启动 Activity/Intent），编辑已有条目仍走原
 *    `PhraseEditActivity`；面板 detach 时由浮层流程计数保护 vault 会话；`FLAG_SECURE` 计算包含浮层。
 * 2. 旧的新增 Activity 浮窗路径（`EXTRA_DIALOG_MODE`、`Theme.PhraseAddDialog`、PhraseEditActivity
 *    的 dialogMode）已移除，编辑页只保留整页编辑。
 * 3. `FcitxInputMethodService.handleFcitxEvent` 在正常 `commitText`/按键转发之前拦截：
 *    CommitString → 浮层草稿；虚拟/物理 Backspace/Return；ClientPreedit/DeleteSurrounding 不写宿主；
 *    拦截函数内不存在宿主 InputConnection 调用；`commitText` 入口同样被保护。
 * 4. `InputView` 将浮层卡片挂在键盘上方（`keyboardView` 内 `windowManager` 之上），切回 Fcitx
 *    KeyboardWindow 保持键盘可见；保存走 repository/vault manager；FLAG_SECURE 与生命周期清理齐全。
 * 5. 浮层 UI 读取键盘 Theme（`PhraseDialogStyle`），包含保存/取消/分组/错误提示与保存中文案；
 *    新增双语文案在默认与简体中文资源中都存在。
 *
 * 局限：只检查源码文本与结构，**不验证运行时行为**；真机 IME 中文输入/候选、卡片位置/高度、
 * 主题切换、长按、键盘弹出等需云端 CI 编译/测试与真机验收。
 */
class PhraseAddOverlayWiringTest {

    /** 从测试工作目录向上查找仓库根目录下的文件。 */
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

    /** 取源码中某个方法/函数从签名到首个顶层结束花括号的范围。 */
    private fun methodBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("$signature body missing", end > start)
        return source.substring(start, end)
    }

    /** 面板 `+` 直接打开 IME 内浮层；新增路径不启动任何 Activity，编辑已有条目仍走编辑页。 */
    @Test
    fun `panel add entry opens in ime overlay without activity`() {
        val window = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        assertTrue(window.contains("onAdd = { openAddOverlay() }"))
        assertFalse(window.contains("launchEdit()"))
        assertFalse(window.contains("dialogMode"))
        val addBody = methodBody(window, "private fun openAddOverlay()")
        assertTrue(addBody.contains("service.openPhraseAddOverlay("))
        assertTrue(addBody.contains("openInlineUnlock(group.id)"))
        assertTrue(addBody.contains("phrase_add_unlock_required"))
        assertFalse(addBody.contains("PhraseEditActivity"))
        assertFalse(addBody.contains("PhraseUnlockActivity"))
        assertFalse(addBody.contains("startActivity"))
        assertFalse(addBody.contains("Intent("))
        val editBody = methodBody(window, "private fun launchEditEntry(entry: PhraseEntry)")
        assertTrue(editBody.contains("PhraseActivityContract.editIntent("))
        assertTrue(editBody.contains("entryId = entry.id"))
        assertFalse(editBody.contains("dialogMode"))
        val detached = methodBody(window, "override fun onDetached()")
        assertTrue(detached.contains("PhraseUiController.isPhraseAddOverlayFlowActive()"))
        val secure = methodBody(window, "private fun updatePhraseWindowSecurity(")
        assertTrue(secure.contains("PhraseAddOverlayInput.isActive()"))
    }

    /** 旧的 dialogMode Activity 浮窗路径已从契约、主题、编辑页与管理页移除。 */
    @Test
    fun `old dialog activity path is removed`() {
        val contract = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseActivityContract.kt"
        )
        assertFalse(contract.contains("EXTRA_DIALOG_MODE"))
        assertFalse(contract.contains("parseDialogMode"))
        assertFalse(contract.contains("dialogMode"))
        assertTrue(contract.contains("fun editIntent("))
        assertFalse(contract.contains("EXTRA_TITLE"))
        assertFalse(contract.contains("EXTRA_CONTENT"))

        val themes = repoText("app/src/main/res/values/themes.xml")
        assertFalse(themes.contains("Theme.PhraseAddDialog"))

        val edit = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseEditActivity.kt"
        )
        assertFalse(edit.contains("dialogMode"))
        assertFalse(edit.contains("Theme_PhraseAddDialog"))
        assertFalse(edit.contains("setFinishOnTouchOutside"))
        assertFalse(edit.contains("configureDialogWindow"))
        assertTrue(edit.contains("FLAG_SECURE"))
        assertTrue(edit.contains("onSaveSucceeded"))
        assertFalse(edit.contains("EXTRA_TITLE"))
        assertFalse(edit.contains("EXTRA_CONTENT"))

        val manage = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseManageActivity.kt"
        )
        assertFalse(manage.contains("dialogMode"))
    }

    /** 服务端在正常 commit/forward 之前拦截 Fcitx 事件；拦截路径不触碰宿主 InputConnection。 */
    @Test
    fun `service intercepts fcitx events before host commit`() {
        val service = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        val handle = methodBody(service, "private fun handleFcitxEvent(event: FcitxEvent<*>)")
        val interceptIndex = handle.indexOf("if (handlePhraseAddOverlayEvent(event)) return")
        assertTrue("overlay intercept must be first", interceptIndex >= 0)
        val commitIndex = handle.indexOf("is FcitxEvent.CommitStringEvent")
        val keyIndex = handle.indexOf("is FcitxEvent.KeyEvent")
        assertTrue(interceptIndex < commitIndex)
        assertTrue(interceptIndex < keyIndex)

        val intercept = methodBody(
            service,
            "private fun handlePhraseAddOverlayEvent(event: FcitxEvent<*>): Boolean"
        )
        assertTrue(intercept.contains("CommitStringEvent"))
        assertTrue(intercept.contains("PhraseAddOverlayInput.consumeCommitText("))
        assertTrue(intercept.contains("ClientPreeditEvent"))
        assertTrue(intercept.contains("DeleteSurroundingEvent"))
        assertTrue(intercept.contains("consumePhraseAddOverlayKeyEvent("))
        for (forbidden in listOf(
            "commitText(",
            "sendKeyEvent",
            "deleteSurroundingText",
            "sendDownUpKeyEvents",
            "currentInputConnection",
        )) {
            assertFalse("intercept must not call $forbidden", intercept.contains(forbidden))
        }

        val key = methodBody(
            service,
            "private fun consumePhraseAddOverlayKeyEvent(data: FcitxEvent.KeyEvent.Data): Boolean"
        )
        assertTrue(key.contains("FcitxKey_BackSpace"))
        assertTrue(key.contains("FcitxKey_Return"))
        assertTrue(key.contains("cachedKeyEvents.remove"))
        assertTrue(key.contains("PhraseAddOverlayInput.consumeBackspace()"))
        assertTrue(key.contains("PhraseAddOverlayInput.consumeReturn()"))
        assertTrue(key.contains("PhraseAddOverlayInput.consumeCommitText("))
        for (forbidden in listOf(
            "currentInputConnection",
            "sendKeyEvent",
            "sendDownUpKeyEvents",
            "deleteSurroundingText",
        )) {
            assertFalse("key intercept must not call $forbidden", key.contains(forbidden))
        }

        val commit = methodBody(service, "fun commitText(text: String, cursor: Int = -1)")
        val guardIndex = commit.indexOf("PhraseAddOverlayInput.isActive()")
        val icIndex = commit.indexOf("val ic = currentInputConnection")
        assertTrue(guardIndex >= 0)
        assertTrue(guardIndex < icIndex)
        assertTrue(commit.contains("PhraseAddOverlayInput.consumeCommitText(text)"))

        val cleanup = methodBody(
            service,
            "internal fun cleanupPhraseInlineUnlockForViewLifecycle(sourceInputView: InputView? = null)"
        )
        assertTrue(cleanup.contains("PhraseAddOverlayInput.releaseActive()"))
        assertTrue(cleanup.contains("clearPhraseAddOverlayForLifecycle()"))

        val onKeyDown = methodBody(service, "override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean")
        val onKeyUp = methodBody(service, "override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean")
        assertTrue(onKeyDown.contains("PhraseAddOverlayInput.isActive()"))
        assertTrue(onKeyUp.contains("PhraseAddOverlayInput.isActive()"))
        assertFalse(service.contains("PhraseAddOverlayInput.beginClosing()"))
        assertTrue(service.contains("clearPhraseAddOverlayForLifecycle()"))
    }

    /** InputView 在键盘上方承载浮层，切回键盘窗口、保存走仓库/vault、清理与 FLAG_SECURE 齐全。 */
    @Test
    fun `input view hosts overlay above keyboard and saves through data layer`() {
        val input = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt"
        )
        assertTrue(input.contains("private val phraseAddOverlayHost"))
        assertTrue(input.contains("PhraseAddOverlayController"))
        assertTrue(input.contains("PhraseAddOverlayUi"))
        assertTrue(input.contains("PhraseAddOverlayInput.register(this, phraseAddOverlayReceiver)"))
        assertTrue(input.contains("PhraseAddOverlayInput.unregister(this)"))
        assertTrue(input.contains("PhraseUiController.beginPhraseAddOverlayFlow()"))
        assertTrue(input.contains("PhraseUiController.endPhraseAddOverlayFlow()"))
        assertTrue(input.contains("PhraseVaultManager.getInstance(service)"))
        assertTrue(input.contains("PhraseRepositories.getInstance(service)"))
        assertTrue(input.contains("repository.addPlainEntry(plan.group.id, plan.title, plan.content)"))
        assertTrue(input.contains("vaultManager.addEncryptedEntry(plan.group.id, plan.title, plan.content)"))
        assertTrue(input.contains("WindowManager.LayoutParams.FLAG_SECURE"))
        assertTrue(input.contains("windowManager.attachWindow(KeyboardWindow)"))
        assertTrue(input.contains("windowManager.attachWindow(PhraseWindow())"))
        assertTrue(input.contains("below(phraseAddOverlayHost)"))
        assertTrue(input.contains("below(kawaiiBar.view)"))
        assertTrue(input.contains("phraseAddOverlayHost.setPadding(sidePadding, 0, sidePadding, 0)"))
        assertTrue(input.contains("PhraseAddOverlayInput.beginClosing()"))
        assertTrue(input.contains("postFcitxJob { reset() }"))
        assertFalse(input.contains("PhraseUiController.isPhraseAddOverlayFlowActive"))
        assertTrue(input.contains("clearPhraseAddOverlayForLifecycle"))

        val openBody = methodBody(input, "internal fun openPhraseAddOverlay(")
        assertFalse(openBody.contains("startActivity"))
        assertFalse(openBody.contains("PhraseEditActivity"))
        assertFalse(openBody.contains("Dialog"))
        assertFalse(openBody.contains("Intent("))
        val finishBody = methodBody(input, "private fun finishPhraseAddOverlay(")
        assertTrue(finishBody.contains("PhraseAddOverlayInput.beginClosing()"))
        assertTrue(finishBody.contains("PhraseAddOverlayInput.unregister(this@InputView)"))
        assertTrue(finishBody.contains("reattachPhrasePanel("))
        assertFalse(finishBody.contains("startActivity"))
    }

    /** 浮层 UI 使用键盘主题映射（无硬编码颜色），提供保存/取消/分组/错误/保存中文案。 */
    @Test
    fun `overlay ui reads keyboard theme and exposes controls`() {
        val ui = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseAddOverlayUi.kt"
        )
        assertTrue(ui.contains("PhraseDialogStyle.palette("))
        assertTrue(ui.contains("ThemeManager.prefs.keyRadius"))
        assertTrue(ui.contains("ThemeManager.prefs.keyBorder"))
        assertTrue(ui.contains("theme"))
        assertTrue(ui.contains("palette.cardBackground"))
        assertTrue(ui.contains("palette.fieldBackground"))
        assertTrue(ui.contains("palette.accentBackground"))
        assertTrue(ui.contains("palette.errorText"))
        assertTrue(ui.contains("R.string.phrase_save"))
        assertTrue(ui.contains("R.string.phrase_cancel"))
        assertTrue(ui.contains("R.string.phrase_add_saving"))
        assertTrue(ui.contains("R.string.phrase_edit_group_label"))
        assertTrue(ui.contains("PhraseAddError.Validation"))
        assertTrue(ui.contains("onFieldClicked"))
        assertTrue(ui.contains("onGroupClicked"))
        assertTrue(ui.contains("onSaveClicked"))
        assertTrue(ui.contains("onCancelClicked"))
        assertFalse(ui.contains("Color.parseColor"))
        assertFalse(ui.contains("0xFF"))
        assertFalse(ui.contains("startActivity"))
        assertFalse(ui.contains("PhraseEditActivity"))
        assertFalse(ui.contains("Intent("))
        assertFalse(ui.contains("AlertDialog"))
        assertFalse(ui.contains("setFinishOnTouchOutside"))

        val style = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseDialogStyle.kt"
        )
        assertTrue(style.contains("fun palette(theme: Theme, keyRadiusDp: Int, keyBorder: Boolean)"))
    }

    /** 浮层配色全部来自键盘 Theme 字段，并跟随 keyRadius/keyBorder 偏好。 */
    @Test
    fun `overlay palette maps keyboard theme colors`() {
        val theme = ThemePreset.MaterialLight
        val palette = PhraseDialogStyle.palette(theme, keyRadiusDp = 6, keyBorder = true)
        assertEquals(theme.keyboardColor, palette.cardBackground)
        assertEquals(theme.keyShadowColor, palette.cardBorder)
        assertTrue(palette.cardBorderEnabled)
        assertEquals(theme.keyBackgroundColor, palette.fieldBackground)
        assertEquals(theme.dividerColor, palette.fieldStroke)
        assertEquals(theme.keyTextColor, palette.fieldText)
        assertEquals(theme.altKeyTextColor, palette.fieldHint)
        assertEquals(theme.accentKeyBackgroundColor, palette.accentBackground)
        assertEquals(theme.accentKeyTextColor, palette.accentText)
        assertEquals(theme.keyPressHighlightColor, palette.ripple)
        assertEquals(6, palette.keyRadiusDp)
        val noBorder = PhraseDialogStyle.palette(theme, keyRadiusDp = 0, keyBorder = false)
        assertFalse(noBorder.cardBorderEnabled)
        assertEquals(0, noBorder.keyRadiusDp)
    }

    /** 新增双语文案定义齐全；旧 `phrase_entry_actions` 移除不影响本功能。 */
    @Test
    fun `new bilingual strings exist for overlay`() {
        val en = repoText("app/src/main/res/values/strings.xml")
        val zh = repoText("app/src/main/res/values-zh-rCN/strings.xml")
        for (name in listOf("phrase_add_unlock_required", "phrase_add_saving")) {
            assertTrue("$name missing in values/strings.xml", en.contains("name=\"$name\""))
            assertTrue("$name missing in values-zh-rCN/strings.xml", zh.contains("name=\"$name\""))
        }
    }
}
