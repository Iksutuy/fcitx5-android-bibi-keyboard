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
 * 常用语面板的单列列表适配器：条目 = 标题 + 内容摘要/展开全文，点击回调交给 `PhraseWindow`。
 *
 * 展示规则：
 * - 折叠态：普通分组单行预览；加密分组只显示前 2 个码点 + 省略号（≤2 码点全遮罩），并设置
 *   “加密内容已隐藏”无障碍说明；标题保持正常显示；
 * - 展开态：由 `PhraseWindow` 在明确长按且校验解锁会话后指定唯一 `expandedEntryId`，展示完整
 *   标题/内容，并在条目内提供编辑/删除/收起操作，保留原编辑/删除接线；
 * - 一次只展开一个条目；切换分组/锁定/清空时调用方传空列表与本类回收逻辑会清除展开态与明文。
 *
 * 使用同步的列表替换（`submitEntries`）而不是异步 Diff；清空时同步清除已绑定 ViewHolder 的
 * 文本与点击回调、移除并回收 RecyclerView 子视图、清空 recycled view pool，保证锁定/错误/
 * 切换分组时立即释放旧条目明文引用，不把已锁定的明文留在隐藏列表或回收池里。
 *
 * @param theme 当前主题，透传给 [PhraseEntryUi]。
 * @param onEntryClick 折叠条目点击回调；由 `PhraseWindow.onFill` 执行真实提交。
 * @param onEntryLongClick 条目长按回调；由 `PhraseWindow` 校验解锁后切换展开/收起。
 * @param onEntryEdit 展开态编辑按钮回调；由 `PhraseWindow` 拉起既有编辑页。
 * @param onEntryDelete 展开态删除按钮回调；由 `PhraseWindow` 走既有删除确认。
 * @param onEntryCollapse 展开态条目主体/收起按钮回调；仅收起当前条目。
 */
class PhraseAdapter(
    private val theme: Theme,
    private val onEntryClick: (PhraseEntry) -> Unit,
    private val onEntryLongClick: (PhraseEntry) -> Unit,
    private val onEntryEdit: (PhraseEntry) -> Unit,
    private val onEntryDelete: (PhraseEntry) -> Unit,
    private val onEntryCollapse: (PhraseEntry) -> Unit,
) : RecyclerView.Adapter<PhraseAdapter.ViewHolder>() {

    /** 当前展示的条目列表；替换时立即覆盖旧引用。 */
    private var entries: List<PhraseEntry> = emptyList()

    /** 当前列表是否属于加密分组（折叠态启用前缀遮罩）。 */
    private var secretContent: Boolean = false

    /** 当前唯一展开的条目 id；null 表示全部折叠。 */
    private var expandedEntryId: Long? = null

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
     * @param secretContent true 表示当前列表属于加密分组，折叠态启用前缀遮罩。
     * @param expandedEntryId 当前唯一展开的条目 id；默认 null（全部折叠）。
     */
    fun submitEntries(
        newEntries: List<PhraseEntry>,
        secretContent: Boolean = false,
        expandedEntryId: Long? = null,
    ) {
        entries = newEntries
        this.secretContent = secretContent
        this.expandedEntryId = expandedEntryId?.takeIf { id -> newEntries.any { it.id == id } }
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

    /** 创建固定宽度、包裹高度的条目视图，配合 [PhraseEntryUi] 的最小高度统一折叠态尺寸。 */
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val entryUi = PhraseEntryUi(parent.context, theme)
        entryUi.root.layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        return ViewHolder(entryUi)
    }

    /**
     * 绑定条目：折叠态使用单行预览/加密前缀遮罩，展开态使用完整内容并显示编辑/删除/收起操作。
     *
     * 点击折叠条目仍执行填充；点击展开条目主体仅收起，避免误触填充；长按用于切换展开状态。
     */
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = entries[position]
        val expanded = entry.id == expandedEntryId
        val summary = if (expanded) {
            PhraseContentPreview.expanded(entry.content)
        } else {
            PhraseContentPreview.collapsed(entry.content, secretContent)
        }
        holder.entryUi.bind(
            title = entry.title,
            summary = summary,
            expanded = expanded,
            encryptedContentHidden = secretContent && !expanded,
        )
        holder.entryUi.root.setOnClickListener {
            if (expanded) onEntryCollapse(entry) else onEntryClick(entry)
        }
        holder.entryUi.root.setOnLongClickListener {
            onEntryLongClick(entry)
            true
        }
        holder.entryUi.setActionListeners(
            onEdit = { onEntryEdit(entry) },
            onDelete = { onEntryDelete(entry) },
            onCollapse = { onEntryCollapse(entry) },
        )
    }

    /**
     * 条目视图持有者。
     *
     * @param entryUi 单条常用语视图。
     */
    class ViewHolder(val entryUi: PhraseEntryUi) : RecyclerView.ViewHolder(entryUi.root)
}
