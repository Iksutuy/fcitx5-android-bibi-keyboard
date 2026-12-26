/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 物理键盘已消费 keyCode 跟踪的 JVM 测试（I5 key-up/长按边界）。
 *
 * 覆盖：首次 down 记录后 repeat down 与 key-up 都被消费；key-up 后释放 keyCode；
 * 未跟踪按键不消费；多个按键可同时跟踪；清理后不再跟踪。
 */
class PhraseInlineUnlockConsumedKeysTest {

    /** 首次 down 记录后，repeat down/up 均消费；up 后该 keyCode 不再被跟踪。 */
    @Test
    fun `consumed key is tracked through repeat and consumed on key up`() {
        val tracker = PhraseInlineUnlockConsumedKeys()
        assertFalse("untracked down must not be consumed", tracker.consumeIfTracked(66, isActionUp = false))
        assertFalse("untracked up must not be consumed", tracker.consumeIfTracked(66, isActionUp = true))

        tracker.recordDown(66) // Enter
        assertEquals(1, tracker.trackedCount())
        assertTrue("repeat down must be consumed", tracker.consumeIfTracked(66, isActionUp = false))
        assertEquals("repeat down must keep tracking", 1, tracker.trackedCount())
        assertTrue("repeat down again must be consumed", tracker.consumeIfTracked(66, isActionUp = false))
        assertTrue("key up must be consumed", tracker.consumeIfTracked(66, isActionUp = true))
        assertEquals("key up must release tracking", 0, tracker.trackedCount())
        assertFalse("later new down must not be consumed", tracker.consumeIfTracked(66, isActionUp = false))
    }

    /** 多个按键可同时跟踪，各自 key-up 独立释放；recordDown 幂等。 */
    @Test
    fun `multiple keys are tracked independently and recording is idempotent`() {
        val tracker = PhraseInlineUnlockConsumedKeys()
        tracker.recordDown(66)
        tracker.recordDown(66)
        tracker.recordDown(67)
        assertEquals(2, tracker.trackedCount())

        assertTrue(tracker.consumeIfTracked(67, isActionUp = true))
        assertEquals(1, tracker.trackedCount())
        assertTrue("other key still tracked", tracker.consumeIfTracked(66, isActionUp = false))
        assertFalse("released key no longer tracked", tracker.consumeIfTracked(67, isActionUp = false))
        assertTrue(tracker.consumeIfTracked(66, isActionUp = true))
        assertEquals(0, tracker.trackedCount())
    }

    /** clear 清空所有跟踪，模拟仅测试清理。 */
    @Test
    fun `clear drops all tracked keys`() {
        val tracker = PhraseInlineUnlockConsumedKeys()
        tracker.recordDown(66)
        tracker.recordDown(67)
        assertEquals(2, tracker.trackedCount())
        tracker.clear()
        assertEquals(0, tracker.trackedCount())
        assertFalse(tracker.consumeIfTracked(66, isActionUp = true))
    }
}
