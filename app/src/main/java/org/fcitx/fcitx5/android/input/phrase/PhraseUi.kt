/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import android.content.Context
import android.widget.ViewAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import splitties.views.backgroundColor
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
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
    }

    /** 顶部横向分组 tab 条。 */
    val groupTabs = PhraseGroupTabs(ctx, theme)

    /** 单列条目列表；适配器由 [PhraseWindow] 注入，避免视图层持有数据源。 */
    val entryList = recyclerView {
        layoutManager = LinearLayoutManager(ctx)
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

    /** 列表/空/锁定/错误四态切换器。 */
    private val stateAnimator = view(::ViewAnimator) {
        add(entryList, lParams(matchParent, matchParent))
        add(emptyUi.root, lParams(matchParent, matchParent))
        add(lockedUi.root, lParams(matchParent, matchParent))
        add(errorUi.root, lParams(matchParent, matchParent))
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
