/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure JVM tests for the AIDL protocol metadata and wire codec.
 */
class HandwritingProtocolTest {

    private fun ink() = HandwritingInk(
        strokes = listOf(
            HandwritingStroke(
                listOf(
                    HandwritingInkPoint(1f, 2f, 0L),
                    HandwritingInkPoint(3f, 4f, 10L),
                )
            ),
            HandwritingStroke(
                listOf(
                    HandwritingInkPoint(5f, 6f, 20L),
                )
            ),
        ),
        width = 200f,
        height = 80f,
    )

    private inline fun assertRejects(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        fail("Expected IllegalArgumentException")
    }

    @Test
    fun `protocol constants are re-exported from aidl`() {
        assertEquals(IHandwritingRecognitionProvider.PROTOCOL_VERSION, HandwritingProtocol.PROTOCOL_VERSION)
        assertEquals(2, HandwritingProtocol.PROTOCOL_VERSION)
        assertEquals(IHandwritingRecognitionProvider.PROVIDER_ID, HandwritingProtocol.PROVIDER_ID)
        assertEquals("handwriting-mlkit", HandwritingProtocol.PROVIDER_ID)
        assertEquals(
            IHandwritingRecognitionProvider.SERVICE_ACTION_SUFFIX,
            HandwritingProtocol.SERVICE_ACTION_SUFFIX
        )
        assertEquals(".plugin.HANDWRITING", HandwritingProtocol.SERVICE_ACTION_SUFFIX)
    }

    @Test
    fun `service action and permission follow the main application id`() {
        assertEquals(
            "org.fcitx.fcitx5.android.plugin.HANDWRITING",
            HandwritingProtocol.serviceAction("org.fcitx.fcitx5.android")
        )
        assertEquals(
            "org.fcitx.fcitx5.android.debug.plugin.HANDWRITING",
            HandwritingProtocol.serviceAction("org.fcitx.fcitx5.android.debug")
        )
        assertEquals(
            "org.fcitx.fcitx5.android.permission.PLUGIN",
            HandwritingProtocol.pluginPermission("org.fcitx.fcitx5.android")
        )
        assertEquals(
            "org.fcitx.fcitx5.android.debug.permission.PLUGIN",
            HandwritingProtocol.pluginPermission("org.fcitx.fcitx5.android.debug")
        )
        assertEquals(
            "org.fcitx.fcitx5.android.plugin.handwriting_mlkit",
            HandwritingProtocol.pluginPackage("org.fcitx.fcitx5.android")
        )
        assertEquals(
            "org.fcitx.fcitx5.android.plugin.handwriting_mlkit.debug",
            HandwritingProtocol.pluginPackage("org.fcitx.fcitx5.android.debug")
        )
        assertTrue(
            "org.fcitx.fcitx5.android.plugin.handwriting_mlkit".startsWith(
                HandwritingProtocol.PLUGIN_PACKAGE_PREFIX
            )
        )
        assertTrue(
            "org.fcitx.fcitx5.android.plugin.handwriting_mlkit.debug".startsWith(
                HandwritingProtocol.PLUGIN_PACKAGE_PREFIX
            )
        )
    }

    @Test
    fun `wire codec flattens strokes and exclusive stroke ends`() {
        val wire = HandwritingWireCodec.encode(ink())
        assertArrayEquals(floatArrayOf(1f, 3f, 5f), wire.xs, 0f)
        assertArrayEquals(floatArrayOf(2f, 4f, 6f), wire.ys, 0f)
        assertArrayEquals(longArrayOf(0L, 10L, 20L), wire.ts)
        assertArrayEquals(intArrayOf(2, 3), wire.strokeEnds)
    }

    @Test
    fun `wire codec round trips validated ink`() {
        val original = ink()
        val wire = HandwritingWireCodec.encode(original)
        val decoded = HandwritingWireCodec.decode(
            wire.xs,
            wire.ys,
            wire.ts,
            wire.strokeEnds,
            original.width,
            original.height,
        )
        assertEquals(original, decoded)
        assertEquals(3, decoded.pointCount)
    }

    @Test
    fun `wire codec rejects malformed arrays`() {
        assertRejects {
            HandwritingWireCodec.decode(null, floatArrayOf(1f), longArrayOf(0L), intArrayOf(1), 10f, 10f)
        }
        assertRejects {
            HandwritingWireCodec.decode(floatArrayOf(1f), null, longArrayOf(0L), intArrayOf(1), 10f, 10f)
        }
        assertRejects {
            HandwritingWireCodec.decode(floatArrayOf(1f), floatArrayOf(1f), null, intArrayOf(1), 10f, 10f)
        }
        assertRejects {
            HandwritingWireCodec.decode(floatArrayOf(1f), floatArrayOf(1f), longArrayOf(0L), null, 10f, 10f)
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f, 2f),
                floatArrayOf(1f),
                longArrayOf(0L, 1L),
                intArrayOf(2),
                10f,
                10f,
            )
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f),
                floatArrayOf(1f),
                longArrayOf(0L, 1L),
                intArrayOf(1),
                10f,
                10f,
            )
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f),
                floatArrayOf(1f),
                longArrayOf(0L),
                intArrayOf(),
                10f,
                10f,
            )
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f, 2f),
                floatArrayOf(1f, 2f),
                longArrayOf(0L, 1L),
                intArrayOf(1),
                10f,
                10f,
            )
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f, 2f),
                floatArrayOf(1f, 2f),
                longArrayOf(0L, 1L),
                intArrayOf(2, 2),
                10f,
                10f,
            )
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f, 2f),
                floatArrayOf(1f, 2f),
                longArrayOf(0L, 1L),
                intArrayOf(0, 2),
                10f,
                10f,
            )
        }
    }

    @Test
    fun `wire codec rejects invalid points and writing area from aidl`() {
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(Float.NaN),
                floatArrayOf(1f),
                longArrayOf(0L),
                intArrayOf(1),
                10f,
                10f,
            )
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f),
                floatArrayOf(1f),
                longArrayOf(-1L),
                intArrayOf(1),
                10f,
                10f,
            )
        }
        assertRejects {
            HandwritingWireCodec.decode(
                floatArrayOf(1f),
                floatArrayOf(1f),
                longArrayOf(0L),
                intArrayOf(1),
                0f,
                10f,
            )
        }
    }
}
