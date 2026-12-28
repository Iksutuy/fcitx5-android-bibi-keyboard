/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.input.phrase.PhraseEditorKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手写隐私策略的纯 JVM 测试。
 *
 * 覆盖密码/可见密码/数字 PIN、旧 flags（Password/Sensitive）与 OTP 已知限制；验证
 * `CapabilityFlags` 与 `PhraseEditorKey` 对数字 PIN 使用同一来源，不依赖 EditorInfo 运行时。
 */
class HandwritingPrivacyPolicyTest {

    private fun key(inputType: Int, imeOptions: Int = 0, fieldId: Int = 1): PhraseEditorKey =
        PhraseEditorKey.from(
            inputType = inputType,
            fieldId = fieldId,
            imeOptions = imeOptions,
            hintText = null,
        )

    private fun flags(vararg flags: CapabilityFlag): CapabilityFlags = CapabilityFlags(*flags)

    @Test
    fun `password variations are sensitive`() {
        val password = key(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val webPassword = key(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        val visiblePassword = key(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val numberPassword = key(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        assertTrue(HandwritingPrivacyPolicy.isSensitive(password, CapabilityFlags.DefaultFlags))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(webPassword, CapabilityFlags.DefaultFlags))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(visiblePassword, CapabilityFlags.DefaultFlags))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(numberPassword, CapabilityFlags.DefaultFlags))
    }

    @Test
    fun `number PIN detection shares one source with capability flags`() {
        val inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        assertTrue(CapabilityFlags.isPasswordInputType(inputType))
        assertTrue(key(inputType).isPasswordField)
        assertFalse(CapabilityFlags.isPasswordInputType(InputType.TYPE_CLASS_NUMBER))
        assertFalse(key(InputType.TYPE_CLASS_NUMBER).isPasswordField)
        val visible = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        assertTrue(CapabilityFlags.isPasswordInputType(visible))
        assertTrue(key(visible).isPasswordField)
        assertFalse(CapabilityFlags.isPasswordInputType(InputType.TYPE_CLASS_TEXT))
    }

    @Test
    fun `old password or sensitive capability flags are sensitive`() {
        val plain = key(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL)
        assertFalse(HandwritingPrivacyPolicy.isSensitive(plain, CapabilityFlags.DefaultFlags))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(plain, flags(CapabilityFlag.Password)))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(plain, flags(CapabilityFlag.Sensitive)))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(plain, flags(CapabilityFlag.Password, CapabilityFlag.Sensitive)))
    }

    @Test
    fun `app marked sensitive field is rejected`() {
        val marked = key(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
        )
        assertTrue(marked.isSensitiveFlag)
        assertTrue(HandwritingPrivacyPolicy.isSensitive(marked, CapabilityFlags.DefaultFlags))
    }

    @Test
    fun `null editor info fails closed`() {
        assertTrue(HandwritingPrivacyPolicy.isSensitive(null as PhraseEditorKey?, CapabilityFlags.DefaultFlags))
    }

    @Test
    fun `TYPE_NULL and zero input type fail closed`() {
        val nullInfo = EditorInfo().apply { inputType = InputType.TYPE_NULL }
        assertTrue(HandwritingPrivacyPolicy.isSensitive(nullInfo, CapabilityFlags.DefaultFlags))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(key(InputType.TYPE_NULL), CapabilityFlags.DefaultFlags))
        assertTrue(HandwritingPrivacyPolicy.isSensitive(key(0), CapabilityFlags.DefaultFlags))
    }

    @Test
    fun `otp number field without password variation or flags is not covered`() {
        // 已知限制：纯数字 OTP 字段通常只上报 TYPE_CLASS_NUMBER，没有密码变体或敏感标记，
        // 系统层面无法与普通数字输入区分；此测试锁定当前行为并提示设备验收范围。
        val otpLike = key(InputType.TYPE_CLASS_NUMBER)
        assertFalse(HandwritingPrivacyPolicy.isSensitive(otpLike, CapabilityFlags.DefaultFlags))
        // 若应用主动标记 IME_FLAG_NO_PERSONALIZED_LEARNING，则会被拒绝。
        val markedOtp = key(
            InputType.TYPE_CLASS_NUMBER,
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
        )
        assertTrue(HandwritingPrivacyPolicy.isSensitive(markedOtp, CapabilityFlags.DefaultFlags))
    }

    @Test
    fun `commit guard requires token match fresh connection and no overlay`() {
        assertTrue(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = 7L,
                currentSessionToken = 7L,
                sensitive = false,
                inputConnectionAvailable = true,
                phraseOverlayActive = false,
                text = "你好",
            )
        )
        assertFalse(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = 7L,
                currentSessionToken = 8L,
                sensitive = false,
                inputConnectionAvailable = true,
                phraseOverlayActive = false,
                text = "你好",
            )
        )
        assertFalse(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = null,
                currentSessionToken = 7L,
                sensitive = false,
                inputConnectionAvailable = true,
                phraseOverlayActive = false,
                text = "你好",
            )
        )
        assertFalse(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = 7L,
                currentSessionToken = null,
                sensitive = false,
                inputConnectionAvailable = true,
                phraseOverlayActive = false,
                text = "你好",
            )
        )
        assertFalse(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = 7L,
                currentSessionToken = 7L,
                sensitive = true,
                inputConnectionAvailable = true,
                phraseOverlayActive = false,
                text = "你好",
            )
        )
        assertFalse(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = 7L,
                currentSessionToken = 7L,
                sensitive = false,
                inputConnectionAvailable = false,
                phraseOverlayActive = false,
                text = "你好",
            )
        )
        assertFalse(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = 7L,
                currentSessionToken = 7L,
                sensitive = false,
                inputConnectionAvailable = true,
                phraseOverlayActive = true,
                text = "你好",
            )
        )
        assertFalse(
            HandwritingCommitPolicy.canCommit(
                expectedSessionToken = 7L,
                currentSessionToken = 7L,
                sensitive = false,
                inputConnectionAvailable = true,
                phraseOverlayActive = false,
                text = "   ",
            )
        )
    }

    @Test
    fun `capability flags helper classifies visible password consistently`() {
        // 旧 CapabilityFlags 对可见密码只置 Sensitive；隐私策略两者都算敏感，结果一致。
        assertTrue(
            HandwritingPrivacyPolicy.isSensitive(
                key(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
                flags(CapabilityFlag.Sensitive),
            ),
        )
    }
}
