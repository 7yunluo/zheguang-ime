// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.imeview.KeyboardSkin

/**
 * 键盘上的确认对话框：半透明遮罩 + 圆角卡片 + 取消 / 确认两个按钮。
 *
 * 铺满输入视图，点遮罩等于取消；显示期间挡住下面所有按键。
 */
internal class ConfirmDialogView(context: Context) : FrameLayout(context) {

    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
    }
    private val titleView = TextView(context).apply {
        setTypeface(typeface, Typeface.BOLD)
    }
    private val messageView = TextView(context).apply {
        setLineSpacing(0f, 1.15f)
    }
    private val cancelView = TextView(context).apply {
        gravity = Gravity.CENTER
        isClickable = true
    }
    private val confirmView = TextView(context).apply {
        gravity = Gravity.CENTER
        isClickable = true
    }

    private var confirmAction: (() -> Unit)? = null

    private var skin: KeyboardSkin = KeyboardSkin.darkGlass()

    init {
        visibility = View.GONE
        isClickable = true
        setBackgroundColor(SCRIM_COLOR)
        setOnClickListener { dismiss() }
        card.setPadding(dp(22), dp(20), dp(22), dp(16))
        card.addView(titleView, LinearLayout.LayoutParams(FILL, WRAP))
        card.addView(
            messageView,
            LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = dp(8) },
        )
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        buttons.addView(
            cancelView,
            LinearLayout.LayoutParams(0, dp(BUTTON_HEIGHT_DP), 1f),
        )
        buttons.addView(
            confirmView,
            LinearLayout.LayoutParams(0, dp(BUTTON_HEIGHT_DP), 1f).apply { marginStart = dp(10) },
        )
        card.addView(
            buttons,
            LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = dp(18) },
        )
        addView(
            card,
            LayoutParams(dp(CARD_MAX_WIDTH_DP), WRAP, Gravity.CENTER).apply {
                leftMargin = dp(24)
                rightMargin = dp(24)
            },
        )
        cancelView.setOnClickListener { dismiss() }
        confirmView.setOnClickListener {
            val action = confirmAction
            dismiss()
            action?.invoke()
        }
        applyColors()
    }

    /** 绑定标题、正文与确认按钮文字，显示出来；点确认时执行 [onConfirm]。 */
    fun show(
        title: String,
        message: String,
        confirm: String = "删除",
        onConfirm: () -> Unit,
    ) {
        confirmAction = onConfirm
        titleView.text = title
        messageView.text = message
        confirmView.text = confirm
        cancelView.text = "取消"
        // 屏幕窄时卡片别顶到边，按实际宽度收一次
        (card.layoutParams as LayoutParams).width =
            (resources.displayMetrics.widthPixels - dp(64)).coerceAtMost(dp(CARD_MAX_WIDTH_DP))
        visibility = View.VISIBLE
        alpha = 0f
        animate().alpha(1f).setDuration(FADE_MS).start()
    }

    /** 收起对话框。 */
    fun dismiss() {
        if (visibility == View.GONE) return
        animate().cancel()
        visibility = View.GONE
    }

    /** 跟随键盘皮肤换配色与字体。 */
    fun setSkin(value: KeyboardSkin) {
        if (skin == value) return
        skin = value
        applyColors()
    }

    private fun applyColors() {
        val font = KeyboardFont.of(skin)
        card.background = roundedDrawable(context, skin.panelCardColor(), skin.boardCornerRadiusDp.toInt(), skin.keyStroke)
        titleView.setTextColor(skin.keyText)
        messageView.setTextColor(ColorUtils.setAlphaComponent(skin.keyText, 0xCC))
        confirmView.setTextColor(Color.WHITE)
        confirmView.background = panelStateBackground(
            context,
            CONFIRM_COLOR,
            CONFIRM_PRESSED_COLOR,
            skin.cornerRadiusDp.toInt(),
            Color.TRANSPARENT,
        )
        cancelView.setTextColor(skin.keyText)
        cancelView.background = panelStateBackground(
            context,
            ColorUtils.setAlphaComponent(skin.keyText, 0x14),
            ColorUtils.setAlphaComponent(skin.keyText, 0x28),
            skin.cornerRadiusDp.toInt(),
            Color.TRANSPARENT,
        )
        font.applyTo(titleView, TITLE_SP)
        font.applyTo(messageView, MESSAGE_SP)
        font.applyTo(confirmView, BUTTON_SP)
        font.applyTo(cancelView, BUTTON_SP)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val FILL = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        const val CARD_MAX_WIDTH_DP = 340
        const val BUTTON_HEIGHT_DP = 44
        const val TITLE_SP = 17f
        const val MESSAGE_SP = 14f
        const val BUTTON_SP = 15f
        const val FADE_MS = 120L
        const val SCRIM_COLOR = 0x99000000.toInt()
        const val CONFIRM_COLOR = 0xFFD93B3B.toInt()
        const val CONFIRM_PRESSED_COLOR = 0xFFB32D2D.toInt()
    }
}
