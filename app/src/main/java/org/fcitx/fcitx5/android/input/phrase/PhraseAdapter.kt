/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.theme.Theme

/**
 * 常用语面板的单列列表适配器：条目 = 标题 + 内容摘要，点击回调交给 `PhraseWindow`。
 *
 * 使用同步的列表替换（`submitEntries`）而不是异步 Diff；清空时同步清除已绑定 ViewHolder 的
 * 文本与点击回调、移除并回收 RecyclerView 子视图、清空 recycled view pool，保证锁定/错误/
 * 切换分组时立即释放旧条目明文引用，不把已锁定的明文留在隐藏列表或回收池里。
 * 长按回调交给 `PhraseWindow` 弹出编辑/删除菜单（Task 4 接线）；清空/回收时同时解除点击与
 * 长按回调，避免旧条目继续响应。
 *
 * @param theme 当前主题，透传给 [PhraseEntryUi]。
 * @param onEntryClick 条目点击回调；由 `PhraseWindow.onFill` 执行真实提交。
 * @param onEntryLongClick 条目长按回调；由 `PhraseWindow` 弹出编辑/删除菜单。
 */
class PhraseAdapter(
    private val theme: Theme,
    private val onEntryClick: (PhraseEntry) -> Unit,
    private val onEntryLongClick: (PhraseEntry) -> Unit,
) : RecyclerView.Adapter<PhraseAdapter.ViewHolder>() {

    /** 当前展示的条目列表；替换时立即覆盖旧引用。 */
    private var entries: List<PhraseEntry> = emptyList()

    /** 当前绑定的 RecyclerView（由系统回调设置），用于清空时主动移除并回收子视图。 */
    private var attachedRecyclerView: RecyclerView? = null

    /** 记录绑定的 RecyclerView，供同步清空使用。 */
    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerView = recyclerView
    }

    /** 解绑时释放 RecyclerView 引用，避免适配器持有视图树。 */
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        if (attachedRecyclerView === recyclerView) {
            attachedRecyclerView = null
        }
    }

    /**
     * 同步替换全部条目并刷新列表。
     *
     * 传入空列表时：先同步清空已绑定 [ViewHolder] 的文本/点击回调，再让 RecyclerView 的
     * LayoutManager 移除并回收所有子视图、清空 recycled view pool，最后通知数据集变化。
     * 这样锁定/错误/切换分组时明文引用立即释放，不等待下一次布局或异步 Diff。
     *
     * @param newEntries 新的条目列表；传入空列表即立即清空界面与旧明文引用。
     */
    fun submitEntries(newEntries: List<PhraseEntry>) {
        entries = newEntries
        if (newEntries.isEmpty()) {
            clearBoundViews()
        }
        notifyDataSetChanged()
    }

    /** 同步清空当前已绑定条目的文本/点击回调，并移除回收 RecyclerView 子视图与视图池。 */
    private fun clearBoundViews() {
        val recyclerView = attachedRecyclerView ?: return
        for (index in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(index)
            (recyclerView.getChildViewHolder(child) as? ViewHolder)?.entryUi?.clear()
        }
        recyclerView.layoutManager?.removeAllViews()
        recyclerView.recycledViewPool.clear()
    }

    /** ViewHolder 进入回收池前再次清空文本与点击回调，避免复用前残留旧明文。 */
    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.entryUi.clear()
    }

    override fun getItemCount(): Int = entries.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(PhraseEntryUi(parent.context, theme))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = entries[position]
        holder.entryUi.setEntry(entry.title, summarizePhraseContent(entry.content))
        holder.entryUi.root.setOnClickListener {
            onEntryClick(entry)
        }
        holder.entryUi.root.setOnLongClickListener {
            onEntryLongClick(entry)
            true
        }
    }

    /**
     * 条目视图持有者。
     *
     * @param entryUi 单条常用语视图。
     */
    class ViewHolder(val entryUi: PhraseEntryUi) : RecyclerView.ViewHolder(entryUi.root)
}
