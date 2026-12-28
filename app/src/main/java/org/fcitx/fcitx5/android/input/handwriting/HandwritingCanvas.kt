/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.annotation.ColorInt
import org.fcitx.fcitx5.android.common.handwriting.HandwritingInkPoint

/**
 * 手写画布自定义 View。
 *
 * 只负责触摸采集与实时笔迹绘制：不持有后端/Controller、不创建 Bitmap、不做截图；笔迹数据由
 * [Listener.strokes] 从 Controller/缓冲读取，单点数据源避免重复状态。触摸点包含
 * `MotionEvent.historical*` 历史点合并；移动中通过帧合并器限制 `postInvalidateOnAnimation`
 * 频率；仅在 `isShown` 且窗口可见（`onWindowVisibilityChanged`）时绘制；`ACTION_CANCEL`
 * 取消进行中的半截 stroke。颜色由外部注入当前主题笔迹色。
 *
 * @param context 上下文。
 * @param attrs 可选属性。
 * @param inkColor 当前主题的笔迹颜色。
 */
class HandwritingCanvas @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @ColorInt inkColor: Int = 0,
) : View(context, attrs) {

    /**
     * 画布事件与笔迹只读来源。
     *
     * 回调都在主线程同步调用；[strokes] 返回 Controller 当前可绘制的只读 stroke 列表。
     */
    interface Listener {
        /** 落笔开始一条 stroke。 */
        fun onStrokeStart(x: Float, y: Float, t: Long)

        /** 移动追加点（含历史触点）。 */
        fun onStrokeMove(x: Float, y: Float, t: Long)

        /** 抬手结束 stroke。 */
        fun onStrokeEnd()

        /** 手势被系统取消：丢弃进行中的 stroke，不触发识别。 */
        fun onStrokeCancel()

        /** 用户点击撤销。 */
        fun onUndo()

        /** 用户点击清空。 */
        fun onClear()

        /** 画布尺寸变化（像素）；供识别 WritingArea 使用。 */
        fun onCanvasSizeChanged(width: Int, height: Int)

        /** 当前可绘制 stroke（包含进行中的 stroke），由 Controller 缓冲提供。 */
        fun strokes(): List<List<HandwritingInkPoint>>
    }

    /** 事件与笔迹来源；由 HandwritingUi 绑定。 */
    var listener: Listener? = null

    /** 屏幕密度，用于笔宽换算。 */
    private val density: Float = context.resources.displayMetrics.density

    /** 复用的笔迹 Paint（圆头圆角，抗锯齿）。 */
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = inkColor
        strokeWidth = HandwritingCanvasMetrics.STROKE_WIDTH_DP * density
    }

    /** 单点笔迹（点）绘制用 Paint，复用。 */
    private val dotPaint = Paint(strokePaint).apply {
        style = Paint.Style.FILL
    }

    /** 复用 Path：每个 stroke 一个 Path。 */
    private val paths = ArrayList<Path>()

    /** 按 stroke 身份缓存已渲染点数与重置决策（淘汰最旧 stroke 时避免索引错位拼接）。 */
    private val pathCache = HandwritingPathCache()

    /** 帧合并器：限制 MOVE 期间重绘频率。 */
    private val frameCoalescer = HandwritingFrameCoalescer()

    /** 窗口可见性（由 onWindowVisibilityChanged 更新）。 */
    private var windowVisible: Boolean = false

    /** 当前活动指针 id。 */
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    /**
     * 设置主题笔迹颜色。
     *
     * @param color 当前主题的笔迹颜色。
     */
    fun setInkColor(@ColorInt color: Int) {
        if (strokePaint.color != color) {
            strokePaint.color = color
            dotPaint.color = color
            invalidateIfVisible()
        }
    }

    /**
     * 当前是否有笔迹。
     *
     * @return 存在非空 stroke 返回 true。
     */
    fun hasInk(): Boolean = listener?.strokes()?.any { it.isNotEmpty() } == true

    /**
     * 撤销最后一条笔迹（或进行中的 stroke）。
     *
     * @return 撤销前是否有笔迹。
     */
    fun undo(): Boolean {
        val hadInk = hasInk()
        listener?.onUndo()
        clearRenderedPaths()
        frameCoalescer.reset()
        invalidateIfVisible()
        return hadInk
    }

    /** 清空全部笔迹。 */
    fun clear() {
        listener?.onClear()
        clearRenderedPaths()
        frameCoalescer.reset()
        invalidateIfVisible()
    }

    /**
     * 外部数据源可能变化（提交/敏感/隐藏清理）时请求重绘，让 [onDraw] 重新同步 Path 缓存。
     *
     * 由 HandwritingUi 在检测到 Controller 笔迹变化时调用；不可见时保持安静。
     */
    fun invalidateInk() {
        frameCoalescer.reset()
        invalidateIfVisible()
    }

    /**
     * 只清空已渲染的 Path 缓存，不回调 Listener（窗口释放/隐藏时清理视图用）。
     */
    fun clearVisuals() {
        clearRenderedPaths()
        frameCoalescer.reset()
        invalidateIfVisible()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowVisible = windowVisibility == VISIBLE
    }

    override fun onDetachedFromWindow() {
        windowVisible = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        if (windowVisible) {
            invalidateIfVisible()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        listener?.onCanvasSizeChanged(w, h)
    }

    /** 是否允许绘制：必须已附着显示且窗口可见。 */
    private fun shouldDraw(): Boolean = isShown && windowVisible

    /** 仅在可见时请求下一帧重绘（postInvalidateOnAnimation 合并帧）。 */
    private fun invalidateIfVisible() {
        if (shouldDraw()) postInvalidateOnAnimation()
    }

    /** MOVE 期间按帧间隔合并重绘请求。 */
    private fun invalidateOnFrame(eventTimeMs: Long) {
        if (shouldDraw() && frameCoalescer.shouldInvalidate(eventTimeMs)) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!shouldDraw()) return
        val strokes = listener?.strokes() ?: emptyList()
        syncPaths(strokes)
        for (i in paths.indices) {
            val points = strokes[i]
            if (points.size == 1) {
                val point = points[0]
                canvas.drawCircle(point.x, point.y, strokePaint.strokeWidth / 2f, dotPaint)
            } else if (points.size > 1) {
                canvas.drawPath(paths[i], strokePaint)
            }
        }
    }

    /**
     * 增量同步 Path 缓存：按 stroke 身份判断是否重置对应 Path（数量减少时裁剪，点数增加时只追加新点）。
     *
     * @param strokes Controller 提供的只读 stroke 列表。
     */
    private fun syncPaths(strokes: List<List<HandwritingInkPoint>>) {
        while (paths.size > strokes.size) {
            paths.removeAt(paths.lastIndex)
        }
        while (paths.size < strokes.size) {
            paths.add(Path())
        }
        val tokens = strokes.map { it as Any }
        val pointCounts = IntArray(strokes.size) { strokes[it].size }
        val steps = pathCache.sync(tokens, pointCounts)
        for (i in strokes.indices) {
            val points = strokes[i]
            val path = paths[i]
            val step = steps[i]
            if (step.needsReset) path.reset()
            var rendered = step.alreadyRendered
            if (points.isNotEmpty() && rendered == 0) {
                path.moveTo(points[0].x, points[0].y)
                rendered = 1
            }
            while (rendered < points.size) {
                val point = points[rendered]
                path.lineTo(point.x, point.y)
                rendered += 1
            }
        }
    }

    /** 清空 Path 缓存（下次绘制按数据重建）。 */
    private fun clearRenderedPaths() {
        for (path in paths) path.reset()
        paths.clear()
        pathCache.clear()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                frameCoalescer.reset()
                listener?.onStrokeStart(event.x, event.y, event.eventTime)
                invalidateIfVisible()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                for (i in 0 until event.historySize) {
                    listener?.onStrokeMove(
                        event.getHistoricalX(index, i),
                        event.getHistoricalY(index, i),
                        event.getHistoricalEventTime(i),
                    )
                }
                listener?.onStrokeMove(event.getX(index), event.getY(index), event.eventTime)
                invalidateOnFrame(event.eventTime)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val pointerId = activePointerId
                if (pointerId != MotionEvent.INVALID_POINTER_ID) {
                    val index = event.findPointerIndex(pointerId)
                    if (index >= 0) {
                        listener?.onStrokeMove(event.getX(index), event.getY(index), event.eventTime)
                        listener?.onStrokeEnd()
                    } else {
                        listener?.onStrokeCancel()
                    }
                }
                finishGesture()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    listener?.onStrokeCancel()
                }
                finishGesture()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                if (event.getPointerId(pointerIndex) == activePointerId) {
                    // 主指针抬起：结束当前 stroke；后续 ACTION_UP（剩余手指）因 activePointerId 已失效
                    // 只做手势清理，不再误发 onStrokeCancel。
                    listener?.onStrokeMove(
                        event.getX(pointerIndex),
                        event.getY(pointerIndex),
                        event.eventTime,
                    )
                    listener?.onStrokeEnd()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    frameCoalescer.reset()
                    invalidateIfVisible()
                }
                return true
            }
            else -> return super.onTouchEvent(event)
        }
    }

    /** 手势结束后的公共清理：释放指针、允许父视图拦截、强制重绘最后一帧。 */
    private fun finishGesture() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        parent?.requestDisallowInterceptTouchEvent(false)
        frameCoalescer.reset()
        invalidateIfVisible()
    }
}
