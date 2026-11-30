// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.yunluo.zheguang.core.KeyStyleIds
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.imeview.applyToTextView
import dev.yunluo.zheguang.engine.NineKeySyllables
import dev.yunluo.zheguang.imeview.keySurfaceStyle

/** 九键左侧的音节选择器：列出当前位置能放的音节，点一下把切分钉住。 */
@SuppressLint("ViewConstructor")
class NineKeyReadingView(context: Context) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val scroll = ScrollView(context)
    private val list = LinearLayout(context)
    private val cells = ArrayList<TextView>()
    private var shown: List<NineKeySyllables.Reading> = emptyList()
    private var shownSkin: KeyboardSkin? = null

    /** 点中某个音节时的回调。 */
    var onPick: (NineKeySyllables.Reading) -> Unit = {}

    init {
        list.orientation = LinearLayout.VERTICAL
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 填入可选读音，内容与皮肤都没变时保留滚动位置。 */
    fun bind(readings: List<NineKeySyllables.Reading>, skin: KeyboardSkin) {
        if (readings == shown && skin == shownSkin) return
        // 换主题也要重建，格子里的颜色是建的时候写死的
        val changed = readings != shown
        shown = readings
        shownSkin = skin
        fill(skin)
        if (changed) scroll.scrollTo(0, 0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 布局过程中加子视图不一定排得上，挪到下一帧再按真实高度重排
        val skin = shownSkin
        if (h != oldh && skin != null) {
            post { if (skin === shownSkin) fill(skin) }
        }
    }

    /** 键面和普通按键一样：同样的圆角、键底与描边，没有面板底色和阴影。 */
    private fun fill(skin: KeyboardSkin) {
        val gap = (skin.keyGapDp * density).toInt().coerceAtLeast(1)
        val cell = cellHeight(gap)
        list.setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
        while (cells.size < shown.size) {
            val text = TextView(context).apply {
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            cells.add(text)
            list.addView(text)
        }
        shown.forEachIndexed { index, reading ->
            val text = cells[index]
            // 近音读法加个 ≈，字号小一档，跟打准的读音区分开
            text.text = if (reading.near) NEAR_PREFIX + reading.letters else reading.letters
            text.visibility = VISIBLE
            text.skinFormat(skin, reading)
            text.setOnClickListener { onPick(reading) }
            text.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                cell,
            ).apply { bottomMargin = gap }
        }
        for (index in shown.size until cells.size) cells[index].visibility = GONE
    }

    private fun TextView.skinFormat(skin: KeyboardSkin, reading: NineKeySyllables.Reading) {
        val style = skin.keySurfaceStyle(KeyStyleIds.QUICK_PUNCT, density)
        val size = when {
            reading.near -> 13f
            reading.letters.length > 4 -> 12f
            else -> 15f
        }
        skin.applyToTextView(this, size)
        setTextColor(style.textColor)
        background = GradientDrawable().apply {
            cornerRadius = skin.cornerRadiusDp * density
            setColor(if (style.showFill) style.fillColor else Color.TRANSPARENT)
            if (style.showBorder && style.borderWidthPx > 0f && Color.alpha(style.borderColor) > 0) {
                setStroke(style.borderWidthPx.toInt().coerceAtLeast(1), style.borderColor)
            }
        }
    }

    /** 一屏正好 4 格，取整往上凑，不留半截。 */
    private fun cellHeight(gap: Int): Int {
        val pad = gap / 2
        val raw = ((height - pad + SLOTS - 1) / SLOTS) - gap
        return raw.coerceAtLeast(dp(MIN_CELL_DP))
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        /** 一屏放几格。 */
        private const val SLOTS = 4

        /** 键高很小时的下限。 */
        private const val MIN_CELL_DP = 20

        /** 近音读法前面的记号。 */
        private const val NEAR_PREFIX = "≈"
    }
}
