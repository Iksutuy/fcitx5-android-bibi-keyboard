/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [PhraseAddOverlayInput] 的纯 JVM 测试。
 *
 * 验证服务端拦截桥的单一所有者语义、消费返回值、关闭期丢弃（不污染草稿）、释放与测试清理。
 */
class PhraseAddOverlayInputTest {

    /** 记录收到的输入事件。 */
    private class RecordingReceiver : PhraseAddOverlayInput.Receiver {
        val texts = mutableListOf<String>()
        var backspaces = 0
        var returns = 0

        override fun onCommitText(text: String) {
            texts.add(text)
        }

        override fun onBackspace() {
            backspaces += 1
        }

        override fun onReturn() {
            returns += 1
        }
    }

    @Before
    fun setUp() {
        PhraseAddOverlayInput.clearForTest()
    }

    @After
    fun tearDown() {
        PhraseAddOverlayInput.clearForTest()
    }

    /** 未注册时所有事件均返回 false，交由原服务路径处理。 */
    @Test
    fun `inactive bridge does not consume events`() {
        assertFalse(PhraseAddOverlayInput.isActive())
        assertFalse(PhraseAddOverlayInput.consumeCommitText("你好"))
        assertFalse(PhraseAddOverlayInput.consumeBackspace())
        assertFalse(PhraseAddOverlayInput.consumeReturn())
    }

    /** 注册后提交文本/退格/回车都返回 true 并精确转发一次。 */
    @Test
    fun `active bridge consumes and forwards events`() {
        val receiver = RecordingReceiver()
        PhraseAddOverlayInput.register(owner = this, receiver = receiver)
        assertTrue(PhraseAddOverlayInput.isActive())
        assertTrue(PhraseAddOverlayInput.consumeCommitText("你好😀"))
        assertTrue(PhraseAddOverlayInput.consumeBackspace())
        assertTrue(PhraseAddOverlayInput.consumeReturn())
        assertEquals(listOf("你好😀"), receiver.texts)
        assertEquals(1, receiver.backspaces)
        assertEquals(1, receiver.returns)
        assertFalse(PhraseAddOverlayInput.isClosing())
    }

    /** 非所有者注销不会清空当前接收器；所有者注销后恢复未激活。 */
    @Test
    fun `unregister requires matching owner`() {
        val receiver = RecordingReceiver()
        PhraseAddOverlayInput.register(owner = this, receiver = receiver)
        PhraseAddOverlayInput.unregister(Any())
        assertTrue(PhraseAddOverlayInput.isActive())
        PhraseAddOverlayInput.unregister(this)
        assertFalse(PhraseAddOverlayInput.isActive())
        assertFalse(PhraseAddOverlayInput.consumeCommitText("x"))
        assertTrue(receiver.texts.isEmpty())
    }

    /** 关闭期仍需消费事件但不再写入草稿（吞掉 Fcitx reset 可能补发的提交）。 */
    @Test
    fun `closing bridge consumes but discards events`() {
        val receiver = RecordingReceiver()
        PhraseAddOverlayInput.register(owner = this, receiver = receiver)
        PhraseAddOverlayInput.beginClosing()
        assertTrue(PhraseAddOverlayInput.isActive())
        assertTrue(PhraseAddOverlayInput.isClosing())
        assertTrue(PhraseAddOverlayInput.consumeCommitText("草稿"))
        assertTrue(PhraseAddOverlayInput.consumeBackspace())
        assertTrue(PhraseAddOverlayInput.consumeReturn())
        assertTrue(receiver.texts.isEmpty())
        assertEquals(0, receiver.backspaces)
        assertEquals(0, receiver.returns)
        // reset 完成前桥必须保持 active closing；只有显式注销后才停止消费。
        PhraseAddOverlayInput.unregister(this)
        assertFalse(PhraseAddOverlayInput.isActive())
        assertFalse(PhraseAddOverlayInput.isClosing())
        assertFalse(PhraseAddOverlayInput.consumeCommitText("迟到"))
    }

    /** 生命周期释放清空接收器并复位关闭标记；重新注册恢复正常转发。 */
    @Test
    fun `releaseActive clears state and allows re-register`() {
        val first = RecordingReceiver()
        PhraseAddOverlayInput.register(owner = this, receiver = first)
        PhraseAddOverlayInput.beginClosing()
        PhraseAddOverlayInput.releaseActive()
        assertFalse(PhraseAddOverlayInput.isActive())
        assertFalse(PhraseAddOverlayInput.isClosing())
        assertFalse(PhraseAddOverlayInput.consumeCommitText("x"))

        val second = RecordingReceiver()
        PhraseAddOverlayInput.register(owner = this, receiver = second)
        assertFalse(PhraseAddOverlayInput.isClosing())
        assertTrue(PhraseAddOverlayInput.consumeCommitText("重新打开"))
        assertEquals(listOf("重新打开"), second.texts)
    }
}
