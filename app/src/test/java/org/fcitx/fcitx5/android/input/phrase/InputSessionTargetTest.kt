/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 输入会话目标身份与 `PhraseTargetVerifier` 的纯 JVM 测试。
 *
 * 覆盖：`onStartInput` 递增 sessionId、字段/包名/连接变化、自身应用输入、返回宿主后按包名+字段
 * 匹配、同包同型双字段（fieldId=-1）碰撞、Web/WebView 字段、非密码字段、普通明文与 secret
 * 的不同自动填充策略，以及目标的 `toString` 不泄露 hint 原文。
 *
 * 局限：不验证 Android `EditorInfo` 在真实浏览器/WebView/多输入框应用中的实际取值；线上行为
 * 依赖真机验收与云端 CI。
 */
class InputSessionTargetTest {

    /** 构造 Password 字段 key。 */
    private fun passwordKey(
        fieldId: Int = 42,
        hint: String? = "password",
        imeOptions: Int = 0,
        web: Boolean = false,
    ): PhraseEditorKey {
        val variation = if (web) {
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        } else {
            InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        return PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_TEXT or variation,
            fieldId = fieldId,
            imeOptions = imeOptions,
            hintText = hint,
        )
    }

    /** 构造普通文本字段 key。 */
    private fun plainKey(fieldId: Int = 42, hint: String? = "note"): PhraseEditorKey =
        PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            fieldId = fieldId,
            imeOptions = 0,
            hintText = hint,
        )

    /** 构造目标快照。 */
    private fun newTarget(
        packageName: String = "com.example.app",
        editorKey: PhraseEditorKey = passwordKey(),
        connectionToken: Long = 7L,
        inputSessionId: Long = 1L,
        isOwnApp: Boolean = false,
    ): PhraseTarget = PhraseTarget(
        packageName = packageName,
        editorKey = editorKey,
        connectionToken = connectionToken,
        inputSessionId = inputSessionId,
        isOwnApp = isOwnApp,
    )

    /** 构造仅用于 verifier 的请求。 */
    private fun newRequest(
        target: PhraseTarget,
        kind: PhraseFillKind,
        nowMs: Long = 5_000L,
    ): PhraseFillRequest = PhraseFillRequest(
        handle = "handle-1",
        target = target,
        kind = kind,
        generation = 1L,
        issuedAtMs = nowMs,
        expiresAtMs = nowMs + PendingPhraseFill.DEFAULT_TTL_MS,
    )

    /** 每次 onStartInput 递增 sessionId。 */
    @Test
    fun `onStartInput increments session id`() {
        val tracker = InputSessionTracker()
        val first = tracker.onStartInput("com.example.app", passwordKey(), 7L, false)
        val second = tracker.onStartInput("com.example.app", passwordKey(), 7L, false)
        assertTrue(second.inputSessionId > first.inputSessionId)
        assertEquals(second, tracker.current())
    }

    /** 相同 EditorInfo/包名/连接时不产生新会话；字段或包名变化时递增 sessionId。 */
    @Test
    fun `editor info update only creates a new session on change`() {
        val tracker = InputSessionTracker()
        tracker.onStartInput("com.example.app", passwordKey(), 7L, false)
        assertNull(tracker.onEditorInfoUpdated("com.example.app", passwordKey(), 7L, false))

        val fieldChanged = requireNotNull(
            tracker.onEditorInfoUpdated("com.example.app", passwordKey(fieldId = 99), 7L, false)
        )
        assertEquals(99, fieldChanged.editorKey.fieldId)

        val packageChanged = requireNotNull(
            tracker.onEditorInfoUpdated("com.other.app", passwordKey(fieldId = 99), 7L, false)
        )
        assertEquals("com.other.app", packageChanged.packageName)
        assertTrue(packageChanged.inputSessionId > fieldChanged.inputSessionId)
    }

    /** 连接对象变化（新 token）递增 sessionId，并更新目标的 connectionToken。 */
    @Test
    fun `connection change creates a new session with new token`() {
        val tracker = InputSessionTracker()
        val first = tracker.onStartInput("com.example.app", passwordKey(), 7L, false)
        assertNull(tracker.onConnectionChanged(7L))
        val changed = requireNotNull(tracker.onConnectionChanged(8L))
        assertEquals(8L, changed.connectionToken)
        assertTrue(changed.inputSessionId > first.inputSessionId)
    }

    /** onFinishInput 清空当前目标；下次 onStartInput 继续递增 sessionId。 */
    @Test
    fun `finish input clears current and next start keeps increasing`() {
        val tracker = InputSessionTracker()
        val first = tracker.onStartInput("com.example.app", passwordKey(), 7L, false)
        tracker.onFinishInput()
        assertNull(tracker.current())
        val second = tracker.onStartInput("com.example.app", passwordKey(), 7L, false)
        assertTrue(second.inputSessionId > first.inputSessionId)
    }

    /** 自身应用输入被标记且不可填充；null 输入类型也不可填充。 */
    @Test
    fun `own app and null input type are not fillable`() {
        val tracker = InputSessionTracker()
        val own = tracker.onStartInput(
            "org.fcitx.fcitx5.android",
            passwordKey(),
            7L,
            isOwnApp = true,
        )
        assertTrue(own.isOwnApp)
        assertFalse(own.isFillable)

        val nullType = PhraseEditorKey.from(inputType = 0, fieldId = 42, imeOptions = 0, hintText = null)
        assertFalse(newTarget(editorKey = nullType).isFillable)
        assertFalse(newTarget(packageName = "").isFillable)
        assertFalse(newTarget(connectionToken = 0L).isStrong)
    }

    /** 返回宿主后（同包同字段、新连接、新 sessionId）普通明文可直接匹配，secret 需确认。 */
    @Test
    fun `return host matches by package and field but secret needs confirmation`() {
        val original = newTarget(connectionToken = 7L, inputSessionId = 1L)
        val returned = newTarget(connectionToken = 9L, inputSessionId = 2L)
        assertTrue(PhraseTargetVerifier.isSameHostField(original, returned))

        assertEquals(
            PhraseTargetVerdict.AUTO_FILL,
            PhraseTargetVerifier.verify(newRequest(original, PhraseFillKind.PLAIN), returned, 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.CONFIRMATION_REQUIRED,
            PhraseTargetVerifier.verify(newRequest(original, PhraseFillKind.SECRET), returned, 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.AUTO_FILL,
            PhraseTargetVerifier.verify(newRequest(original, PhraseFillKind.SECRET), original, 5_000L),
        )
    }

    /** 同包同型双字段（fieldId=-1）key 碰撞：secret 必须确认，普通明文仍按字段匹配。 */
    @Test
    fun `same package same type double fields with unknown field id collide`() {
        val first = passwordKey(fieldId = -1, hint = "password")
        val second = passwordKey(fieldId = -1, hint = "password")
        assertEquals(first, second)
        val target = newTarget(editorKey = first)

        assertEquals(
            PhraseTargetVerdict.CONFIRMATION_REQUIRED,
            PhraseTargetVerifier.verify(newRequest(target, PhraseFillKind.SECRET), newTarget(editorKey = second), 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.AUTO_FILL,
            PhraseTargetVerifier.verify(newRequest(target, PhraseFillKind.PLAIN), newTarget(editorKey = second), 5_000L),
        )
    }

    /** Web/WebView 密码字段即使 fieldId 稳定也不自动填充 secret。 */
    @Test
    fun `web password field requires confirmation for secret`() {
        val web = passwordKey(fieldId = 42, web = true)
        assertTrue(web.isPasswordOrSensitive)
        assertTrue(web.isWebField)
        assertFalse(web.isStrongField)
        val target = newTarget(editorKey = web)
        assertEquals(
            PhraseTargetVerdict.CONFIRMATION_REQUIRED,
            PhraseTargetVerifier.verify(newRequest(target, PhraseFillKind.SECRET), target, 5_000L),
        )
    }

    /** 非密码字段 / IME_FLAG_NO_PERSONALIZED_LEARNING 的判定。 */
    @Test
    fun `password and sensitive field detection`() {
        val password = passwordKey()
        assertTrue(password.isPasswordOrSensitive)
        assertTrue(password.isStrongField)

        val numberPassword = PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            fieldId = 42,
            imeOptions = 0,
            hintText = "pin",
        )
        assertTrue(numberPassword.isPasswordOrSensitive)

        val sensitive = PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            fieldId = 42,
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            hintText = null,
        )
        assertTrue(sensitive.isPasswordOrSensitive)
        assertTrue(sensitive.isStrongField)

        val plain = plainKey()
        assertFalse(plain.isPasswordOrSensitive)
        assertFalse(plain.isStrongField)
    }

    /** hintText 参与 editorInfoKey 指纹：hint 变化即视为不同字段。 */
    @Test
    fun `hint text is part of editor info key`() {
        assertNotEquals(passwordKey(hint = "password"), passwordKey(hint = "pin"))
        assertEquals(passwordKey(hint = "password"), passwordKey(hint = "password"))
        assertFalse(passwordKey(hint = "secret-hint").toString().contains("secret-hint"))
    }

    /** 包名/字段/连接/自身应用/过期/无连接等不匹配一律拒绝。 */
    @Test
    fun `mismatched or expired targets are rejected`() {
        val target = newTarget()
        val request = newRequest(target, PhraseFillKind.SECRET)
        assertEquals(
            PhraseTargetVerdict.REJECTED,
            PhraseTargetVerifier.verify(request, newTarget(packageName = "com.other.app"), 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.REJECTED,
            PhraseTargetVerifier.verify(request, newTarget(editorKey = passwordKey(fieldId = 99)), 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.REJECTED,
            PhraseTargetVerifier.verify(request, newTarget(isOwnApp = true), 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.REJECTED,
            PhraseTargetVerifier.verify(request, newTarget(connectionToken = 0L), 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.REJECTED,
            PhraseTargetVerifier.verify(request, null, 5_000L),
        )
        assertEquals(
            PhraseTargetVerdict.REJECTED,
            PhraseTargetVerifier.verify(
                request,
                target,
                5_000L + PendingPhraseFill.DEFAULT_TTL_MS,
            ),
        )
    }

    /** 目标 toString 不输出 hint 原文；strong/fillable 派生属性符合预期。 */
    @Test
    fun `strong target requires stable password field and external package`() {
        val strong = newTarget()
        assertTrue(strong.isStrong)
        assertTrue(strong.isFillable)

        assertFalse(newTarget(editorKey = passwordKey(fieldId = 0)).isStrong)
        assertFalse(newTarget(editorKey = passwordKey(fieldId = -1)).isStrong)
        assertFalse(newTarget(editorKey = plainKey()).isStrong)
        assertFalse(newTarget(connectionToken = 0L).isStrong)
        assertFalse(newTarget(isOwnApp = true).isStrong)
        assertFalse(newTarget(packageName = "").isStrong)
    }
}
