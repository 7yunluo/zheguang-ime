// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 模糊音的派生方向：每组规则两个方向都写，全拼与双拼互转都能出字。
 */
@RunWith(AndroidJUnit4::class)
class FuzzyDirectionTest {

    @Test
    fun bothDirectionsWorkForFullAndDoublePinyin() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        RimeAssets.reset(context)
        val engine = RimeEngine.createOrNull(context, japanese = false, fuzzyIds = setOf("eng_en", "ing_in"))
            ?: error("引擎建不起来")
        try {
            engine.selectSchema("zheguang_pinyin")
            assertTrue("全拼 nen 应出「能」", "能" in engine.candidatesAll("nen"))
            assertTrue("全拼 neng 应出「嫩」", "嫩" in engine.candidatesAll("neng"))

            engine.selectSchema("zheguang_flypy")
            assertTrue("小鹤 uf 应出「生」", "生" in engine.candidatesAll("uf"))
            assertTrue("小鹤 ug 应出「神」", "神" in engine.candidatesAll("ug"))
            assertTrue("小鹤 yb 应出「硬」", "硬" in engine.candidatesAll("yb"))
            assertTrue("小鹤 yk 应出「引」", "引" in engine.candidatesAll("yk"))
        } finally {
            engine.close()
        }
    }
}
