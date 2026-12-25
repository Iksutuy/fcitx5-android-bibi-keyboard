/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 备用密码功能的静态接线/资源回归测试（纯 JVM，不引入 Robolectric）。
 *
 * 断言解锁页与管页真实接线密码面板/设置入口、密码输入为掩码且不保存状态、无 Intent 明文/
 * SharedPreferences/日志、Room v2 schema 与迁移 SQL 一致、所有新增文案在 values 与
 * values-zh-rCN 同时存在。局限：不验证运行时视图、Room 迁移执行、Keystore 或真机行为；
 * 这些由云端编译、Room instrumented 测试与真机验收覆盖。
 */
class PhrasePasswordWiringTest {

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

    /** 所有新增密码文案资源名；values 与 values-zh-rCN 都必须定义。 */
    private val passwordStringKeys = listOf(
        "phrase_unlock_choose_method",
        "phrase_unlock_primary",
        "phrase_password_fallback",
        "phrase_password_use",
        "phrase_password_set",
        "phrase_password_change",
        "phrase_password_remove",
        "phrase_password_unlock_title",
        "phrase_password_set_title",
        "phrase_password_unlock_hint",
        "phrase_password_set_hint",
        "phrase_password_requires_fingerprint",
        "phrase_password_hint",
        "phrase_password_confirm_hint",
        "phrase_password_mismatch",
        "phrase_password_empty",
        "phrase_password_set_and_unlock",
        "phrase_password_wrong",
        "phrase_password_wrong_attempts",
        "phrase_password_cooldown",
        "phrase_password_set_success",
        "phrase_password_change_success",
        "phrase_password_removed",
        "phrase_password_remove_confirm_title",
        "phrase_password_remove_confirm_message",
        "phrase_password_remove_confirm_action",
        "phrase_unlock_error_wrong_password",
        "phrase_unlock_error_password_too_short",
        "phrase_unlock_error_password_too_long",
        "phrase_unlock_error_password_contains_whitespace",
        "phrase_unlock_error_password_invalid_character",
        "phrase_unlock_error_password_cooldown",
        "phrase_unlock_error_password_not_configured",
    )

    /** 解锁页必须接线密码面板、状态读取、解锁/初始化调用与输入清理。 */
    @Test
    fun `unlock activity wires password panel state and cleanup`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseUnlockActivity.kt"
        )
        listOf(
            "usePasswordButton",
            "passwordPanel",
            "passwordInput",
            "passwordConfirmInput",
            "passwordSubmitButton",
            "passwordFallbackState",
            "unlockWithPassword",
            "initializeWithPassword",
            "passwordThrottleState",
            "PhrasePasswordPolicy.validate",
            "InputType.TYPE_TEXT_VARIATION_PASSWORD",
            "clearPasswordInputs",
            "password.fill('\\u0000')",
            "ACTION_SCREEN_OFF",
            "FLAG_SECURE",
            "beginActivityFlow",
            "endActivityFlow",
            "PhraseUiController",
            "override fun onPause",
            "vaultManager.lock(groupId)",
            "cancelPasswordJobs(lockGroup = !resultDelivered)",
            "!isActive",
        ).forEach { token ->
            assertTrue("PhraseUnlockActivity must contain `$token`", source.contains(token))
        }
        assertFalse(
            "unlock must not write password to SharedPreferences",
            source.contains("getSharedPreferences") || source.contains("PreferenceManager"),
        )
        assertFalse("unlock must not log password", Regex("Log\\.[dviwe]\\([^\\n]*password", RegexOption.IGNORE_CASE).containsMatchIn(source))
        assertFalse("unlock must not put password in Intent", Regex("putExtra\\([^\\n]*password", RegexOption.IGNORE_CASE).containsMatchIn(source))
        assertTrue("unlock must hide/clear password panel on leave", source.contains("hidePasswordPanel"))
        assertTrue("unlock must cancel password jobs", source.contains("cancelPasswordJobs"))
    }

    /** 管理页必须在已解锁时提供设置/修改/移除备用密码入口，并复用掩码输入与校验。 */
    @Test
    fun `manage activity wires password dialog and locked state guard`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseManageActivity.kt"
        )
        listOf(
            "passwordFallbackButton",
            "passwordFallbackState",
            "setPasswordFallback",
            "clearPasswordFallback",
            "PhrasePasswordPolicy.validate",
            "InputType.TYPE_TEXT_VARIATION_PASSWORD",
            "importantForAutofill",
            "DialogPhrasePasswordBinding",
            "passwordConfirmInput",
            "PhraseVaultError.NOT_UNLOCKED",
            "updatePasswordEntryVisibility",
            "passwordSaving",
            "passwordSaveJob",
            "passwordRemoveJob",
            "activePasswordDialog",
            "applySavingUi",
            "dialog.setCancelable(!saving)",
            "AlertDialog.BUTTON_NEGATIVE",
            "AlertDialog.BUTTON_NEUTRAL",
            "dialog.window?.setFlags",
            "override fun onPause",
            "override fun onStop",
            "override fun onDestroy",
            "passwordRemoveJob === thisJob",
            "if (passwordSaving) return@setOnClickListener",
            "if (passwordSaving) return@setOnEditorActionListener true",
        ).forEach { token ->
            assertTrue("PhraseManageActivity must contain `$token`", source.contains(token))
        }
        assertFalse("manage must not use SharedPreferences", source.contains("getSharedPreferences"))
        assertFalse("manage must not put password in Intent", Regex("putExtra\\([^\\n]*password", RegexOption.IGNORE_CASE).containsMatchIn(source))
    }

    /** 布局必须提供密码面板/输入框且为密码掩码；不得硬编码用户文案。 */
    @Test
    fun `layouts expose masked password inputs without hardcoded text`() {
        val unlockLayout = repoText("app/src/main/res/layout/activity_phrase_unlock.xml")
        listOf("use_password_button", "password_panel", "password_input", "password_confirm_input", "password_submit_button")
            .forEach { id -> assertTrue("unlock layout must contain @+id/$id", unlockLayout.contains("@+id/$id")) }
        assertTrue("password input must be masked", unlockLayout.contains("android:inputType=\"textPassword\""))
        assertTrue("password input must disable autofill", unlockLayout.contains("android:importantForAutofill=\"no\""))

        val manageLayout = repoText("app/src/main/res/layout/activity_phrase_manage.xml")
        assertTrue(manageLayout.contains("@+id/password_fallback_button"))

        val dialogLayout = repoText("app/src/main/res/layout/dialog_phrase_password.xml")
        assertTrue(dialogLayout.contains("android:inputType=\"textPassword\""))
        assertTrue(dialogLayout.contains("@+id/password_input"))
        assertTrue(dialogLayout.contains("@+id/password_confirm_input"))
        listOf(unlockLayout, manageLayout, dialogLayout).forEach { layout ->
            assertFalse(
                "layout must not hardcode user-visible text",
                Regex("android:text=\"(?!@string/)").containsMatchIn(layout),
            )
        }
    }

    /** 所有新增密码文案必须同时存在于默认与简体中文资源。 */
    @Test
    fun `password strings exist in values and values zh rCN`() {
        val en = repoText("app/src/main/res/values/strings.xml")
        val zh = repoText("app/src/main/res/values-zh-rCN/strings.xml")
        passwordStringKeys.forEach { key ->
            assertTrue("missing $key in values/strings.xml", en.contains("name=\"$key\""))
            assertTrue("missing $key in values-zh-rCN/strings.xml", zh.contains("name=\"$key\""))
        }
    }

    /** Room schema 2 与迁移 SQL 必须追加可空密码字段并保留 v1 数据表结构。 */
    @Test
    fun `schema v2 and migration add nullable password columns`() {
        val schemaV1 = repoText(
            "app/schemas/org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase/1.json"
        )
        val schemaV2 = repoText(
            "app/schemas/org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase/2.json"
        )
        assertTrue(schemaV1.contains("\"version\": 1"))
        assertTrue(schemaV2.contains("\"version\": 2"))
        // 不在此处断言 identityHash 字面量：真实 hash 由云端 KSP 生成 + git diff 门禁核验。
        assertTrue(schemaV2.contains("\"identityHash\""))
        val schemaV1Asset = repoText(
            "app/src/androidTest/assets/schemas/org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase/1.json"
        )
        assertEquals("androidTest v1 fixture must equal committed schema v1", schemaV1, schemaV1Asset)
        listOf("passwordWrappedDek", "passwordWrapNonce", "passwordSalt", "passwordIterations")
            .forEach { column -> assertTrue("schema v2 missing $column", schemaV2.contains("\"$column\"")) }
        // 新列必须可空（无 notNull 字段）；由字段片段逐项断言。
        Regex("\"fieldPath\": \"(passwordWrappedDek|passwordWrapNonce|passwordSalt|passwordIterations)\"[^}]*}").findAll(schemaV2)
            .forEach { match ->
                assertFalse("password column must be nullable: ${match.value}", match.value.contains("\"notNull\": true"))
            }

        val database = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/db/PhraseDatabase.kt"
        )
        assertTrue(database.contains("version = 2"))
        assertTrue(database.contains("MIGRATION_1_2"))
        assertTrue(database.contains(".addMigrations(MIGRATION_1_2)"))
        listOf("passwordWrappedDek", "passwordWrapNonce", "passwordSalt", "passwordIterations").forEach { column ->
            assertTrue("migration must add $column", database.contains("ADD COLUMN $column"))
        }
        val dao = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/db/PhraseDao.kt"
        )
        listOf("initializePasswordWrap", "updatePasswordWrap", "clearPasswordWrap").forEach { method ->
            assertTrue("DAO must expose $method", dao.contains(method))
        }
        val repository = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/PhraseRepository.kt"
        )
        listOf("initializePasswordWrap", "savePasswordWrap", "clearPasswordWrap", "readPasswordWrap")
            .forEach { method -> assertTrue("repository must contain $method", repository.contains(method)) }
        listOf("PASSWORD_WRAP_MIN_PAYLOAD_BYTES", "NONCE_SIZE_BYTES")
            .forEach { token -> assertTrue("repository must validate $token", repository.contains(token)) }

        val migrationTest = repoText(
            "app/src/androidTest/java/org/fcitx/fcitx5/android/data/phrase/PhraseDatabaseMigrationTest.kt"
        )
        listOf(
            "androidTest/assets",
            "schemas/org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase/1.json",
            "setupQueries",
            "createSql",
            "savePasswordWrap",
            "initializePasswordWrap",
            "clearPasswordWrap",
        ).forEach { token ->
            assertTrue("migration test must use real 1.json fixture / password write path: `$token`", migrationTest.contains(token))
        }
        assertFalse(
            "migration test must not hardcode the handwritten v1 identity hash",
            migrationTest.contains("bbfeda81dd343218f3c57e5785d7e0bc"),
        )

        val managerSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/data/phrase/crypto/PhraseVaultManager.kt"
        )
        assertTrue("manager must guard canceled password ops with ensureActive", managerSource.contains("ensureActive"))
        val ci = repoText(".github/workflows/ci.yml")
        listOf(
            "room-schemas",
            "Verify Room schema export is committed",
            "git status --porcelain -- app/schemas/",
            "compileDebugAndroidTestKotlin",
        )
            .forEach { token ->
                assertTrue("CI must upload/verify KSP-generated Room schema: `$token`", ci.contains(token))
            }
    }
}
