/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HandwritingPathCache] 纯 JVM 行为测试。
 *
 * 覆盖：稳定身份追加只追加新点；索引上的 stroke 身份变化（MAX_STROKES 淘汰最旧）必须 reset；
 * 同身份点数回退 reset；裁剪尾部；clear 重置缓存。防止 Canvas 旧 Path 与新索引错位拼接。
 */
class HandwritingPathCacheTest {

    @Test
    fun `initial strokes request reset and then append only new points`() {
        val cache = HandwritingPathCache()
        val strokeA = Any()
        val first = cache.sync(listOf(strokeA), intArrayOf(2))
        assertEquals(1, first.size)
        assertTrue(first[0].needsReset)
        assertEquals(0, first[0].alreadyRendered)
        assertEquals(2, first[0].pointCount)

        val appended = cache.sync(listOf(strokeA), intArrayOf(3))
        assertFalse(appended[0].needsReset)
        assertEquals(2, appended[0].alreadyRendered)
        assertEquals(3, appended[0].pointCount)
    }

    @Test
    fun `dropping oldest stroke resets shifted indexes by identity`() {
        val cache = HandwritingPathCache()
        val strokeA = Any()
        val strokeB = Any()
        cache.sync(listOf(strokeA, strokeB), intArrayOf(2, 2))

        val strokeC = Any()
        val shifted = cache.sync(listOf(strokeB, strokeC), intArrayOf(2, 1))
        assertEquals(2, shifted.size)
        assertTrue("index 0 changed from A to B, must reset", shifted[0].needsReset)
        assertEquals(0, shifted[0].alreadyRendered)
        assertTrue("index 1 changed from B to C, must reset", shifted[1].needsReset)
        assertEquals(0, shifted[1].alreadyRendered)
        assertEquals(2, cache.size)
    }

    @Test
    fun `removing trailing strokes trims cache and keeps stable prefixes`() {
        val cache = HandwritingPathCache()
        val strokeA = Any()
        val strokeB = Any()
        val strokeC = Any()
        cache.sync(listOf(strokeA, strokeB, strokeC), intArrayOf(1, 2, 3))

        val trimmed = cache.sync(listOf(strokeA, strokeB), intArrayOf(1, 2))
        assertEquals(2, trimmed.size)
        assertFalse(trimmed[0].needsReset)
        assertFalse(trimmed[1].needsReset)
        assertEquals(2, cache.size)

        val single = cache.sync(listOf(strokeA), intArrayOf(1))
        assertEquals(1, single.size)
        assertFalse(single[0].needsReset)
        assertEquals(1, cache.size)
    }

    @Test
    fun `same identity with fewer points resets`() {
        val cache = HandwritingPathCache()
        val strokeA = Any()
        cache.sync(listOf(strokeA), intArrayOf(4))
        val shrunk = cache.sync(listOf(strokeA), intArrayOf(2))
        assertTrue(shrunk[0].needsReset)
        assertEquals(0, shrunk[0].alreadyRendered)
        assertEquals(2, shrunk[0].pointCount)
    }

    @Test
    fun `clear empties cache so next identical token resets`() {
        val cache = HandwritingPathCache()
        val strokeA = Any()
        cache.sync(listOf(strokeA), intArrayOf(2))
        cache.clear()
        assertEquals(0, cache.size)
        val afterClear = cache.sync(listOf(strokeA), intArrayOf(2))
        assertTrue(afterClear[0].needsReset)
        assertEquals(0, afterClear[0].alreadyRendered)

        val empty = cache.sync(emptyList(), intArrayOf())
        assertTrue(empty.isEmpty())
        assertEquals(0, cache.size)
    }
}
