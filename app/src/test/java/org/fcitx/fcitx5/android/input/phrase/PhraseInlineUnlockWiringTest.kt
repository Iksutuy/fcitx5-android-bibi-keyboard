/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 面板内解锁与“常用语解锁”设置页的静态接线回归测试（纯 JVM，不引入 Robolectric）。
 *
 * 验证：
 * 1. 锁定分组 tab/解锁按钮只进入面板内解锁，密码提交路径不启动 Activity/AlertDialog；
 * 2. 指纹按钮（CONFIGURED_FINGERPRINT/FINGERPRINT_ONLY）与“完整解锁页”出口复用既有透明 Activity，
 *    与面板内密码路径隔离；恢复保护 TTL 跟随自动锁定设置 provider；
 * 3. 取消/超时/会话锁定/卸载都会清空密码缓冲并锁定在途尝试；Opening 有超时/早退清理；
 * 4. 物理键盘在内联解锁期间由 IME 服务消费并路由（ASCII/退格/Enter），已消费 keyCode 的
 *    repeat/key-up 继续消费，绝不转发宿主应用；
 * 5. 内联解锁期间 IME 窗口 FLAG_SECURE，退出清除；InputView 卸载/替换、Service 销毁与窗口挂载
 *    通过 Service 级清理释放桥/解锁状态/FLAG_SECURE；设置确认/指纹/掩码/验证中文案真实接线；
 * 6. 设置页独立项、路由、首页入口、偏好键、默认值、动态 TTL 与面板关闭开关全部真实接线；
 * 7. 新增双语文案齐全、无新增 Room schema/migration、无占位实现/日志泄漏、无硬编码颜色。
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
    private val keyboardMetricsPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUnlockKeyboardMetrics.kt"
    private val hardwarePolicyPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlockHardwareInputPolicy.kt"
    private val hardwareInputPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInlineUnlockHardwareInput.kt"
    private val servicePath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/FcitxInputMethodService.kt"
    private val inputViewPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/InputView.kt"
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
    private val vaultPolicyPath =
        "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/crypto/PhraseVaultPolicy.kt"
    private val vaultManagerPath =
        "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/crypto/PhraseVaultManager.kt"
    private val passwordLengthStorePath =
        "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/crypto/PhrasePasswordLengthStore.kt"
    private val sessionControllerPath =
        "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseSessionController.kt"

    /** 新增/修改的所有非测试源码文件，用于统一安全与无占位断言。 */
    private val featureMainFiles = listOf(
        controllerPath,
        inlineUiPath,
        passwordLengthStorePath,
        keyboardPath,
        keyboardLayoutPath,
        keyboardMetricsPath,
        hardwarePolicyPath,
        hardwareInputPath,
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
        "phrase_auto_lock_until_screen_off",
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
        "phrase_fixed_lock_summary_timed",
        "phrase_inline_unlock_opening",
        "phrase_inline_unlock_use_fingerprint",
        "phrase_inline_setup_ascii_hint",
        "phrase_inline_use_full_unlock",
        "phrase_inline_mask_ellipsis",
        "phrase_inline_verifying",
        "phrase_inline_next",
        "phrase_inline_password_auto_hint",
        "phrase_inline_password_manual_hint",
        "phrase_inline_setup_confirm_hint",
        "phrase_inline_unlock_timeout",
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

    /** 指纹/完整解锁页次要入口复用既有透明 Activity；面板内密码路径不经过它们。 */
    @Test
    fun `fingerprint and full unlock secondary entries are isolated from password path`() {
        val source = repoText(windowPath)
        val opening = blockBetween(source, "private fun openInlineUnlock", "private fun onInlineCharacter")
        assertTrue(
            "inline unlock must derive fingerprint availability from fallback state",
            opening.contains("fingerprintAvailable = PhraseInlineUnlockPolicy.showsFingerprint(fallback)"),
        )
        val fingerprint = blockBetween(
            source,
            "private fun onInlineFingerprintRequested",
            "private fun onInlineFullUnlockRequested",
        )
        assertTrue("fingerprint handler must check per-state availability", fingerprint.contains("ready.fingerprintAvailable"))
        assertTrue("fingerprint handler must reuse unlock activity", fingerprint.contains("launchUnlock(groupId)"))
        assertTrue("fingerprint handler must clear inline buffer", fingerprint.contains("abandonInlineUnlock(lockGroup = true)"))

        val fullUnlock = blockBetween(
            source,
            "private fun onInlineFullUnlockRequested",
            "private fun handleInlineHardwareKey",
        )
        assertTrue("full unlock exit must reuse existing unlock activity", fullUnlock.contains("launchUnlock(groupId)"))
        assertTrue("full unlock exit must clear inline buffer", fullUnlock.contains("abandonInlineUnlock(lockGroup = true)"))

        // 既有透明 Activity 保留给指纹/完整解锁页/非面板入口；密码 UI/键盘/状态机不得引用它。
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
        assertTrue(
            "panel close must consider auto lock mode",
            onDetached.contains("AppPrefs.getInstance().phrase.autoLockTimeout.getValue()"),
        )
        assertTrue(onDetached.contains("shouldLockVaultOnPanelClose("))
        assertTrue(onDetached.contains("autoLockTimeout = autoLockTimeout"))
        assertTrue(onDetached.contains("onPanelClosed("))
        assertTrue(onDetached.contains("lockVault = lockVaultOnClose"))

        val inlinePolicy = repoText(controllerPath)
        assertTrue(inlinePolicy.contains("autoLockTimeout: PhraseAutoLockTimeout"))
        assertTrue(
            "panel close policy must delegate to the shared session policy",
            inlinePolicy.contains("PhraseSessionLockPolicy.effectiveLockOnPanelClose(lockOnPanelClose, autoLockTimeout)"),
        )

        val sessionPolicy = repoText(sessionControllerPath)
        assertTrue(sessionPolicy.contains("object PhraseSessionLockPolicy"))
        assertTrue(sessionPolicy.contains("fun shouldLockVault("))
        assertTrue(sessionPolicy.contains("fun effectiveLockOnPanelClose("))
        assertTrue(sessionPolicy.contains("PhraseLockReason.SCREEN_OFF"))
        assertTrue(sessionPolicy.contains("PhraseLockReason.SERVICE_DESTROYED"))
        assertTrue(sessionPolicy.contains("autoLockTimeoutProvider"))
        val lockInternal = blockBetween(sessionPolicy, "private fun lockInternal", "// 外部 Monica 授权页")
        assertTrue(
            "lockInternal must consult auto lock mode policy",
            lockInternal.contains("PhraseSessionLockPolicy.shouldLockVault(autoLockTimeoutProvider(), reason)"),
        )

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
        assertTrue(timeout.contains("UNTIL_SCREEN_OFF(PhraseVaultPolicy.NO_TIMEOUT_MS"))
        assertTrue(timeout.contains("THIRTY_SECONDS(30_000L"))
        assertTrue(timeout.contains("ONE_MINUTE(60_000L"))
        assertTrue(timeout.contains("FIVE_MINUTES(5 * 60_000L"))
        assertTrue(timeout.contains("FIFTEEN_MINUTES(15 * 60_000L"))
        assertTrue(timeout.contains("val DEFAULT: PhraseAutoLockTimeout = UNTIL_SCREEN_OFF"))
        assertTrue(timeout.contains("\"phrase_auto_lock_timeout\""))
        assertTrue(timeout.contains("\"phrase_lock_on_panel_close\""))
        assertFalse("settings must not persist secrets", timeout.contains("password\""))

        assertTrue(
            "lock-on-panel-close switch must be disabled in until-screen-off mode",
            prefs.contains("enableUiOn = { autoLockTimeout.getValue() != PhraseAutoLockTimeout.UNTIL_SCREEN_OFF }"),
        )

        val fragment = repoText(fragmentPath)
        assertTrue(fragment.contains("phrase_fixed_lock_summary_timed"))
        assertTrue(fragment.contains("PhraseUnlockPrefsKeys.AUTO_LOCK_TIMEOUT"))
        assertTrue(fragment.contains("registerOnChangeListener(fixedLockChangeListener)"))

        val policy = repoText(vaultPolicyPath)
        assertTrue(policy.contains("NO_TIMEOUT_MS"))
        assertTrue(policy.contains("fun isUnlimitedTimeout("))
        assertTrue(policy.contains("fun shouldLockOnEvent("))

        val service = repoText(servicePath)
        assertTrue(
            "IME service must inject auto lock mode provider",
            service.contains("autoLockTimeoutProvider = {") &&
                service.contains("AppPrefs.getInstance().phrase.autoLockTimeout.getValue()"),
        )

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
        // 错误提示使用主题 popupBackground/popupText 配对（对比度），不再用强调色当文字色。
        assertTrue(inlineUi.contains("theme.popupBackgroundColor"))
        assertTrue(inlineUi.contains("theme.popupTextColor"))
        assertTrue(inlineUi.contains("theme.clipboardEntryColor"))
        assertTrue(inlineUi.contains("R.string.phrase_unlock_title"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_use_full_unlock"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_setup_ascii_hint"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_verifying"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_mask_ellipsis"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_next"))
        assertTrue(inlineUi.contains("PhraseInlineUnlockFailure"))
        assertTrue(inlineUi.contains("PhraseUnlockMessages"))
        assertTrue(
            "full unlock button must be wired to callback",
            inlineUi.contains("R.string.phrase_inline_use_full_unlock") &&
                inlineUi.contains("onFullUnlock?.invoke()"),
        )
        assertFalse("inline page must not hardcode colors", Regex("0x[0-9a-fA-F]{6,8}").containsMatchIn(inlineUi))
        assertFalse("inline page must not hardcode Color.parseColor", inlineUi.contains("Color.parseColor"))

        val keyboard = repoText(keyboardPath)
        assertTrue(keyboard.contains("theme.keyboardColor"))
        assertTrue(keyboard.contains("theme.keyBackgroundColor"))
        assertTrue(keyboard.contains("theme.accentKeyBackgroundColor"))
        assertTrue(keyboard.contains("theme.keyPressHighlightColor"))
        assertTrue("keys must use theme border color", keyboard.contains("theme.dividerColor"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_letters"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_digits"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_symbols"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_shift"))
        assertTrue(keyboard.contains("R.string.phrase_inline_key_backspace"))
        assertFalse("keyboard must not hardcode colors", Regex("0x[0-9a-fA-F]{6,8}").containsMatchIn(keyboard))
        assertFalse("keyboard must not hardcode Color.parseColor", keyboard.contains("Color.parseColor"))

        // 默认数字页：初始页与 reset() 都使用布局常量 DEFAULT_MODE（Digits），
        // 字母/符号页仍可通过切页键进入。
        assertTrue(
            "keyboard initial page must use the layout default digits mode",
            keyboard.contains(
                "private var mode: PhraseUnlockKeyboardMode = PhraseUnlockKeyboardLayout.DEFAULT_MODE",
            ),
        )
        assertTrue(
            "keyboard reset must return to the layout default digits mode",
            keyboard.contains(
                "mode = PhraseUnlockKeyboardLayout.DEFAULT_MODE",
            ),
        )
        assertFalse(
            "keyboard must not reset to the letters page",
            Regex("""mode\s*=\s*PhraseUnlockKeyboardMode\.Letters""").containsMatchIn(keyboard),
        )
        assertTrue(
            "layout default page must be digits",
            repoText(keyboardLayoutPath).contains(
                "val DEFAULT_MODE: PhraseUnlockKeyboardMode = PhraseUnlockKeyboardMode.Digits",
            ),
        )
        assertTrue(
            "inline unlock must reset the keyboard when entering a new unlock state",
            inlineUi.contains("keyboard.reset()"),
        )

        // 自适应键盘：按键尺寸/字号/圆角随可用高度计算，不再使用固定 18sp/13sp。
        assertTrue("keyboard must compute adaptive metrics", keyboard.contains("PhraseUnlockKeyboardSizing.compute("))
        assertTrue("keyboard must react to size changes", keyboard.contains("override fun onSizeChanged("))
        assertTrue("keyboard must use theme key metrics", keyboard.contains("ThemeManager.prefs"))
        assertTrue("keyboard must read theme key radius", keyboard.contains("prefs.keyRadius.getValue()"))
        assertTrue("keyboard must use scaled text", keyboard.contains("AutoScaleTextView"))
        assertTrue(
            "keyboard text must scale proportionally instead of clipping",
            keyboard.contains("AutoScaleTextView.Mode.Proportional"),
        )
        assertFalse("must not keep fixed 18sp key font", keyboard.contains("KEY_TEXT_SIZE_SP = 18f"))
        assertFalse("must not keep fixed 13sp special key font", keyboard.contains("SPECIAL_KEY_TEXT_SIZE_SP = 13f"))

        // 解锁页：滚动兜底 + 键盘高度分配 + 完整解锁页移出底部。
        assertTrue("inline page must scroll when panel is too small", inlineUi.contains("ScrollView"))
        assertTrue("scroll view must fill viewport", inlineUi.contains("isFillViewport = true"))
        assertTrue(
            "keyboard height must be allocated from remaining panel height",
            inlineUi.contains("PhraseInlineUnlockLayoutSizing.keyboardHeightPx("),
        )
        assertTrue(
            "minimum keyboard height must come from pure sizing",
            inlineUi.contains("PhraseUnlockKeyboardSizing.minimumHeightPx("),
        )
        assertTrue("keyboard size changes must trigger height reallocation", inlineUi.contains("updateKeyboardHeight()"))
        assertTrue(
            "full unlock exit must stay reachable in header",
            inlineUi.contains("fullUnlockButton") &&
                Regex("addView\\(\\s*fullUnlockButton").containsMatchIn(inlineUi),
        )
        assertFalse(
            "full unlock exit must not remain a bottom row below the keyboard",
            inlineUi.contains("updateActionsRowVisibility"),
        )
    }

    /** I5：IME 服务在内联解锁激活时拦截所有物理按键，路由到状态机且绝不转发宿主应用。 */
    @Test
    fun `physical keyboard is intercepted and consumed during inline unlock`() {
        val window = repoText(windowPath)
        assertTrue(
            "window must register hardware key handler with lifecycle release callback",
            window.contains("PhraseInlineUnlockHardwareInput.register(") &&
                window.contains("handler = { event -> handleInlineHardwareKey(event) }") &&
                window.contains("onRelease = { releaseFromInputViewLifecycle() }"),
        )
        assertTrue(
            "window must unregister hardware key handler on detach",
            window.contains("PhraseInlineUnlockHardwareInput.unregister(this)"),
        )
        val handler = blockBetween(window, "private fun handleInlineHardwareKey", "private fun startInlineCooldownWatcher")
        assertTrue("handler must only consume when inline unlock active", handler.contains("inlineUnlock.state()"))
        assertTrue("handler must use pure routing policy", handler.contains("PhraseInlineUnlockHardwareInputPolicy.resolve("))
        assertTrue("handler must route characters", handler.contains("PhraseInlineHardwareAction.Input -> onInlineCharacter(action.char)"))
        assertTrue("handler must route backspace", handler.contains("PhraseInlineHardwareAction.Backspace -> onInlineBackspace()"))
        assertTrue("handler must route submit", handler.contains("PhraseInlineHardwareAction.Submit -> submitInlineUnlock()"))
        assertTrue("handler must consume all active keys", handler.contains("return true"))
        assertTrue(
            "handler must not route long-press repeat events",
            handler.contains("event.repeatCount == 0"),
        )

        val bridge = repoText(hardwareInputPath)
        assertTrue("bridge must track consumed keyCodes", bridge.contains("PhraseInlineUnlockConsumedKeys"))
        assertTrue("bridge must check tracked key before handler", bridge.contains("consumedKeys.consumeIfTracked(event.keyCode, isActionUp)"))
        assertTrue("bridge must record handled key downs", bridge.contains("consumedKeys.recordDown(event.keyCode)"))
        assertTrue("bridge must consume late key up/repeat", bridge.contains("alreadyTracked"))
        assertTrue("bridge must expose lifecycle release", bridge.contains("fun releaseActive()"))
        assertTrue("bridge must invoke release callback", bridge.contains("release?.invoke()"))

        val service = repoText(servicePath)
        val keyDown = blockBetween(service, "override fun onKeyDown", "override fun onKeyUp")
        assertTrue(
            "onKeyDown must dispatch hardware keys to inline unlock first",
            keyDown.contains("PhraseInlineUnlockHardwareInput.dispatch(event)"),
        )
        assertTrue(
            "onKeyDown must consume before forwarding to Fcitx engine",
            keyDown.indexOf("PhraseInlineUnlockHardwareInput.dispatch(event)") <
                keyDown.indexOf("forwardKeyEvent(event)"),
        )
        assertTrue(
            "onKeyDown must consume before notifying the physical keyboard manager",
            keyDown.indexOf("PhraseInlineUnlockHardwareInput.dispatch(event)") <
                keyDown.indexOf("inputDeviceMgr.evaluateOnKeyDown"),
        )
        val keyUp = blockBetween(service, "override fun onKeyUp", "onViewClicked")
        assertTrue(
            "onKeyUp must also consume inline unlock keys",
            keyUp.contains("PhraseInlineUnlockHardwareInput.dispatch(event)"),
        )
        assertTrue(
            "onKeyUp must consume before forwarding",
            keyUp.indexOf("PhraseInlineUnlockHardwareInput.dispatch(event)") <
                keyUp.indexOf("forwardKeyEvent(event)"),
        )
    }

    /** M2：Opening 读取超时/切换分组早退不会永久挂起或误锁。 */
    @Test
    fun `opening lookup has timeout and early-exit cleanup`() {
        val window = repoText(windowPath)
        val opening = blockBetween(window, "private fun openInlineUnlock", "private fun onInlineCharacter")
        assertTrue("lookup must be bounded by timeout", opening.contains("withTimeoutOrNull("))
        assertTrue("lookup must use policy timeout constant", opening.contains("INLINE_LOOKUP_TIMEOUT_MS"))
        assertTrue("timeout must enter Failed(Timeout)", opening.contains("PhraseInlineUnlockFailure.Timeout"))
        assertTrue("early exit must clear only matching Opening token", opening.contains("inlineUnlock.cancelOpening(token, groupId)"))
        assertTrue("external unlock must refresh entries", opening.contains("refresh()"))
    }

    /** M4/C1：内联解锁或展开加密条目全文期间 IME 窗口启用 FLAG_SECURE，退出/收起后重算清除。 */
    @Test
    fun `inline unlock applies flag secure while active and clears it on exit`() {
        val window = repoText(windowPath)
        assertTrue(window.contains("WindowManager.LayoutParams.FLAG_SECURE"))
        val helper = blockBetween(
            window,
            "private fun updatePhraseWindowSecurity",
            "private fun launchPhraseActivity",
        )
        assertTrue("helper must add FLAG_SECURE", helper.contains("window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue("helper must clear FLAG_SECURE", helper.contains("window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(
            "helper must protect expanded encrypted entry content",
            helper.contains("inlineUnlockActive || isEncryptedEntryExpanded()"),
        )
        val render = blockBetween(window, "private fun render()", "private fun currentSnapshot")
        assertTrue(
            "render must enable secure for active inline unlock before rebinding",
            render.contains("updatePhraseWindowSecurity(inlineUnlockActive = true)"),
        )
        assertTrue(
            "render must recompute secure after rebinding list",
            render.contains("updatePhraseWindowSecurity()"),
        )
        val abandon = blockBetween(window, "private fun abandonInlineUnlock", "private fun updatePhraseWindowSecurity")
        assertTrue("abandon must recompute secure flag with no-arg call", abandon.contains("updatePhraseWindowSecurity()"))
        val detach = blockBetween(window, "override fun onDetached()", "\n    }")
        assertTrue("detach must clear inline unlock/secure flag", detach.contains("abandonInlineUnlock(lockGroup = false)"))
        assertTrue(
            "detach must recompute secure flag with inline inactive",
            detach.contains("updatePhraseWindowSecurity(inlineUnlockActive = false)"),
        )
    }

    /** I6：InputView 卸载/替换、Service 销毁与新建窗口挂载都由 Service 级清理桥/解锁状态/FLAG_SECURE。 */
    @Test
    fun `input view and service lifecycle clean bridge unlock state and flag secure`() {
        val service = repoText(servicePath)
        val cleanup = blockBetween(
            service,
            "internal fun cleanupPhraseInlineUnlockForViewLifecycle",
            "private fun replaceInputView",
        )
        assertTrue("cleanup must release hardware bridge", cleanup.contains("PhraseInlineUnlockHardwareInput.releaseActive()"))
        assertTrue(
            "cleanup must clear FLAG_SECURE unconditionally",
            cleanup.contains("window.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"),
        )
        assertTrue("cleanup must ignore stale InputView callbacks", cleanup.contains("inputView !== sourceInputView"))

        val replace = blockBetween(service, "private fun replaceInputView", "private fun replaceCandidateView")
        val cleanupIndex = replace.indexOf("cleanupPhraseInlineUnlockForViewLifecycle()")
        val createIndex = replace.indexOf("InputView(this, fcitx, theme)")
        assertTrue("replaceInputView must call lifecycle cleanup", cleanupIndex >= 0)
        assertTrue("replaceInputView must clean before creating new InputView", cleanupIndex < createIndex)

        val onDestroy = blockBetween(service, "override fun onDestroy()", "private var showingDialog")
        assertTrue(
            "service onDestroy must clean inline unlock lifecycle",
            onDestroy.contains("cleanupPhraseInlineUnlockForViewLifecycle()"),
        )

        val inputView = repoText(inputViewPath)
        val detached = blockBetween(inputView, "override fun onDetachedFromWindow()", "super.onDetachedFromWindow()")
        assertTrue(
            "InputView detach must clean inline unlock lifecycle with source check",
            detached.contains("service.cleanupPhraseInlineUnlockForViewLifecycle(this)"),
        )

        val window = repoText(windowPath)
        val attached = blockBetween(
            window,
            "override fun onAttached()",
            "val restore = PhraseUiController.consumeRestore()",
        )
        val attachedCleanupIndex = attached.indexOf("service.cleanupPhraseInlineUnlockForViewLifecycle()")
        val registerIndex = attached.indexOf("PhraseInlineUnlockHardwareInput.register(")
        assertTrue("new window attach must unconditionally clean stale state", attachedCleanupIndex >= 0)
        assertTrue("attach cleanup must run before registering bridge", attachedCleanupIndex < registerIndex)
        assertTrue(
            "window must register lifecycle release callback",
            attached.contains("onRelease = { releaseFromInputViewLifecycle() }"),
        )

        val release = blockBetween(window, "private fun releaseFromInputViewLifecycle", "fun refresh()")
        assertTrue("release must remove session lock listener", release.contains("removeLockListener(this)"))
        assertTrue("release must clear inline unlock and lock abandoned group", release.contains("abandonInlineUnlock(lockGroup = true)"))
        assertTrue("release must cancel group loading", release.contains("groupsJob?.cancel()"))
        assertTrue("release must cancel entries loading", release.contains("entriesJob?.cancel()"))
        assertTrue("release must dismiss dialogs", release.contains("dismissActiveDialog()"))
        assertFalse(
            "window flag secure must not depend on per-window boolean",
            window.contains("inlineUnlockSecureApplied"),
        )
    }

    /** I2：恢复保护 TTL 注入 provider，跟随自动锁定设置（max(60s, auto-lock TTL)）。 */
    @Test
    fun `restore protection ttl follows auto lock setting via provider`() {
        val controller = repoText(sessionControllerPath)
        assertTrue(controller.contains("restoreTtlMsProvider: () -> Long = { RESTORE_TTL_MS }"))
        assertTrue(controller.contains("fun restoreTtlMsFor(autoLockTimeoutMs: Long): Long"))
        assertTrue(controller.contains("maxOf(RESTORE_TTL_MS, autoLockTimeoutMs.coerceAtLeast(0L))"))
        val prune = blockBetween(controller, "private fun pruneExpiredRestore", "private fun clearRestoreTargetLocked")
        assertTrue("prune must read provider dynamically", prune.contains("restoreTtlMsProvider()"))
        assertFalse("prune must not use fixed RESTORE_TTL_MS directly", prune.contains(">= RESTORE_TTL_MS"))
        val service = repoText(servicePath)
        assertTrue("service must inject restore TTL provider", service.contains("restoreTtlMsProvider ="))
        assertTrue(
            "service must derive restore TTL from auto lock setting",
            service.contains("PhraseSessionController.restoreTtlMsFor(") &&
                service.contains("AppPrefs.getInstance().phrase.autoLockTimeout.getValue().timeoutMs"),
        )
    }

    /** I1/I3/M1/M6：设置确认阶段/指纹可用性/掩码提示/验证中文案在 UI 中真实接线。 */
    @Test
    fun `inline unlock ui handles setup confirmation fingerprint mask and verifying hints`() {
        val inlineUi = repoText(inlineUiPath)
        assertTrue("UI must render confirming hint", inlineUi.contains("state.confirming"))
        assertTrue("UI must use confirm hint string", inlineUi.contains("R.string.phrase_inline_setup_confirm_hint"))
        assertTrue("UI must show verifying hint", inlineUi.contains("R.string.phrase_inline_verifying"))
        assertTrue("UI must use next label for first setup entry", inlineUi.contains("R.string.phrase_inline_next"))
        assertTrue(
            "SETUP submitting must keep set-and-unlock label instead of falling back to next",
            inlineUi.contains("state.confirming || state.submitting"),
        )
        assertTrue("UI must show mismatch failure", inlineUi.contains("PhraseInlineUnlockFailure.Mismatch"))
        assertTrue("UI must show timeout failure", inlineUi.contains("PhraseInlineUnlockFailure.Timeout"))
        assertTrue(
            "UI must render remaining-attempt failures",
            inlineUi.contains("PhraseInlineUnlockFailure.WrongPasswordRemaining") &&
                inlineUi.contains("R.string.phrase_password_wrong_attempts"),
        )
        assertTrue(
            "UI must use the current CONTAINS_WHITESPACE enum value",
            inlineUi.contains("PhrasePasswordError.CONTAINS_WHITESPACE"),
        )
        assertFalse(
            "UI must not reference removed error/state names",
            inlineUi.contains("PhrasePasswordError.WHITESPACE") ||
                inlineUi.contains("PhraseInlineUnlockFailure.NotConfigured"),
        )
        assertTrue(
            "UI must show fingerprint from Ready state",
            inlineUi.contains("showFingerprint(state.fingerprintAvailable)"),
        )
        assertTrue("UI must show mask ellipsis", inlineUi.contains("R.string.phrase_inline_mask_ellipsis"))
        assertTrue("UI must cap visible mask dots", inlineUi.contains("MAX_VISIBLE_MASK_DOTS"))
        assertTrue("UI must expose full unlock exit", inlineUi.contains("R.string.phrase_inline_use_full_unlock"))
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

    /** C1：UI 清理与真正锁定通知分离；保留会话时窗口不得显示锁定页，外部桥只在强制原因清空。 */
    @Test
    fun `session cleanup separates ui-only cleanup from vault lock notifications`() {
        val controller = repoText(sessionControllerPath)
        val window = repoText(windowPath)
        assertTrue(
            "window listener must receive reason and vault flag",
            window.contains("addLockListener(this) { reason, vaultWasLocked ->"),
        )
        val sessionLocked = blockBetween(window, "private fun onSessionLocked", "private fun dismissActiveDialog")
        assertTrue(
            "UI cleanup must not assume vault is locked",
            sessionLocked.contains("vaultManager?.isUnlocked(selected.id) == true") &&
                sessionLocked.contains("PhraseSessionLockPolicy.shouldMarkEncryptedGroupLocked("),
        )
        assertTrue(
            "still-unlocked encrypted group must refresh entries",
            sessionLocked.contains("if (selected != null && (!selected.encrypted || !vaultLocked))") &&
                sessionLocked.contains("refresh()"),
        )
        assertTrue(
            "Monica clearAll must be guarded by forced reasons",
            Regex(
                "if \\(PhraseSessionLockPolicy\\.shouldForceClearSecrets\\(reason\\)\\) \\{\\s*" +
                    "MonicaBridgeSession\\.clearAll\\(\\)\\s*\\}"
            ).containsMatchIn(sessionLocked),
        )
        assertTrue(controller.contains("fun shouldForceClearSecrets(reason: PhraseLockReason?): Boolean"))
        assertTrue(controller.contains("fun shouldMarkEncryptedGroupLocked("))
        assertTrue(controller.contains("fun cancelPendingUnlocks()"))

        val uiOnly = blockBetween(controller, "private fun lockUiStateOnly", "统一的锁定清理路径")
        assertTrue("ui-only cleanup must notify vaultLocked=false", uiOnly.contains("listeners.forEach { it(reason, false) }"))
        assertTrue("ui-only cleanup must drop pending unlock contexts", uiOnly.contains("vault.cancelPendingUnlocks()"))
        assertTrue("ui-only cleanup must preserve external flow pending", uiOnly.contains("preservePendingUnlocks"))
        assertTrue("vault lock must notify vaultLocked=true", controller.contains("listeners.forEach { it(reason, true) }"))

        val service = repoText(servicePath)
        assertTrue("service adapter must implement pending cleanup", service.contains("override fun cancelPendingUnlocks()"))
        assertTrue(
            "service must share forced-clear predicate",
            service.contains("PhraseSessionLockPolicy.shouldForceClearSecrets(reason)"),
        )
    }

    /** I1/I3：chrome 布局变化后重算键盘高度；紧凑按钮保持 32–48dp 触控目标；行数由布局提供。 */
    @Test
    fun `adaptive keyboard height reacts to chrome relayout and touch targets stay usable`() {
        val inlineUi = repoText(inlineUiPath)
        assertTrue(
            "chrome children must be watched for layout changes",
            inlineUi.contains("child.addOnLayoutChangeListener") &&
                inlineUi.contains("child === keyboard.root || child === bottomSpacer"),
        )
        assertTrue(inlineUi.contains("private fun scheduleKeyboardHeightUpdate()"))
        val mask = blockBetween(inlineUi, "private fun showMask", "private fun showHint")
        val hint = blockBetween(inlineUi, "private fun showHint", "private fun showError")
        val error = blockBetween(inlineUi, "private fun showError", "private fun showKeyboard")
        val fingerprint = blockBetween(inlineUi, "private fun showFingerprint", "private fun showFullUnlock")
        assertTrue("mask visibility changes must reschedule height", mask.contains("scheduleKeyboardHeightUpdate()"))
        assertTrue("hint text changes must reschedule height", hint.contains("scheduleKeyboardHeightUpdate()"))
        assertTrue("error text changes must reschedule height", error.contains("scheduleKeyboardHeightUpdate()"))
        assertTrue("fingerprint row changes must reschedule height", fingerprint.contains("scheduleKeyboardHeightUpdate()"))
        val fullUnlock = inlineUi.substring(inlineUi.indexOf("private fun showFullUnlock"))
        assertTrue("full unlock button changes must reschedule height", fullUnlock.contains("scheduleKeyboardHeightUpdate()"))
        assertTrue(
            "compact action buttons must keep a 32-48dp touch target",
            inlineUi.contains("ACTION_TOUCH_TARGET_DP = 40") &&
                inlineUi.contains("minimumHeight = ctx.dp(ACTION_TOUCH_TARGET_DP)") &&
                inlineUi.contains("minimumWidth = ctx.dp(ACTION_TOUCH_TARGET_DP)"),
        )
        val keyboard = repoText(keyboardPath)
        assertTrue(
            "keyboard sizing must take row count from layout",
            keyboard.contains("rowCount = PhraseUnlockKeyboardLayout.rowCount(mode)"),
        )
        assertTrue("keyboard must expose current page row count", keyboard.contains("val currentRowCount: Int"))
        assertTrue(
            "keyboard rebuild must refresh metrics for the current page/height",
            keyboard.contains("metrics = root.height.takeIf { it > 0 }?.let { computeMetrics(it) }"),
        )
        assertTrue("keyboard must notify mode switches", keyboard.contains("onModeChanged?.invoke()"))
        assertTrue(
            "UI minimum height must use current page row count",
            inlineUi.contains("rowCount = keyboard.currentRowCount"),
        )
        assertTrue(
            "UI must reschedule height on keyboard mode switch",
            inlineUi.contains("keyboard.onModeChanged = { scheduleKeyboardHeightUpdate() }"),
        )
        assertTrue(repoText(keyboardLayoutPath).contains("fun rowCount("))
    }

    /** 不新增 Room schema/migration，不写占位实现，不把密码写入日志/SharedPreferences。 */
    @Test
    fun `feature files stay room-free placeholder-free and log-free`() {
        val metrics = repoText(keyboardMetricsPath)
        assertTrue("metrics must not depend on Android views", !metrics.contains("import android."))
        assertTrue("layout sizing must be pure JVM", metrics.contains("object PhraseInlineUnlockLayoutSizing"))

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

    /** 已知长度自动提交：屏幕键盘与物理键盘共用字符入口、长度元数据不落 Room/不存密码、UI 提示齐全。 */
    @Test
    fun `known password length auto submit is wired through panel input and metadata store`() {
        val window = repoText(windowPath)
        val opening = blockBetween(window, "private fun openInlineUnlock", "private fun onInlineCharacter")
        assertTrue(
            "inline unlock must read known password length metadata with fallback state",
            opening.contains("manager.passwordFallbackState(groupId) to manager.passwordLengthHint(groupId)"),
        )
        assertTrue(
            "inline unlock must pass length hint into state machine",
            opening.contains("expectedPasswordLength = passwordLengthHint"),
        )
        assertFalse("password length read must not start activity", opening.contains("startActivity"))

        val character = blockBetween(window, "private fun onInlineCharacter", "private fun onInlineBackspace")
        assertTrue(
            "auto submit must check vaultManager availability first",
            character.contains("vaultManager != null"),
        )
        assertTrue("character input must check auto submit", character.contains("inlineUnlock.autoSubmitIfLengthReached()"))
        assertTrue("auto submit must use the existing submit path", character.contains("submitInlineUnlock(autoSubmit)"))
        assertFalse("auto submit must not bypass the state machine", character.contains("unlockWithPassword("))

        // 屏幕安全键盘与物理键盘都进入 onInlineCharacter，保证两条输入路径行为一致。
        assertTrue(
            "on-screen keyboard must route chars into onInlineCharacter",
            window.contains("onCharacter = { char -> onInlineCharacter(char) }"),
        )
        val handler = blockBetween(window, "private fun handleInlineHardwareKey", "private fun startInlineCooldownWatcher")
        assertTrue(
            "physical keyboard must route chars into onInlineCharacter",
            handler.contains("PhraseInlineHardwareAction.Input -> onInlineCharacter(action.char)"),
        )
        assertTrue(
            "manual unlock entry must call state machine submit",
            window.contains("submitInlineUnlock(inlineUnlock.submit())"),
        )

        val controller = repoText(controllerPath)
        assertTrue(controller.contains("fun autoSubmitIfLengthReached()"))
        assertTrue(controller.contains("fun autoSubmitLengthFor("))
        assertTrue(controller.contains("val autoSubmitArmed: Boolean"))
        assertTrue("controller must accept known length metadata", controller.contains("expectedPasswordLength: Int? = null"))
        assertTrue("auto submit must reuse submit()", controller.contains("return submit()"))
        val failure = blockBetween(controller, "fun completeFailure(", "fun setCooldown(")
        assertTrue(
            "submission failure must disarm auto submit to break short-metadata loops",
            failure.contains("expectedPasswordLength = null"),
        )
        assertTrue(
            "manual submit at a length different from metadata must disarm auto submit",
            controller.contains("buffer.size != ready.expectedPasswordLength"),
        )

        val inlineUi = repoText(inlineUiPath)
        assertTrue("UI must differentiate auto/manual password hints", inlineUi.contains("state.autoSubmitArmed"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_password_auto_hint"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_password_manual_hint"))
        assertTrue(inlineUi.contains("R.string.phrase_inline_setup_confirm_hint"))
        assertTrue("UI must keep submitting state visible", inlineUi.contains("R.string.phrase_inline_verifying"))
        assertTrue("UI must keep the manual unlock label", inlineUi.contains("R.string.phrase_unlock"))

        val vaultManager = repoText(vaultManagerPath)
        assertTrue(vaultManager.contains("fun passwordLengthHint(groupId: Long): Int?"))
        assertTrue(vaultManager.contains("recordPasswordLengthBestEffort(groupId, passwordCodePointLength(password))"))
        assertTrue("length must use Unicode code points like the password policy", vaultManager.contains("Character.codePointCount("))
        assertTrue(vaultManager.contains("passwordLengthStore.record(groupId, length)"))
        assertTrue(vaultManager.contains("passwordLengthStore.clear(groupId)"))
        assertTrue(
            "production manager must use the dedicated SharedPreferences metadata store",
            vaultManager.contains("SharedPreferencesPhrasePasswordLengthStore(") &&
                vaultManager.contains("SharedPreferencesPhrasePasswordLengthStore.PREFS_NAME"),
        )
        assertTrue(vaultManager.contains("passwordLengthStore: PhrasePasswordLengthStore = PhrasePasswordLengthStore.None"))

        val store = repoText(passwordLengthStorePath)
        assertTrue("metadata store must use independent SharedPreferences file", store.contains("phrase_unlock_metadata"))
        assertTrue("metadata store must validate 4-64 range", store.contains("fun sanitize(length: Int?): Int?"))
        assertTrue(
            "metadata store must read Int and ignore tampered types",
            store.contains("preferences.all[keyOf(groupId)] as? Int"),
        )
        assertFalse("metadata store must not persist passwords", store.contains("putString("))

        // 长度元数据不得随全文备份/设备迁移恢复（与 phrasedb 一样排除）。
        val fullBackup = repoText("app/src/main/res/xml/full_backup_content.xml")
        assertTrue(
            "full backup must exclude phrase_unlock_metadata.xml",
            fullBackup.contains("phrase_unlock_metadata.xml"),
        )
        val extractionRules = repoText("app/src/main/res/xml/data_extraction_rules.xml")
        assertEquals(
            "cloud backup and device transfer must both exclude phrase_unlock_metadata.xml",
            2,
            Regex("phrase_unlock_metadata\\.xml").findAll(extractionRules).count(),
        )
    }
}
