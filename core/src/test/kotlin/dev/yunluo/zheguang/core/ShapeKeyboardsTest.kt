// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 字形输入（笔画 / 仓颉 / 注音）的键位表与键盘布局。 */
class ShapeKeyboardsTest {

    @Test
    fun zhuyinSymbolsAndCodesLineUp() {
        // 每顶键帽都要有对应的键码，而且键码串与方案 alphabet 完全一致
        assertEquals(ZhuyinKeys.SYMBOLS.length, ZhuyinKeys.CODES.length)
        assertEquals(ZhuyinKeys.CODES, ZhuyinKeys.ALPHABET)
        assertEquals(41, ZhuyinKeys.CODES.length)
        for (symbol in ZhuyinKeys.rows.flatten()) {
            assertTrue(ZhuyinKeys.codeOf(symbol) != null, "注音键帽没有键码：$symbol")
        }
        // 大千键位：ㄅ=1 ㄆ=q ㄇ=a ㄈ=z
        assertEquals('1', ZhuyinKeys.codeOf("ㄅ"))
        assertEquals('q', ZhuyinKeys.codeOf("ㄆ"))
        assertEquals('a', ZhuyinKeys.codeOf("ㄇ"))
        assertEquals('z', ZhuyinKeys.codeOf("ㄈ"))
        assertEquals('6', ZhuyinKeys.codeOf("ˊ"))
        assertEquals('7', ZhuyinKeys.codeOf("˙"))
    }

    @Test
    fun zhuyinDisplayShowsFirstToneForSeparator() {
        // su'cl → ㄋㄧˉㄏㄠ：空格打出来的分隔符就是一聲
        assertEquals("ㄋㄧˉㄏㄠ", ZhuyinKeys.display("su'cl"))
        assertEquals('\'', ZhuyinKeys.symbolOf('\''))
    }

    @Test
    fun zhuyinRowsMatchDaqianLayout() {
        // 大千式第一行 11 键，其余三行 10 键
        assertEquals(listOf(11, 10, 10, 10), ZhuyinKeys.rows.map { it.size })
        assertEquals("ㄅ", ZhuyinKeys.rows[0][0])
        assertEquals("ㄦ", ZhuyinKeys.rows[0][10])
        assertEquals("ㄈ", ZhuyinKeys.rows[3][0])
        assertEquals("ㄥ", ZhuyinKeys.rows[3][9])
    }

    @Test
    fun strokeKeysMatchSchemaAlphabet() {
        assertEquals("hspnz", StrokeKeys.ALPHABET)
        assertEquals(5, StrokeKeys.keys.size)
        assertEquals(
            listOf("一", "丨", "丿", "丶", "㇜"),
            StrokeKeys.keys.map { it.first },
        )
        assertEquals("hspnz", StrokeKeys.keys.map { it.second }.joinToString(""))
        // 5 号键折笔严格映射为 U+31DC（㇜），绝不出现康熙部首 U+2F04、乙（U+4E59）、U+31D5 或扩展 B U+200CB
        val displayed = StrokeKeys.display("hspnz")
        assertEquals("一丨丿丶㇜", displayed)
        assertTrue('\u2F04' !in displayed && '乙' !in displayed && '\u31D5' !in displayed)
        assertEquals("一'丨", StrokeKeys.display("h's"))
        // 字体不支持 U+31DC 时可降级为视觉一致的 ㄥ（U+3125），仍绝不出现 U+2F04/乙/U+31D5
        assertEquals("一丨丿丶ㄥ", StrokeKeys.display("hspnz", StrokeKeys.FALLBACK_HZ_CHAR))
        assertEquals(
            listOf(
                KeyIcon.STROKE_H,
                KeyIcon.STROKE_S,
                KeyIcon.STROKE_P,
                KeyIcon.STROKE_N,
                KeyIcon.STROKE_Z,
            ),
            StrokeKeys.ALPHABET.map { StrokeKeys.iconOf(it) },
        )
    }

    @Test
    fun cangjieRootsMatchSchemaXlit() {
        assertEquals("abcdefghijklmnopqrstuvwxyz", CangjieRoots.ALPHABET)
        assertEquals(26, CangjieRoots.ROOTS.length)
        // 与方案 preedit_format 的 xlit 一致
        assertEquals("日月金木水火土竹戈十大中一弓人心手口尸廿山女田難卜符", CangjieRoots.ROOTS)
        assertEquals("日", CangjieRoots.rootOf('a'))
        assertEquals("符", CangjieRoots.rootOf('z'))
        assertEquals("難", CangjieRoots.rootOf('x'))
        // 传 = 人手弓戈（o 人、q 手、n 弓、i 戈）
        assertEquals("人手弓戈", CangjieRoots.display("oqni"))
    }

    @Test
    fun strokeLayoutReusesNineKeyFrame() {
        val spec = KeyboardLayouts.stroke()
        val nine = KeyboardLayouts.nineKey()
        // 与九键同一套架子：行数、行高、键宽单位都一样，皮肤与外观配置才通用
        assertEquals(nine.rows.size, spec.rows.size)
        assertEquals(nine.rowWeights, spec.rowWeights)
        assertEquals(nine.rowSplits, spec.rowSplits)
        assertEquals(nine.unitWidth, spec.unitWidth)
        val rows = spec.rows.drop(1)
        assertEquals(4, rows.size)
        // 每行第一格都是标点条占位键，最后一格是右侧功能键
        assertEquals(KeyAction.QUICK_PUNCT, rows[0][0].action)
        assertEquals(KeyAction.QUICK_PUNCT, rows[1][0].action)
        assertEquals(KeyAction.QUICK_PUNCT, rows[2][0].action)
        assertEquals(KeyAction.BACKSPACE, rows[0].last().action)
        assertEquals(KeyAction.RETRY, rows[1].last().action)
        // 中间九格：五个笔画（带矢量图标）、通配、分词、冒号、分号
        val cells = rows.take(3).map { it.drop(1).dropLast(1) }.flatten()
        assertEquals(9, cells.size)
        assertEquals(listOf("一", "丨", "丿", "丶", "㇜"), cells.take(5).map { it.label })
        assertEquals("hspnz", cells.take(5).map { it.text }.joinToString(""))
        assertEquals(
            listOf(
                KeyIcon.STROKE_H,
                KeyIcon.STROKE_S,
                KeyIcon.STROKE_P,
                KeyIcon.STROKE_N,
                KeyIcon.STROKE_Z,
            ),
            cells.take(5).map { it.icon },
        )
        assertEquals("通配", cells[5].label)
        assertEquals("*", cells[5].text)
        assertEquals(KeyAction.SEPARATOR, cells[6].action)
        // 第三行后两格为冒号、分号，右列底键为数字 0（左列保留原九键标点栏）
        assertEquals(listOf("：", "；"), cells.drop(7).map { it.text })
        val rightBottom = rows[2].last()
        assertEquals("0", rightBottom.label)
        assertEquals("0", rightBottom.text)
        // 笔画键的样式 ID 与 26 键字母 `TEXT:h/s/p/n/z` 完全隔离，避免逐键外观串色/串贴图
        assertEquals(
            listOf("STROKE:h", "STROKE:s", "STROKE:p", "STROKE:n", "STROKE:z", "STROKE:*"),
            cells.take(6).map { KeyStyleIds.of(it) },
        )
        assertTrue(cells.take(6).all { KeyStyleIds.groupOf(KeyStyleIds.of(it)) == KeyGroup.ALPHA })
        // 九格各挂一个数字 1-9：角标显示，上滑上屏，长按气泡里也能选
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9"), cells.map { it.hint })
        assertEquals("1", cells[0].swipeUp)
        assertEquals("", cells[0].swipeDown)
        assertEquals(listOf("6"), cells[5].longPressOptions)
        // 下滑方向时数字改挂下滑
        val down = KeyboardLayouts.stroke(punctuationSwipe = QuickPunctuation.Swipe.DOWN)
        val downCells = down.rows.drop(1).take(3).map { it.drop(1).dropLast(1) }.flatten()
        assertEquals("", downCells[0].swipeUp)
        assertEquals("1", downCells[0].swipeDown)
        // 关掉快捷标点时只有长按能出数字
        val off = KeyboardLayouts.stroke(punctuationSwipe = QuickPunctuation.Swipe.OFF)
        val offCells = off.rows.drop(1).take(3).map { it.drop(1).dropLast(1) }.flatten()
        assertEquals("", offCells[0].swipeUp)
        assertEquals(listOf("1"), offCells[0].longPressOptions)
        assertTrue(spec.rows.last().any { it.action == KeyAction.SPACE })
    }

    @Test
    fun strokeWildcardsExpandToRealCodes() {
        // 没通配符就不展开
        assertTrue(StrokeKeys.expandWildcards("hs").isEmpty())
        // 一个通配符 → 按 h s p n z 顺序展开五个笔画码
        assertEquals(listOf("hh", "hs", "hp", "hn", "hz"), StrokeKeys.expandWildcards("h*"))
        assertEquals(listOf("h'h", "h's", "h'p", "h'n", "h'z"), StrokeKeys.expandWildcards("h'*"))
        // 两个通配符 → 25 个，超过了就截前 25 个
        assertEquals(25, StrokeKeys.expandWildcards("**").size)
        assertEquals(25, StrokeKeys.expandWildcards("***").size)
        // 展开结果都是方案认的字母
        assertTrue(StrokeKeys.expandWildcards("*").all { it[0] in StrokeKeys.ALPHABET })
    }

    @Test
    fun zhuyinLayoutSpellsEveryKey() {
        val spec = KeyboardLayouts.zhuyin()
        val rows = spec.rows.drop(1).dropLast(1)
        // 前三行 11/10/10，第四行 10 个符号加退格补成 11
        assertEquals(listOf(11, 10, 10, 11), rows.map { it.size })
        assertEquals(KeyAction.BACKSPACE, rows[3].last().action)
        // 每个符号键都送得出对应的键码
        for (key in rows.flatMap { it }.filter { it.action == KeyAction.TEXT }) {
            val code = ZhuyinKeys.codeOf(key.label)
            assertTrue(code != null, "键帽没有键码：${key.label}")
            assertEquals(code.toString(), key.text)
        }
        // 底行是编辑区，与 26 键同一套排布（7 个槽：符 / 123 / ，/ 空格 / 。/ 语言 / 回车）
        assertEquals(KeyboardLayouts.qwerty().rows.last().size, spec.rows.last().size)
        assertEquals(7, spec.rows.last().size)
        assertTrue(spec.rows.last().any { it.action == KeyAction.SPACE })
    }

    @Test
    fun cangjieLayoutUsesRootLabels() {
        val spec = KeyboardLayouts.cangjie()
        val letters = spec.rows.drop(1).flatMap { it }.filter { it.action == KeyAction.TEXT }
        assertEquals(26, letters.size)
        // 键帽是字根，提交的是字母，且全小写（仓颉 alphabet 只有小写）
        assertEquals("qwertyuiopasdfghjklzxcvbnm", letters.map { it.text }.joinToString(""))
        assertEquals("手田水口廿卜山戈人心", letters.take(10).map { it.label }.joinToString(""))
        // 行首固定是分词键，末行末尾是退格
        val third = spec.rows[3]
        assertEquals(KeyAction.SEPARATOR, third.first().action)
        assertEquals(KeyAction.BACKSPACE, third.last().action)
    }

    @Test
    fun nineKeyLettersShowUpOnLongPress() {
        val cells = KeyboardLayouts.nineKey().rows.drop(1).take(3).map { it.drop(1).dropLast(1) }.flatten()
        // ABC / DEF / GHI … 每个字母键长按弹出自己的全部字母
        assertEquals(listOf("A", "B", "C"), cells[1].longPressOptions)
        assertEquals(listOf("P", "Q", "R", "S"), cells[6].longPressOptions)
        val bubble = KeyBubbles.longPress(cells[1])
        assertEquals(listOf("A", "B", "C"), bubble.map { it.text })
        assertTrue(bubble.all { it.kind == KeyBubbleKind.OPTION })
        assertEquals(0, KeyBubbles.defaultIndex(bubble))
    }

    @Test
    fun labelOnlyKeysKeepTheirLabelInBubbles() {
        // 键帽与提交内容不同的键：按下气泡显示键帽，长按不弹大小写
        val stroke = KeyboardLayouts.stroke().rows[1][1]
        assertEquals("一", KeyBubbles.preview(stroke))
        // 笔画键的长按气泡只列它挂的那个数字
        assertEquals(listOf("1"), KeyBubbles.longPress(stroke).map { it.text })
        // 5 号键折笔按下气泡为 ㇜（绝非 U+2F04/乙/U+31D5），通配键按下气泡显示「通配」
        val strokeZ = KeyboardLayouts.stroke().rows[2][2]
        assertEquals("㇜", KeyBubbles.preview(strokeZ))
        assertEquals(listOf("5"), KeyBubbles.longPress(strokeZ).map { it.text })
        val wildcard = KeyboardLayouts.stroke().rows[2][3]
        assertEquals("通配", KeyBubbles.preview(wildcard))
        assertEquals(listOf("6"), KeyBubbles.longPress(wildcard).map { it.text })

        val zhuyin = KeyboardLayouts.zhuyin().rows[1][0]
        assertEquals("ㄅ", KeyBubbles.preview(zhuyin))
        assertTrue(KeyBubbles.longPress(zhuyin).isEmpty())

        // 26 键字母键照旧：气泡显示小写字母，长按弹大小写
        val letter = KeyboardLayouts.qwerty().rows[1][0]
        assertEquals("q", KeyBubbles.preview(letter))
        assertTrue(KeyBubbles.longPress(letter).isNotEmpty())
    }
}
