/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 新增常用语底部浮窗的静态接线与配色映射测试（纯 JVM，不引入 Robolectric）。
 *
 * 覆盖：`PhraseActivityContract` 布尔 dialog extra 的默认值/解析/构造、`PhraseWindow` 仅新增入口
 * 传 `dialogMode = true` 而编辑入口为 false、`PhraseEditActivity` 在 `super.onCreate` 前切换浮窗
 * 主题并配置底部/铺满宽/包裹高/键盘可见窗口参数与自动聚焦 IME、保留 FLAG_SECURE/解锁/草稿/
 * 保存后恢复流程、`Theme.PhraseAddDialog` 透明浮动主题、布局可滚动与 [PhraseDialogStyle] 配色
 * 读取当前键盘 Theme。
 *
 * 局限：不验证运行时窗口位置、真实 IME 弹出/中文输入、主题切换瞬间与各 ROM 的 adjustResize
 * 差异；这些由云端 CI 编译/单元测试与真机验收覆盖。
 */
class PhraseAddDialogWiringTest {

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

    /** 取源码中某个方法/函数从签名到首个顶层结束花括号的范围。 */
    private fun methodBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature missing", start >= 0)
        val end = source.indexOf("\n    }", start)
        assertTrue("$signature body missing", end > start)
        return source.substring(start, end)
    }

    /** 契约只增加布尔 dialog extra，默认 false，editIntent 显式携带且不携带明文。 */
    @Test
    fun `contract exposes boolean dialog mode with safe default`() {
        val contract = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseActivityContract.kt"
        )
        assertTrue(contract.contains("EXTRA_DIALOG_MODE"))
        assertTrue(contract.contains("parseDialogMode(intent: Intent): Boolean"))
        assertTrue(contract.contains("getBooleanExtra(EXTRA_DIALOG_MODE, false)"))
        assertTrue(contract.contains("dialogMode: Boolean = false"))
        assertTrue(contract.contains("putExtra(EXTRA_DIALOG_MODE, dialogMode)"))
        assertFalse(contract.contains("EXTRA_TITLE"))
        assertFalse(contract.contains("EXTRA_CONTENT"))
    }

    /** 面板新增入口传 dialogMode=true；编辑入口显式 false，保持整页编辑。 */
    @Test
    fun `panel passes dialog mode only for add entry`() {
        val window = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        val addBody = methodBody(window, "private fun launchEdit()")
        assertTrue(addBody.contains("entryId = null"))
        assertTrue(addBody.contains("dialogMode = true"))
        val editBody = methodBody(window, "private fun launchEditEntry(entry: PhraseEntry)")
        assertTrue(editBody.contains("entryId = entry.id"))
        assertTrue(editBody.contains("dialogMode = false"))
    }

    /** 编辑 Activity 在 super.onCreate 前切换浮窗主题，并配置底部/铺满宽/包裹高/键盘参数。 */
    @Test
    fun `edit activity configures floating dialog window and ime`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseEditActivity.kt"
        )
        val onCreate = methodBody(source, "override fun onCreate(savedInstanceState: Bundle?)")
        val themeIndex = onCreate.indexOf("setTheme(R.style.Theme_PhraseAddDialog)")
        val superIndex = onCreate.indexOf("super.onCreate(savedInstanceState)")
        assertTrue("must set dialog theme before super.onCreate", themeIndex >= 0 && superIndex > themeIndex)
        assertTrue(onCreate.contains("entryIdExtra == null && PhraseActivityContract.parseDialogMode(intent)"))
        assertTrue(source.contains("window.setGravity(Gravity.BOTTOM)"))
        assertTrue(source.contains("ViewGroup.LayoutParams.MATCH_PARENT"))
        assertTrue(source.contains("ViewGroup.LayoutParams.WRAP_CONTENT"))
        assertTrue(source.contains("SOFT_INPUT_ADJUST_RESIZE"))
        assertTrue(source.contains("SOFT_INPUT_STATE_ALWAYS_VISIBLE"))
        assertTrue(source.contains("binding.editTitle.requestFocus()"))
        assertTrue(source.contains("showSoftInput(binding.editTitle"))
        assertTrue(source.contains("ThemeManager.activeTheme"))
        assertTrue(source.contains("PhraseDialogStyle.palette("))
        assertTrue(source.contains("ThemeManager.addOnChangedListener(themeChangeListener)"))
        assertTrue(source.contains("ThemeManager.removeOnChangedListener(themeChangeListener)"))
        // I1：点击浮窗外部不静默结束，避免丢失已输入草稿。
        assertTrue(source.contains("setFinishOnTouchOutside(false)"))
        // 窗口尺寸必须在 setContentView 之后设置，避免被 PhoneWindow.generateLayout 覆盖。
        val setContentViewIndex = onCreate.indexOf("setContentView(binding.root)")
        val configureLayoutIndex = onCreate.indexOf("configureDialogLayout()")
        assertTrue(
            "window layout must be configured after setContentView",
            setContentViewIndex >= 0 && configureLayoutIndex > setContentViewIndex,
        )
        assertTrue(
            "configureDialogLayout must set window size after content view",
            methodBody(source, "private fun configureDialogLayout()").contains("window.setLayout("),
        )
        // Critical：必须保留 FrameLayout 生成的 LayoutParams 类型，不能替换成通用 ViewGroup.LayoutParams。
        val layoutConfig = methodBody(source, "private fun configureDialogLayout()")
        assertTrue(layoutConfig.contains("binding.phraseEditRoot.layoutParams.apply {"))
        assertTrue(layoutConfig.contains("binding.phraseEditScroll.layoutParams.apply {"))
        assertFalse(
            "must not replace FrameLayout.LayoutParams with generic ViewGroup.LayoutParams",
            layoutConfig.contains("binding.phraseEditRoot.layoutParams = ViewGroup.LayoutParams(") ||
                layoutConfig.contains("binding.phraseEditScroll.layoutParams = ViewGroup.LayoutParams("),
        )
        // 窗口获得焦点时重试 showSoftInput，覆盖部分 ROM 首次 post 被忽略的情况。
        assertTrue(source.contains("override fun onWindowFocusChanged(hasFocus: Boolean)"))
        assertTrue(source.contains("imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)"))
    }

    /** 浮窗复用原保存/解锁/草稿/恢复接线，保留 FLAG_SECURE 且不写明文 Intent/日志。 */
    @Test
    fun `edit activity keeps secure save unlock and restore wiring`() {
        val source = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseEditActivity.kt"
        )
        assertTrue(source.contains("FLAG_SECURE"))
        assertTrue(source.contains("PhraseEditDraftHolder"))
        assertTrue(source.contains("launchUnlock("))
        assertTrue(source.contains("onSaveSucceeded"))
        assertTrue(source.contains("PhraseUiController.requestRestore("))
        assertTrue(source.contains("PhraseUiController.beginActivityFlow()"))
        assertTrue(source.contains("PhraseUiController.endActivityFlow()"))
        assertFalse(source.contains("EXTRA_TITLE"))
        assertFalse(source.contains("EXTRA_CONTENT"))
        assertFalse(source.contains("Log."))
        // I2：浮窗保存后写回选中/待恢复分组并结束自身，等待下次打开面板消费恢复请求。
        val saveBody = methodBody(source, "private fun onSaveSucceeded(groupId: Long)")
        assertTrue(saveBody.contains("PhraseUiController.selectGroup(groupId)"))
        assertTrue(saveBody.contains("PhraseUiController.requestRestore(groupId, source)"))
        assertTrue(saveBody.contains("finish()"))
    }

    /** 浮窗主题透明、浮动、无标题、底部键盘 adjustResize|stateAlwaysVisible。 */
    @Test
    fun `dialog theme is transparent floating with resize soft input`() {
        val themes = repoText("app/src/main/res/values/themes.xml")
        val start = themes.indexOf("name=\"Theme.PhraseAddDialog\"")
        assertTrue("Theme.PhraseAddDialog missing", start >= 0)
        val end = themes.indexOf("</style>", start)
        val block = themes.substring(start, end)
        assertTrue(block.contains("Theme.AppCompat.Dialog"))
        assertTrue(block.contains("<item name=\"android:windowIsFloating\">true</item>"))
        assertTrue(block.contains("<item name=\"android:windowBackground\">@android:color/transparent</item>"))
        assertTrue(block.contains("<item name=\"android:windowNoTitle\">true</item>"))
        assertTrue(block.contains("adjustResize|stateAlwaysVisible"))
        assertTrue(block.contains("<item name=\"android:backgroundDimEnabled\">false</item>"))
        assertTrue(block.contains("<item name=\"android:windowCloseOnTouchOutside\">false</item>"))
    }

    /** 编辑布局是可滚动卡片结构，供浮窗在键盘上方滚动且不遮挡键盘。 */
    @Test
    fun `edit layout wraps form in scrollable card`() {
        val layout = repoText("app/src/main/res/layout/activity_phrase_edit.xml")
        assertTrue(layout.contains("@+id/phrase_edit_root"))
        assertTrue(layout.contains("@+id/phrase_edit_scroll"))
        assertTrue(layout.contains("@+id/phrase_edit_card"))
        assertTrue(layout.contains("<ScrollView"))
        assertTrue(layout.contains("@string/phrase_edit_title_label"))
        assertTrue(layout.contains("@string/phrase_edit_content_label"))
        assertTrue(layout.contains("@string/phrase_edit_group_label"))
    }

    /** 配色映射全部读取键盘 Theme 字段，并跟随 keyRadius/keyBorder 偏好。 */
    @Test
    fun `dialog palette maps keyboard theme colors`() {
        val theme = ThemePreset.MaterialLight
        val palette = PhraseDialogStyle.palette(theme, keyRadiusDp = 6, keyBorder = true)
        assertEquals(theme.keyboardColor, palette.cardBackground)
        assertEquals(theme.keyShadowColor, palette.cardBorder)
        assertTrue(palette.cardBorderEnabled)
        assertEquals(theme.keyBackgroundColor, palette.fieldBackground)
        assertEquals(theme.dividerColor, palette.fieldStroke)
        assertEquals(theme.keyTextColor, palette.fieldText)
        assertEquals(theme.altKeyTextColor, palette.fieldHint)
        assertEquals(theme.accentKeyBackgroundColor, palette.accentBackground)
        assertEquals(theme.accentKeyTextColor, palette.accentText)
        assertEquals(theme.popupBackgroundColor, palette.popupBackground)
        assertEquals(theme.popupTextColor, palette.popupText)
        assertEquals(theme.keyPressHighlightColor, palette.ripple)
        assertEquals(6, palette.keyRadiusDp)
    }
}
