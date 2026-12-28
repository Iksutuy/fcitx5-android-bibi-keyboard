/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 画布/笔迹实现的静态接线回归测试（纯 JVM，不验证运行时绘制/触控）。
 *
 * 检查：Canvas 为主题笔迹色、复用 Path/Paint、合并历史触点、用 `postInvalidateOnAnimation`
 * 与帧合并、仅 `isShown`/`onWindowVisibilityChanged` 可见时绘制、无 Bitmap/截图、无日志、
 * 处理 `ACTION_CANCEL` 并暴露 `undo`/`clear`/`hasInk`、使用 HandwritingPathCache 按身份同步
 * Path、可被 render 的 invalidateInk 触发重绘、多指抬起不误取消；笔迹缓冲不接收 language。
 *
 * 局限：本文件是静态源码扫描；Path 缓存与渲染变化检测行为由 HandwritingPathCacheTest /
 * HandwritingInkRenderDetectorTest 覆盖；真机触控、笔迹延迟、分辨率/旋转适配需云端 CI 与设备验收。
 */
class HandwritingCanvasWiringTest {

    private fun repoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("Cannot locate $relativePath from ${System.getProperty("user.dir")}")
    }

    private fun canvasSource(): String = repoFile(
        "app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingCanvas.kt",
    ).readText()

    private fun bufferSource(): String = repoFile(
        "app/src/main/java/org/fcitx/fcitx5/android/input/handwriting/HandwritingInkBuffer.kt",
    ).readText()

    @Test
    fun `canvas draws themed ink with reused paint and path and no bitmap`() {
        val source = canvasSource()
        assertTrue(source.contains("strokePaint"))
        assertTrue(source.contains("Paint(Paint.ANTI_ALIAS_FLAG)"))
        assertTrue(source.contains("Path()"))
        assertTrue(source.contains("setInkColor"))
        assertTrue(source.contains("inkColor"))
        assertFalse("Canvas must not import Bitmap", source.contains("import android.graphics.Bitmap"))
        assertFalse("Canvas must not create Bitmap", source.contains("createBitmap"))
        assertFalse("Canvas must not draw Bitmap", source.contains("drawBitmap"))
        assertFalse("Canvas must not log ink", source.contains("Timber."))
        assertFalse("Canvas must not log ink", source.contains("Log."))
    }

    @Test
    fun `canvas coalesces frames and only draws when shown and window visible`() {
        val source = canvasSource()
        assertTrue(source.contains("postInvalidateOnAnimation()"))
        assertTrue(source.contains("HandwritingFrameCoalescer"))
        assertTrue(source.contains("isShown"))
        assertTrue(source.contains("override fun onWindowVisibilityChanged"))
        assertTrue(source.contains("shouldDraw()"))
        assertTrue(source.contains("getHistoricalX"))
        assertTrue(source.contains("getHistoricalY"))
        assertTrue(source.contains("getHistoricalEventTime"))
        assertTrue(source.contains("HandwritingPathCache"))
        assertTrue(source.contains("invalidateInk()"))
        assertTrue(source.contains("pointerId != MotionEvent.INVALID_POINTER_ID"))
        assertTrue(source.contains("ACTION_POINTER_UP"))
    }

    @Test
    fun `canvas handles action cancel discard and exposes undo clear hasInk`() {
        val source = canvasSource()
        assertTrue(source.contains("MotionEvent.ACTION_CANCEL"))
        assertTrue(source.contains("onStrokeCancel()"))
        assertTrue(source.contains("fun undo()"))
        assertTrue(source.contains("fun clear()"))
        assertTrue(source.contains("fun hasInk()"))
        assertTrue(source.contains("listener?.strokes()"))
    }

    @Test
    fun `ink buffer snapshot has no language and enforces explicit limits`() {
        val source = bufferSource()
        assertTrue(source.contains("fun snapshot(): HandwritingInk?"))
        assertFalse(source.contains("language: HandwritingLanguage"))
        assertFalse(source.contains("language: String"))
        assertTrue(source.contains("maxPointsPerStroke"))
        assertTrue(source.contains("maxTotalPoints"))
        assertTrue(source.contains("maxStrokes"))
        assertTrue(source.contains("cancelStroke"))
        assertTrue(source.contains("removeFirst()"))
        assertTrue(source.contains("updateCanvasSize"))
        assertFalse("Buffer must not log ink", source.contains("Timber."))
        assertFalse("Buffer must not persist ink", source.contains("SharedPreferences"))
    }

    @Test
    fun `canvas and buffer files have SPDX headers`() {
        assertTrue(canvasSource().contains("SPDX-License-Identifier"))
        assertTrue(bufferSource().contains("SPDX-License-Identifier"))
    }
}
