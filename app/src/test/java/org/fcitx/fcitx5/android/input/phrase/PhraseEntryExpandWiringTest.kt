/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 常用语面板条目单行/展开/间距/加密预览的静态接线测试（纯 JVM，不引入 Robolectric）。
 *
 * 覆盖：折叠态单行 `maxLines=1`/`ellipsize=END` 与固定最小高度、长按切换唯一展开条目、
 * 点击折叠条目仍填充而展开态点击仅收起、展开态编辑/删除/收起操作不丢失原编辑/删除接线、
 * 切换分组/锁定/清空时重置展开并清空明文、列表 ItemDecoration 间距、普通/加密预览在面板与
 * 管理/搜索页的接线，以及加密折叠态“内容已隐藏”无障碍说明。
 *
 * 局限：不验证实际像素高度、RecyclerView 布局/回收时序、长按手势或展开后滚动表现；依赖云端
 * CI 与真机验收。
 */
class PhraseEntryExpandWiringTest {

    /** 从测试工作目录向上查找仓库根目录下的文件。 */
    private fun repoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("Cannot locate $relativePath from ${System.getProperty("user.dir")}")
    }

    /** 读取仓库内 UTF-8 文本文件。 */
    private fun repoText(relativePath: String): String = repoFile(relativePath).readText(Charsets.UTF_8)

    /** 取源码中某个函数/方法的范围。 */
    private fun methodBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("$signature body missing", end > start)
        return source.substring(start, end)
    }

    /** 条目视图：折叠单行省略 + 最小高度固定；展开态可显示全文并带操作行。 */
    @Test
    fun `entry ui collapses to one line and supports expanded full content`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseEntryUi.kt"
        )
        assertTrue(source.contains("COLLAPSED_MAX_LINES = 1"))
        assertTrue(source.contains("COLLAPSED_MIN_HEIGHT_DP = 56"))
        assertTrue(source.contains("ACTION_MIN_HEIGHT_DP = 48"))
        assertTrue(source.contains("minimumHeight = ctx.dp(ACTION_MIN_HEIGHT_DP)"))
        assertTrue(source.contains("minimumHeight = ctx.dp(COLLAPSED_MIN_HEIGHT_DP)"))
        assertTrue(source.contains("titleView.minLines = COLLAPSED_MAX_LINES"))
        assertTrue(source.contains("minLines = COLLAPSED_MAX_LINES"))
        assertTrue(source.contains("titleView.maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_MAX_LINES"))
        assertTrue(source.contains("summaryView.maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_MAX_LINES"))
        assertTrue(source.contains("summaryView.ellipsize = if (expanded) null else TextUtils.TruncateAt.END"))
        // I3：折叠态显式写入 LayoutParams.height（基准 56dp 按 fontScale 放大），展开态恢复 WRAP_CONTENT。
        assertTrue(source.contains("private fun collapsedHeightPx(): Int"))
        assertTrue(source.contains("cfg.fontScale") || source.contains("configuration.fontScale"))
        assertTrue(source.contains("params.height = if (expanded) ViewGroup.LayoutParams.WRAP_CONTENT else collapsedHeight"))
        assertTrue(source.contains("root.layoutParams = params"))
        assertTrue(source.contains("R.string.phrase_collapse"))
        assertTrue(source.contains("R.string.phrase_encrypted_content_hidden"))
        assertTrue(source.contains("contentDescription"))
        assertTrue(source.contains("actionRow.visibility = if (expanded) View.VISIBLE else View.GONE"))
        val clearBody = methodBody(source, "fun clear()")
        assertTrue(clearBody.contains("summaryView.contentDescription = null"))
        assertTrue(clearBody.contains("actionRow.visibility = View.GONE"))
        assertTrue(clearBody.contains("editButton.setOnClickListener(null)"))
        assertTrue(clearBody.contains("deleteButton.setOnClickListener(null)"))
        assertTrue(clearBody.contains("collapseButton.setOnClickListener(null)"))
    }

    /** 适配器：折叠点击填充、展开点击收起、长按展开；编辑/删除/收起回调全部接线。 */
    @Test
    fun `adapter wires expanded actions and keeps fill click`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseAdapter.kt"
        )
        assertTrue(source.contains("onEntryEdit: (PhraseEntry) -> Unit"))
        assertTrue(source.contains("onEntryDelete: (PhraseEntry) -> Unit"))
        assertTrue(source.contains("onEntryCollapse: (PhraseEntry) -> Unit"))
        assertTrue(source.contains("if (expanded) onEntryCollapse(entry) else onEntryClick(entry)"))
        assertTrue(source.contains("onEntryLongClick(entry)"))
        assertTrue(source.contains("setActionListeners("))
        assertTrue(source.contains("PhraseContentPreview.collapsed(entry.content, secretContent)"))
        assertTrue(source.contains("PhraseContentPreview.expanded(entry.content)"))
        assertTrue(source.contains("secretContent: Boolean = false"))
        assertTrue(source.contains("expandedEntryId: Long? = null"))
        assertTrue(source.contains("RecyclerView.LayoutParams("))
        assertTrue(source.contains("ViewGroup.LayoutParams.MATCH_PARENT"))
        assertTrue(source.contains("ViewGroup.LayoutParams.WRAP_CONTENT"))
    }

    /** 面板：长按切换唯一展开，展开/收起/编辑/删除保留原逻辑，切换分组/锁定/清空时重置。 */
    @Test
    fun `panel toggles single expanded entry and resets on lock or group change`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        assertTrue(source.contains("private var expandedEntryId: Long? = null"))
        assertTrue(source.contains("onEntryEdit = { entry -> onEntryEditRequested(entry) }"))
        assertTrue(source.contains("onEntryDelete = { entry -> onEntryDeleteRequested(entry) }"))
        assertTrue(source.contains("onEntryCollapse = { entry -> collapseEntry(entry) }"))
        val longPress = methodBody(source, "private fun onEntryLongPress(entry: PhraseEntry)")
        assertTrue(longPress.contains("val group = groups.firstOrNull { it.id == entry.groupId }"))
        assertTrue(longPress.contains("manager.isUnlocked(group.id)"))
        assertTrue(longPress.contains("manager.touch(group.id)"))
        assertTrue(longPress.contains("expandedEntryId = if (expandedEntryId == entry.id) null else entry.id"))
        assertTrue(longPress.contains("render()"))
        val collapse = methodBody(source, "private fun collapseEntry(entry: PhraseEntry)")
        assertTrue(collapse.contains("expandedEntryId = null"))
        val edit = methodBody(source, "private fun onEntryEditRequested(entry: PhraseEntry)")
        assertTrue(edit.contains("collapseEntry(entry)"))
        assertTrue(edit.contains("launchEditEntry(entry)"))
        val delete = methodBody(source, "private fun onEntryDeleteRequested(entry: PhraseEntry)")
        assertTrue(delete.contains("collapseEntry(entry)"))
        assertTrue(delete.contains("confirmDeleteEntry(entry, group)"))
        // 切换分组/非内容态/内联解锁时重置展开；空列表清空适配器。
        assertTrue(source.contains("selectedGroupId = snapshot.selectedGroup?.id\n            expandedEntryId = null"))
        assertTrue(source.contains("expandedEntryId = null\n                adapter.submitEntries(emptyList())"))
        assertTrue(source.contains("expandedEntryId = null\n            adapter.submitEntries(emptyList())"))
        assertTrue(source.contains("adapter.submitEntries(\n                state.entries,\n                secretContent = encrypted,\n                expandedEntryId = expandedEntryId,"))
        assertEqualsContains(source, "private fun loadSelectedGroup()", "expandedEntryId = null")
        assertEqualsContains(source, "override fun onDetached()", "expandedEntryId = null")
    }

    /** 辅助：断言某方法体内包含指定片段。 */
    private fun assertEqualsContains(source: String, signature: String, expected: String) {
        assertTrue("$signature must contain $expected", methodBody(source, signature).contains(expected))
    }

    /** C1：展开加密条目全文期间为 IME 窗口设置 FLAG_SECURE；收起/切换/锁定/detach 重算清除。 */
    @Test
    fun `expanded encrypted entry protects ime window with flag secure`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        assertTrue(source.contains("private fun updatePhraseWindowSecurity("))
        assertTrue(source.contains("private fun isEncryptedEntryExpanded()"))
        assertTrue(source.contains("inlineUnlockActive || isEncryptedEntryExpanded()"))
        assertTrue(source.contains("FLAG_SECURE"))
        assertTrue(source.contains("window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(source.contains("window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(source.contains("group.encrypted && loadedGroupId == group.id && entries.any { it.id == expanded }"))
        val render = methodBody(source, "private fun render()")
        assertTrue(render.contains("if (inlineState != PhraseInlineUnlockState.Idle) {"))
        assertTrue(render.contains("updatePhraseWindowSecurity(inlineUnlockActive = true)"))
        assertTrue(render.contains("updatePhraseWindowSecurity()"))
        val abandon = methodBody(source, "private fun abandonInlineUnlock(lockGroup: Boolean)")
        assertTrue(abandon.contains("updatePhraseWindowSecurity()"))
        assertTrue(
            methodBody(source, "override fun onDetached()")
                .contains("updatePhraseWindowSecurity(inlineUnlockActive = false)")
        )
        assertTrue(
            methodBody(source, "private fun releaseFromInputViewLifecycle()")
                .contains("updatePhraseWindowSecurity(inlineUnlockActive = false)")
        )
        assertTrue(
            methodBody(source, "private fun onSessionLocked(reason: PhraseLockReason, vaultWasLocked: Boolean)")
                .contains("updatePhraseWindowSecurity(inlineUnlockActive = false)")
        )
    }

    /** 列表 ItemDecoration 间距与布局/管理/搜索的单行预览接线。 */
    @Test
    fun `list spacing and management search previews are wired`() {
        val ui = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseUi.kt"
        )
        assertTrue(ui.contains("addItemDecoration(PhraseItemSpacingDecoration("))
        val decoration = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseItemSpacingDecoration.kt"
        )
        assertTrue(decoration.contains("class PhraseItemSpacingDecoration"))
        assertTrue(decoration.contains("outRect.set(0, 0, 0, spacingPx)"))
        assertTrue(decoration.contains("RecyclerView.ItemDecoration"))
        assertTrue(decoration.contains("require(spacingPx >= 0)"))
        assertTrue(decoration.contains("outRect.bottom") || decoration.contains("outRect.set(0, 0, 0, spacingPx)"))
        val manage = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseManageActivity.kt"
        )
        assertTrue(manage.contains("PhraseContentPreview.collapsed(entry.content, secretContent)"))
        assertTrue(manage.contains("entryAdapter.replace(loaded, secretContent = group.encrypted)"))
        assertTrue(manage.contains("summaryView.contentDescription = if (secretContent)"))
        val search = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseSearchActivity.kt"
        )
        assertTrue(search.contains("PhraseContentPreview.collapsed(entry.content, encrypted = false)"))
        assertTrue(search.contains("PhraseContentPreview.collapsed(entry.content, encrypted = true)"))
        assertTrue(search.contains("encryptedContentHidden = false"))
        assertTrue(search.contains("encryptedContentHidden = true"))
        assertTrue(search.contains("summaryView.contentDescription = if (item.encryptedContentHidden)"))
        listOf(
            "app/src/main/res/layout/item_phrase_manage_entry.xml",
            "app/src/main/res/layout/item_phrase_search_result.xml",
        ).forEach { path ->
            val layout = repoText(path)
            assertTrue("$path summary must be single line", layout.contains("android:maxLines=\"1\""))
            assertTrue("$path summary must ellipsize", layout.contains("android:ellipsize=\"end\""))
        }
        val stringsEn = repoText("app/src/main/res/values/strings.xml")
        val stringsZh = repoText("app/src/main/res/values-zh-rCN/strings.xml")
        listOf("phrase_collapse", "phrase_encrypted_content_hidden").forEach { key ->
            assertTrue("$key missing in English", stringsEn.contains("name=\"$key\""))
            assertTrue("$key missing in Chinese", stringsZh.contains("name=\"$key\""))
        }
    }
}
