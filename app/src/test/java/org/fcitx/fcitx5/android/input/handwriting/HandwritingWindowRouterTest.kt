/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手写窗口路由的纯 JVM 测试：enabled/敏感/当前窗口/输入会话 token/物理键盘/常用语浮层 →
 * ShowHandwriting/ShowKeyboard/Clear；`currentInputEditorInfo == null` fail-closed。
 */
class HandwritingWindowRouterTest {

    private val router = HandwritingWindowRouter()

    private fun request(
        enabled: Boolean = true,
        editorInfoKnown: Boolean = true,
        sensitive: Boolean = false,
        inputSessionToken: Long? = 11L,
        currentWindow: HandwritingWindowKind = HandwritingWindowKind.Keyboard,
        activeHandwritingSessionToken: Long? = null,
        physicalKeyboard: Boolean = false,
        phraseOverlayActive: Boolean = false,
    ): HandwritingRouteRequest = HandwritingRouteRequest(
        enabled = enabled,
        editorInfoKnown = editorInfoKnown,
        sensitive = sensitive,
        inputSessionToken = inputSessionToken,
        currentWindow = currentWindow,
        activeHandwritingSessionToken = activeHandwritingSessionToken,
        physicalKeyboard = physicalKeyboard,
        phraseOverlayActive = phraseOverlayActive,
    )

    @Test
    fun `eligible start input shows new handwriting window`() {
        val route = router.route(HandwritingRouteEvent.StartInput, request())
        assertTrue(route is HandwritingWindowRoute.ShowHandwriting)
        assertTrue((route as HandwritingWindowRoute.ShowHandwriting).replace)
    }

    @Test
    fun `same attached session keeps existing window`() {
        val route = router.route(
            HandwritingRouteEvent.StartInput,
            request(
                currentWindow = HandwritingWindowKind.Handwriting,
                activeHandwritingSessionToken = 11L,
            ),
        )
        assertEquals(HandwritingWindowRoute.ShowHandwriting(replace = false), route)
    }

    @Test
    fun `changed session token replaces existing handwriting window`() {
        val route = router.route(
            HandwritingRouteEvent.StartInput,
            request(
                inputSessionToken = 12L,
                currentWindow = HandwritingWindowKind.Handwriting,
                activeHandwritingSessionToken = 11L,
            ),
        )
        assertEquals(HandwritingWindowRoute.ShowHandwriting(replace = true), route)
    }

    @Test
    fun `rebuilt keyboard with enabled re-enters handwriting`() {
        assertEquals(
            HandwritingWindowRoute.ShowHandwriting(replace = true),
            router.route(
                HandwritingRouteEvent.Toggle,
                request(
                    enabled = true,
                    currentWindow = HandwritingWindowKind.Keyboard,
                    activeHandwritingSessionToken = null,
                ),
            ),
        )
    }

    @Test
    fun `stale detached active token is replaced on start input`() {
        assertEquals(
            HandwritingWindowRoute.ShowHandwriting(replace = true),
            router.route(
                HandwritingRouteEvent.StartInput,
                request(
                    enabled = true,
                    currentWindow = HandwritingWindowKind.Keyboard,
                    inputSessionToken = 21L,
                    activeHandwritingSessionToken = 20L,
                ),
            ),
        )
    }

    @Test
    fun `disabled always routes to keyboard`() {
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(HandwritingRouteEvent.StartInput, request(enabled = false)),
        )
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(
                HandwritingRouteEvent.Toggle,
                request(enabled = false, currentWindow = HandwritingWindowKind.Handwriting),
            ),
        )
    }

    @Test
    fun `sensitive field forces keyboard even when enabled`() {
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(HandwritingRouteEvent.StartInput, request(sensitive = true)),
        )
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(
                HandwritingRouteEvent.Toggle,
                request(sensitive = true, currentWindow = HandwritingWindowKind.Handwriting),
            ),
        )
    }

    @Test
    fun `null editor info fails closed to keyboard`() {
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(
                HandwritingRouteEvent.StartInput,
                request(editorInfoKnown = false),
            ),
        )
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(
                HandwritingRouteEvent.Toggle,
                request(editorInfoKnown = false, currentWindow = HandwritingWindowKind.Handwriting),
            ),
        )
    }

    @Test
    fun `missing input session token fails closed`() {
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(HandwritingRouteEvent.StartInput, request(inputSessionToken = null)),
        )
    }

    @Test
    fun `physical keyboard and phrase overlay force keyboard`() {
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(HandwritingRouteEvent.StartInput, request(physicalKeyboard = true)),
        )
        assertEquals(
            HandwritingWindowRoute.ShowKeyboard,
            router.route(HandwritingRouteEvent.StartInput, request(phraseOverlayActive = true)),
        )
    }

    @Test
    fun `toggle from status area or other window shows handwriting`() {
        val route = router.route(
            HandwritingRouteEvent.Toggle,
            request(currentWindow = HandwritingWindowKind.Other),
        )
        assertEquals(HandwritingWindowRoute.ShowHandwriting(replace = true), route)
    }

    @Test
    fun `window hidden and finish input clear state`() {
        assertEquals(
            HandwritingWindowRoute.Clear,
            router.route(HandwritingRouteEvent.WindowHidden, request()),
        )
        assertEquals(
            HandwritingWindowRoute.Clear,
            router.route(HandwritingRouteEvent.FinishInput, request()),
        )
        // 即使 enabled/sensitive/currentWindow 如何，隐藏/结束都必须清理
        assertEquals(
            HandwritingWindowRoute.Clear,
            router.route(
                HandwritingRouteEvent.WindowHidden,
                request(enabled = false, sensitive = true, currentWindow = HandwritingWindowKind.Handwriting),
            ),
        )
    }
}
