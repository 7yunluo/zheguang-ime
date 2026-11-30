// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 笔画 / 仓颉 / 注音三个字形方案的冒烟测试：方案能选中，候选按预期出前几条。 */
@RunWith(AndroidJUnit4::class)
class RimeShapeSchemaTest {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return RimeEngine.createOrNull(context) ?: error("engine null")
    }

    @Test
    fun shapeSchemasAreDeployed() {
        val ids = engine().schemaList().map { it.id }
        for (id in listOf("zheguang_stroke", "zheguang_cangjie", "zheguang_zhuyin")) {
            assertTrue("方案没有部署：$id", id in ids)
        }
    }

    @Test
    fun strokeWildcardMergesExpandedCodes() {
        val engine = engine()
        assertTrue(engine.switchSchema("zheguang_stroke"))
        // 通配符展开成五个真实编码后合并：h* 是两笔，等于 hh/hs/hp/hn/hz 五份候选的并集
        val wild = engine.candidates("h*")
        assertTrue("通配符没有候选", wild.isNotEmpty())
        for (code in listOf("hs", "hz", "hp")) {
            for (word in engine.candidates(code).take(5)) {
                assertTrue("h* 里丢了 $code 的候选 $word", word in wild)
            }
        }
        // 中间位通配：h*s 里要有第二笔为竖的那些字
        val middle = engine.candidates("h*s")
        assertTrue("h*s 没有候选", middle.isNotEmpty())
        for (word in engine.candidates("hhs").take(5)) {
            assertTrue("h*s 里丢了 hhs 的候选 $word", word in middle)
        }
    }

    @Test
    fun strokeCandidatesByStrokeCount() {
        val engine = engine()
        assertTrue(engine.switchSchema("zheguang_stroke"))
        // 一横的首选是一，两横（hh）是三，撇点折（psz）出亻旁的字
        assertTrue(engine.candidates("h").take(5).contains("一"))
        assertTrue(engine.candidates("hh").take(5).contains("三"))
        assertTrue(engine.candidates("sz").take(5).contains("口"))
        // 多字：一横一竖分词后各出一字，凑成词（分词键是打词的前提）
        assertTrue(engine.candidates("h'h").first() == "一一")
        assertTrue(engine.candidates("hs'hs").first() == "十十")
        assertTrue(engine.candidates("hsp'hs").first() == "才十")
    }

    @Test
    fun cangjieCodesResolveToSimplifiedChars() {
        val engine = engine()
        assertTrue(engine.switchSchema("zheguang_cangjie"))
        // m = 一，hqi = 我，hapi = 的，yyk = 这，oqni = 传（码表是繁体，字面统一成简体）
        assertTrue(engine.candidates("m").take(5).contains("一"))
        assertTrue(engine.candidates("hqi").first() == "我")
        assertTrue(engine.candidates("hapi").first() == "的")
        assertTrue(engine.candidates("yyk").first() == "这")
        assertTrue(engine.candidates("oqni").first() == "传")
    }

    @Test
    fun zhuyinUsesThePinyinDictionary() {
        val engine = engine()
        assertTrue(engine.switchSchema("zheguang_zhuyin"))
        // 大千键位：1=ㄅ 8=ㄚ s=ㄋ u=ㄧ c=ㄏ l=ㄠ，m=ㄩ，x=ㄌ j=ㄨ i=ㄛ
        assertTrue(engine.candidates("18").take(5).contains("八"))
        assertTrue(engine.candidates("1").take(5).contains("不"))
        assertTrue(engine.candidates("su").take(3).contains("你"))
        assertTrue(engine.candidates("sucl").first() == "你好")
        assertTrue(engine.candidates("sm").take(3).contains("女"))
        assertTrue(engine.candidates("xji").take(3).contains("落"))
        // 声调键 6 = ˊ：方案只是让声调键能被接受并断音节，rime 的候选不分声调，
        // 声调过滤由 App 的 ZhuyinTones 按读音表做，所以这里候选与不打声调时一样
        assertTrue(engine.candidates("186") == engine.candidates("18"))
        assertTrue(engine.candidates("su6") == engine.candidates("su"))
    }
}
