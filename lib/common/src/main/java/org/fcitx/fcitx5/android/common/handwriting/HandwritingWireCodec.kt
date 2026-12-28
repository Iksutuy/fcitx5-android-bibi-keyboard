/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.common.handwriting

/**
 * Flattened ink representation exchanged over the AIDL provider boundary.
 *
 * @property xs x coordinates of all points in stroke order
 * @property ys y coordinates of all points in stroke order
 * @property ts timestamps of all points in stroke order
 * @property strokeEnds strictly increasing exclusive end indices, last == xs.size
 */
class HandwritingInkWire(
    val xs: FloatArray,
    val ys: FloatArray,
    val ts: LongArray,
    val strokeEnds: IntArray,
)

/**
 * Encodes [HandwritingInk] to and from parallel arrays so the AIDL interface
 * avoids Parcelable boilerplate while still validating malformed input.
 */
object HandwritingWireCodec {
    /**
     * Flattens [ink] into parallel coordinate/timestamp arrays plus exclusive
     * stroke end indices.
     *
     * @param ink validated ink model
     * @return flattened wire representation
     */
    fun encode(ink: HandwritingInk): HandwritingInkWire {
        val pointCount = ink.pointCount
        val xs = FloatArray(pointCount)
        val ys = FloatArray(pointCount)
        val ts = LongArray(pointCount)
        val strokeEnds = IntArray(ink.strokes.size)
        var index = 0
        ink.strokes.forEachIndexed { strokeIndex, stroke ->
            for (point in stroke.points) {
                xs[index] = point.x
                ys[index] = point.y
                ts[index] = point.t
                index++
            }
            strokeEnds[strokeIndex] = index
        }
        return HandwritingInkWire(xs, ys, ts, strokeEnds)
    }

    /**
     * Rebuilds and validates [HandwritingInk] from AIDL arrays.
     *
     * @param xs x coordinates, non-null
     * @param ys y coordinates, same length as [xs]
     * @param ts timestamps, same length as [xs]
     * @param strokeEnds strictly increasing exclusive ends, last == xs.size
     * @param width writing area width
     * @param height writing area height
     * @return validated ink model
     * @throws IllegalArgumentException when arrays are null, lengths differ,
     *   stroke ends are invalid, or points/dimensions violate model invariants
     */
    fun decode(
        xs: FloatArray?,
        ys: FloatArray?,
        ts: LongArray?,
        strokeEnds: IntArray?,
        width: Float,
        height: Float,
    ): HandwritingInk {
        val xValues = requireNotNull(xs) { "xs must not be null" }
        val yValues = requireNotNull(ys) { "ys must not be null" }
        val tValues = requireNotNull(ts) { "ts must not be null" }
        val ends = requireNotNull(strokeEnds) { "strokeEnds must not be null" }
        require(xValues.size == yValues.size && xValues.size == tValues.size) {
            "Point arrays must have the same length"
        }
        require(ends.isNotEmpty()) { "At least one stroke is required" }
        require(ends.last() == xValues.size) { "Last stroke end must equal point count" }
        var start = 0
        val strokes = ArrayList<HandwritingStroke>(ends.size)
        for (end in ends) {
            require(end > start && end <= xValues.size) {
                "Stroke ends must be strictly increasing and within bounds"
            }
            val points = ArrayList<HandwritingInkPoint>(end - start)
            for (i in start until end) {
                points.add(HandwritingInkPoint(xValues[i], yValues[i], tValues[i]))
            }
            strokes.add(HandwritingStroke(points))
            start = end
        }
        return HandwritingInk(strokes, width, height)
    }
}
