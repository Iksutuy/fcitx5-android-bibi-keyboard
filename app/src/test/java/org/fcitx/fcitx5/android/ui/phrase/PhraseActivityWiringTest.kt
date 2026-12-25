/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 常用语 Activities 的静态接线回归测试（纯 JVM，不引入 Robolectric）。
 *
 * 断言计划 Task 4 的安全/接线约束：Manifest 注册（exported=false、excludeFromRecents、
 * 解锁页透明主题且不 showWhenLocked）、`FragmentActivity` + `BiometricPrompt` + `CryptoObject`、
 * 所有页面 `FLAG_SECURE` / 禁止保存敏感状态 / onStop 清理、Intent 只含 id、面板扩展/长按/解锁入口
 * 真实接线、旧窗口 detach 不会在 Activity 流程/待恢复请求期间 lockAll，以及布局无硬编码用户文案。
 *
 * 局限：只做源码/资源文本断言，不验证运行时视图、BiometricPrompt 行为或 Keystore；这些由云端 CI
 * 编译与真机验收覆盖。
 */
class PhraseActivityWiringTest {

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

    /** 读取指定 Activity 源码。 */
    private fun activitySource(name: String): String =
        repoText("app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/$name.kt")

    /** 所有显示解密/搜索/编辑内容的 Activity 都设置 FLAG_SECURE 并清理生命周期状态。 */
    @Test
    fun `activities enable flag secure and clear on stop`() {
        val files = listOf(
            "PhraseEditActivity",
            "PhraseSearchActivity",
            "PhraseManageActivity",
            "PhraseUnlockActivity",
        )
        files.forEach { name ->
            val source = activitySource(name)
            assertTrue("$name must set FLAG_SECURE", source.contains("FLAG_SECURE"))
            assertTrue("$name must write restore/result state through PhraseUiController", source.contains("PhraseUiController"))
            assertTrue("$name must participate in activity flow guard", source.contains("beginActivityFlow"))
            assertTrue("$name must end activity flow guard", source.contains("endActivityFlow"))
            assertTrue("$name must not put title/content in Intent extras", !source.contains("EXTRA_TITLE") && !source.contains("EXTRA_CONTENT"))
        }
        // Manifest 移除了 DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION：不得使用 ContextCompat.RECEIVER_NOT_EXPORTED。
        listOf("PhraseEditActivity", "PhraseUnlockActivity").forEach { name ->
            val source = activitySource(name)
            assertFalse("$name must use platform registerReceiver", source.contains("RECEIVER_NOT_EXPORTED"))
            assertTrue("$name must register ACTION_SCREEN_OFF", source.contains("registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))"))
        }
        // importantForAutofill setter 仅 API 26+ 可用，程序化设置必须带版本守卫。
        listOf("PhraseEditActivity", "PhraseSearchActivity", "PhraseManageActivity").forEach { name ->
            val source = activitySource(name)
            assertTrue(
                "$name must guard importantForAutofill with API 26 check",
                source.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.O"),
            )
        }
    }

    /** 编辑页禁用输入框状态保存，且 onStop/onDestroy 清空字段，不读取/保存状态中的明文。 */
    @Test
    fun `edit activity disables state saving and clears fields`() {
        val source = activitySource("PhraseEditActivity")
        assertTrue(source.contains("isSaveEnabled = false"))
        assertTrue(source.contains("freezesText = false"))
        assertTrue(source.contains("IMPORTANT_FOR_AUTOFILL_NO"))
        assertTrue(source.contains("clearSensitiveFields()"))
        assertTrue(source.contains("onStop()"))
        assertTrue(source.contains("onDestroy()"))
        assertFalse("edit activity must not persist title/content", source.contains("putExtra(EXTRA_TITLE"))
        assertFalse("edit activity must not write ClipData", source.contains("ClipData"))
    }

    /** 解锁页必须是 FragmentActivity，使用 BiometricPrompt、CryptoObject、一次性 handle 与策略选择。 */
    @Test
    fun `unlock activity uses fragment activity biometric crypto object and vault manager`() {
        val source = activitySource("PhraseUnlockActivity")
        assertTrue(source.contains("class PhraseUnlockActivity : FragmentActivity()"))
        assertTrue(source.contains("BiometricPrompt"))
        assertTrue(source.contains("BiometricPrompt.CryptoObject"))
        assertTrue(source.contains("prepareUnlock("))
        assertTrue(source.contains("completeUnlock("))
        assertTrue(source.contains("PhraseVaultPolicy.authenticationStrategy"))
        assertTrue(source.contains("PhraseVaultPolicy.mapBiometricError"))
        assertTrue(source.contains("PhraseVaultPolicy.mapUnlockFailure"))
        assertTrue(source.contains("BiometricManager.Authenticators.BIOMETRIC_STRONG"))
        assertTrue(source.contains("BiometricManager.Authenticators.DEVICE_CREDENTIAL"))
        assertTrue(source.contains("isKeyguardLocked"))
        assertTrue(source.contains("ACTION_SCREEN_OFF"))
        assertTrue(source.contains("onUserLeaveHint"))
        assertFalse("unlock must not use ComponentActivity directly", source.contains(": ComponentActivity()"))
        assertFalse("unlock must not downgrade", source.contains("startActivity(Intent(Intent.ACTION_VIEW"))
    }

    /** 搜索/编辑具备 60s 会话 TTL 监视；编辑草稿经临时持有器清理；解锁页支持不可恢复错误不可重试。 */
    @Test
    fun `lock watchers draft holder and retry policy are wired`() {
        val search = activitySource("PhraseSearchActivity")
        assertTrue(search.contains("LOCK_POLL_INTERVAL_MS"))
        assertTrue(search.contains("sweepExpired()"))
        assertTrue(search.contains("startLockWatch("))
        assertTrue(search.contains("clearResults()"))
        assertTrue(search.contains("phrase_search_scope_all_locked"))
        val edit = activitySource("PhraseEditActivity")
        assertTrue(edit.contains("LOCK_POLL_INTERVAL_MS"))
        assertTrue(edit.contains("sweepExpired()"))
        assertTrue(edit.contains("restartLockWatch("))
        assertTrue(edit.contains("PhraseEditDraftHolder"))
        assertTrue(edit.contains("PhraseEditDraftHolder.take()"))
        val unlock = activitySource("PhraseUnlockActivity")
        assertTrue(unlock.contains("PhraseEditDraftHolder.clear()"))
        assertTrue(unlock.contains("PhraseUnlockMessages.canRetry"))
        assertTrue(unlock.contains("showDeviceLockedPanel"))
        assertFalse(unlock.contains("PhraseUnlockMessages.isAuthenticationFailure"))
        val manage = activitySource("PhraseManageActivity")
        assertTrue(manage.contains("clearEntries()"))
        assertTrue(manage.contains("activeDialog?.dismiss()"))
        assertTrue(manage.contains("getGroupSecret"))
        assertTrue(manage.contains("isKeyHardwareBacked"))
    }

    /** 搜索结果只写 id，不把标题/内容/明文写入 Intent 或结果 extra。 */
    @Test
    fun `search activity writes only ids to controller`() {
        val source = activitySource("PhraseSearchActivity")
        assertTrue(source.contains("offerSelection("))
        assertTrue(source.contains("requestRestore("))
        assertTrue(source.contains("searchPlainEntries("))
        assertTrue(source.contains("PhraseSearchPolicy.filterEntries("))
        assertFalse(source.contains("putExtra(EXTRA_TITLE"))
        assertFalse(source.contains("putExtra(EXTRA_CONTENT"))
        assertFalse(source.contains("setResult(RESULT_OK, Intent"))
    }

    /** 管理页保护固定加密组（不可重命名/删除）、支持解锁/锁定与全组搜索、不显示锁定条目。 */
    @Test
    fun `manage activity protects encrypted group and searches unlocked groups`() {
        val source = activitySource("PhraseManageActivity")
        assertTrue(source.contains("PhraseActivitySource.MANAGE"))
        assertTrue(source.contains("allGroups = true"))
        assertTrue(source.contains("vaultManager.lock("))
        assertTrue(source.contains("vaultManager.isUnlocked("))
        assertTrue(source.contains("phrase_error_encrypted_group_protected"))
        assertTrue(source.contains("PhraseVaultManager.isKeyHardwareBacked") || source.contains("isKeyHardwareBacked"))
        assertTrue(source.contains("startLockWatch("))
        assertTrue(source.contains("entries = emptyList()"))
    }

    /** Manifest 注册四个 Activity：exported=false、excludeFromRecents、解锁页透明主题且不 showWhenLocked。 */
    @Test
    fun `manifest registers private excluded activities with unlock theme`() {
        val manifest = repoText("app/src/main/AndroidManifest.xml")
        listOf(
            ".ui.phrase.PhraseEditActivity",
            ".ui.phrase.PhraseManageActivity",
            ".ui.phrase.PhraseSearchActivity",
            ".ui.phrase.PhraseUnlockActivity",
        ).forEach { name ->
            val index = manifest.indexOf("android:name=\"$name\"")
            assertTrue("$name must be registered", index >= 0)
            val end = manifest.indexOf("/>", index)
            assertTrue("$name declaration malformed", end > index)
            val block = manifest.substring(index, end)
            assertTrue("$name must not be exported", block.contains("android:exported=\"false\""))
            assertTrue("$name must be excluded from recents", block.contains("android:excludeFromRecents=\"true\""))
        }
        val unlockIndex = manifest.indexOf("android:name=\".ui.phrase.PhraseUnlockActivity\"")
        val end = manifest.indexOf("/>", unlockIndex)
        val unlockBlock = manifest.substring(unlockIndex, end)
        assertTrue(unlockBlock.contains("android:theme=\"@style/Theme.PhraseUnlock\""))
        assertFalse(unlockBlock.contains("showWhenLocked"))
        assertFalse(unlockBlock.contains("noHistory"))
        val theme = repoText("app/src/main/res/values/themes.xml")
        assertTrue(theme.contains("name=\"Theme.PhraseUnlock\""))
        assertTrue(theme.contains("Theme.Translucent.NoTitleBar"))
    }

    /** 面板标题栏扩展、长按编辑/删除与锁定组解锁入口必须全部真实接线。 */
    @Test
    fun `phrase panel wires extension long press and unlock entry`() {
        val window = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        assertTrue(window.contains("override fun onCreateBarExtension()"))
        assertTrue(window.contains("ui.extension"))
        assertTrue(window.contains("setOnExtensionClickListeners("))
        assertTrue(window.contains("setOnUnlockClickListener"))
        assertTrue(window.contains("onEntryLongPress"))
        assertTrue(window.contains("onGroupTabClicked"))
        assertTrue(window.contains("confirmDeleteEntry"))
        assertTrue(window.contains("launchUnlock("))
        assertTrue(window.contains("PhraseActivityContract.manageIntent"))
        assertTrue(window.contains("PhraseActivityContract.searchIntent"))
        assertTrue(window.contains("PhraseActivityContract.editIntent"))
        assertTrue(window.contains("PhraseActivityContract.unlockIntent"))
        val ui = repoText("app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUi.kt")
        assertTrue(ui.contains("val extension"))
        assertTrue(ui.contains("R.string.phrase_manage"))
        assertTrue(ui.contains("R.string.phrase_search"))
        assertTrue(ui.contains("R.string.phrase_add"))
        assertTrue(ui.contains("setOnExtensionClickListeners"))
        assertTrue(ui.contains("setOnUnlockClickListener"))
        val adapter = repoText("app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseAdapter.kt")
        assertTrue(adapter.contains("setOnLongClickListener"))
        assertTrue(adapter.contains("onEntryLongClick"))
        val instruction = repoText("app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInstructionUi.kt")
        assertTrue(instruction.contains("Button(ctx)"))
        assertTrue(instruction.contains("R.string.phrase_unlock"))
    }

    /**
     * 旧 PhraseWindow detach 在 Activity 流程运行中或仍有待恢复请求时不得 lockAll/cancelUnlock，
     * 避免取消解锁页 pending handle 或在解锁成功后立刻清掉会话；正常关闭面板仍会锁定。
     */
    @Test
    fun `panel detach skips lock while activity flow or restore pending`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        val start = source.indexOf("override fun onDetached()")
        assertTrue("onDetached missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("onDetached body missing", end > start)
        val body = source.substring(start, end)
        assertTrue(body.contains("PhraseUiController.isActivityFlowActive()"))
        assertTrue(body.contains("PhraseUiController.peekRestore()"))
        assertTrue(body.contains("dismissActiveDialog()"))
        assertTrue(body.contains("manager.cancelUnlock()"))
        assertTrue(body.contains("manager.lockAll()"))
        val guardIndex = body.indexOf("internalFlowActive")
        val lockIndex = body.indexOf("manager.cancelUnlock()")
        assertTrue("guard must appear before lock calls", guardIndex >= 0 && guardIndex < lockIndex)
    }

    /** 所有布局中的用户可见文本都引用字符串资源，不硬编码文案；并检查 Activity 源码引用的资源存在。 */
    @Test
    fun `layouts use string resources without hardcoded text`() {
        val layouts = listOf(
            "activity_phrase_edit.xml",
            "activity_phrase_search.xml",
            "activity_phrase_manage.xml",
            "activity_phrase_unlock.xml",
            "item_phrase_search_result.xml",
            "item_phrase_manage_group.xml",
            "item_phrase_manage_entry.xml",
        )
        val activityLayouts = listOf(
            "activity_phrase_edit.xml",
            "activity_phrase_search.xml",
            "activity_phrase_manage.xml",
            "activity_phrase_unlock.xml",
        )
        val hardcoded = Regex("android:(text|hint|contentDescription)=\"(?!@string/)[^\"]+\"")
        layouts.forEach { name ->
            val text = repoText("app/src/main/res/layout/$name")
            assertFalse("$name contains hardcoded user-visible text", hardcoded.containsMatchIn(text))
            if (name in activityLayouts) {
                assertTrue("$name must reference at least one string resource", text.contains("@string/"))
            }
        }
        // 列表项布局由适配器运行时设置文本（标题/摘要为运行时数据）；断言其包含真实可复用 id 控件。
        listOf(
            "item_phrase_search_result.xml",
            "item_phrase_manage_group.xml",
            "item_phrase_manage_entry.xml",
        ).forEach { name ->
            val text = repoText("app/src/main/res/layout/$name")
            assertTrue("$name must contain runtime-bound TextView ids", text.contains("@+id/"))
        }
    }

    /** 新增源码引用的 `phrase*` 字符串在 values 与 values-zh-rCN 中都存在。 */
    @Test
    fun `all new phrase string references exist in both locales`() {
        val sources = listOf(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseUnlockMessages.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseErrorMessages.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseEditActivity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseSearchActivity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseManageActivity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseUnlockActivity.kt",
        ) + listOf(
            "app/src/main/res/layout/activity_phrase_edit.xml",
            "app/src/main/res/layout/activity_phrase_search.xml",
            "app/src/main/res/layout/activity_phrase_manage.xml",
            "app/src/main/res/layout/activity_phrase_unlock.xml",
            "app/src/main/res/layout/item_phrase_search_result.xml",
            "app/src/main/res/layout/item_phrase_manage_group.xml",
            "app/src/main/res/layout/item_phrase_manage_entry.xml",
        )
        val keys = sources.flatMap { path ->
            val text = repoText(path)
            Regex("""R\.string\.([A-Za-z0-9_]+)""").findAll(text).map { it.groupValues[1] }.toList() +
                Regex("""@string/([A-Za-z0-9_]+)""").findAll(text).map { it.groupValues[1] }.toList()
        }.filter { it.startsWith("phrase") }.toSet()
        assertTrue("no phrase strings found in new sources", keys.isNotEmpty())
        val locales = listOf(
            "app/src/main/res/values/strings.xml",
            "app/src/main/res/values-zh-rCN/strings.xml",
        )
        locales.forEach { localePath ->
            val text = repoText(localePath)
            keys.forEach { key ->
                assertTrue("$key missing in $localePath", text.contains("name=\"$key\""))
            }
        }
    }
}
