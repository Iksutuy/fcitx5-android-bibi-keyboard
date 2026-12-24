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
 * 使用同步的列表替换（`submitEntries`）而不是异步 Diff，保证锁定/错误/切换分组时
 * 立即释放旧条目引用并清空界面，不把已锁定的明文留在适配器里。不提供长按菜单：
 * 编辑/删除入口在 Task 4 接入，避免出现无响应菜单项。
 *
 * @param theme 当前主题，透传给 [PhraseEntryUi]。
 * @param onEntryClick 条目点击回调；由 `PhraseWindow.onFill` 执行真实提交。
 */
class PhraseAdapter(
    private val theme: Theme,
    private val onEntryClick: (PhraseEntry) -> Unit,
) : RecyclerView.Adapter<PhraseAdapter.ViewHolder>() {

    /** 当前展示的条目列表；替换时立即覆盖旧引用。 */
    private var entries: List<PhraseEntry> = emptyList()

    /**
     * 同步替换全部条目并刷新列表。
     *
     * @param newEntries 新的条目列表；传入空列表即立即清空界面与旧明文引用。
     */
    fun submitEntries(newEntries: List<PhraseEntry>) {
        entries = newEntries
        notifyDataSetChanged()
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
    }

    /**
     * 条目视图持有者。
     *
     * @param entryUi 单条常用语视图。
     */
    class ViewHolder(val entryUi: PhraseEntryUi) : RecyclerView.ViewHolder(entryUi.root)
}
