/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * `PendingPhraseFill` 纯 JVM 行为测试（不依赖 Android 运行时，不触发真实 InputConnection）。
 *
 * 覆盖：普通明文直接消费、secret 强目标自动消费与弱目标必须显式确认、目标/字段/自身应用/
 * 连接不匹配拒绝、一次性、重复 offer 替换、30 秒过期、clear、迟到 handle 不清除新请求、
 * 并发替换，以及请求/目标的 `toString` 不泄露 handle 或 hint 原文。
 *
 * 局限：本测试只验证进程内状态机与纯身份判定；真实输入连接身份、焦点恢复与 Activity 返回
 * 时序仍需云端编译与真机/仪器测试验证。
 */
class PendingPhraseFillTest {

    /** 可控单调时钟（毫秒），用于 TTL 测试。 */
    private class FakeClock(var nowMs: Long = 1_000L) {
        /** 推进时钟。 */
        fun advance(deltaMs: Long) {
            nowMs += deltaMs
        }
    }

    /** 默认密码字段 key：外部应用的 Password 字段，fieldId 稳定。 */
    private fun passwordKey(
        fieldId: Int = 42,
        hint: String? = "password",
        imeOptions: Int = 0,
    ): PhraseEditorKey = PhraseEditorKey.from(
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        fieldId = fieldId,
        imeOptions = imeOptions,
        hintText = hint,
    )

    /** 普通文本字段 key。 */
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

    /** 构造待测对象。 */
    private fun newPending(clock: FakeClock): PendingPhraseFill = PendingPhraseFill(clock = { clock.nowMs })

    /** 普通明文在目标匹配时可直接消费一次。 */
    @Test
    fun `plain fill is consumed once for matching target`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget(editorKey = plainKey())
        val request = requireNotNull(pending.offer(target, PhraseFillKind.PLAIN))

        val result = pending.takeForCommit(
            handle = request.handle,
            currentTarget = target,
            confirmed = false,
            nowMs = clock.nowMs,
        )
        assertTrue(result is PhraseFillTakeResult.Accepted)
        assertNull("one-shot request must be cleared after accept", pending.peek())
        assertTrue(
            "second take must fail",
            pending.takeForCommit(request.handle, target, nowMs = clock.nowMs) is PhraseFillTakeResult.Rejected
        )
    }

    /** secret 在强目标（同一 InputConnection、稳定 fieldId、Password 字段、非本应用）时可直接消费。 */
    @Test
    fun `secret fill auto-commits only for strong target`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget()
        val request = pending.offer(target, PhraseFillKind.SECRET)!!
        val result = pending.takeForCommit(request.handle, target, nowMs = clock.nowMs)
        assertTrue(result is PhraseFillTakeResult.Accepted)
    }

    /** 非密码字段上的 secret 不允许自动提交，必须显式确认。 */
    @Test
    fun `secret on non-password field requires confirmation`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget(editorKey = plainKey())
        val request = pending.offer(target, PhraseFillKind.SECRET)!!
        val result = pending.takeForCommit(request.handle, target, nowMs = clock.nowMs)
        assertEquals(PhraseFillTakeResult.ConfirmationRequired, result)
        assertNotNull("confirmation-required request must stay pending", pending.peek())
    }

    /** fieldId 未知（-1/0）的同型字段不能证明同一字段，secret 必须显式确认。 */
    @Test
    fun `secret with unstable field id requires confirmation`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget(editorKey = passwordKey(fieldId = -1))
        val request = pending.offer(target, PhraseFillKind.SECRET)!!
        assertEquals(
            PhraseFillTakeResult.ConfirmationRequired,
            pending.takeForCommit(request.handle, target, nowMs = clock.nowMs),
        )
    }

    /** Web/WebView 密码字段（web 变体）即使 fieldId 稳定也不自动填充。 */
    @Test
    fun `secret on web password field requires confirmation`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val webKey = PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            fieldId = 42,
            imeOptions = 0,
            hintText = "password",
        )
        val target = newTarget(editorKey = webKey)
        val request = pending.offer(target, PhraseFillKind.SECRET)!!
        assertEquals(
            PhraseFillTakeResult.ConfirmationRequired,
            pending.takeForCommit(request.handle, target, nowMs = clock.nowMs),
        )
    }

    /** IME_FLAG_NO_PERSONALIZED_LEARNING 标记的敏感字段且非 web 时可视为 Password/Sensitive 强字段。 */
    @Test
    fun `sensitive flag makes non-web field strong when other conditions hold`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val sensitiveKey = PhraseEditorKey.from(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            fieldId = 42,
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            hintText = "secret",
        )
        val target = newTarget(editorKey = sensitiveKey)
        val request = pending.offer(target, PhraseFillKind.SECRET)!!
        assertTrue(
            pending.takeForCommit(request.handle, target, nowMs = clock.nowMs) is PhraseFillTakeResult.Accepted
        )
    }

    /** Activity 返回后 InputConnection 身份改变（同包同字段）时 secret 必须显式确认。 */
    @Test
    fun `secret after activity return with new connection requires confirmation`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val original = newTarget(connectionToken = 7L, inputSessionId = 1L)
        val returned = newTarget(connectionToken = 9L, inputSessionId = 2L)
        val request = pending.offer(original, PhraseFillKind.SECRET)!!

        assertEquals(
            PhraseFillTakeResult.ConfirmationRequired,
            pending.takeForCommit(request.handle, returned, nowMs = clock.nowMs),
        )
        assertTrue(
            "explicit confirmation may fill after return when package/field still match",
            pending.takeForCommit(request.handle, returned, confirmed = true, nowMs = clock.nowMs) is PhraseFillTakeResult.Accepted,
        )
    }

    /** 普通明文在 Activity 返回后连接身份改变但包名与字段指纹匹配时可直接消费。 */
    @Test
    fun `plain after activity return matches by package and field`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val original = newTarget(editorKey = plainKey(), connectionToken = 7L, inputSessionId = 1L)
        val returned = newTarget(editorKey = plainKey(), connectionToken = 9L, inputSessionId = 2L)
        val request = pending.offer(original, PhraseFillKind.PLAIN)!!
        assertTrue(
            pending.takeForCommit(request.handle, returned, nowMs = clock.nowMs) is PhraseFillTakeResult.Accepted
        )
    }

    /** 目标应用/字段变化时拒绝并清空 pending。 */
    @Test
    fun `target mismatch rejects and clears pending`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget()
        val request = pending.offer(target, PhraseFillKind.SECRET)!!

        val otherField = newTarget(editorKey = passwordKey(fieldId = 99))
        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(request.handle, otherField, confirmed = true, nowMs = clock.nowMs),
        )
        assertNull(pending.peek())

        val request2 = pending.offer(target, PhraseFillKind.PLAIN)!!
        val otherPackage = newTarget(packageName = "com.other.app")
        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(request2.handle, otherPackage, nowMs = clock.nowMs),
        )
        assertNull(pending.peek())
    }

    /** 本应用自己的输入框/无输入连接/空包名均不能消费 pending。 */
    @Test
    fun `own app and missing connection are rejected`() {
        val clock = FakeClock()
        val pending = newPending(clock)

        val ownTarget = newTarget(isOwnApp = true)
        assertNull("offering into own app must be rejected", pending.offer(ownTarget, PhraseFillKind.PLAIN))
        assertNull(pending.peek())

        val target = newTarget()
        val request = pending.offer(target, PhraseFillKind.PLAIN)!!
        val noConnection = newTarget(connectionToken = 0L)
        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(request.handle, noConnection, nowMs = clock.nowMs),
        )
        assertNull(pending.peek())
    }

    /** 空包名或 null 输入类型的目标不可登记。 */
    @Test
    fun `invalid targets are not offered`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        assertNull(pending.offer(newTarget(packageName = ""), PhraseFillKind.PLAIN))
        val nullTypeKey = PhraseEditorKey.from(inputType = 0, fieldId = 42, imeOptions = 0, hintText = null)
        assertNull(pending.offer(newTarget(editorKey = nullTypeKey), PhraseFillKind.PLAIN))
        assertNull(pending.peek())
    }

    /** 30 秒 TTL：29.999s 仍有效，30s 整过期并清空。 */
    @Test
    fun `pending expires after thirty seconds`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget()

        val before = pending.offer(target, PhraseFillKind.PLAIN)!!
        clock.advance(PendingPhraseFill.DEFAULT_TTL_MS - 1L)
        assertTrue(
            pending.takeForCommit(before.handle, target, nowMs = clock.nowMs) is PhraseFillTakeResult.Accepted
        )

        val expired = pending.offer(target, PhraseFillKind.PLAIN)!!
        clock.advance(PendingPhraseFill.DEFAULT_TTL_MS)
        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(expired.handle, target, nowMs = clock.nowMs),
        )
        assertNull(pending.peek())
    }

    /** 时钟回拨时按 fail-closed 处理，不把过期请求当作有效。 */
    @Test
    fun `clock rollback fails closed`() {
        val clock = FakeClock(nowMs = 10_000L)
        val pending = newPending(clock)
        val target = newTarget()
        val request = pending.offer(target, PhraseFillKind.PLAIN)!!
        clock.advance(-1_000L)
        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(request.handle, target, nowMs = clock.nowMs),
        )
        assertNull(pending.peek())
    }

    /** 重复 offer 替换旧请求：旧 handle 不能消费，也不能清掉新请求。 */
    @Test
    fun `duplicate offer invalidates old handle without clearing new pending`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget()
        val first = pending.offer(target, PhraseFillKind.SECRET)!!
        val second = pending.offer(target, PhraseFillKind.SECRET)!!
        assertTrue(first.handle != second.handle)

        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(first.handle, target, confirmed = true, nowMs = clock.nowMs),
        )
        assertNotNull("stale handle must not clear the newer pending request", pending.peek())

        assertTrue(
            pending.takeForCommit(second.handle, target, nowMs = clock.nowMs) is PhraseFillTakeResult.Accepted
        )
    }

    /** clear 后旧 handle 失效。 */
    @Test
    fun `clear invalidates pending`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget()
        val request = pending.offer(target, PhraseFillKind.PLAIN)!!
        assertTrue(pending.clear())
        assertNull(pending.peek())
        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(request.handle, target, nowMs = clock.nowMs),
        )
    }

    /** 输入会话变化时：匹配目标保留（含待确认 secret），不匹配则清空。 */
    @Test
    fun `input session change keeps matching target and clears mismatched target`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget()
        val request = pending.offer(target, PhraseFillKind.SECRET)!!
        val returned = newTarget(connectionToken = 9L, inputSessionId = 2L)
        assertFalse("matching package/field survives session change for confirmation", pending.onInputSessionChanged(returned))
        assertNotNull(pending.peek())

        pending.onInputSessionChanged(newTarget(editorKey = passwordKey(fieldId = 99)))
        assertNull(pending.peek())
        assertEquals(
            PhraseFillTakeResult.Rejected,
            pending.takeForCommit(request.handle, returned, nowMs = clock.nowMs),
        )
    }

    /** 多线程重复 offer 后，只有最后一次请求可被消费。 */
    @Test
    fun `concurrent offers leave exactly one consumable request`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val target = newTarget()
        val threads = 8
        val perThread = 8
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads * perThread)
        val handles = Collections.synchronizedList(mutableListOf<String>())
        try {
            repeat(threads) {
                pool.execute {
                    try {
                        start.await()
                        repeat(perThread) {
                            pending.offer(target, PhraseFillKind.SECRET)?.let { handles += it.handle }
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue("concurrent offers timed out", done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(threads * perThread, handles.size)

        var accepted = 0
        handles.forEach { handle ->
            if (pending.takeForCommit(handle, target, nowMs = clock.nowMs) is PhraseFillTakeResult.Accepted) {
                accepted += 1
            }
        }
        assertEquals("exactly one request must be consumable", 1, accepted)
        assertNull(pending.peek())
    }

    /** 请求与目标的 toString 不包含 handle 或 hint 原文，避免日志泄露。 */
    @Test
    fun `toString redacts handle and hint text`() {
        val clock = FakeClock()
        val pending = newPending(clock)
        val hint = "my-secret-hint"
        val target = newTarget(editorKey = passwordKey(hint = hint))
        val request = pending.offer(target, PhraseFillKind.SECRET)!!
        assertFalse(request.toString().contains(request.handle))
        assertFalse(target.toString().contains(hint))
        assertFalse(target.editorKey.toString().contains(hint))
        assertTrue(request.toString().contains("PhraseFillRequest"))
    }
}
