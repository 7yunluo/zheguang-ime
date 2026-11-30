// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import dev.yunluo.zheguang.core.DevicePosture

/** 设置入口：启用输入法与按形态键盘参数。 */
class SettingsActivity : Activity() {

    private lateinit var store: PostureSettings
    private lateinit var detail: LinearLayout
    private var selectedPosture: DevicePosture = DevicePosture.COMPACT
    private var binding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PostureSettings(this)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
            setBackgroundColor(Color.parseColor("#F7F8FA"))
        }

        container.addView(TextView(this).apply {
            text = "晢珖输入法"
            textSize = 26f
            setTextColor(Color.parseColor("#1F2329"))
        })

        container.addView(TextView(this).apply {
            text = "版本 0.1.0 · 框架版\n\n当前能力：26 键输入、演示拼音候选、按折叠姿态自动分体；支持字母键上/下滑、空格移光标、剪贴板/表情/符号面板与按形态反馈。\n后续接入 librime、皮肤与特效引擎。"
            textSize = 14f
            setTextColor(Color.parseColor("#5F6368"))
            setPadding(0, dp(12), 0, dp(24))
        })

        container.addView(Button(this).apply {
            text = "打开输入法设置"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        })

        container.addView(Button(this).apply {
            text = "切换输入法"
            setOnClickListener {
                val manager = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                manager.showInputMethodPicker()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        container.addView(TextView(this).apply {
            text = "按形态记忆"
            textSize = 18f
            setTextColor(Color.parseColor("#1F2329"))
            setPadding(0, dp(28), 0, dp(4))
        })
        container.addView(TextView(this).apply {
            text = "每种折叠形态分别保存键高、键距、音效与震动。"
            textSize = 13f
            setTextColor(Color.parseColor("#5F6368"))
        })

        val labels = PostureSettings.editablePostures.map { PostureSettings.label(it) }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_item, labels).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setPadding(0, dp(8), 0, dp(8))
        }
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedPosture = PostureSettings.editablePostures[position]
                if (!binding) bindDetail()
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        container.addView(spinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(detail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        container.addView(Button(this).apply {
            text = "复制到其它形态"
            setOnClickListener { copyToOthers() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(16)
        })

        val scroll = ScrollView(this).apply {
            addView(container, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(scroll)
        bindDetail()
    }

    private fun bindDetail() {
        binding = true
        detail.removeAllViews()
        val tuning = store.get(selectedPosture)
        detail.addView(slider("键高", 30, 58, tuning.keyHeightDp.toInt(), "dp") { value ->
            update { it.copy(keyHeightDp = value.toFloat()) }
        })
        detail.addView(slider("键距", 2, 16, tuning.keyGapDp.toInt(), "dp") { value ->
            update { it.copy(keyGapDp = value.toFloat()) }
        })
        detail.addView(switchRow("按键音", tuning.soundEnabled) { checked ->
            update { it.copy(soundEnabled = checked) }
        })
        detail.addView(slider("音量", 0, 100, tuning.soundVolume, "%") { value ->
            update { it.copy(soundVolume = value) }
        })

        val modes = listOf("震动关闭", "跟随系统", "自定义强度")
        val modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_item, modes).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(tuning.hapticMode.ordinal)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    update { it.copy(hapticMode = HapticMode.entries[position]) }
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
        }
        detail.addView(labelRow("震动模式"))
        detail.addView(modeSpinner)
        detail.addView(slider("震动强度", 0, 255, tuning.hapticStrength, "") { value ->
            update { it.copy(hapticStrength = value) }
        })
        detail.addView(TextView(this).apply {
            text = "跟随系统时强度由系统设置决定；自定义强度仅在震动模式为「自定义强度」时生效。"
            textSize = 12f
            setTextColor(Color.parseColor("#7A7F87"))
            setPadding(0, dp(4), 0, dp(8))
        })
        binding = false
    }

    private fun update(block: (PostureTuning) -> PostureTuning) {
        if (binding) return
        store.put(selectedPosture, block(store.get(selectedPosture)))
    }

    private fun copyToOthers() {
        val source = store.get(selectedPosture)
        PostureSettings.editablePostures.filter { it != selectedPosture }.forEach {
            store.put(it, source)
        }
        android.widget.Toast.makeText(this, "已复制到其它形态", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun slider(title: String, min: Int, max: Int, value: Int, suffix: String, onChange: (Int) -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val label = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#1F2329"))
        }
        fun render(current: Int) {
            label.text = if (suffix.isEmpty()) "$title  $current" else "$title  $current$suffix"
        }
        render(value)
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = (value - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val current = progress + min
                    render(current)
                    if (fromUser) onChange(current)
                }

                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        box.addView(label)
        box.addView(seek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return box
    }

    private fun switchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(2))
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(Color.parseColor("#1F2329"))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, value -> onChange(value) }
        })
        return row
    }

    private fun labelRow(title: String): View = TextView(this).apply {
        text = title
        textSize = 14f
        setTextColor(Color.parseColor("#1F2329"))
        setPadding(0, dp(10), 0, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
