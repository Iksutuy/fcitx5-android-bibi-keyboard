/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * 常用语面板条目垂直间距装饰：为每个条目底部预留固定间距，避免相邻卡片背景/圆角互相
 * 覆盖，并确保折叠/展开状态下间距一致。
 *
 * 通过 `getItemOffsets` 把间距计入条目边界，而不是在条目内部加 margin，RecyclerView 会为
 * 间距保留布局空间，不会裁剪卡片底部；与 `clipToPadding=false` 配合时列表首尾留白正常。
 *
 * @param spacingPx 条目底部间距（像素，必须 >= 0）。
 */
class PhraseItemSpacingDecoration(private val spacingPx: Int) : RecyclerView.ItemDecoration() {

    init {
        require(spacingPx >= 0) { "spacingPx must be non-negative" }
    }

    /**
     * 为每个条目底部增加 [spacingPx] 的偏移；左右与顶部不额外偏移（列表已有 padding）。
     *
     * @param outRect 条目偏移输出矩形。
     * @param view 目标条目视图。
     * @param parent 所属 RecyclerView。
     * @param state 当前布局状态。
     */
    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        super.getItemOffsets(outRect, view, parent, state)
        outRect.set(0, 0, 0, spacingPx)
    }
}
