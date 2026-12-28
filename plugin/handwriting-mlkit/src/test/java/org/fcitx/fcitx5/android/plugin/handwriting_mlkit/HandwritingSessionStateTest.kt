/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.plugin.handwriting_mlkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for provider session isolation and late-callback suppression.
 */
class HandwritingSessionStateTest {

    @Test
    fun `normal request delivery is accepted once`() {
        val tracker = HandwritingRequestTracker()
        tracker.start(1L)

        assertTrue(tracker.takeRecognitionDelivery(1L))
        assertFalse(tracker.takeRecognitionDelivery(1L))
    }

    @Test
    fun `cancel suppresses the late recognition callback`() {
        val tracker = HandwritingRequestTracker()
        tracker.start(2L)
        tracker.cancel(2L)

        assertFalse(tracker.takeRecognitionDelivery(2L))
        assertFalse(tracker.takeRecognitionDelivery(2L))
    }

    @Test
    fun `cancel unknown request does not affect later requests`() {
        val tracker = HandwritingRequestTracker()
        tracker.cancel(9L)
        tracker.start(10L)

        assertTrue(tracker.takeRecognitionDelivery(10L))
    }

    @Test
    fun `close suppresses recognition and model callbacks`() {
        val tracker = HandwritingRequestTracker()
        tracker.start(3L)
        tracker.close()

        assertFalse(tracker.takeRecognitionDelivery(3L))
        assertFalse(tracker.acceptModelCallback())
    }

    @Test
    fun `start after close is not delivered`() {
        val tracker = HandwritingRequestTracker()
        tracker.close()
        tracker.start(4L)

        assertFalse(tracker.takeRecognitionDelivery(4L))
    }

    @Test
    fun `registry isolates sessions by token and rejects blank tokens`() {
        val disposed = mutableListOf<String>()
        val registry = HandwritingSessionRegistry<String>(
            create = { token -> "session:$token" },
            dispose = { session -> disposed.add(session) },
        )

        assertNull(registry.getOrCreate(""))
        assertNull(registry.getOrCreate("   "))
        assertNull(registry.get(""))
        assertNull(registry.get("missing"))

        val first = registry.getOrCreate("client-a")
        val second = registry.getOrCreate("client-b")
        assertSame(first, registry.getOrCreate("client-a"))
        assertTrue(first != second)
        assertEquals("session:client-a", first)
        assertEquals("session:client-b", second)

        registry.closeSession("client-a")
        assertEquals(listOf("session:client-a"), disposed)
        assertNull(registry.get("client-a"))
        assertSame(second, registry.get("client-b"))

        registry.closeAll()
        assertEquals(listOf("session:client-a", "session:client-b"), disposed)
        assertNull(registry.get("client-b"))

        val recreated = registry.getOrCreate("client-a")
        assertEquals("session:client-a", recreated)
        registry.closeAll()
        assertEquals(
            listOf("session:client-a", "session:client-b", "session:client-a"),
            disposed,
        )
    }
}
