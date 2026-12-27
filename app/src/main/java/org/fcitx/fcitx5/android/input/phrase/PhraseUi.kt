/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.view.Gravity
import android.widget.ViewAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.dsl.recyclerview.recyclerView
import splitties.views.setPaddingDp

/**
 * 常用语面板的视图组合：顶部 [PhraseGroupTabs] + 主体状态切换器（单列列表/空/锁定/错误）。
 *
 * 状态切换由 [showState] 驱动，不在此处做数据加载或权限判断；条目列表为空态/锁定/错误时
 * 由 [PhraseWindow] 保证同时清空适配器。面板不新增 `IdleUi` 状态，也不提供未接线的按钮。
 *
 * @param ctx 上下文。
 * @param theme 当前主题；背景、面板底色与条目样式取自主题。
 */
class PhraseUi(override val ctx: Context, private val theme: Theme) : Ui {

    companion object {
        /** 列表与面板左右内边距（dp）。 */
        private const val LIST_HORIZONTAL_PADDING_DP = 8

        /** 列表与面板上下内边距（dp）。 */
        private const val LIST_VERTICAL_PADDING_DP = 4

        /** 主体切换器中列表页下标。 */
        private const val PAGE_CONTENT = 0

        /** 主体切换器中空态页下标。 */
        private const val PAGE_EMPTY = 1

        /** 主体切换器中锁定页下标。 */
        private const val PAGE_LOCKED = 2

        /** 主体切换器中错误页下标。 */
        private const val PAGE_ERROR = 3

        /** 主体切换器中面板内解锁页下标。 */
        private const val PAGE_UNLOCK = 4

        /** 标题栏扩展工具按钮边长（dp）；与剪贴板删除按钮保持一致。 */
        private const val EXTENSION_BUTTON_SIZE_DP = 40

        /** 列表相邻条目的垂直间距（dp）；由 [PhraseItemSpacingDecoration] 计入布局。 */
        private const val ENTRY_SPACING_DP = 8
    }

    /** 管理入口按钮：打开 `PhraseManageActivity`。 */
    private val manageButton = ToolButton(ctx, R.drawable.ic_baseline_settings_24, theme).apply {
        contentDescription = ctx.getString(R.string.phrase_manage)
    }

    /** 搜索入口按钮：打开 `PhraseSearchActivity`（默认当前分组）。 */
    private val searchButton = ToolButton(ctx, R.drawable.ic_baseline_search_24, theme).apply {
        contentDescription = ctx.getString(R.string.phrase_search)
    }

    /** 新增入口按钮：由窗口在 IME 内打开新增常用语浮层（不启动 Activity）。 */
    private val addButton = ToolButton(ctx, R.drawable.ic_baseline_plus_24, theme).apply {
        contentDescription = ctx.getString(R.string.phrase_add)
    }

    /**
     * 标题栏扩展工具区：管理、搜索、新增；`+` 保持在最右侧。
     *
     * 所有按钮均由 `PhraseWindow` 注入真实点击回调并设置 `contentDescription`，不放置无响应按钮。
     */
    val extension = horizontalLayout {
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        add(manageButton, lParams(dp(EXTENSION_BUTTON_SIZE_DP), dp(EXTENSION_BUTTON_SIZE_DP)))
        add(searchButton, lParams(dp(EXTENSION_BUTTON_SIZE_DP), dp(EXTENSION_BUTTON_SIZE_DP)))
        add(addButton, lParams(dp(EXTENSION_BUTTON_SIZE_DP), dp(EXTENSION_BUTTON_SIZE_DP)))
    }

    /**
     * 设置标题栏扩展按钮的点击监听（全部真实接线）。
     *
     * @param onManage 点击管理按钮打开管理页。
     * @param onSearch 点击搜索按钮打开搜索页。
     * @param onAdd 点击新增按钮在 IME 内打开新增常用语浮层。
     * @param onAdd 点击新增按钮打开编辑页。
     */
    fun setOnExtensionClickListeners(
        onManage: () -> Unit,
        onSearch: () -> Unit,
        onAdd: () -> Unit,
    ) {
        manageButton.setOnClickListener { onManage() }
        searchButton.setOnClickListener { onSearch() }
        addButton.setOnClickListener { onAdd() }
    }

    /**
     * 设置锁定态“解锁”按钮的点击监听。
     *
     * @param listener 点击回调；由 `PhraseWindow` 拉起 `PhraseUnlockActivity`。
     */
    fun setOnUnlockClickListener(listener: () -> Unit) {
        lockedUi.setOnUnlockClickListener(listener)
    }

    /** 顶部横向分组 tab 条。 */
    val groupTabs = PhraseGroupTabs(ctx, theme)

    /** 单列条目列表；适配器由 [PhraseWindow] 注入，避免视图层持有数据源。 */
    val entryList = recyclerView {
        layoutManager = LinearLayoutManager(ctx)
        addItemDecoration(PhraseItemSpacingDecoration(ctx.dp(ENTRY_SPACING_DP)))
        setPaddingDp(
            LIST_HORIZONTAL_PADDING_DP,
            LIST_VERTICAL_PADDING_DP,
            LIST_HORIZONTAL_PADDING_DP,
            LIST_VERTICAL_PADDING_DP,
        )
        clipToPadding = false
    }

    /** 空组/无分组说明视图。 */
    private val emptyUi = PhraseInstructionUi.Empty(ctx, theme)

    /** 加密组锁定说明视图。 */
    private val lockedUi = PhraseInstructionUi.Locked(ctx, theme)

    /** 加载/解密错误说明视图。 */
    private val errorUi = PhraseInstructionUi.Error(ctx, theme)

    /** 面板内解锁页（安全键盘、掩码、错误、取消与指纹次要按钮）。 */
    val unlockUi = PhraseInlineUnlockUi(ctx, theme)

    /** 列表/空/锁定/错误/面板内解锁五页切换器。 */
    private val stateAnimator = view(::ViewAnimator) {
        add(entryList, lParams(matchParent, matchParent))
        add(emptyUi.root, lParams(matchParent, matchParent))
        add(lockedUi.root, lParams(matchParent, matchParent))
        add(errorUi.root, lParams(matchParent, matchParent))
        add(unlockUi.root, lParams(matchParent, matchParent))
    }

    private val keyBorder by ThemeManager.prefs.keyBorder

    /** 面板根视图：分组 tabs 在上，主体状态切换器占满剩余高度。 */
    override val root = verticalLayout {
        if (!keyBorder) {
            backgroundColor = theme.barColor
        }
        add(groupTabs.root, lParams(matchParent, wrapContent))
        add(stateAnimator, lParams(matchParent, matchParent))
    }

    /**
     * 显示面板内解锁页并渲染状态机快照。
     *
     * 解锁期间不再显示列表/锁定页，避免锁定页“解锁”按钮与键盘同时出现；退出解锁（取消/成功/
     * 会话锁定）后由 [showState] 切回常规面板状态。
     *
     * @param state 面板内解锁状态（非 Idle）。
     * @param groupName 目标加密分组名称。
     */
    fun showInlineUnlock(state: PhraseInlineUnlockState, groupName: String) {
        unlockUi.render(state, groupName)
        stateAnimator.displayedChild = PAGE_UNLOCK
    }

    /**
     * 按归约后的面板状态切换主体视图。
     *
     * @param state 面板状态；`Content` 显示列表页，`Empty`/`Locked`/`Error` 分别显示对应说明页。
     *              列表内容与适配器由调用方在调用前同步更新。
     */
    fun showState(state: PhrasePanelState) {
        when (state) {
            PhrasePanelState.Empty -> stateAnimator.displayedChild = PAGE_EMPTY
            PhrasePanelState.Locked -> stateAnimator.displayedChild = PAGE_LOCKED
            is PhrasePanelState.Content -> stateAnimator.displayedChild = PAGE_CONTENT
            is PhrasePanelState.Error -> {
                errorUi.setError(state.error)
                stateAnimator.displayedChild = PAGE_ERROR
            }
        }
    }
}
