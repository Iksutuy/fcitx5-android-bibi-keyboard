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
 *    拦截函数内不存在宿主 InputConnection 调用；`commitText`/剪切粘贴/撤销重做/滑动选区/光标更新等
 *    所有宿主变更入口在浮层激活时均被服务层守卫。
 * 4. `InputView` 将浮层卡片挂在键盘上方（`keyboardView` 内 `windowManager` 之上），切回 Fcitx
 *    KeyboardWindow 保持键盘可见；保存走 repository/vault manager；FLAG_SECURE 与生命周期清理齐全；
 *    所有退出路径统一 closing→清草稿→reset→宽限期→注销→清组合态，Back/Escape 显式取消，
 *    物理键盘模式不得隐藏 InputView，preedit 未提交拒绝保存，锁定加密组提供“去解锁”。
 * 5. 浮层 UI 读取键盘 Theme（`PhraseDialogStyle`），包含保存/取消/分组/错误提示/去解锁与保存中文案；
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
        assertFalse("lifecycle cleanup must not bypass reset", cleanup.contains("PhraseAddOverlayInput.releaseActive()"))
        assertTrue(cleanup.contains("clearPhraseAddOverlayForLifecycle()"))

        val onKeyDown = methodBody(service, "override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean")
        val onKeyUp = methodBody(service, "override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean")
        assertTrue(onKeyDown.contains("PhraseAddOverlayInput.isActive()"))
        assertTrue(onKeyUp.contains("PhraseAddOverlayInput.isActive()"))
        assertTrue(onKeyDown.contains("cancelPhraseAddOverlayByBackKey()"))
        assertTrue(onKeyDown.contains("isPhraseAddOverlayBackKey(keyCode)"))
        assertTrue(onKeyUp.contains("isPhraseAddOverlayBackKey(keyCode)"))
        assertTrue(service.contains("KeyEvent.KEYCODE_BACK"))
        assertTrue(service.contains("KeyEvent.KEYCODE_ESCAPE"))
        // 浮层激活分支必须早于 evaluateOnKeyDown，禁止切物理键盘模式隐藏 InputView。
        val overlayBranch = onKeyDown.indexOf("if (overlayActive)")
        assertTrue(overlayBranch >= 0)
        assertTrue(overlayBranch < onKeyDown.indexOf("evaluateOnKeyDown"))
        assertTrue(onKeyUp.contains("forwardKeyEvent(event)"))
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
        assertTrue(input.contains("PhraseAddOverlayInput.unregister(this@InputView)"))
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
        assertTrue(finishBody.contains("beginPhraseAddOverlayClose(refreshInsets = true)"))
        assertFalse(finishBody.contains("PhraseAddOverlayInput.unregister("))
        assertFalse(finishBody.contains("startActivity"))
        val beginBody = methodBody(input, "private fun beginPhraseAddOverlayClose(refreshInsets: Boolean)")
        val closingIndex = beginBody.indexOf("PhraseAddOverlayInput.beginClosing()")
        val clearIndex = beginBody.indexOf("clearPhraseAddOverlayState(refreshInsets)")
        val resetIndex = beginBody.indexOf("postFcitxJob { reset() }")
        val graceIndex = beginBody.indexOf("delay(PHRASE_ADD_OVERLAY_CLOSE_GRACE_MS)")
        val unregisterIndex = beginBody.indexOf("PhraseAddOverlayInput.unregister(this@InputView)")
        val clearComposingIndex = beginBody.indexOf("service.clearPhraseComposingStateForOverlay()")
        assertTrue(closingIndex >= 0 && closingIndex < clearIndex)
        assertTrue(clearIndex < resetIndex && resetIndex < graceIndex)
        assertTrue(graceIndex < unregisterIndex && unregisterIndex < clearComposingIndex)
        assertTrue(beginBody.contains("reattachPhrasePanel("))
        val lifecycleBody = methodBody(input, "internal fun clearPhraseAddOverlayForLifecycle()")
        assertFalse(lifecycleBody.contains("PhraseAddOverlayInput.unregister("))
        assertFalse(lifecycleBody.contains("PhraseAddOverlayInput.releaseActive("))
        assertTrue(lifecycleBody.contains("beginPhraseAddOverlayClose(refreshInsets = false)"))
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
        assertTrue(ui.contains("PhraseAddError.ComposingPending"))
        assertTrue(ui.contains("R.string.phrase_add_composing_pending"))
        assertTrue(ui.contains("onFieldClicked"))
        assertTrue(ui.contains("onGroupClicked"))
        assertTrue(ui.contains("onUnlockClicked"))
        assertTrue(ui.contains("R.string.phrase_add_go_unlock"))
        assertTrue(ui.contains("onSaveClicked"))
        assertTrue(ui.contains("onCancelClicked"))
        assertTrue(ui.contains("MaxHeightScrollView"))
        assertTrue(ui.contains("CARD_MAX_HEIGHT_DP"))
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
        for (name in listOf(
            "phrase_add_unlock_required",
            "phrase_add_saving",
            "phrase_add_composing_pending",
            "phrase_add_unlock_done",
            "phrase_add_go_unlock",
        )) {
            assertTrue("$name missing in values/strings.xml", en.contains("name=\"$name\""))
            assertTrue("$name missing in values-zh-rCN/strings.xml", zh.contains("name=\"$name\""))
        }
    }

    /** C1：浮层激活时所有宿主 InputConnection 变更入口都在最前面消费/拒绝，不触碰宿主。 */
    @Test
    fun `host input mutations are guarded while overlay is active`() {
        val service = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        val guardedEntries = listOf(
            "private fun handleDeleteSurrounding(before: Int, after: Int)" to "deleteSurroundingText",
            "private fun handleBackspaceKey()" to "sendDownUpKeyEvents",
            "private fun handleReturnKey()" to "sendDownUpKeyEvents",
            "private fun handleArrowKey(keyCode: Int)" to "setSelection",
            "fun commitPhrase(text: String): Boolean" to "currentInputConnection",
            "fun commitPhrase(text: String, request: PhraseFillRequest, confirmed: Boolean = false): Boolean" to "currentPhraseTarget",
            "private fun sendDownKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0)" to "sendKeyEvent",
            "private fun sendUpKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0)" to "sendKeyEvent",
            "fun deleteSelection()" to "commitText",
            "fun sendCombinationKeyEvents(" to "sendDownKeyEvent",
            "fun applySelectionOffset(offsetStart: Int, offsetEnd: Int = 0)" to "setSelection",
            "fun cancelSelection()" to "setSelection",
            "fun finishComposing()" to "finishComposingText",
            "fun sendBackspaceKeyEvent()" to "sendDownUpKeyEvents",
            "fun performHostContextMenuAction(actionId: Int)" to "currentInputConnection",
            "private fun handleCursorUpdate(" to "setComposingRegion",
            "private fun updateComposingText(text: FormattedText)" to "setComposingText",
        )
        for ((signature, hostToken) in guardedEntries) {
            val body = methodBody(service, signature)
            val guardIndex = body.indexOf("PhraseAddOverlayInput.isActive()")
            val hostIndex = body.indexOf(hostToken)
            assertTrue("$signature must check overlay bridge", guardIndex >= 0)
            assertTrue("$signature must guard before $hostToken", hostIndex > guardIndex)
        }
        val finishView = methodBody(service, "override fun onFinishInputView(finishingInput: Boolean)")
        assertTrue(finishView.contains("if (!PhraseAddOverlayInput.isActive())"))
        assertTrue(
            finishView.indexOf("if (!PhraseAddOverlayInput.isActive())") <
                finishView.indexOf("finishComposingText()")
        )
        assertFalse(
            methodBody(service, "fun finishComposing()")
                .substringBefore("if (PhraseAddOverlayInput.isActive()) return")
                .contains("finishComposingText")
        )
        // 工具栏文本编辑窗口不再直接调用当前 InputConnection；语音 partial 直接写宿主也被守卫。
        val textEditing = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/editing/TextEditingWindow.kt"
        )
        assertFalse(textEditing.contains("currentInputConnection"))
        assertFalse(textEditing.contains("sendDownUpKeyEvents"))
        assertTrue(textEditing.contains("performHostContextMenuAction"))
        assertTrue(textEditing.contains("sendBackspaceKeyEvent()"))
        val systemSpeech = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/link/SystemSpeechRecognizerClient.kt"
        )
        assertTrue(systemSpeech.contains("PhraseAddOverlayInput.isActive()"))
        val asrSpeech = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/link/AsrkbSpeechClient.kt"
        )
        assertTrue(asrSpeech.contains("PhraseAddOverlayInput.isActive()"))
    }

    /** C2/I7：键盘隐藏/失焦/切窗/onStartInput/锁屏/生命周期退出都走统一关闭流程。 */
    @Test
    fun `lifecycle exits route through unified overlay close`() {
        val service = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        for (signature in listOf(
            "override fun onWindowHidden()",
            "override fun onStartInput(attribute: EditorInfo, restarting: Boolean)",
            "override fun onFinishInputView(finishingInput: Boolean)",
            "override fun onFinishInput()",
            "override fun onUnbindInput()",
        )) {
            assertTrue(
                "$signature must clear overlay lifecycle",
                methodBody(service, signature).contains("clearPhraseAddOverlayForLifecycle()")
            )
        }
        assertTrue(
            methodBody(service, "override fun onDestroy()")
                .contains("cleanupPhraseInlineUnlockForViewLifecycle()")
        )
        val hostWindow = methodBody(
            service,
            "internal fun onPhraseAddOverlayHostWindowChanged(keyboardWindow: Boolean)"
        )
        assertTrue(hostWindow.contains("clearPhraseAddOverlayForLifecycle()"))
        val serviceClear = methodBody(service, "internal fun clearPhraseAddOverlayForLifecycle()")
        assertTrue(serviceClear.contains("inputView?.clearPhraseAddOverlayForLifecycle()"))
        assertFalse(serviceClear.contains("PhraseAddOverlayInput.releaseActive("))
        assertFalse(serviceClear.contains("PhraseAddOverlayInput.unregister("))
        val kawaii = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/bar/KawaiiBarComponent.kt"
        )
        assertTrue(kawaii.contains("service.onPhraseAddOverlayHostWindowChanged(window is KeyboardWindow)"))

        val input = repoText("app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt")
        assertTrue(input.contains("phraseAddOverlayLockListener"))
        assertTrue(
            input.contains(
                "phraseAddOverlayLockListener: (PhraseLockReason, Boolean) -> Unit = { _, _ ->\n" +
                    "        clearPhraseAddOverlayForLifecycle()\n    }"
            )
        )
        assertTrue(input.contains("service.cleanupPhraseInlineUnlockForViewLifecycle(this)"))
        val lifecycle = methodBody(input, "internal fun clearPhraseAddOverlayForLifecycle()")
        assertTrue(lifecycle.contains("PhraseUiController.clearPhraseAddUnlock()"))
        assertTrue(lifecycle.contains("beginPhraseAddOverlayClose(refreshInsets = false)"))
        assertTrue(lifecycle.contains("clearPhraseAddOverlayState(refreshInsets = false)"))
        assertFalse(lifecycle.contains("PhraseAddOverlayInput.releaseActive("))
        assertFalse(lifecycle.contains("PhraseAddOverlayInput.unregister("))
        val begin = methodBody(input, "private fun beginPhraseAddOverlayClose(refreshInsets: Boolean)")
        assertTrue(begin.indexOf("PhraseAddOverlayInput.beginClosing()") <
            begin.indexOf("clearPhraseAddOverlayState(refreshInsets)"))
        assertTrue(begin.indexOf("clearPhraseAddOverlayState(refreshInsets)") <
            begin.indexOf("postFcitxJob { reset() }"))
        assertTrue(begin.indexOf("postFcitxJob { reset() }") <
            begin.indexOf("withTimeoutOrNull(PHRASE_ADD_OVERLAY_CLOSE_TIMEOUT_MS)"))
        assertTrue(begin.indexOf("withTimeoutOrNull(PHRASE_ADD_OVERLAY_CLOSE_TIMEOUT_MS)") <
            begin.indexOf("delay(PHRASE_ADD_OVERLAY_CLOSE_GRACE_MS)"))
        assertTrue(begin.indexOf("delay(PHRASE_ADD_OVERLAY_CLOSE_GRACE_MS)") <
            begin.indexOf("PhraseAddOverlayInput.unregister(this@InputView)"))
        assertTrue(begin.indexOf("PhraseAddOverlayInput.unregister(this@InputView)") <
            begin.indexOf("service.clearPhraseComposingStateForOverlay()"))
    }

    /** I3/I4：Back/Escape 显式取消浮层，物理键盘模式在浮层激活期间不得隐藏 InputView。 */
    @Test
    fun `back escape and physical keyboard mode are guarded`() {
        val service = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        val onKeyDown = methodBody(service, "override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean")
        assertTrue(onKeyDown.contains("isPhraseAddOverlayBackKey(keyCode)"))
        assertTrue(onKeyDown.contains("cancelPhraseAddOverlayByBackKey()"))
        assertTrue(onKeyDown.indexOf("if (overlayActive)") < onKeyDown.indexOf("evaluateOnKeyDown"))
        val onViewClicked = methodBody(service, "override fun onViewClicked(focusChanged: Boolean)")
        assertTrue(onViewClicked.contains("if (!PhraseAddOverlayInput.isActive())"))
        val onToolType = methodBody(service, "override fun onUpdateEditorToolType(toolType: Int)")
        assertTrue(onToolType.contains("if (!PhraseAddOverlayInput.isActive())"))
        val startView = methodBody(service, "override fun onStartInputView(info: EditorInfo, restarting: Boolean)")
        assertTrue(startView.contains("forceVirtualKeyboard = PhraseAddOverlayInput.isActive()"))

        val device = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/InputDeviceManager.kt"
        )
        assertTrue(device.contains("fun forceVirtualKeyboardForOverlay()"))
        assertTrue(device.contains("forceVirtualKeyboard: Boolean = false"))
        val input = repoText("app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt")
        val open = methodBody(input, "internal fun openPhraseAddOverlay(")
        assertTrue(open.contains("service.ensurePhraseAddOverlayVirtualKeyboard()"))
        val cancel = methodBody(input, "internal fun cancelPhraseAddOverlayByBackKey()")
        assertTrue(cancel.contains("finishPhraseAddOverlay(reattachPanel = true)"))
    }

    /** I5/I6：保存前拒绝未提交 preedit；锁定加密组提供“去解锁”并复用既有内联解锁。 */
    @Test
    fun `preedit save gate and locked group unlock action`() {
        val service = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        val preedit = methodBody(service, "internal fun hasPendingPhraseAddOverlayComposition(): Boolean")
        assertTrue(preedit.contains("inputPanelCached.preedit"))
        assertTrue(preedit.contains("clientPreeditCached"))
        assertTrue(preedit.contains("panelPreedit.isNotEmpty() || clientPreedit.isNotEmpty()"))
        val input = repoText("app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt")
        val save = methodBody(input, "private fun savePhraseAddOverlay()")
        assertTrue(save.contains("hasPendingPhraseAddOverlayComposition()"))
        assertTrue(save.indexOf("hasPendingPhraseAddOverlayComposition()") <
            save.indexOf("prepareSave("))
        assertTrue(save.contains("PhraseAddError.ComposingPending"))
        val unlock = methodBody(input, "private fun requestUnlockForPhraseAddOverlay()")
        assertTrue(unlock.contains("PhraseUiController.requestPhraseAddUnlock(groupId)"))
        assertTrue(unlock.contains("finishPhraseAddOverlay(reattachPanel = true, savedGroupId = groupId)"))
        val mark = methodBody(input, "private fun markPhraseAddOverlayGroupIfLocked()")
        assertTrue(mark.contains("PhraseAddError.GroupLocked"))
        assertTrue(input.contains("onUnlockClicked()"))

        val window = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        val consume = methodBody(window, "private fun maybeConsumePendingAddUnlock()")
        assertTrue(consume.contains("PhraseUiController.consumePhraseAddUnlock()"))
        assertTrue(consume.contains("openInlineUnlock(groupId)"))
        assertTrue(window.contains("showSnackbar(R.string.phrase_add_unlock_done"))
        val ui = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseAddOverlayUi.kt"
        )
        assertTrue(ui.contains("val showUnlock = error == PhraseAddError.GroupLocked"))
        assertTrue(ui.contains("R.string.phrase_add_go_unlock"))
        assertTrue(ui.contains("unlockButton.visibility = if (showUnlock) View.VISIBLE else View.GONE"))
    }

}
