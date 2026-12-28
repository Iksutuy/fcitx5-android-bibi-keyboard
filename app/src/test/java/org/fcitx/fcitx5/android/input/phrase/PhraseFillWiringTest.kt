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
 * Task 5 输入侧接线的静态回归测试（纯 JVM，不引入 Robolectric）。
 *
 * 断言：`FcitxInputMethodService.commitPhrase(text, request, confirmed)` 走一次性 pending 校验并复用
 * `commitText`；`PhraseWindow.onFill` 走 `offerFill`/controller 而非明文直提；`InputView.startInput`
 * 通过恢复策略决策（feature flag 默认 false，回退键盘）；服务在输入会话/键盘隐藏/焦点丢失/屏幕
 * 关闭/超时接入会话控制器；新输入侧文件不触碰 SharedPreferences/剪贴板/日志，也不在
 * `PendingPhraseFill` 中保存明文。
 *
 * 局限：本类只检查源码文本与引用关系，不验证运行时行为；行为级决策由 `PhraseInputPolicyTest`
 * 与 `PhraseSessionControllerTest` 覆盖，真实 InputConnection 身份、Activity 返回时序与锁屏广播
 * 仍需云端 CI 与真机验收。
 */
class PhraseFillWiringTest {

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

    /** 服务提供一次性 pending 校验的目标绑定提交入口，并复用 commitText。 */
    @Test
    fun `service exposes target bound commitPhrase and reuses commitText`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        val start = source.indexOf("fun commitPhrase(text: String, request: PhraseFillRequest")
        assertTrue("target-bound commitPhrase declaration missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("target-bound commitPhrase body not found", end > start)
        val body = source.substring(start, end)
        assertTrue("must consume pending handle via controller", body.contains("takeForCommit("))
        assertTrue("must check currentInputConnection", body.contains("currentInputConnection == null"))
        assertTrue("must reuse commitText", body.contains("commitText(text)"))
        assertTrue("must return false when rejected", body.contains("return false"))
        assertTrue("legacy commitPhrase(text) must remain for compatibility", source.contains("fun commitPhrase(text: String): Boolean"))
        assertTrue(
            "legacy bypass entry must be marked deprecated",
            source.contains("Bypasses target binding; use commitPhrase(text, request, confirmed)"),
        )
        assertFalse(
            "unused commitPhrase(text, target) compatibility overload must be removed",
            source.contains("fun commitPhrase(text: String, target: PhraseTarget)"),
        )
    }

    /** PhraseWindow 点击条目必须走会话控制器登记目标并消费一次性请求。 */
    @Test
    fun `phrase window fill uses controller request instead of plaintext direct commit`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        val start = source.indexOf("private fun onFill(entry: PhraseEntry)")
        assertTrue("PhraseWindow.onFill missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("PhraseWindow.onFill body not found", end > start)
        val body = source.substring(start, end)
        assertTrue("onFill must register target via offerFill", body.contains("offerFill("))
        assertTrue("onFill must commit with request", body.contains("service.commitPhrase(entry.content, request"))
        assertFalse(
            "onFill must not call legacy commitPhrase(text) directly",
            body.contains("service.commitPhrase(entry.content)"),
        )
        assertTrue("weak targets must show explicit confirmation", source.contains("confirmFill("))
        assertTrue("must register lock listener", source.contains("addLockListener("))
        assertTrue("must register internal activity launch target", source.contains("onInternalActivityLaunched()"))
        assertTrue("must restore selected search result", source.contains("offerRestoredSelection("))
        assertTrue("must complete restore", source.contains("onRestoreCompleted()"))
    }

    /**
     * InputView.startInput 先询问恢复策略；feature flag 默认 false 时策略返回 false，落回键盘。
     * 行为级开关/匹配断言由 `PhraseInputPolicyTest` 覆盖，这里只保证调用顺序与结构存在。
     */
    @Test
    fun `input view asks restore policy before keyboard`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt"
        )
        val start = source.indexOf("fun startInput(")
        assertTrue("InputView.startInput missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("InputView.startInput body not found", end > start)
        val body = source.substring(start, end)
        assertTrue("must ask controller whether to restore", body.contains("shouldRestorePhraseWindow()"))
        val restoreIndex = body.indexOf("windowManager.attachWindow(PhraseWindow())")
        val routeIndex = body.indexOf("routeHandwriting(")
        assertTrue("must attach PhraseWindow on restore", restoreIndex >= 0)
        assertTrue("restore must come before handwriting/keyboard routing", routeIndex > restoreIndex)
        // 键盘回退（含原 focusChangeResetKeyboard/!restarting 语义）在 routeHandwriting/showKeyboardWindow 中执行。
        val routeBody = source.substring(source.indexOf("private fun routeHandwriting("))
        val keyboardIndex = routeBody.indexOf("windowManager.attachWindow(KeyboardWindow)")
        assertTrue("must attach keyboard fallback", keyboardIndex >= 0)
    }

    /** 服务在输入会话、键盘隐藏、焦点丢失、解绑、屏幕关闭与超时处接入会话控制器。 */
    @Test
    fun `service wires session controller lifecycle events`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
        )
        listOf(
            "phraseSessionController.onInputSessionStarted(",
            "phraseSessionController.onKeyboardHidden()",
            "phraseSessionController.onFocusLost()",
            "phraseSessionController.onInputUnbound()",
            "phraseSessionController.onScreenOff()",
            "phraseSessionController.onTimeoutTick()",
            "ACTION_SCREEN_OFF",
        ).forEach { token ->
            assertTrue("missing lifecycle wiring: $token", source.contains(token))
        }
        val window = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        val policyIndex = window.indexOf(
            "val lockVaultOnClose = PhraseInlineUnlockPolicy.shouldLockVaultOnPanelClose("
        )
        assertTrue(
            "PhraseWindow must decide panel-close locking via PhraseInlineUnlockPolicy",
            policyIndex >= 0,
        )
        assertTrue(
            "PhraseWindow must feed the lock-on-panel-close setting into the policy",
            window.contains("AppPrefs.getInstance().phrase.lockOnPanelClose.getValue()"),
        )
        val panelCloseIndex = window.indexOf("service.phraseSessionController.onPanelClosed(")
        assertTrue(
            "PhraseWindow must own the single panel-close lock path",
            panelCloseIndex > policyIndex,
        )
        val panelCloseEnd = window.indexOf(")", panelCloseIndex)
        assertTrue("PhraseWindow.onPanelClosed call must be complete", panelCloseEnd > panelCloseIndex)
        val panelCloseCall = window.substring(panelCloseIndex, panelCloseEnd)
        assertTrue(
            "panel close must pass the already-locked vault hint",
            panelCloseCall.contains("vaultLocked = manager != null"),
        )
        assertTrue(
            "panel close must pass the policy decision as lockVault",
            panelCloseCall.contains("lockVault = lockVaultOnClose"),
        )
        val lockAllIndex = window.indexOf("manager.lockAll()")
        assertTrue(
            "lockAll must be gated by the policy decision",
            lockAllIndex > policyIndex &&
                window.substring(policyIndex, lockAllIndex).contains("if (lockVaultOnClose)"),
        )
        val bar = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/bar/KawaiiBarComponent.kt"
        )
        assertFalse(
            "KawaiiBarComponent must not duplicate PhraseWindow panel-close lockAll",
            bar.contains("phraseSessionController.onPanelClosed()"),
        )
    }

    /** 新输入侧文件不得使用持久化/剪贴板/日志输出任何敏感内容。 */
    @Test
    fun `new input files do not persist or log sensitive data`() {
        val files = listOf(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseTarget.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseFillRequest.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseTargetVerifier.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PendingPhraseFill.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/InputSessionTracker.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseSessionController.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInputPolicies.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWebHostPolicy.kt",
        )
        files.forEach { path ->
            val text = repoText(path)
            listOf(
                "SharedPreferences",
                "getSharedPreferences",
                "ClipboardManager",
                "setPrimaryClip",
                "ClipData",
                "android.util.Log",
                "Timber.",
                "putExtra(",
            ).forEach { forbidden ->
                assertFalse("$path must not contain $forbidden", text.contains(forbidden))
            }
        }
    }

    /** PendingPhraseFill 仅保存内存句柄/目标/代际，不保存明文或密码字段。 */
    @Test
    fun `pending phrase fill stores no plaintext fields`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PendingPhraseFill.kt"
        )
        assertFalse("PendingPhraseFill must not store text", source.contains("val text"))
        assertFalse("PendingPhraseFill must not store content", source.contains("val content"))
        assertFalse("PendingPhraseFill must not store password", source.contains("val password"))
        assertTrue("must expose takeForCommit", source.contains("fun takeForCommit("))
        assertTrue("must expose offer", source.contains("fun offer("))
        val requestSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseFillRequest.kt"
        )
        assertFalse("PhraseFillRequest must not store text", requestSource.contains("val text"))
        assertFalse("PhraseFillRequest must not store content", requestSource.contains("val content"))
        assertTrue("PhraseFillRequest must bind target", requestSource.contains("val target: PhraseTarget"))
        assertTrue("PhraseFillRequest must bind generation", requestSource.contains("val generation: Long"))
    }

    /** 控制器保持纯 JVM 可测：不直接依赖 PhraseUiController/Android。 */
    @Test
    fun `session controller is pure and uses injected hooks`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseSessionController.kt"
        )
        assertFalse("controller must not import Android", source.contains("import android."))
        assertFalse(
            "controller must not import PhraseUiController directly",
            source.contains("import org.fcitx.fcitx5.android.ui.phrase.PhraseUiController"),
        )
        assertTrue("controller must expose injected UI hooks", source.contains("interface PhraseUiStateHooks"))
        assertTrue("controller must expose vault session interface", source.contains("interface PhraseVaultSession"))
        assertTrue("controller must expose timeout tick", source.contains("fun onTimeoutTick("))
    }
}
