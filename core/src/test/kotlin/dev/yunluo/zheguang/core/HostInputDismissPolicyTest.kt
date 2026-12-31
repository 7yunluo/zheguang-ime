// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HostInputDismissPolicyTest {

    @Test
    fun `键盘已显示时显式请求立即收起面板`() {
        assertTrue(
            HostInputDismissPolicy.shouldDismissOnShowInputRequested(
                accepted = true,
                configChange = false,
                inputViewShown = true,
                explicit = true,
                sinceOverlayOpenedMs = 10L,
            ),
        )
    }

    @Test
    fun `键盘未显示或配置变更时不收起`() {
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnShowInputRequested(
                accepted = true,
                configChange = false,
                inputViewShown = false,
                explicit = true,
                sinceOverlayOpenedMs = 1000L,
            ),
        )
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnShowInputRequested(
                accepted = true,
                configChange = true,
                inputViewShown = true,
                explicit = true,
                sinceOverlayOpenedMs = 1000L,
            ),
        )
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnShowInputRequested(
                accepted = false,
                configChange = false,
                inputViewShown = true,
                explicit = true,
                sinceOverlayOpenedMs = 1000L,
            ),
        )
    }

    @Test
    fun `隐式请求在面板刚展开保护期内忽略，过窗后放行`() {
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnShowInputRequested(
                accepted = true,
                configChange = false,
                inputViewShown = true,
                explicit = false,
                sinceOverlayOpenedMs = HostInputDismissPolicy.IMPLICIT_SHOW_GUARD_MS - 1,
            ),
        )
        assertTrue(
            HostInputDismissPolicy.shouldDismissOnShowInputRequested(
                accepted = true,
                configChange = false,
                inputViewShown = true,
                explicit = false,
                sinceOverlayOpenedMs = HostInputDismissPolicy.IMPLICIT_SHOW_GUARD_MS,
            ),
        )
    }

    @Test
    fun `选区变化在用户点击输入框挪光标时收起面板`() {
        assertTrue(
            HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = 5,
                oldSelEnd = 5,
                newSelStart = 2,
                newSelEnd = 2,
                candidatesStart = -1,
                candidatesEnd = -1,
                hasDismissibleOverlay = true,
                sinceOverlayOpenedMs = 800L,
                sinceHostEditMs = 1000L,
            ),
        )
    }

    @Test
    fun `输入法自身插入表情或退格导致的选区变化不误收面板`() {
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = 2,
                oldSelEnd = 2,
                newSelStart = 4,
                newSelEnd = 4,
                candidatesStart = -1,
                candidatesEnd = -1,
                hasDismissibleOverlay = true,
                sinceOverlayOpenedMs = 2000L,
                sinceHostEditMs = 80L,
            ),
        )
    }

    @Test
    fun `面板刚展开后的延迟选区回调不误收面板`() {
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = 2,
                oldSelEnd = 2,
                newSelStart = 3,
                newSelEnd = 3,
                candidatesStart = -1,
                candidatesEnd = -1,
                hasDismissibleOverlay = true,
                sinceOverlayOpenedMs = 120L,
                sinceHostEditMs = 2000L,
            ),
        )
    }

    @Test
    fun `无面板、初始选区、未变化或组字末尾刷新时不收起`() {
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = 2,
                oldSelEnd = 2,
                newSelStart = 1,
                newSelEnd = 1,
                candidatesStart = -1,
                candidatesEnd = -1,
                hasDismissibleOverlay = false,
                sinceOverlayOpenedMs = 1000L,
                sinceHostEditMs = 1000L,
            ),
        )
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = -1,
                oldSelEnd = -1,
                newSelStart = 3,
                newSelEnd = 3,
                candidatesStart = -1,
                candidatesEnd = -1,
                hasDismissibleOverlay = true,
                sinceOverlayOpenedMs = 1000L,
                sinceHostEditMs = 1000L,
            ),
        )
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = 3,
                oldSelEnd = 3,
                newSelStart = 3,
                newSelEnd = 3,
                candidatesStart = -1,
                candidatesEnd = -1,
                hasDismissibleOverlay = true,
                sinceOverlayOpenedMs = 1000L,
                sinceHostEditMs = 1000L,
            ),
        )
        assertFalse(
            HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = 2,
                oldSelEnd = 2,
                newSelStart = 5,
                newSelEnd = 5,
                candidatesStart = 0,
                candidatesEnd = 5,
                hasDismissibleOverlay = true,
                sinceOverlayOpenedMs = 1000L,
                sinceHostEditMs = 1000L,
            ),
        )
    }
}
