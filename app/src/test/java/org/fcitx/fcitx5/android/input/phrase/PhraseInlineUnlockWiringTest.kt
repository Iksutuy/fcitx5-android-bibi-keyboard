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
 * 面板内解锁与“常用语解锁”设置页的静态接线回归测试（纯 JVM，不引入 Robolectric）。
 *
 * 验证：
 * 1. 锁定分组 tab/解锁按钮只进入面板内解锁，密码路径不启动 Activity/AlertDialog；
 * 2. 指纹次要入口仅“仅指纹包装”模式可用，且仍复用既有透明 Activity；
 * 3. 取消/超时/会话锁定/卸载都会清空密码缓冲并锁定在途尝试；
 * 4. 设置页独立项、路由、首页入口、偏好键、默认值、动态 TTL 与面板关闭开关全部真实接线；
 * 5. 新增双语文案齐全、无新增 Room schema/migration、无占位实现/日志泄漏、无硬编码颜色。
 *
 * 局限：只检查源码文本/资源存在性，**不验证运行时行为**；运行时依赖云端 CI 编译/测试与真机
 * 手工验收（面板高度、安全键盘触控、IME 不收起、系统指纹弹窗仍存在等）。
 */
class PhraseInlineUnlockWiringTest {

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

    /** 读取 [startMarker] 到其后第一个 [endMarker] 之间的源码块。 */
    private fun blockBetween(source: String, startMarker: String, endMarker: String): String {
        val start = source.indexOf(startMarker)
        assertTrue("missing marker: $startMarker", start >= 0)
        val end = source.indexOf(endMarker, start + startMarker.length)
        assertTrue("missing end marker: $endMarker after $startMarker", end > start)
        return source.substring(start, end)
    }

    private val windowPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
    private val uiPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUi.kt"
    private val controllerPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlock.kt"
    private val inlineUiPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlockUi.kt"
    private val keyboardPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUnlockKeyboard.kt"
    private val keyboardLayoutPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUnlockKeyboardLayout.kt"
    private val fragmentPath =
        "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/PhraseUnlockSettingsFragment.kt"
    private val settingsRoutePath =
        "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/SettingsRoute.kt"
    private val mainFragmentPath =
        "app/src/main/java/org/fcitx/fcitx5/android/ui/main/MainFragment.kt"
    private val appPrefsPath =
        "app/src/main/java/org/fcitx/fcitx5/android/data/prefs/AppPrefs.kt"
    private val vaultPath =
        "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/crypto/PhraseVault.kt"
    private val vaultManagerPath =
        "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/crypto/PhraseVaultManager.kt"
    private val sessionControllerPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseSessionController.kt"

    /** 新增/修改的所有非测试源码文件，用于统一安全与无占位断言。 */
    private val featureMainFiles = listOf(
        controllerPath,
        inlineUiPath,
        keyboardPath,
        keyboardLayoutPath,
        fragmentPath,
        "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/PhraseAutoLockTimeout.kt",
        windowPath,
        uiPath,
        vaultPath,
        vaultManagerPath,
        sessionControllerPath,
        appPrefsPath,
    )

    /** 新增双语文案键；values 与 values-zh-rCN 都必须定义且非空。 */
    private val newStringKeys = listOf(
        "phrase_unlock_settings_title",
        "phrase_auto_lock_timeout_title",
        "phrase_auto_lock_30s",
        "phrase_auto_lock_1m",
        "phrase_auto_lock_5m",
        "phrase_auto_lock_15m",
        "phrase_lock_on_panel_close_title",
        "phrase_lock_on_panel_close_summary",
        "phrase_unlock_security_section",
        "phrase_manage_password_title",
        "phrase_manage_password_summary",
        "phrase_fixed_lock_title",
        "phrase_fixed_lock_summary",
        "phrase_inline_unlock_opening",
        "phrase_inline_unlock_use_fingerprint",
        "phrase_inline_key_letters",
        "phrase_inline_key_digits",
        "phrase_inline_key_symbols",
        "phrase_inline_key_shift",
        "phrase_inline_key_backspace",
    )

    /** 锁定分组 tab 与锁定态解锁按钮只进入面板内解锁，不启动 Activity。 */
    @Test
    fun `locked group tab and unlock button enter in-panel unlock without activity`() {
        val source = repoText(windowPath)
        assertTrue(source.contains("PhraseInlineUnlockController"))
        assertTrue(source.contains("ui.showInlineUnlock("))

        val groupClick = blockBetween(source, "private fun onGroupTabClicked", "private fun onUnlockRequested")
        assertTrue("locked group tab must enter inline unlock", groupClick.contains("openInlineUnlock(group.id)"))
        assertFalse("locked group tab must not launch unlock activity", groupClick.contains("launchUnlock("))

        val unlockRequested = blockBetween(source, "private fun onUnlockRequested", "private fun openInlineUnlock")
        assertTrue("unlock button must enter inline unlock", unlockRequested.contains("openInlineUnlock(group.id)"))
        assertFalse("unlock button must not launch unlock activity", unlockRequested.contains("launchUnlock("))
        assertFalse("password path must not use AlertDialog", unlockRequested.contains("AlertDialog"))

        val opening = blockBetween(source, "private fun openInlineUnlock", "private fun onInlineCharacter")
        assertTrue("inline unlock reads password fallback state", opening.contains("passwordFallbackState(groupId)"))
        assertTrue("inline unlock checks password throttle", opening.contains("passwordThrottleState(groupId)"))
        assertTrue("inline unlock uses state machine ready", opening.contains("inlineUnlock.ready("))
        assertFalse("password path must not start activity", opening.contains("startActivity"))
        assertFalse("password path must not use unlock intent", opening.contains("PhraseActivityContract.unlockIntent"))
        assertFalse("password path must not launch activity", opening.contains("launchPhraseActivity"))

        val submit = blockBetween(source, "private fun submitInlineUnlock", "private fun cancelInlineUnlock")
        assertTrue("submit must use vault password unlock", submit.contains("unlockWithPassword(submit.groupId, password)"))
        assertTrue(
            "submit must support setup password path",
            submit.contains("initializeWithPassword(submit.groupId, password)"),
        )
        assertTrue("password array must be cleared", submit.contains("password.fill("))
        assertFalse("submit must not launch activity", submit.contains("startActivity"))
        assertFalse("submit must not use unlock intent", submit.contains("PhraseActivityContract.unlockIntent"))
        assertFalse("submit must not show AlertDialog", submit.contains("AlertDialog"))
    }

    /** 指纹入口仅“仅指纹包装”模式可用并复用既有透明 Activity；密码路径不经过它。 */
    @Test
    fun `fingerprint secondary entry is isolated from password path`() {
        val source = repoText(windowPath)
        val fingerprint = blockBetween(
            source,
            "private fun onInlineFingerprintRequested",
            "private fun startInlineCooldownWatcher",
        )
        assertTrue("fingerprint handler must check mode policy", fingerprint.contains("PhraseInlineUnlockPolicy.showsFingerprint"))
        assertTrue("fingerprint handler must reuse unlock activity", fingerprint.contains("launchUnlock(groupId)"))
        assertTrue("fingerprint handler must clear inline buffer", fingerprint.contains("abandonInlineUnlock(lockGroup = true)"))

        // 既有透明 Activity 保留给指纹/非面板入口；密码 UI/键盘/状态机不得引用它。
        val unlockActivity = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseUnlockActivity.kt"
        )
        assertTrue(unlockActivity.contains("class PhraseUnlockActivity : FragmentActivity()"))
        assertTrue(
            repoText("app/src/main/AndroidManifest.xml").contains(".ui.phrase.PhraseUnlockActivity")
        )
        listOf(controllerPath, inlineUiPath, keyboardPath, keyboardLayoutPath).forEach { path ->
            val text = repoText(path)
            listOf(
                "PhraseUnlockActivity",
                "PhraseActivityContract",
                "startActivity",
                "AlertDialog",
                "InputConnection",
                "commitText",
                "setComposingText",
                "android.util.Log",
                "timber.log.Timber",
                "Timber.",
            ).forEach { forbidden ->
                assertFalse("$path must not reference $forbidden", text.contains(forbidden))
            }
        }
    }

    /** 取消/超时/会话锁定/卸载清空密码缓冲、取消在途协程并锁定在途尝试。 */
    @Test
    fun `cancel timeout lock and detach clear password buffer and in-flight attempts`() {
        val source = repoText(windowPath)

        val cancel = blockBetween(source, "private fun cancelInlineUnlock", "private fun onInlineFingerprintRequested")
        assertTrue("cancel must abandon with lock", cancel.contains("abandonInlineUnlock(lockGroup = true)"))

        val abandon = blockBetween(source, "private fun abandonInlineUnlock", "private fun launchPhraseActivity")
        assertTrue("abandon must clear state machine", abandon.contains("inlineUnlock.cancel()"))
        assertTrue("abandon must lock abandoned group", abandon.contains("vaultManager?.lock(groupId)"))
        assertTrue("abandon must cancel lookup job", abandon.contains("inlineUnlockJob?.cancel()"))
        assertTrue("abandon must cancel submit job", abandon.contains("inlineSubmitJob?.cancel()"))
        assertTrue("abandon must cancel cooldown job", abandon.contains("inlineCooldownJob?.cancel()"))
        assertTrue("abandon must cancel idle timer", abandon.contains("inlineIdleTimeoutJob?.cancel()"))

        val idle = blockBetween(source, "private fun restartInlineIdleTimer", "private fun abandonInlineUnlock")
        assertTrue("idle timer must use policy timeout", idle.contains("INLINE_IDLE_TIMEOUT_MS"))
        assertTrue("idle timeout must clear and lock", idle.contains("abandonInlineUnlock(lockGroup = true)"))

        val sessionLocked = blockBetween(source, "private fun onSessionLocked", "private fun dismissActiveDialog")
        assertTrue(
            "session lock must clear inline unlock",
            sessionLocked.contains("abandonInlineUnlock(lockGroup = false)"),
        )

        val onDetached = blockBetween(source, "override fun onDetached()", "\n    }")
        assertTrue("detach must clear inline unlock", onDetached.contains("abandonInlineUnlock(lockGroup = false)"))
        assertTrue("detach must still cancel pending unlocks", onDetached.contains("manager.cancelUnlock()"))
        assertTrue("detach must still contain lockAll", onDetached.contains("manager.lockAll()"))
    }

    /** 面板关闭开关接入：设置读取→策略→会话控制器 onPanelClosed(lockVault=...)。 */
    @Test
    fun `panel close lock switch is wired through window and session controller`() {
        val window = repoText(windowPath)
        val onDetached = blockBetween(window, "override fun onDetached()", "\n    }")
        assertTrue(onDetached.contains("AppPrefs.getInstance().phrase.lockOnPanelClose.getValue()"))
        assertTrue(onDetached.contains("shouldLockVaultOnPanelClose("))
        assertTrue(onDetached.contains("onPanelClosed("))
        assertTrue(onDetached.contains("lockVault = lockVaultOnClose"))

        val controller = repoText(sessionControllerPath)
        assertTrue(controller.contains("fun onPanelClosed(vaultLocked: Boolean = false, lockVault: Boolean = true)"))
        assertTrue(controller.contains("lockUiStateOnly(PhraseLockReason.PANEL_CLOSED)"))
        val uiOnly = blockBetween(controller, "private fun lockUiStateOnly", "统一的锁定清理路径")
        assertTrue(uiOnly.contains("pendingFill.clear()"))
        assertTrue(uiOnly.contains("uiState.clearSelection()"))
        assertTrue(uiOnly.contains("onSecretsInvalidated(reason)"))
        assertFalse("ui-only close must not call lockAll", uiOnly.contains("vault.lockAll()"))
        assertFalse("ui-only close must not clear tracked groups", uiOnly.contains("trackedEncryptedGroups.clear()"))
    }

    /** 设置页独立项：首页入口、路由、Fragment 与非假按钮真实接线。 */
    @Test
    fun `phrase unlock settings screen is wired in settings architecture`() {
        val main = repoText(mainFragmentPath)
        assertTrue(main.contains("R.string.phrase_unlock_settings_title"))
        assertTrue(main.contains("SettingsRoute.PhraseUnlock"))

        val route = repoText(settingsRoutePath)
        assertTrue(route.contains("data object PhraseUnlock : SettingsRoute()"))
        assertTrue(route.contains("fragment<PhraseUnlockSettingsFragment, PhraseUnlock>"))
        assertTrue(route.contains("label = ctx.getString(R.string.phrase_unlock_settings_title)"))
        assertTrue(route.contains("import org.fcitx.fcitx5.android.ui.main.settings.behavior.PhraseUnlockSettingsFragment"))

        val fragment = repoText(fragmentPath)
        assertTrue(fragment.contains("ManagedPreferenceFragment(AppPrefs.getInstance().phrase)"))
        assertTrue(fragment.contains("R.string.phrase_manage_password_title"))
        assertTrue(fragment.contains("R.string.phrase_manage_password_summary"))
        assertTrue(fragment.contains("PhraseActivityContract.manageIntent("))
        assertTrue(fragment.contains("PhraseActivitySource.MANAGE"))
        assertTrue(fragment.contains("R.string.phrase_fixed_lock_title"))
        assertTrue(fragment.contains("R.string.phrase_fixed_lock_summary"))
        assertTrue("fixed lock row must not be selectable", fragment.contains("isSelectable = false"))
        assertFalse("settings page must not fake a password action", fragment.contains("TODO"))
    }

    /** 偏好项持久化与安全默认：枚举/TTL 动态读取/面板关闭默认开启。 */
    @Test
    fun `unlock settings persist with safe defaults and feed vault ttl`() {
        val prefs = repoText(appPrefsPath)
        assertTrue(prefs.contains("inner class Phrase : ManagedPreferenceCategory(R.string.phrase_unlock_settings_title"))
        assertTrue(prefs.contains("PhraseUnlockPrefsKeys.AUTO_LOCK_TIMEOUT"))
        assertTrue(prefs.contains("PhraseAutoLockTimeout.DEFAULT"))
        assertTrue(prefs.contains("PhraseUnlockPrefsKeys.LOCK_ON_PANEL_CLOSE"))
        assertTrue(prefs.contains("val phrase = Phrase().register()"))
        val sync = blockBetween(prefs, "fun syncToDeviceEncryptedStorage", "companion object")
        assertTrue("phrase prefs should sync to device-encrypted storage", sync.contains("phrase"))

        val timeout = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/PhraseAutoLockTimeout.kt"
        )
        assertTrue(timeout.contains("ONE_MINUTE(60_000L"))
        assertTrue(timeout.contains("val DEFAULT: PhraseAutoLockTimeout = ONE_MINUTE"))
        assertTrue(timeout.contains("\"phrase_auto_lock_timeout\""))
        assertTrue(timeout.contains("\"phrase_lock_on_panel_close\""))
        assertFalse("settings must not persist secrets", timeout.contains("password\""))

        val vault = repoText(vaultPath)
        assertTrue(vault.contains("timeoutMsProvider: () -> Long"))
        assertTrue(vault.contains("constructor(clock: () -> Long, timeoutMs: Long)"))
        assertTrue(vault.contains("private fun timeoutMs(): Long"))

        val manager = repoText(vaultManagerPath)
        assertTrue(manager.contains("timeoutMsProvider ="))
        assertTrue(manager.contains("AppPrefs.getInstance().phrase.autoLockTimeout.getValue().timeoutMs"))
    }

    /** 面板内解锁页接入 PhraseUi 状态切换器，且 UI 主题化/无硬编码颜色。 */
    @Test
    fun `inline unlock page is wired into phrase ui with theme colors`() {
        val ui = repoText(uiPath)
        assertTrue(ui.contains("PAGE_UNLOCK = 4"))
        assertTrue(ui.contains("val unlockUi = PhraseInlineUnlockUi(ctx, theme)"))
        assertTrue(ui.contains("add(unlockUi.root, lParams(matchParent, matchParent))"))
        assertTrue(ui.contains("fun showInlineUnlock(state: PhraseInlineUnlockState, groupName: String)"))
        assertTrue(ui.contains("stateAnimator.displayedChild = PAGE_UNLOCK"))

        val inlineUi = repoText(inlineUiPath)
        assertTrue(inlineUi.contains("theme.keyTextColor"))
        assertTrue(inlineUi.contains("theme.altKeyTextColor"))
        assertTrue(inlineUi.contains("theme.accentKeyBackgroundColor"))
        assertTrue(inlineUi.contains("theme.clipboardEntryColor"))
        assertTrue(inlineUi.contains("R.string.phrase_unlock_title"))
        assertTrue(inlineUi.contains("PhraseInlineUnlockFailure"))
        assertTrue(inlineUi.contains("PhraseUnlockMessages"))
        assertFalse("inline page must not hardcode colors", Regex("0x[0-9a-fA-F]{6,8}").containsMatchIn(inlineUi))
        assertFalse("inline page must not hardcode Color.parseColor", inlineUi.contains("Color.parseColor"))

        val keyboard = repoText(keyboardPath)
        assertTrue(keyboard.contains("theme.keyboardColor"))
        assertTrue(keyboard.contains("theme.keyBackgroundColor"))
        assertTrue(keyboard.contains("theme.accentKeyBackgroundColor"))
        assertTrue(keyboard.contains("theme.keyPressHighlightColor"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_letters"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_digits"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_symbols"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_shift"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_backspace"))
        assertFalse("keyboard must not hardcode colors", Regex("0x[0-9a-fA-F]{6,8}").containsMatchIn(keyboard))
        assertFalse("keyboard must not hardcode Color.parseColor", keyboard.contains("Color.parseColor"))
    }

    /** 新增文案在默认与简体中文资源中都有非空定义。 */
    @Test
    fun `new unlock strings exist in both locales`() {
        val defaultXml = repoText("app/src/main/res/values/strings.xml")
        val zhXml = repoText("app/src/main/res/values-zh-rCN/strings.xml")
        newStringKeys.forEach { key ->
            val pattern = Regex("<string\\s+name=\"$key\"")
            assertTrue("missing $key in values/strings.xml", pattern.containsMatchIn(defaultXml))
            assertTrue("missing $key in values-zh-rCN/strings.xml", pattern.containsMatchIn(zhXml))
            assertFalse(
                "empty $key in values/strings.xml",
                Regex("<string\\s+name=\"$key\"\\s*/>").containsMatchIn(defaultXml),
            )
        }
    }

    /** 不新增 Room schema/migration，不写占位实现，不把密码写入日志/SharedPreferences。 */
    @Test
    fun `feature files stay room-free placeholder-free and log-free`() {
        featureMainFiles.forEach { path ->
            val text = repoText(path)
            assertFalse("$path must not touch Room", text.contains("androidx.room"))
            assertFalse("$path must not add migrations", text.contains("Migration("))
            assertFalse("$path must not contain TODO placeholders", text.contains("TODO("))
            assertFalse("$path must not contain FIXME placeholders", text.contains("FIXME"))
        }
        listOf(controllerPath, inlineUiPath, keyboardPath, keyboardLayoutPath).forEach { path ->
            val text = repoText(path)
            assertFalse("$path must not log", text.contains("println("))
            assertFalse("$path must not log", text.contains("Timber."))
            assertFalse("$path must not log", text.contains("Log.d("))
            assertFalse("$path must not log", text.contains("Log.v("))
        }
    }
}
