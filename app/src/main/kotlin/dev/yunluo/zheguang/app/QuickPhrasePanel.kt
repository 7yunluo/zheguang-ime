// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.yunluo.zheguang.core.QuickPhrase
import dev.yunluo.zheguang.core.ThemeTokens

/** 快捷短语面板：一条短语一张卡片，点一下直接上屏。 */
@SuppressLint("ViewConstructor")
class QuickPhrasePanelView(
    context: Context,
    private val theme: ThemeTokens,
    private val font: KeyboardFont,
    phrases: List<QuickPhrase>,
    private val onPick: (QuickPhrase) -> Unit,
) : LinearLayout(context) {

    private val list = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, 0, 0, dp(8))
    }

    /** 上一次上屏的时间，用来挡掉连点。 */
    private var lastPickAt = 0L

    init {
        orientation = VERTICAL
        // 底部导航栏的留白由 PanelHost 统一让开
        setPadding(dp(12), dp(4), dp(12), 0)
        addView(
            ScrollView(context).apply {
                isFillViewport = true
                addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            },
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f),
        )
        bind(phrases)
    }

    private fun bind(phrases: List<QuickPhrase>) {
        list.removeAllViews()
        if (phrases.isEmpty()) {
            list.addView(
                TextView(context).apply {
                    text = "还没有快捷短语\n点右上角「编辑」去添加"
                    font.applyTo(this, 14f)
                    setTextColor(theme.keyHint)
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(36), dp(16), dp(16))
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
            return
        }
        phrases.forEach { phrase ->
            list.addView(
                buildRow(phrase),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) },
            )
        }
    }

    private fun buildRow(phrase: QuickPhrase): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = panelStateBackground(
            context,
            theme.keyBackground,
            theme.keyPressed,
            CARD_RADIUS_DP,
            Color.TRANSPARENT,
        )
        isClickable = true
        setOnClickListener {
            // 抬手连点两次只算一次，避免同一句连上两遍
            val now = SystemClock.elapsedRealtime()
            if (now - lastPickAt < REPEAT_GUARD_MS) return@setOnClickListener
            lastPickAt = now
            onPick(phrase)
        }
        addView(
            TextView(context).apply {
                text = phrase.label
                font.applyTo(this, 14f)
                setTextColor(theme.keyText)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        // 有名称时把内容压成一行放在下面做预览
        if (phrase.title.isNotBlank()) {
            addView(
                TextView(context).apply {
                    text = phrase.text.replace('\n', ' ')
                    font.applyTo(this, 12f)
                    setTextColor(theme.keyHint)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {

        /** 卡片圆角与连点保护时长。 */
        const val CARD_RADIUS_DP = 10
        const val REPEAT_GUARD_MS = 400L
    }
}
