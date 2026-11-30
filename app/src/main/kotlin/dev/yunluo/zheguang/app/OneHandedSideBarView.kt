// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.yunluo.zheguang.imeview.KeyboardSkin

/**
 * 单手模式下摆在空白一侧的三个快捷按钮：退出单手（回到正常键盘）、交换左右位置、调节单手宽度。
 *
 * 容器本身不拦截触摸，避免吃掉边缘按键向外扩展的命中区。
 */
@SuppressLint("ViewConstructor")
class OneHandedSideBarView(
    context: Context,
    private val onExit: () -> Unit,
    private val onSwapSide: () -> Unit,
    private val onResize: () -> Unit,
) : FrameLayout(context) {

    private val exitIcon = ImageView(context).apply {
        setImageResource(R.drawable.ic_one_handed_exit)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val swapIcon = ImageView(context).apply {
        setImageResource(R.drawable.ic_one_handed_swap)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val resizeIcon = ImageView(context).apply {
        setImageResource(R.drawable.ic_one_handed_resize)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val exitButton = FrameLayout(context).apply {
        isClickable = true
        isFocusable = true
        contentDescription = "退出单手模式"
        addView(exitIcon, LayoutParams(dp(20), dp(20), Gravity.CENTER))
        setOnClickListener { onExit() }
    }

    private val swapButton = FrameLayout(context).apply {
        isClickable = true
        isFocusable = true
        contentDescription = "移到左侧"
        addView(swapIcon, LayoutParams(dp(20), dp(20), Gravity.CENTER))
        setOnClickListener { onSwapSide() }
    }

    private val resizeButton = FrameLayout(context).apply {
        isClickable = true
        isFocusable = true
        contentDescription = "调节单手键盘大小"
        addView(resizeIcon, LayoutParams(dp(20), dp(20), Gravity.CENTER))
        setOnClickListener { onResize() }
    }

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(exitButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(
            swapButton,
            LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                topMargin = dp(14)
            },
        )
        addView(
            resizeButton,
            LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                topMargin = dp(14)
            },
        )
    }

    init {
        isClickable = false
        isFocusable = false
        addView(column, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    /** 跟随键盘皮肤更新按钮背景、描边与图标颜色。 */
    fun applySkin(skin: KeyboardSkin) {
        val normalBg = if (Color.alpha(skin.effectiveKeyFill) > 0) {
            skin.effectiveKeyFill
        } else {
            skin.panelCardColor()
        }
        for (button in arrayOf(exitButton, swapButton, resizeButton)) {
            button.background = panelCircleBackground(
                context = context,
                normalColor = normalBg,
                pressedColor = skin.keyPressed,
                strokeColor = skin.effectiveKeyStroke,
            )
        }
        for (icon in arrayOf(exitIcon, swapIcon, resizeIcon)) {
            icon.panelTint(skin.toolIcon)
        }
    }

    /** 按空白区宽度、高度及键盘所在侧更新按钮尺寸、方向与对齐方式。 */
    fun updateLayout(alignRight: Boolean, sideWidthPx: Int, areaHeightPx: Int) {
        val maxByWidth = (sideWidthPx - dp(10)).coerceAtLeast(dp(28))
        val maxByHeight = ((areaHeightPx - dp(16)) / 3).coerceAtLeast(dp(28))
        val btnSize = minOf(dp(40), maxByWidth, maxByHeight)
        val maxGap = ((areaHeightPx - btnSize * 3 - dp(8)) / 2).coerceAtLeast(dp(4))
        val gap = minOf(dp(14), maxGap)
        val iconSize = (btnSize * 0.48f).toInt().coerceAtLeast(dp(15))

        (exitButton.layoutParams as LinearLayout.LayoutParams).apply {
            if (width != btnSize || height != btnSize) {
                width = btnSize
                height = btnSize
                exitButton.layoutParams = this
            }
        }
        for (button in arrayOf(swapButton, resizeButton)) {
            (button.layoutParams as LinearLayout.LayoutParams).apply {
                if (width != btnSize || height != btnSize || topMargin != gap) {
                    width = btnSize
                    height = btnSize
                    topMargin = gap
                    button.layoutParams = this
                }
            }
        }
        for (icon in arrayOf(exitIcon, swapIcon, resizeIcon)) {
            (icon.layoutParams as LayoutParams).apply {
                if (width != iconSize || height != iconSize) {
                    width = iconSize
                    height = iconSize
                    icon.layoutParams = this
                }
            }
        }

        swapIcon.rotation = if (alignRight) 0f else 180f
        swapButton.contentDescription = if (alignRight) "移到左侧" else "移到右侧"

        val targetGravity: Int
        val targetLeftMargin: Int
        val targetRightMargin: Int
        if (sideWidthPx <= dp(112)) {
            targetGravity = Gravity.CENTER
            targetLeftMargin = 0
            targetRightMargin = 0
        } else if (alignRight) {
            targetGravity = Gravity.CENTER_VERTICAL or Gravity.END
            targetLeftMargin = 0
            targetRightMargin = dp(14)
        } else {
            targetGravity = Gravity.CENTER_VERTICAL or Gravity.START
            targetLeftMargin = dp(14)
            targetRightMargin = 0
        }
        (column.layoutParams as LayoutParams).apply {
            if (gravity != targetGravity || leftMargin != targetLeftMargin || rightMargin != targetRightMargin) {
                gravity = targetGravity
                leftMargin = targetLeftMargin
                rightMargin = targetRightMargin
                column.layoutParams = this
            }
        }
    }

    private fun dp(value: Int): Int = context.panelDp(value)
}
