// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.core.ThemeTokens

/** 历史与搜索共用的可回收行。只给屏幕内的记录做文本排版和高亮。 */
internal class ClipboardRows(
    private val context: Context,
    private val theme: ThemeTokens,
    private val font: KeyboardFont,
    private val compact: Boolean = false,
    private val onPick: (ClipEntry) -> Unit,
    private val onSplit: (ClipEntry) -> Boolean,
    private val onDelete: (ClipEntry) -> Unit,
) : BaseAdapter() {
    private var entries: List<ClipEntry> = emptyList()
    private var highlight: ((String) -> CharSequence)? = null

    fun submit(items: List<ClipEntry>, highlight: ((String) -> CharSequence)? = null) {
        this.entries = items
        this.highlight = highlight
        notifyDataSetChanged()
    }

    override fun getCount() = entries.size
    override fun getItem(position: Int) = entries[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = 2
    override fun getItemViewType(position: Int) = if (entries[position].fromCloud) 1 else 0

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val entry = getItem(position)
        val row = convertView as? Row ?: Row(entry.fromCloud)
        row.bind(entry)
        return row
    }

    private inner class Row(cloud: Boolean) : LinearLayout(context) {
        private lateinit var entry: ClipEntry
        private val localBadge = if (cloud) null else TextView(context).apply {
            font.applyTo(this, if (compact) 11f else 12f)
            setTextColor(theme.keyText)
            gravity = Gravity.CENTER
            val x = dp(if (compact) 6 else 8)
            val y = dp(if (compact) 2 else 4)
            setPadding(x, y, x, y)
        }
        private val preview = TextView(context).apply {
            font.applyTo(this, if (compact) 13.5f else 14f)
            setTextColor(theme.keyText)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        private val source = if (!cloud) null else TextView(context).apply {
            font.applyTo(this, if (compact) 10.5f else 11f)
            setTextColor(theme.keyHint)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(if (compact) 1 else 2), 0, 0)
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (compact) setPadding(dp(9), dp(7), dp(4), dp(7))
            else setPadding(dp(10), dp(9), dp(6), dp(9))
            val normal = if (compact) ColorUtils.setAlphaComponent(theme.keyBackground, 200) else theme.keyBackground
            val pressed = if (compact) ColorUtils.setAlphaComponent(theme.keyPressed, 235) else theme.keyPressed
            background = panelStateBackground(context, normal, pressed, 10, Color.TRANSPARENT)
            setOnClickListener { onPick(entry) }
            setOnLongClickListener { entry.text != null && onSplit(entry) }
            isFocusable = false

            val badge = localBadge ?: ImageView(context).apply {
                setImageResource(R.drawable.ic_tool_cloud)
                scaleType = ImageView.ScaleType.FIT_CENTER
                panelTint(theme.candidateHighlight)
                contentDescription = "来自云端"
                val x = dp(if (compact) 5 else 6)
                val y = dp(if (compact) 3 else 4)
                setPadding(x, y, x, y)
                layoutParams = LayoutParams(dp(if (compact) 26 else 28), dp(if (compact) 22 else 24))
            }
            val badgeColor = if (compact) ColorUtils.setAlphaComponent(theme.keyPressed, 210) else theme.keyPressed
            badge.background = roundedDrawable(context, badgeColor, if (compact) 7 else 8, Color.TRANSPARENT)
            addView(badge, badge.layoutParams ?: LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            val column = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(if (compact) 8 else 10), 0, dp(if (compact) 4 else 6), 0)
                addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                source?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
            }
            addView(column, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val box = if (compact) 28 else 30
            val delete = EditGlyphButton(context, EditGlyph.CLOSE, theme.keyHint, box).apply {
                contentDescription = "删除这条记录"
                background = panelStateBackground(context, Color.TRANSPARENT, theme.keyPressed, 10, Color.TRANSPARENT)
                setOnClickListener { onDelete(entry) }
                isFocusable = false
            }
            addView(delete, LayoutParams(dp(box), dp(box)))
        }

        fun bind(item: ClipEntry) {
            entry = item
            localBadge?.text = if (item.isImage) "图" else "文"
            source?.apply {
                visibility = if (item.device.isBlank()) GONE else VISIBLE
                text = "来自 ${item.device}"
            }
            // 两行预览无需排版整篇文章，搜索、拆词和粘贴始终使用完整记录。
            val text = item.text ?: item.uri?.lastPathSegment ?: "图片"
            val label = if (text.length > 1024) {
                val end = if (text[1023].isHighSurrogate()) 1023 else 1024
                text.substring(0, end) + "…"
            } else text
            val singleLine = label.replace('\n', ' ')
            preview.text = highlight?.invoke(singleLine) ?: singleLine
        }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
}

internal fun clipboardList(context: Context, spacingDp: Int) = ListView(context).apply {
    divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
    dividerHeight = (spacingDp * resources.displayMetrics.density).toInt()
    setSelector(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
    cacheColorHint = Color.TRANSPARENT
    isFocusable = false
    isFocusableInTouchMode = false
}
